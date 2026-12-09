package kr.leejimin.localaiagent.core

/**
 * OpenAI-compatible chat-completions wire format, shared by OpenRouter, Groq and the Gemini
 * compatibility endpoint. Everything here is pure so the app and the JVM unit tests use the
 * same encoding and decoding.
 */
object OpenAi {
    const val DEFAULT_TEMPERATURE = 0.7

    fun messageJson(message: ChatMessage): Json {
        val fields = LinkedHashMap<String, Json>()
        fields["role"] = Json.of(message.role.wire)
        when (message.role) {
            Role.ASSISTANT -> {
                if (message.toolCalls.isEmpty()) {
                    fields["content"] = Json.of(message.content)
                } else {
                    fields["content"] = if (message.content.isBlank()) Json.Null else Json.of(message.content)
                    fields["tool_calls"] = Json.arr(message.toolCalls.map(::toolCallJson))
                }
            }
            Role.TOOL -> {
                fields["content"] = Json.of(message.content)
                message.toolCallId?.let { fields["tool_call_id"] = Json.of(it) }
                message.name?.let { fields["name"] = Json.of(it) }
            }
            else -> fields["content"] = contentJson(message)
        }
        return Json.obj(fields)
    }

    /**
     * Text-only messages keep the plain string form. With attachments the content becomes the
     * OpenAI vision array: `[{"type":"text"},{"type":"image_url","image_url":{"url":"data:…"}}]`,
     * and text documents are inlined as an extra text part.
     */
    private fun contentJson(message: ChatMessage): Json {
        if (message.attachments.isEmpty()) return Json.of(message.content)
        val parts = ArrayList<Json>()
        if (message.content.isNotBlank()) {
            parts.add(Json.obj("type" to Json.of("text"), "text" to Json.of(message.content)))
        }
        message.attachments.forEach { attachment ->
            val url = attachment.dataUrl()
            if (attachment.isImage && url != null) {
                parts.add(
                    Json.obj(
                        "type" to Json.of("image_url"),
                        "image_url" to Json.obj("url" to Json.of(url)),
                    ),
                )
            } else {
                val body = attachment.text.ifBlank { "(빈 파일)" }
                parts.add(
                    Json.obj(
                        "type" to Json.of("text"),
                        "text" to Json.of("[첨부 파일: " + attachment.name + "]\n" + body),
                    ),
                )
            }
        }
        return if (parts.isEmpty()) Json.of(message.content) else Json.arr(parts)
    }

    fun toolCallJson(call: ToolCall): Json = Json.obj(
        "id" to Json.of(call.id),
        "type" to Json.of("function"),
        "function" to Json.obj(
            "name" to Json.of(call.name),
            "arguments" to Json.of(call.argumentsJson.ifBlank { "{}" }),
        ),
    )

    /** Builds the POST body. [tools] is a list of OpenAI tool objects. */
    fun chatBody(
        model: String,
        messages: List<ChatMessage>,
        tools: List<Json> = emptyList(),
        stream: Boolean = false,
        temperature: Double = DEFAULT_TEMPERATURE,
        maxTokens: Int? = null,
        topP: Double? = null,
    ): Json {
        val fields = LinkedHashMap<String, Json>()
        fields["model"] = Json.of(model)
        fields["messages"] = Json.arr(messages.map(::messageJson))
        fields["temperature"] = Json.of(temperature)
        fields["stream"] = Json.of(stream)
        if (tools.isNotEmpty()) {
            fields["tools"] = Json.arr(tools)
            fields["tool_choice"] = Json.of("auto")
        }
        maxTokens?.let { fields["max_tokens"] = Json.of(it) }
        if (topP != null && topP < 1.0) fields["top_p"] = Json.of(topP)
        return Json.obj(fields)
    }

    /** Parses a non-streaming completion. Throws [ProviderException] when the payload is an error. */
    fun parseResponse(body: String): AssistantTurn {
        val root = try {
            Json.parse(body)
        } catch (e: JsonException) {
            throw ProviderException("응답을 해석하지 못했어요: " + e.message, FailureKind.BAD_RESPONSE)
        }
        val error = root["error"]
        if (error != null && !error.isNull) {
            val text = error["message"]?.asString() ?: error.asString()
            throw ProviderException(
                text ?: "제공자 오류",
                classifyMessage(text),
                retryable = true,
            )
        }
        val choice = root["choices"]?.asArray()?.firstOrNull()
            ?: throw ProviderException("응답에 choices가 없어요", FailureKind.BAD_RESPONSE)
        val message = choice["message"] ?: throw ProviderException("응답에 message가 없어요", FailureKind.BAD_RESPONSE)
        val content = message["content"]?.asString().orEmpty()
        val calls = message["tool_calls"]?.asArray()?.mapNotNull(::parseToolCall).orEmpty()
        return AssistantTurn(
            content = content,
            toolCalls = calls,
            finishReason = choice["finish_reason"]?.asString(),
            model = root["model"]?.asString(),
            promptTokens = root["usage"]?.get("prompt_tokens")?.asInt(),
            completionTokens = root["usage"]?.get("completion_tokens")?.asInt(),
        )
    }

    fun parseToolCall(json: Json): ToolCall? {
        val fn = json["function"] ?: return null
        val name = fn["name"]?.asString() ?: return null
        val args = when (val raw = fn["arguments"]) {
            is Json.Str -> raw.value
            null, is Json.Null -> "{}"
            else -> raw.stringify()
        }
        return ToolCall(json["id"]?.asString() ?: "call_" + name, name, args)
    }

    /** Strips the "data: " prefix from an SSE line; null for comments, blank lines and [DONE]. */
    fun ssePayload(line: String): String? {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith(":")) return null
        if (!trimmed.startsWith("data:")) return null
        val payload = trimmed.removePrefix("data:").trim()
        if (payload.isEmpty() || payload == "[DONE]") return null
        return payload
    }

    fun isDone(line: String): Boolean = line.trim().removePrefix("data:").trim() == "[DONE]"

    /** One parsed streaming delta. */
    data class StreamDelta(
        val content: String? = null,
        val toolCallIndex: Int? = null,
        val toolCallId: String? = null,
        val toolCallName: String? = null,
        val toolCallArguments: String? = null,
        val finishReason: String? = null,
        val model: String? = null,
        val error: String? = null,
        val promptTokens: Int? = null,
        val completionTokens: Int? = null,
    )

    fun parseStreamEvent(payload: String): StreamDelta {
        val root = try {
            Json.parse(payload)
        } catch (e: JsonException) {
            return StreamDelta(error = "스트림 조각 해석 실패")
        }
        root["error"]?.let { err ->
            if (!err.isNull) return StreamDelta(error = err["message"]?.asString() ?: err.asString())
        }
        val choice = root["choices"]?.asArray()?.firstOrNull()
        val usage = root["usage"]
        if (choice == null) {
            return StreamDelta(
                model = root["model"]?.asString(),
                promptTokens = usage?.get("prompt_tokens")?.asInt(),
                completionTokens = usage?.get("completion_tokens")?.asInt(),
            )
        }
        val delta = choice["delta"] ?: choice["message"]
        var index: Int? = null
        var id: String? = null
        var name: String? = null
        var args: String? = null
        delta?.get("tool_calls")?.asArray()?.forEach { call ->
            val position = call["index"]?.asInt() ?: 0
            val fn = call["function"]
            if (fn != null || call["id"] != null) {
                index = position
                call["id"]?.asString()?.let { id = it }
                fn?.get("name")?.asString()?.let { name = it }
                fn?.get("arguments")?.asString()?.let { args = it }
            }
        }
        return StreamDelta(
            content = delta?.get("content")?.asString(),
            toolCallIndex = index,
            toolCallId = id,
            toolCallName = name,
            toolCallArguments = args,
            finishReason = choice["finish_reason"]?.asString(),
            model = root["model"]?.asString(),
            promptTokens = usage?.get("prompt_tokens")?.asInt(),
            completionTokens = usage?.get("completion_tokens")?.asInt(),
        )
    }

    /**
     * Reassembles streamed deltas (content and tool-call fragments) into one assistant turn.
     * Tool calls arrive split across chunks: id/name first, then argument fragments.
     */
    class StreamAccumulator {
        private val content = StringBuilder()
        private val calls = LinkedHashMap<Int, MutableToolCall>()
        var finishReason: String? = null
            private set
        var model: String? = null
            private set
        var promptTokens: Int? = null
            private set
        var completionTokens: Int? = null
            private set

        private data class MutableToolCall(
            var id: String? = null,
            var name: String? = null,
            val arguments: StringBuilder = StringBuilder(),
        )

        fun add(delta: StreamDelta) {
            delta.model?.let { model = it }
            delta.promptTokens?.let { promptTokens = it }
            delta.completionTokens?.let { completionTokens = it }
            delta.content?.let { if (it != "null") content.append(it) }
            delta.finishReason?.let { finishReason = it }
            val index = delta.toolCallIndex
            if (index != null && (delta.toolCallId != null || delta.toolCallName != null || delta.toolCallArguments != null)) {
                val call = calls.getOrPut(index) { MutableToolCall() }
                delta.toolCallId?.let { call.id = it }
                delta.toolCallName?.let { call.name = it }
                delta.toolCallArguments?.let { call.arguments.append(it) }
            }
        }

        fun finish(): AssistantTurn = AssistantTurn(
            content = content.toString(),
            toolCalls = calls.entries.sortedBy { it.key }.mapNotNull { (_, call) ->
                val name = call.name ?: return@mapNotNull null
                ToolCall(call.id ?: "call_$name", name, call.arguments.toString().ifBlank { "{}" })
            },
            finishReason = finishReason,
            model = model,
            promptTokens = promptTokens,
            completionTokens = completionTokens,
        )

        val streamedChars: Int get() = content.length

        fun contentOrEmpty(): String = content.toString()
    }

    /** Builds one SSE chunk in OpenAI's streaming shape (used by the local /v1 gateway). */
    fun streamChunk(
        id: String,
        model: String,
        content: String? = null,
        toolCalls: Json? = null,
        finishReason: String? = null,
        role: String? = if (content == null && toolCalls == null && finishReason == null) "assistant" else null,
    ): String {
        val delta = LinkedHashMap<String, Json>()
        role?.let { delta["role"] = Json.of(it) }
        content?.let { delta["content"] = Json.of(it) }
        toolCalls?.let { delta["tool_calls"] = it }
        val chunk = Json.obj(
            "id" to Json.of(id),
            "object" to Json.of("chat.completion.chunk"),
            "created" to Json.of(System.currentTimeMillis() / 1000),
            "model" to Json.of(model),
            "choices" to Json.arr(
                Json.obj(
                    "index" to Json.of(0),
                    "delta" to Json.obj(delta),
                    "finish_reason" to Json.strOrNull(finishReason),
                ),
            ),
        )
        return "data: " + chunk.stringify() + "\n\n"
    }

    fun finalChunk(id: String, model: String, finishReason: String?): String =
        streamChunk(id, model, finishReason = finishReason ?: "stop") + "data: [DONE]\n\n"

    /** Error payload in OpenAI's shape, so OpenCode and other clients can show it. */
    fun errorJson(message: String, type: String = "provider_error", code: Int? = null): String =
        Json.obj(
            "error" to Json.obj(
                "message" to Json.of(message),
                "type" to Json.of(type),
                "code" to (code?.let { Json.of(it) } ?: Json.Null),
            ),
        ).stringify()

    /** Maps a provider error message to a failure kind when no HTTP status is available. */
    fun classifyMessage(message: String?): FailureKind {
        val text = message.orEmpty().lowercase()
        return when {
            "rate limit" in text || "rate_limit" in text || "429" in text -> FailureKind.RATE_LIMIT
            "quota" in text || "insufficient" in text || "credits" in text -> FailureKind.QUOTA
            "api key" in text || "unauthor" in text || "401" in text || "authentication" in text -> FailureKind.AUTH
            "context length" in text || "too many tokens" in text || "maximum context" in text -> FailureKind.CONTEXT
            "timeout" in text || "timed out" in text -> FailureKind.TIMEOUT
            "overload" in text || "unavailable" in text || "500" in text || "502" in text || "503" in text -> FailureKind.SERVER
            else -> FailureKind.UNKNOWN
        }
    }
}

enum class FailureKind {
    RATE_LIMIT,
    SERVER,
    TIMEOUT,
    AUTH,
    QUOTA,
    CONTEXT,
    NETWORK,
    BAD_RESPONSE,
    BAD_REQUEST,
    UNKNOWN,
}

class ProviderException(
    message: String,
    val kind: FailureKind,
    val statusCode: Int? = null,
    val retryable: Boolean = false,
) : Exception(message)

fun kindForStatus(status: Int, message: String? = null): FailureKind = when {
    status == 429 -> FailureKind.RATE_LIMIT
    status == 408 -> FailureKind.TIMEOUT
    status == 401 || status == 403 -> FailureKind.AUTH
    status == 400 || status == 404 || status == 422 -> {
        val classified = OpenAi.classifyMessage(message)
        if (classified == FailureKind.CONTEXT) FailureKind.CONTEXT else FailureKind.BAD_REQUEST
    }
    status == 402 -> FailureKind.QUOTA
    status in 500..599 -> FailureKind.SERVER
    else -> OpenAi.classifyMessage(message)
}
