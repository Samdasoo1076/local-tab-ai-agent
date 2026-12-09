package kr.leejimin.localaiagent.core

import java.net.URLDecoder

/** Minimal HTTP/1.1 request parsing shared by the on-device bridge server and its tests. */
object HttpProtocol {
    data class Request(
        val method: String,
        val path: String,
        val query: Map<String, String>,
        val headers: Map<String, String>,
        val body: String,
    ) {
        fun header(name: String): String? = headers[name.lowercase()]
    }

    /** Parses the request line and headers; [body] is read separately by content length. */
    fun parseHead(lines: List<String>): Request? {
        val startLine = lines.firstOrNull()?.trim().orEmpty()
        val parts = startLine.split(' ')
        if (parts.size < 2) return null
        val method = parts[0].uppercase()
        val target = parts[1]
        val questionMark = target.indexOf('?')
        val path = if (questionMark >= 0) target.substring(0, questionMark) else target
        val query = LinkedHashMap<String, String>()
        if (questionMark >= 0) {
            target.substring(questionMark + 1).split('&').forEach { pair ->
                if (pair.isBlank()) return@forEach
                val eq = pair.indexOf('=')
                val key = if (eq >= 0) pair.substring(0, eq) else pair
                val value = if (eq >= 0) pair.substring(eq + 1) else ""
                query[decode(key)] = decode(value)
            }
        }
        val headers = LinkedHashMap<String, String>()
        lines.drop(1).forEach { line ->
            val colon = line.indexOf(':')
            if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
        }
        return Request(method, normalize(path), query, headers, "")
    }

    fun normalize(path: String): String {
        val trimmed = path.trim().ifEmpty { "/" }
        val noDuplicate = trimmed.replace(Regex("/{2,}"), "/")
        return if (noDuplicate.length > 1) noDuplicate.trimEnd('/') else noDuplicate
    }

    private fun decode(value: String): String = try {
        URLDecoder.decode(value, "UTF-8")
    } catch (e: Exception) {
        value
    }

    data class Response(
        val code: Int,
        val contentType: String,
        val body: String,
        val extraHeaders: Map<String, String> = emptyMap(),
    ) {
        fun toBytes(): ByteArray = buildString {
            append("HTTP/1.1 ").append(code).append(' ').append(reason(code)).append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(body.toByteArray(Charsets.UTF_8).size).append("\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Headers: *\r\n")
            append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n")
            extraHeaders.forEach { (k, v) -> append(k).append(": ").append(v).append("\r\n") }
            append("\r\n").append(body)
        }.toByteArray(Charsets.UTF_8)

        companion object {
            fun json(body: String, code: Int = 200): Response = Response(code, "application/json; charset=utf-8", body)
            fun html(body: String): Response = Response(200, "text/html; charset=utf-8", body)
            fun text(body: String, code: Int = 200): Response = Response(code, "text/plain; charset=utf-8", body)
            fun streamHead(): ByteArray = (
                "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: text/event-stream; charset=utf-8\r\n" +
                    "Cache-Control: no-cache\r\n" +
                    "Connection: close\r\n" +
                    "X-Accel-Buffering: no\r\n" +
                    "Access-Control-Allow-Origin: *\r\n" +
                    "\r\n"
                ).toByteArray(Charsets.UTF_8)
        }
    }

    fun reason(code: Int): String = when (code) {
        200 -> "OK"
        204 -> "No Content"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        500 -> "Internal Server Error"
        502 -> "Bad Gateway"
        503 -> "Service Unavailable"
        else -> "OK"
    }
}

/**
 * OpenAI-compatible proxy exposed on the local bridge, so OpenCode or any other OpenAI client can
 * use the tablet as a multi-provider (OpenRouter/Groq) endpoint with automatic fallback.
 */
class Gateway(
    private val transport: Transport,
    private val usage: UsageSink = UsageSink.NONE,
) {

    data class Result(val code: Int, val body: String, val contentType: String = "application/json; charset=utf-8")

    fun modelsJson(config: AgentConfig, servedModels: List<String> = emptyList()): String {
        val ids = LinkedHashSet<String>()
        ids.add("auto")
        config.primary?.let { ids.add(it.id) }
        config.fallbacks.forEach { ids.add(it.id) }
        servedModels.forEach { ids.add(it) }
        Presets.all().forEach { spec ->
            if (config.credentials.has(spec.provider)) ids.add(spec.id)
        }
        val data = ids.map { id ->
            Json.obj(
                "id" to Json.of(id),
                "object" to Json.of("model"),
                "created" to Json.of(0),
                "owned_by" to Json.of(providerFor(id, config)?.wireName ?: "local-ai-agent"),
            )
        }
        return Json.obj(
            "object" to Json.of("list"),
            "data" to Json.arr(data),
        ).stringify()
    }

    private fun providerFor(id: String, config: AgentConfig): Provider? {
        config.primary?.takeIf { it.id == id }?.let { return it.provider }
        config.fallbacks.firstOrNull { it.id == id }?.let { return it.provider }
        return Presets.all().firstOrNull { it.id == id }?.provider
    }

    /**
     * Handles POST /v1/chat/completions. [writer] receives raw SSE text when the client asked for
     * `stream: true`; it is null for a normal JSON response.
     */
    fun chat(rawBody: String, config: AgentConfig, writer: ((String) -> Unit)? = null): Result {
        val request = try {
            Json.parse(rawBody)
        } catch (e: JsonException) {
            return Result(400, OpenAi.errorJson("요청 본문을 해석하지 못했어요: " + e.message, "invalid_request_error", 400))
        }
        val streamRequested = request["stream"]?.asBool() ?: false
        val requested = request["model"]?.asString()
        val available = config.credentials.availableProviders()
        if (available.isEmpty()) {
            return Result(
                503,
                OpenAi.errorJson("설정된 API 키가 없어요. 앱 설정에서 OpenRouter 또는 Groq 키를 넣어 주세요.", "no_api_key", 503),
            )
        }
        val resolved = FallbackPolicy.resolveRequestedModel(requested, config.primary, available)
            ?: return Result(
                503,
                OpenAi.errorJson("설정된 API 키가 없어요. 앱 설정에서 OpenRouter 또는 Groq 키를 넣어 주세요.", "no_api_key", 503),
            )
        val chain = FallbackPolicy.chain(
            primary = resolved,
            fallbacks = config.chain().filter { it.key != resolved.key },
            availableProviders = available,
        )
        val messagesSummary = request["messages"]?.asArray()?.size ?: 0
        if (messagesSummary == 0) {
            return Result(400, OpenAi.errorJson("messages가 비어 있어요", "invalid_request_error", 400))
        }

        val attempts = ArrayList<String>()
        val blocked = HashSet<Provider>()
        var current: ModelSpec? = chain.firstOrNull()
        while (current != null) {
            val spec = current
            val key = config.credentials.keyFor(spec.provider)
            if (key == null || spec.provider in blocked) {
                attempts.add("${spec.provider.displayName}/${spec.id}: 키 없음 또는 차단")
                current = FallbackPolicy.next(chain, spec, FailureKind.AUTH, blocked)
                continue
            }
            val payload = withModel(request, spec.id).stringify()
            val headers = headersFor(spec.provider, key, config.credentials)
            try {
                if (streamRequested && writer != null) {
                    var forwardedAny = false
                    var forwardedChars = 0
                    val response = transport.execute(
                        HttpRequest(spec.provider.chatUrl, headers, payload, config.credentials.timeoutMs),
                    ) { line ->
                        if (line.isBlank()) return@execute
                        if (OpenAi.isDone(line)) return@execute
                        val data = OpenAi.ssePayload(line) ?: return@execute
                        if (Json.parseLenient(data)?.get("error")?.isNull == false) return@execute
                        forwardedAny = true
                        forwardedChars += data.length
                        writer("data: " + data + "\n\n")
                    }
                    recordBridge(spec, response.code in 200..299, response, TokenEstimate.of(payload), TokenEstimate.of("x".repeat(forwardedChars / 8)))
                    if (response.code !in 200..299) {
                        if (forwardedAny) {
                            writer(OpenAi.errorJson(upstreamError(response), "upstream_error", response.code))
                            writer("data: [DONE]\n\n")
                            return Result(200, "")
                        }
                        val kind = kindForStatus(response.code, response.body)
                        attempts.add("${spec.provider.displayName}/${spec.id}: ${response.code}")
                        if (FallbackPolicy.blocksProvider(kind)) blocked.add(spec.provider)
                        if (!FallbackPolicy.isRetryable(kind)) {
                            return Result(response.code, OpenAi.errorJson(upstreamError(response), "upstream_error", response.code))
                        }
                        current = FallbackPolicy.next(chain, spec, kind, blocked)
                        continue
                    }
                    writer("data: [DONE]\n\n")
                    return Result(200, "", "text/event-stream; charset=utf-8")
                }

                // A client may ask for stream:true while the caller collected a single body; never
                // forward a streaming flag to a non-streaming read.
                val singlePayload = if (streamRequested) {
                    val fields = LinkedHashMap(withModel(request, spec.id).asObject())
                    fields["stream"] = Json.of(false)
                    Json.obj(fields).stringify()
                } else payload
                val response = transport.execute(HttpRequest(spec.provider.chatUrl, headers, singlePayload, config.credentials.timeoutMs))
                recordBridge(spec, response.code in 200..299, response, TokenEstimate.of(payload), 0)
                if (response.code !in 200..299) {
                    val kind = kindForStatus(response.code, upstreamError(response))
                    attempts.add("${spec.provider.displayName}/${spec.id}: ${response.code}")
                    if (FallbackPolicy.blocksProvider(kind)) blocked.add(spec.provider)
                    if (!FallbackPolicy.isRetryable(kind)) {
                        return Result(response.code, OpenAi.errorJson(upstreamError(response), "upstream_error", response.code))
                    }
                    current = FallbackPolicy.next(chain, spec, kind, blocked)
                    continue
                }
                // Pass the provider body through untouched: tools, tool_calls and usage stay intact.
                val measured = runCatching {
                    val root = Json.parse(response.body)
                    (root["usage"]?.get("prompt_tokens")?.asInt() ?: 0) to
                        (root["usage"]?.get("completion_tokens")?.asInt() ?: 0)
                }.getOrNull()
                if (measured != null) recordBridge(spec, true, response, measured.first, measured.second)
                return Result(200, response.body)
            } catch (e: Exception) {
                val kind = if (e is ProviderException) e.kind else FailureKind.NETWORK
                recordBridge(spec, false, null, 0, 0)
                attempts.add("${spec.provider.displayName}/${spec.id}: ${e.message}")
                if (!FallbackPolicy.isRetryable(kind)) {
                    return Result(502, OpenAi.errorJson(e.message ?: "업스트림 오류", "upstream_error", 502))
                }
                current = FallbackPolicy.next(chain, spec, kind, blocked)
            }
        }
        return Result(
            502,
            OpenAi.errorJson(
                "모든 모델이 실패했어요. 시도: " + attempts.joinToString(" / "),
                "all_models_failed",
                502,
            ),
        )
    }

    private fun recordBridge(spec: ModelSpec, ok: Boolean, response: HttpResponse?, prompt: Int, completion: Int) {
        val measured = response?.let {
            runCatching {
                val root = Json.parse(it.body)
                root["usage"]?.get("prompt_tokens")?.asInt() to root["usage"]?.get("completion_tokens")?.asInt()
            }.getOrNull()
        }
        usage.record(
            CallRecord(
                provider = spec.provider,
                model = spec.id,
                ok = ok,
                status = response?.code,
                promptTokens = measured?.first ?: if (ok) prompt else null,
                completionTokens = measured?.second ?: if (ok) completion else null,
                headers = response?.headers.orEmpty(),
                source = CallSource.BRIDGE,
            ),
        )
    }

    private fun withModel(request: Json, model: String): Json {
        val fields = LinkedHashMap(request.asObject())
        fields["model"] = Json.of(model)
        return Json.obj(fields)
    }

    private fun headersFor(provider: Provider, key: String, credentials: LlmCredentials): Map<String, String> =
        LinkedHashMap<String, String>().apply {
            put("Content-Type", "application/json")
            put("Accept", "application/json")
            put("Authorization", "Bearer $key")
            if (provider == Provider.OPENROUTER) {
                put("HTTP-Referer", credentials.referer)
                put("X-Title", credentials.title)
            }
        }

    private fun upstreamError(response: HttpResponse): String = try {
        val root = Json.parse(response.body)
        root["error"]?.get("message")?.asString() ?: root["error"]?.asString() ?: response.body.take(400)
    } catch (e: JsonException) {
        response.body.take(400).ifBlank { "HTTP " + response.code }
    }
}
