package kr.leejimin.localaiagent

import kr.leejimin.localaiagent.core.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeTransport(private val handler: (HttpRequest, ((String) -> Unit)?) -> HttpResponse) : Transport {
    val requests = ArrayList<HttpRequest>()
    override fun execute(request: HttpRequest, onLine: ((String) -> Unit)?): HttpResponse {
        requests.add(request)
        return handler(request, onLine)
    }

    fun bodyAt(index: Int): Json = Json.parse(requests[index].body)
    fun modelAt(index: Int): String = bodyAt(index)["model"]!!.asString()!!
}

/** Emits SSE lines the way HTTP providers do. */
fun sseResponse(vararg payloads: String): (HttpRequest, ((String) -> Unit)?) -> HttpResponse = { _, onLine ->
    payloads.forEach { payload ->
        onLine?.invoke("data: $payload")
        onLine?.invoke("")
    }
    onLine?.invoke("data: [DONE]")
    HttpResponse(200, "")
}

fun jsonResponse(body: String): (HttpRequest, ((String) -> Unit)?) -> HttpResponse = { _, _ ->
    HttpResponse(200, body)
}

class OpenAiProtocolTest {
    @Test
    fun buildsBodyWithToolsAndToolMessages() {
        val messages = listOf(
            ChatMessage(Role.SYSTEM, "너는 에이전트"),
            ChatMessage(Role.USER, "지금 몇 시야?"),
            ChatMessage(
                Role.ASSISTANT,
                "",
                toolCalls = listOf(ToolCall("call_1", "get_current_time", "{}")),
            ),
            ChatMessage(Role.TOOL, "14:02", toolCallId = "call_1", name = "get_current_time"),
        )
        val tools = listOf(
            Json.obj(
                "type" to Json.of("function"),
                "function" to Json.obj("name" to Json.of("get_current_time")),
            ),
        )
        val body = OpenAi.chatBody("openrouter/free", messages, tools, stream = false)
        val encoded = Json.parse(body.stringify())
        assertEquals("openrouter/free", encoded["model"]!!.asString())
        assertEquals(4, encoded["messages"]!!.asArray().size)
        val assistant = encoded["messages"]!![2]!!
        assertTrue(assistant["content"]!!.isNull)
        assertEquals("call_1", assistant["tool_calls"]!![0]!!["id"]!!.asString())
        assertEquals("{}", assistant["tool_calls"]!![0]!!["function"]!!["arguments"]!!.asString())
        val toolMessage = encoded["messages"]!![3]!!
        assertEquals("tool", toolMessage["role"]!!.asString())
        assertEquals("call_1", toolMessage["tool_call_id"]!!.asString())
        assertEquals(1, encoded["tools"]!!.asArray().size)
        assertEquals("auto", encoded["tool_choice"]!!.asString())
    }

    @Test
    fun parsesNativeToolCalls() {
        val body = """
            {"id":"gen-1","model":"meta-llama/llama-3.3-70b-instruct:free",
             "choices":[{"index":0,"finish_reason":"tool_calls","message":{"role":"assistant","content":null,
             "tool_calls":[{"id":"call_9","type":"function","function":{"name":"web_search","arguments":"{\"query\":\"오늘 날씨\"}"}}]}}],
             "usage":{"prompt_tokens":10,"completion_tokens":5}}
        """.trimIndent()
        val turn = OpenAi.parseResponse(body)
        assertEquals(1, turn.toolCalls.size)
        assertEquals("web_search", turn.toolCalls[0].name)
        assertEquals("오늘 날씨", turn.toolCalls[0].arguments()["query"]!!.asString())
        assertEquals("meta-llama/llama-3.3-70b-instruct:free", turn.model)
        assertEquals(10, turn.promptTokens)
    }

    @Test
    fun errorPayloadBecomesRateLimit() {
        val error = runCatching { OpenAi.parseResponse("""{"error":{"message":"Rate limit exceeded: free-models-per-min","code":429}}""") }
        val exception = error.exceptionOrNull() as ProviderException
        assertEquals(FailureKind.RATE_LIMIT, exception.kind)
    }

    @Test
    fun classifiesHttpStatuses() {
        assertEquals(FailureKind.RATE_LIMIT, kindForStatus(429))
        assertEquals(FailureKind.SERVER, kindForStatus(503))
        assertEquals(FailureKind.AUTH, kindForStatus(401))
        assertEquals(FailureKind.TIMEOUT, kindForStatus(408))
        assertEquals(FailureKind.CONTEXT, kindForStatus(400, "This model's maximum context length is 8192 tokens"))
        assertEquals(FailureKind.BAD_REQUEST, kindForStatus(400, "invalid tool schema"))
    }

    @Test
    fun accumulatesFragmentedStream() {
        val accumulator = OpenAi.StreamAccumulator()
        val events = listOf(
            """{"model":"qwen/qwen3-32b","choices":[{"delta":{"role":"assistant"},"finish_reason":null}]}""",
            """{"choices":[{"delta":{"content":"안녕"},"finish_reason":null}]}""",
            """{"choices":[{"delta":{"content":"하세요"},"finish_reason":null}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","function":{"name":"memory_search","arguments":""}}]},"finish_reason":null}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"{\"query\":\"차"}}]},"finish_reason":null}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"량\"}"}}]},"finish_reason":null}]}""",
            """{"choices":[{"delta":{},"finish_reason":"tool_calls"}]}""",
        )
        events.forEach { accumulator.add(OpenAi.parseStreamEvent(it)) }
        val turn = accumulator.finish()
        assertEquals("안녕하세요", turn.content)
        assertEquals(1, turn.toolCalls.size)
        assertEquals("memory_search", turn.toolCalls[0].name)
        assertEquals("차량", turn.toolCalls[0].arguments()["query"]!!.asString())
        assertEquals("tool_calls", turn.finishReason)
        assertEquals("qwen/qwen3-32b", turn.model)
    }

    @Test
    fun sseHelpers() {
        assertEquals("""{"a":1}""", OpenAi.ssePayload("data: {\"a\":1}"))
        assertEquals(null, OpenAi.ssePayload(": ping"))
        assertEquals(null, OpenAi.ssePayload(""))
        assertTrue(OpenAi.isDone("data: [DONE]"))
        assertFalse(OpenAi.isDone("data: {}"))
    }

    @Test
    fun buildsSseChunkShape() {
        val chunk = OpenAi.streamChunk("chatcmpl-1", "openrouter/free", content = "안녕")
        assertTrue(chunk.startsWith("data: {"))
        assertTrue(chunk.endsWith("\n\n"))
        val payload = Json.parse(chunk.removePrefix("data: ").trim())
        assertEquals("chat.completion.chunk", payload["object"]!!.asString())
        assertEquals("안녕", payload["choices"]!![0]!!["delta"]!!["content"]!!.asString())
        val final = OpenAi.finalChunk("chatcmpl-1", "openrouter/free", "stop")
        assertTrue(final.contains("\"finish_reason\":\"stop\""))
        assertTrue(final.endsWith("data: [DONE]\n\n"))
    }

    @Test
    fun streamErrorPayloadSurfaces() {
        val delta = OpenAi.parseStreamEvent("""{"error":{"message":"Provider returned error 503"}}""")
        assertNotNull(delta.error)
        assertEquals(FailureKind.SERVER, OpenAi.classifyMessage(delta.error))
    }
}

class LlmCallerTest {
    private val credentials = LlmCredentials(mapOf(Provider.OPENROUTER to "or-key", Provider.GROQ to "gq-key"))
    private val chain = listOf(
        ModelSpec(Provider.OPENROUTER, "openrouter/free"),
        ModelSpec(Provider.OPENROUTER, "meta-llama/llama-3.3-70b-instruct:free"),
        ModelSpec(Provider.GROQ, "llama-3.3-70b-versatile"),
    )

    @Test
    fun fallsBackOnRateLimit() {
        var call = 0
        val transport = FakeTransport { _, _ ->
            call++
            if (call == 1) {
                HttpResponse(429, """{"error":{"message":"Rate limit exceeded"}}""")
            } else {
                HttpResponse(200, """{"model":"meta-llama/llama-3.3-70b-instruct:free","choices":[{"message":{"content":"됐다"},"finish_reason":"stop"}]}""")
            }
        }
        val caller = LlmCaller(transport)
        val attempts = ArrayList<LlmCaller.Attempt>()
        val outcome = caller.call(chain, listOf(ChatMessage(Role.USER, "hi")), emptyList(), credentials, stream = false, onAttempt = { attempts.add(it) })
        assertEquals("됐다", outcome.turn.content)
        assertEquals(1, attempts.size)
        assertEquals(FailureKind.RATE_LIMIT, attempts[0].kind)
        assertEquals("meta-llama/llama-3.3-70b-instruct:free", outcome.spec.id)
        assertEquals(2, transport.requests.size)
    }

    @Test
    fun authErrorSkipsProviderEntirely() {
        val transport = FakeTransport { request, _ ->
            if (request.url.contains("openrouter")) {
                HttpResponse(401, """{"error":{"message":"No auth credentials found"}}""")
            } else {
                HttpResponse(200, """{"model":"llama-3.3-70b-versatile","choices":[{"message":{"content":"groq!"},"finish_reason":"stop"}]}""")
            }
        }
        val outcome = LlmCaller(transport).call(chain, listOf(ChatMessage(Role.USER, "hi")), emptyList(), credentials, stream = false)
        assertEquals("groq!", outcome.turn.content)
        assertEquals(Provider.GROQ, outcome.spec.provider)
        assertEquals(2, transport.requests.size) // one OpenRouter attempt, then Groq
    }

    @Test
    fun missingKeySkipsWithoutNetwork() {
        val transport = FakeTransport { _, _ ->
            HttpResponse(200, """{"choices":[{"message":{"content":"groq"},"finish_reason":"stop"}]}""")
        }
        val onlyGroq = LlmCredentials(mapOf(Provider.GROQ to "gq"))
        val outcome = LlmCaller(transport).call(
            chain,
            listOf(ChatMessage(Role.USER, "hi")),
            emptyList(),
            onlyGroq,
            stream = false,
        )
        assertEquals(Provider.GROQ, outcome.spec.provider)
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun sendsOpenRouterAttributionHeaders() {
        val transport = FakeTransport { _, _ ->
            HttpResponse(200, """{"choices":[{"message":{"content":"ok"},"finish_reason":"stop"}]}""")
        }
        LlmCaller(transport).call(chain.take(1), listOf(ChatMessage(Role.USER, "hi")), emptyList(), credentials, stream = false)
        assertEquals("https://leejimin.kr/tab-agent", transport.requests[0].headers["HTTP-Referer"])
        assertEquals("Tab AI Agent", transport.requests[0].headers["X-Title"])
        assertEquals("Bearer or-key", transport.requests[0].headers["Authorization"])
    }

    @Test
    fun badRequestDoesNotFallBack() {
        val transport = FakeTransport { _, _ ->
            HttpResponse(400, """{"error":{"message":"invalid tool schema"}}""")
        }
        val result = runCatching {
            LlmCaller(transport).call(chain, listOf(ChatMessage(Role.USER, "hi")), emptyList(), credentials, stream = false)
        }
        assertTrue(result.isFailure)
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun streamingForwardsDeltas() {
        val transport = FakeTransport(
            sseResponse(
                """{"model":"openrouter/free","choices":[{"delta":{"content":"조"},"finish_reason":null}]}""",
                """{"choices":[{"delta":{"content":"아"},"finish_reason":null}]}""",
                """{"choices":[{"delta":{},"finish_reason":"stop"}]}""",
            ),
        )
        val pieces = StringBuilder()
        val outcome = LlmCaller(transport).call(
            chain, listOf(ChatMessage(Role.USER, "hi")), emptyList(), credentials,
            stream = true, onDelta = { pieces.append(it) },
        )
        assertEquals("조아", pieces.toString())
        assertEquals("조아", outcome.turn.content)
        assertEquals("stop", outcome.turn.finishReason)
        assertTrue(transport.bodyAt(0)["stream"]!!.asBool()!!)
    }
}
