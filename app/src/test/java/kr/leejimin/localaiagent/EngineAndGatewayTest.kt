package kr.leejimin.localaiagent

import kr.leejimin.localaiagent.core.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingToolBox(private val results: Map<String, String> = emptyMap()) : ToolBox {
    val calls = ArrayList<Pair<String, Json>>()
    override val defs: List<ToolDef> = listOf(
        ToolDef(
            "get_current_time",
            "현재 시각",
            Schema.objectOf(emptyMap<String, Json>()),
        ) {
            calls.add("get_current_time" to it)
            results["get_current_time"] ?: "2026-12-09 (수) 14:12 KST"
        },
        ToolDef(
            "web_search",
            "웹 검색",
            Schema.objectOf(mapOf("query" to Schema.string("검색어")), listOf("query")),
        ) { args ->
            calls.add("web_search" to args)
            results["web_search"] ?: "1. 제목 - https://example.com - 스니펫"
        },
    )

    override fun execute(name: String, arguments: Json): String {
        val def = defs.firstOrNull { it.name == name } ?: return "도구 오류: 알 수 없는 도구 $name"
        return def.run(arguments)
    }
}

class AgentEngineTest {
    private val credentials = LlmCredentials(mapOf(Provider.OPENROUTER to "or-key", Provider.GROQ to "gq-key"))
    private val config = AgentConfig(
        primary = ModelSpec(Provider.OPENROUTER, "openrouter/free"),
        fallbacks = listOf(ModelSpec(Provider.GROQ, "llama-3.3-70b-versatile")),
        credentials = credentials,
        stream = false,
    )

    @Test
    fun runsToolLoopAndReportsBadges() {
        var call = 0
        val transport = FakeTransport { _, _ ->
            call++
            if (call == 1) {
                HttpResponse(
                    200,
                    """{"model":"openrouter/free","choices":[{"finish_reason":"tool_calls","message":{"content":null,
                    "tool_calls":[{"id":"call_1","type":"function","function":{"name":"get_current_time","arguments":"{}"}}]}}]}""",
                )
            } else {
                HttpResponse(
                    200,
                    """{"model":"openrouter/free","choices":[{"finish_reason":"stop","message":{"content":"지금은 오후 2시 12분이에요."}}]}""",
                )
            }
        }
        val tools = RecordingToolBox()
        val events = ArrayList<AgentEvent>()
        val engine = AgentEngine(LlmCaller(transport), tools, now = { 1_000L })
        val result = engine.run(
            history = listOf(ChatMessage(Role.USER, "이전 질문"), ChatMessage(Role.ASSISTANT, "이전 답")),
            userMessage = ChatMessage(Role.USER, "지금 몇 시야?"),
            config = config,
            memories = listOf(MemoryEntry("car", "모닝", "car", 1)),
            onEvent = { events.add(it) },
        )
        val answer = result.message!!
        assertEquals("지금은 오후 2시 12분이에요.", answer.content)
        assertEquals("openrouter/free", answer.model)
        assertEquals(1, answer.tools.size)
        assertEquals("get_current_time", answer.tools[0].name)
        assertTrue(answer.tools[0].ok)
        assertEquals(1, tools.calls.size)
        assertTrue(events.any { it is AgentEvent.ToolStarted })
        assertTrue(events.any { it is AgentEvent.ToolFinished })

        // The second request must carry the tool result and the system prompt with memory.
        val second = transport.bodyAt(1)
        val messages = second["messages"]!!.asArray()
        assertEquals("system", messages[0]["role"]!!.asString())
        assertTrue(messages[0]["content"]!!.asString()!!.contains("모닝"))
        assertTrue(messages.any { it["role"]!!.asString() == "tool" && it["tool_call_id"]!!.asString() == "call_1" })
        assertEquals(2, second["tools"]!!.asArray().size)
    }

    @Test
    fun recoversTextBasedToolCall() {
        var call = 0
        val transport = FakeTransport { _, _ ->
            call++
            if (call == 1) {
                HttpResponse(
                    200,
                    Json.obj(
                        "model" to Json.of("google/gemma-3-27b-it:free"),
                        "choices" to Json.arr(
                            Json.obj(
                                "finish_reason" to Json.of("stop"),
                                "message" to Json.obj(
                                    "content" to Json.of(
                                        "찾아볼게요.\n<tool_call>{\"name\":\"web_search\",\"arguments\":{\"query\":\"갤탭 S7 스펙\"}}</tool_call>",
                                    ),
                                ),
                            ),
                        ),
                    ).stringify(),
                )
            } else {
                HttpResponse(200, """{"model":"google/gemma-3-27b-it:free","choices":[{"finish_reason":"stop","message":{"content":"스냅드래곤 865+ 모델이에요."}}]}""")
            }
        }
        val tools = RecordingToolBox()
        val result = AgentEngine(LlmCaller(transport), tools, now = { 0L }).run(
            history = emptyList(),
            userMessage = ChatMessage(Role.USER, "갤탭 S7 스펙 알려줘"),
            config = config,
        )
        assertEquals("스냅드래곤 865+ 모델이에요.", result.message!!.content)
        assertEquals("web_search", tools.calls[0].first)
        assertEquals("갤탭 S7 스펙", tools.calls[0].second["query"]!!.asString())
    }

    @Test
    fun fallsBackAcrossProvidersInsideLoop() {
        var call = 0
        val transport = FakeTransport { request, _ ->
            call++
            if (request.url.contains("openrouter")) {
                HttpResponse(429, """{"error":{"message":"Rate limit exceeded"}}""")
            } else {
                HttpResponse(200, """{"model":"llama-3.3-70b-versatile","choices":[{"finish_reason":"stop","message":{"content":"그록이 답했어요"}}]}""")
            }
        }
        val events = ArrayList<AgentEvent>()
        val result = AgentEngine(LlmCaller(transport), EmptyToolBox, now = { 0L }).run(
            history = emptyList(),
            userMessage = ChatMessage(Role.USER, "안녕"),
            config = config,
            onEvent = { events.add(it) },
        )
        assertEquals("그록이 답했어요", result.message!!.content)
        assertEquals("Groq", result.message!!.provider)
        assertTrue(events.any { it is AgentEvent.FallbackHop })
    }

    @Test
    fun stopsAfterMaxSteps() {
        val transport = FakeTransport { _, _ ->
            HttpResponse(
                200,
                """{"choices":[{"finish_reason":"tool_calls","message":{"content":null,
                "tool_calls":[{"id":"c","type":"function","function":{"name":"get_current_time","arguments":"{}"}}]}}]}""",
            )
        }
        val result = AgentEngine(LlmCaller(transport), RecordingToolBox(), now = { 0L }).run(
            history = emptyList(),
            userMessage = ChatMessage(Role.USER, "계속 도구만 불러"),
            config = config.copy(maxSteps = 2),
        )
        // 2 tool rounds + 1 wrap-up call
        assertEquals(3, transport.requests.size)
        assertFalse(result.message!!.failed)
    }

    @Test
    fun noKeyReturnsFailedMessage() {
        val result = AgentEngine(LlmCaller(FakeTransport { _, _ -> HttpResponse(200, "{}") }), EmptyToolBox)
            .run(
                history = emptyList(),
                userMessage = ChatMessage(Role.USER, "안녕"),
                config = config.copy(credentials = LlmCredentials()),
            )
        assertTrue(result.message!!.failed)
        assertTrue(result.message!!.content.contains("API 키"))
    }

    @Test
    fun streamsDeltasToUi() {
        val transport = FakeTransport(
            sseResponse(
                """{"model":"openrouter/free","choices":[{"delta":{"content":"안"},"finish_reason":null}]}""",
                """{"choices":[{"delta":{"content":"녕"},"finish_reason":null}]}""",
                """{"choices":[{"delta":{},"finish_reason":"stop"}]}""",
            ),
        )
        val deltas = StringBuilder()
        val result = AgentEngine(LlmCaller(transport), EmptyToolBox, now = { 0L }).run(
            history = emptyList(),
            userMessage = ChatMessage(Role.USER, "인사해"),
            config = config.copy(stream = true),
            onEvent = { if (it is AgentEvent.Delta) deltas.append(it.text) },
        )
        assertEquals("안녕", deltas.toString())
        assertEquals("안녕", result.message!!.content)
    }
}

class GatewayTest {
    private val config = AgentConfig(
        primary = ModelSpec(Provider.OPENROUTER, "openrouter/free"),
        fallbacks = listOf(
            ModelSpec(Provider.OPENROUTER, "meta-llama/llama-3.3-70b-instruct:free"),
            ModelSpec(Provider.GROQ, "llama-3.3-70b-versatile"),
        ),
        credentials = LlmCredentials(mapOf(Provider.OPENROUTER to "or-key", Provider.GROQ to "gq-key")),
    )

    private fun request(model: String?, stream: Boolean = false, withTools: Boolean = true): String {
        val fields = linkedMapOf<String, Json>(
            "model" to Json.of(model ?: "auto"),
            "messages" to Json.arr(
                Json.obj("role" to Json.of("user"), "content" to Json.of("안녕")),
            ),
            "stream" to Json.of(stream),
        )
        if (withTools) {
            fields["tools"] = Json.arr(
                Json.obj(
                    "type" to Json.of("function"),
                    "function" to Json.obj(
                        "name" to Json.of("read_file"),
                        "description" to Json.of("파일 읽기"),
                        "parameters" to Schema.objectOf(mapOf("path" to Schema.string("경로")), listOf("path")),
                    ),
                ),
            )
            fields["tool_choice"] = Json.of("auto")
        }
        return Json.obj(fields).stringify()
    }

    @Test
    fun modelsEndpointListsAutoAndPresets() {
        val json = Json.parse(Gateway(FakeTransport { _, _ -> HttpResponse(200, "{}") }).modelsJson(config))
        val ids = json["data"]!!.asArray().map { it["id"]!!.asString() }
        assertTrue(ids.contains("auto"))
        assertTrue(ids.contains("openrouter/free"))
        assertTrue(ids.contains("llama-3.3-70b-versatile"))
        assertFalse(ids.contains("gemini-2.0-flash")) // no Gemini key configured
        assertEquals("list", json["object"]!!.asString())
    }

    @Test
    fun passesThroughToolsAndRewritesModel() {
        val upstream = """{"id":"gen-1","model":"openrouter/free","choices":[{"message":{"role":"assistant","content":null,
            "tool_calls":[{"id":"call_1","type":"function","function":{"name":"read_file","arguments":"{\"path\":\"a.md\"}"}}]},"finish_reason":"tool_calls"}]}"""
        val transport = FakeTransport(jsonResponse(upstream))
        val result = Gateway(transport).chat(request("auto"), config)
        assertEquals(200, result.code)
        assertEquals(upstream, result.body)
        val sent = transport.bodyAt(0)
        assertEquals("openrouter/free", sent["model"]!!.asString())
        assertEquals(1, sent["tools"]!!.asArray().size)
        assertEquals("read_file", sent["tools"]!![0]!!["function"]!!["name"]!!.asString())
    }

    @Test
    fun fallsBackToGroqOnRateLimit() {
        var call = 0
        val transport = FakeTransport { _, _ ->
            call++
            if (call <= 2) HttpResponse(429, """{"error":{"message":"Rate limit exceeded"}}""")
            else HttpResponse(200, """{"model":"llama-3.3-70b-versatile","choices":[{"message":{"content":"그록"},"finish_reason":"stop"}]}""")
        }
        val result = Gateway(transport).chat(request("auto"), config)
        assertEquals(200, result.code)
        assertTrue(result.body.contains("그록"))
        assertEquals(3, transport.requests.size)
        assertTrue(transport.requests.last().url.contains("api.groq.com"))
        assertEquals("llama-3.3-70b-versatile", transport.modelAt(2))
    }

    @Test
    fun streamsSseAndTerminatesWithDone() {
        val transport = FakeTransport(
            sseResponse(
                """{"id":"gen-1","model":"openrouter/free","choices":[{"delta":{"content":"안"},"finish_reason":null}]}""",
                """{"id":"gen-1","model":"openrouter/free","choices":[{"delta":{"content":"녕"},"finish_reason":null}]}""",
                """{"id":"gen-1","model":"openrouter/free","choices":[{"delta":{},"finish_reason":"stop"}]}""",
            ),
        )
        val out = StringBuilder()
        val result = Gateway(transport).chat(request(null, stream = true), config, writer = { out.append(it) })
        assertEquals(200, result.code)
        val text = out.toString()
        assertTrue(text.startsWith("data: {"))
        assertTrue(text.contains("\"content\":\"안\""))
        assertTrue(text.trimEnd().endsWith("data: [DONE]"))
        assertTrue(transport.bodyAt(0)["stream"]!!.asBool()!!)
    }

    @Test
    fun explicitProviderPrefixSelectsModel() {
        val transport = FakeTransport(jsonResponse("""{"choices":[{"message":{"content":"ok"},"finish_reason":"stop"}]}"""))
        Gateway(transport).chat(request("groq/llama-3.1-8b-instant"), config)
        assertTrue(transport.requests[0].url.contains("api.groq.com"))
        assertEquals("llama-3.1-8b-instant", transport.modelAt(0))
    }

    @Test
    fun noKeysReturns503() {
        val result = Gateway(FakeTransport { _, _ -> HttpResponse(200, "{}") })
            .chat(request("auto"), config.copy(credentials = LlmCredentials()))
        assertEquals(503, result.code)
        assertTrue(result.body.contains("no_api_key"))
    }

    @Test
    fun invalidBodyReturns400() {
        val result = Gateway(FakeTransport { _, _ -> HttpResponse(200, "{}") }).chat("not json", config)
        assertEquals(400, result.code)
        assertNotNull(Json.parse(result.body)["error"])
    }

    @Test
    fun allModelsFailingReturns502WithAttempts() {
        val transport = FakeTransport { _, _ -> HttpResponse(503, """{"error":{"message":"overloaded"}}""") }
        val result = Gateway(transport).chat(request("auto"), config)
        assertEquals(502, result.code)
        assertTrue(result.body.contains("all_models_failed"))
    }
}
