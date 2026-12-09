package kr.leejimin.localaiagent

import kr.leejimin.localaiagent.core.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonTest {
    @Test
    fun parsesNestedDocument() {
        val json = Json.parse(
            """{"a":[1,2.5,-3,true,false,null],"b":{"c":"한글 \"인용\" \n줄바꿈"},"d":[]}""",
        )
        assertEquals(6, json["a"]!!.asArray().size)
        assertEquals(2.5, json["a"]!![1]!!.asDouble()!!, 0.0001)
        assertEquals(-3, json["a"]!![2]!!.asInt())
        assertTrue(json["a"]!![3]!!.asBool()!!)
        assertTrue(json["a"]!![5]!!.isNull)
        assertEquals("한글 \"인용\" \n줄바꿈", json["b"]!!["c"]!!.asString())
        assertEquals(0, json["d"]!!.asArray().size)
    }

    @Test
    fun roundTripsUnicodeAndEscapes() {
        val original = Json.obj(
            "text" to Json.of("따옴표\"와 \\ 역슬래시, 탭\t줄바꿈\n이모지 🐧"),
            "n" to Json.of(42),
            "ok" to Json.of(true),
        )
        val again = Json.parse(original.stringify())
        assertEquals(original, again)
    }

    @Test
    fun parsesUnicodeEscapes() {
        assertEquals("가", Json.parse("\"\\uAC00\"").asString())
    }

    @Test(expected = JsonException::class)
    fun rejectsTrailingGarbage() {
        Json.parse("{\"a\":1} extra")
    }

    @Test
    fun lenientParsesProseWrappedObject() {
        val value = Json.parseLenient("결과는 다음과 같습니다 {\"name\":\"x\"} 입니다")
        assertEquals("x", value!!["name"]!!.asString())
    }

    @Test
    fun lenientFindsBalancedObjectInsideProse() {
        val value = Json.parseLenient("음... {\"a\":{\"b\":[1,2]}} 그리고 끝")
        assertEquals(2, value!!["a"]!!["b"]!!.asArray().size)
    }

    @Test
    fun lenientReturnsNullForPlainText() {
        assertNull(Json.parseLenient("그냥 문장입니다"))
    }

    @Test
    fun numbersKeepIntegerForm() {
        assertEquals("{\"n\":7}", Json.obj("n" to Json.of(7)).stringify())
        assertEquals("{\"n\":0.5}", Json.obj("n" to Json.of(0.5)).stringify())
    }
}

class ServerProtocolTest {
    @Test
    fun parsesRequestLineHeadersAndQuery() {
        val request = HttpProtocol.parseHead(
            listOf(
                "POST /v1/chat/completions?stream=1&model=auto HTTP/1.1",
                "Host: 192.168.0.10:8765",
                "Content-Type: application/json",
                "Authorization: Bearer abc",
            ),
        )
        assertNotNull(request)
        assertEquals("POST", request!!.method)
        assertEquals("/v1/chat/completions", request.path)
        assertEquals("1", request.query["stream"])
        assertEquals("auto", request.query["model"])
        assertEquals("application/json", request.header("Content-Type"))
        assertEquals("Bearer abc", request.header("authorization"))
    }

    @Test
    fun normalizesPaths() {
        assertEquals("/", HttpProtocol.normalize("/"))
        assertEquals("/", HttpProtocol.normalize(""))
        assertEquals("/v1/models", HttpProtocol.normalize("//v1//models/"))
        assertEquals("/v1/chat/completions", HttpProtocol.normalize("/v1/chat/completions/"))
    }

    @Test
    fun decodesPercentEncodedQuery() {
        val request = HttpProtocol.parseHead(listOf("GET /?q=%ED%95%9C%EA%B8%80 HTTP/1.1"))
        assertEquals("한글", request!!.query["q"])
    }

    @Test
    fun buildsResponseWithByteLength() {
        val bytes = HttpProtocol.Response.json("{\"ok\":true}").toBytes().toString(Charsets.UTF_8)
        assertTrue(bytes.startsWith("HTTP/1.1 200 OK\r\n"))
        assertTrue(bytes.contains("Content-Type: application/json; charset=utf-8\r\n"))
        assertTrue(bytes.contains("Content-Length: 11\r\n"))
        assertTrue(bytes.endsWith("\r\n\r\n{\"ok\":true}"))
    }

    @Test
    fun buildsSseHead() {
        val head = HttpProtocol.Response.streamHead().toString(Charsets.UTF_8)
        assertTrue(head.contains("Content-Type: text/event-stream"))
        assertTrue(head.contains("Cache-Control: no-cache"))
    }

    @Test
    fun rejectsMalformedHead() {
        assertNull(HttpProtocol.parseHead(listOf("garbage")))
    }
}

class FallbackTest {
    private val config = AgentConfig(
        primary = ModelSpec(Provider.OPENROUTER, "openrouter/free"),
        fallbacks = listOf(
            ModelSpec(Provider.OPENROUTER, "meta-llama/llama-3.3-70b-instruct:free"),
            ModelSpec(Provider.GROQ, "llama-3.3-70b-versatile"),
        ),
        credentials = LlmCredentials(mapOf(Provider.OPENROUTER to "or-key", Provider.GROQ to "gq-key")),
    )

    @Test
    fun chainStartsWithPrimaryAndKeepsOrder() {
        val chain = config.chain()
        assertEquals("openrouter/free", chain[0].id)
        assertEquals(Provider.GROQ, chain[2].provider)
    }

    @Test
    fun chainDropsProvidersWithoutKeys() {
        val onlyGroq = config.copy(credentials = LlmCredentials(mapOf(Provider.GROQ to "g")))
        assertEquals(listOf(Provider.GROQ), onlyGroq.chain().map { it.provider }.distinct())
    }

    @Test
    fun addsOtherProviderAsLastResort() {
        val noGroqFallback = config.copy(
            fallbacks = listOf(ModelSpec(Provider.OPENROUTER, "qwen/qwen3-235b-a22b:free")),
            credentials = LlmCredentials(
                mapOf(Provider.OPENROUTER to "or", Provider.GROQ to "gq", Provider.GEMINI to "gm"),
            ),
        )
        val chain = noGroqFallback.chain()
        assertTrue(chain.any { it.provider == Provider.GROQ })
        assertTrue(chain.any { it.provider == Provider.GEMINI })
        assertEquals(Provider.GEMINI, chain.last().provider)
    }

    @Test
    fun rateLimitMovesToNextModel() {
        val chain = config.chain()
        val next = FallbackPolicy.next(chain, chain[0], FailureKind.RATE_LIMIT)
        assertEquals("meta-llama/llama-3.3-70b-instruct:free", next!!.id)
    }

    @Test
    fun authBlocksWholeProvider() {
        val chain = config.chain()
        val next = FallbackPolicy.next(chain, chain[0], FailureKind.AUTH, setOf(Provider.OPENROUTER))
        assertEquals(Provider.GROQ, next!!.provider)
    }

    @Test
    fun nonRetryableKindsAreNotRetried() {
        assertFalse(FallbackPolicy.isRetryable(FailureKind.BAD_REQUEST))
        assertFalse(FallbackPolicy.isRetryable(FailureKind.CONTEXT))
        assertTrue(FallbackPolicy.isRetryable(FailureKind.RATE_LIMIT))
        assertTrue(FallbackPolicy.isRetryable(FailureKind.SERVER))
        assertTrue(FallbackPolicy.isRetryable(FailureKind.TIMEOUT))
    }

    @Test
    fun resolvesRequestedModels() {
        val available = setOf(Provider.OPENROUTER, Provider.GROQ)
        assertEquals("openrouter/free", FallbackPolicy.resolveRequestedModel("auto", config.primary, available)!!.id)
        assertNull(FallbackPolicy.resolveRequestedModel(null, null, available))
        val groq = FallbackPolicy.resolveRequestedModel("groq/llama-3.1-8b-instant", config.primary, available)!!
        assertEquals(Provider.GROQ, groq.provider)
        assertEquals("llama-3.1-8b-instant", groq.id)
        val preset = FallbackPolicy.resolveRequestedModel("qwen/qwen3-235b-a22b:free", config.primary, available)!!
        assertEquals(Provider.OPENROUTER, preset.provider)
        val unknown = FallbackPolicy.resolveRequestedModel("some-new-model", config.primary, available)!!
        assertEquals(Provider.OPENROUTER, unknown.provider)
        assertEquals("some-new-model", unknown.id)
    }
}

class PromptTest {
    @Test
    fun injectsMemoriesAndTools() {
        val prompt = PromptBuilder.build(
            persona = "테스트 성격",
            callName = "지민님",
            memories = listOf(
                MemoryEntry("car", "모닝 54서0691", "car", 1),
                MemoryEntry("coffee", "아메리카노 선호", "taste", 2),
            ),
            toolNames = listOf("web_search", "memory_save"),
            nowKst = "2026-12-09 (수) 14:00",
        )
        assertTrue(prompt.contains("테스트 성격"))
        assertTrue(prompt.contains("지민님"))
        assertTrue(prompt.contains("web_search, memory_save"))
        assertTrue(prompt.contains("모닝 54서0691"))
        assertTrue(prompt.contains("2026-12-09"))
        assertTrue(prompt.contains("<tool_call>"))
    }

    @Test
    fun summaryKeepsNewestAndTruncates() {
        val memories = (1..30).map { MemoryEntry("k$it", "내용".repeat(100), "memo", it.toLong()) }
        val summary = PromptBuilder.memorySummary(memories, limit = 5, perEntry = 10)
        assertEquals(5, summary.lines().size)
        assertTrue(summary.lines().first().contains("k30"))
        assertTrue(summary.lines().first().length < 40)
    }
}

class TextToolCallsTest {
    private val known = setOf("web_search", "memory_save")

    @Test
    fun parsesTaggedCall() {
        val parsed = TextToolCalls.parse(
            "확인해볼게요.\n<tool_call>{\"name\":\"web_search\",\"arguments\":{\"query\":\"오늘 날씨\"}}</tool_call>",
            known,
        )
        assertEquals(1, parsed.calls.size)
        assertEquals("web_search", parsed.calls[0].name)
        assertEquals("오늘 날씨", parsed.calls[0].arguments()["query"]!!.asString())
        assertFalse(parsed.content.contains("<tool_call>"))
    }

    @Test
    fun parsesFencedJson() {
        val parsed = TextToolCalls.parse(
            "저장할게요.\n```json\n{\"name\":\"memory_save\",\"parameters\":{\"key\":\"mood\",\"content\":\"좋음\"}}\n```",
            known,
        )
        assertEquals(1, parsed.calls.size)
        assertEquals("memory_save", parsed.calls[0].name)
    }

    @Test
    fun parsesBareTrailingJson() {
        val parsed = TextToolCalls.parse(
            "{\"name\":\"web_search\",\"arguments\":{\"query\":\"키보드\"}}",
            known,
        )
        assertEquals(1, parsed.calls.size)
        assertEquals("키보드", parsed.calls[0].arguments()["query"]!!.asString())
        assertTrue(parsed.content.isBlank())
    }

    @Test
    fun parsesArrayOfCalls() {
        val parsed = TextToolCalls.parse(
            "<tool_call>[{\"name\":\"web_search\",\"arguments\":{\"query\":\"a\"}},{\"name\":\"memory_save\",\"arguments\":{\"key\":\"b\",\"content\":\"c\"}}]</tool_call>",
            known,
        )
        assertEquals(2, parsed.calls.size)
    }

    @Test
    fun ignoresUnknownTool() {
        val parsed = TextToolCalls.parse("<tool_call>{\"name\":\"rm_rf\",\"arguments\":{}}</tool_call>", known)
        assertTrue(parsed.calls.isEmpty())
        assertTrue(parsed.content.contains("rm_rf"))
    }

    @Test
    fun leavesPlainTextAlone() {
        val parsed = TextToolCalls.parse("그냥 답변입니다. {\"a\":1}", known)
        assertTrue(parsed.calls.isEmpty())
        assertEquals("그냥 답변입니다. {\"a\":1}", parsed.content)
    }
}
