package kr.leejimin.localaiagent.core

import java.io.IOException

data class HttpRequest(
    val url: String,
    val headers: Map<String, String>,
    val body: String,
    val timeoutMs: Int = 60_000,
)

data class HttpResponse(
    val code: Int,
    val body: String,
    /** Lowercased response header names → first value (rate-limit headers for usage display). */
    val headers: Map<String, String> = emptyMap(),
)

/**
 * HTTP access point. The device uses HttpURLConnection; unit tests inject a fake so the fallback
 * chain, tool loop and gateway conversion can be exercised without a network or Android runtime.
 */
interface Transport {
    /**
     * Performs the request. When [onLine] is set the response body is delivered line by line as it
     * arrives (SSE), and the returned body holds whatever was accumulated.
     */
    fun execute(request: HttpRequest, onLine: ((String) -> Unit)? = null): HttpResponse
}

class TransportException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** API keys per provider plus the OpenRouter attribution headers. */
data class LlmCredentials(
    val keys: Map<Provider, String> = emptyMap(),
    val referer: String = "https://leejimin.kr/tab-agent",
    val title: String = "Tab AI Agent",
    val timeoutMs: Int = 90_000,
) {
    fun keyFor(provider: Provider): String? = keys[provider]?.trim()?.takeIf { it.isNotEmpty() }
    fun has(provider: Provider): Boolean = keyFor(provider) != null
    fun availableProviders(): Set<Provider> = Provider.entries.filter { has(it) }.toSet()
}

/** Performs one provider call and applies the fallback policy across a candidate chain. */
class LlmCaller(
    private val transport: Transport,
    private val usage: UsageSink = UsageSink.NONE,
    private val cooldowns: ModelCooldown = ModelCooldown(),
) {

    data class Outcome(
        val turn: AssistantTurn,
        val spec: ModelSpec,
        val elapsedMs: Long,
        val attempts: List<Attempt>,
        val streamedText: Boolean = false,
    )

    data class Attempt(val spec: ModelSpec, val kind: FailureKind, val message: String, val status: Int? = null)

    /**
     * Tries [chain] in order until one returns. [onDelta] receives streamed text as it arrives;
     * [onAttempt] reports each failed hop so the UI can show what was tried.
     */
    fun call(
        chain: List<ModelSpec>,
        messages: List<ChatMessage>,
        tools: List<Json>,
        credentials: LlmCredentials,
        temperature: Double = OpenAi.DEFAULT_TEMPERATURE,
        maxTokens: Int? = null,
        topP: Double? = null,
        stream: Boolean = true,
        onDelta: ((String) -> Unit)? = null,
        onAttempt: ((Attempt) -> Unit)? = null,
    ): Outcome {
        if (chain.isEmpty()) {
            throw ProviderException("사용할 수 있는 모델이 없어요. 설정에서 API 키를 넣어 주세요.", FailureKind.AUTH)
        }
        // Models cooling down after 429/402/5xx are skipped without another request. When every
        // candidate is cooling, use the full list so a long session still gets an answer.
        val cooled = chain.filterNot { cooldowns.isCooling(it.key) }
        val usableChain = if (cooled.isNotEmpty()) cooled else chain
        val attempts = ArrayList<Attempt>()
        val blocked = HashSet<Provider>()
        var lastError: ProviderException? = null
        var streamedAny = false

        var current: ModelSpec? = usableChain.firstOrNull()
        while (current != null) {
            val spec = current
            if (spec.provider in blocked) {
                current = FallbackPolicy.next(usableChain, spec, FailureKind.AUTH, blocked)
                continue
            }
            val key = credentials.keyFor(spec.provider)
            if (key == null) {
                attempts.add(Attempt(spec, FailureKind.AUTH, "${spec.provider.displayName} API 키 없음"))
                blocked.add(spec.provider)
                current = FallbackPolicy.next(usableChain, spec, FailureKind.AUTH, blocked)
                continue
            }
            val started = System.currentTimeMillis()
            var emittedHere = false
            try {
                val turn = callSingle(
                    spec, key, messages, tools, credentials, temperature, maxTokens, stream,
                    topP = topP,
                    onDelta = { delta ->
                        emittedHere = true
                        streamedAny = true
                        onDelta?.invoke(delta)
                    },
                )
                return Outcome(
                    turn = turn,
                    spec = spec,
                    elapsedMs = System.currentTimeMillis() - started,
                    attempts = attempts,
                    streamedText = emittedHere,
                )
            } catch (e: ProviderException) {
                lastError = e
                attempts.add(Attempt(spec, e.kind, e.message ?: "오류", e.statusCode))
                onAttempt?.invoke(attempts.last())
                val cooldownMs = ModelCooldown.durationFor(e.kind)
                if (cooldownMs > 0) {
                    cooldowns.mark(spec.key, cooldownMs)
                    if (e.kind == FailureKind.QUOTA || e.kind == FailureKind.AUTH) {
                        cooldowns.mark("provider::" + spec.provider.wireName, cooldownMs)
                    }
                }
                if (FallbackPolicy.blocksProvider(e.kind)) blocked.add(spec.provider)
                val blockedHere = FallbackPolicy.blocksProvider(e.kind)
                if (emittedHere || streamedAny) throw e
                if (!blockedHere && !FallbackPolicy.isRetryable(e.kind)) throw e
                current = FallbackPolicy.next(usableChain, spec, e.kind, blocked)
            }
        }
        throw lastError ?: ProviderException("모든 모델이 실패했어요.", FailureKind.UNKNOWN)
    }

    fun callSingle(
        spec: ModelSpec,
        apiKey: String,
        messages: List<ChatMessage>,
        tools: List<Json>,
        credentials: LlmCredentials,
        temperature: Double,
        maxTokens: Int?,
        stream: Boolean,
        topP: Double? = null,
        onDelta: ((String) -> Unit)? = null,
    ): AssistantTurn {
        val body = OpenAi.chatBody(
            model = spec.id,
            messages = messages,
            tools = tools,
            stream = stream,
            temperature = temperature,
            maxTokens = maxTokens,
            topP = topP,
        ).stringify()
        val headers = headersFor(spec.provider, apiKey, credentials)
        var recorded = false
        return try {
            if (stream) {
                val accumulator = OpenAi.StreamAccumulator()
                val response = transport.execute(
                    HttpRequest(spec.provider.chatUrl, headers, body, credentials.timeoutMs),
                ) { line ->
                    if (OpenAi.isDone(line)) return@execute
                    val payload = OpenAi.ssePayload(line) ?: return@execute
                    val delta = OpenAi.parseStreamEvent(payload)
                    delta.error?.let { throw ProviderException(it, OpenAi.classifyMessage(it), retryable = true) }
                    accumulator.add(delta)
                    delta.content?.let { onDelta?.invoke(it) }
                }
                if (response.code !in 200..299) {
                    record(usage, spec, false, response, null)
                    recorded = true
                    throw httpError(response)
                }
                val turn = accumulator.finish()
                if (turn.content.isBlank() && turn.toolCalls.isEmpty()) {
                    record(usage, spec, false, response, null)
                    recorded = true
                    throw ProviderException("빈 응답을 받았어요", FailureKind.BAD_RESPONSE)
                }
                recorded = true
                record(
                    usage, spec, true, response,
                    turn.copy(
                        promptTokens = turn.promptTokens,
                        completionTokens = turn.completionTokens ?: TokenEstimate.of(accumulator.contentOrEmpty()),
                    ),
                    promptFallback = TokenEstimate.of(body),
                )
                turn
            } else {
                val response = transport.execute(HttpRequest(spec.provider.chatUrl, headers, body, credentials.timeoutMs))
                if (response.code !in 200..299) {
                    record(usage, spec, false, response, null)
                    recorded = true
                    throw httpError(response)
                }
                val turn = OpenAi.parseResponse(response.body)
                recorded = true
                record(usage, spec, true, response, turn, promptFallback = TokenEstimate.of(body))
                turn
            }
        } catch (e: ProviderException) {
            if (!recorded) record(usage, spec, false, null, null)
            throw e
        } catch (e: TransportException) {
            if (!recorded) record(usage, spec, false, null, null)
            throw ProviderException(e.message ?: "네트워크 오류", FailureKind.NETWORK, retryable = true)
        } catch (e: IOException) {
            if (!recorded) record(usage, spec, false, null, null)
            throw ProviderException(e.message ?: "네트워크 오류", FailureKind.NETWORK, retryable = true)
        }
    }

    private fun record(
        sink: UsageSink,
        spec: ModelSpec,
        ok: Boolean,
        response: HttpResponse?,
        turn: AssistantTurn?,
        promptFallback: Int = 0,
    ) {
        sink.record(
            CallRecord(
                provider = spec.provider,
                model = spec.id,
                ok = ok,
                status = response?.code,
                promptTokens = turn?.promptTokens ?: if (ok) promptFallback else null,
                completionTokens = turn?.completionTokens,
                headers = response?.headers.orEmpty(),
            ),
        )
    }

    private fun httpError(response: HttpResponse): ProviderException {
        val message = try {
            val root = Json.parse(response.body)
            root["error"]?.get("message")?.asString() ?: root["error"]?.asString() ?: response.body
        } catch (e: JsonException) {
            response.body
        }
        val kind = kindForStatus(response.code, message)
        val trimmed = message.take(400)
        return ProviderException(
            "${response.code} ${trimmed.ifBlank { "요청 실패" }}",
            kind,
            response.code,
            retryable = FallbackPolicy.isRetryable(kind),
        )
    }

    private fun headersFor(provider: Provider, apiKey: String, credentials: LlmCredentials): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        headers["Content-Type"] = "application/json"
        headers["Accept"] = "application/json"
        headers["Authorization"] = "Bearer $apiKey"
        if (provider == Provider.OPENROUTER) {
            headers["HTTP-Referer"] = credentials.referer
            headers["X-Title"] = credentials.title
        }
        return headers
    }
}
