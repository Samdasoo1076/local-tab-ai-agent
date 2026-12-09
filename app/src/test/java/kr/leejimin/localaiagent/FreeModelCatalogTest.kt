package kr.leejimin.localaiagent

import kr.leejimin.localaiagent.core.*
import org.junit.Assert.*
import org.junit.Test

/** Free-only guard, catalog ranking, vision filtering and cooldown rotation. */
class FreeModelCatalogTest {

    private val modelsJson = """
    {"data":[
      {"id":"openai/gpt-4o","name":"GPT-4o","context_length":128000,
       "pricing":{"prompt":"0.0000025","completion":"0.00001"},
       "architecture":{"input_modalities":["text","image"]},"supported_parameters":["tools"]},
      {"id":"meta-llama/llama-3.3-70b-instruct:free","name":"Llama 3.3 70B",
       "context_length":131072,"pricing":{"prompt":"0","completion":"0"},
       "architecture":{"input_modalities":["text"]},"supported_parameters":["tools","temperature"]},
      {"id":"qwen/qwen3-235b-a22b:free","name":"Qwen3 235B",
       "context_length":131072,"pricing":{"prompt":"0","completion":"0"},
       "architecture":{"input_modalities":["text"]},"supported_parameters":["tools"]},
      {"id":"google/gemma-3-27b-it:free","name":"Gemma 3 27B",
       "context_length":96000,"pricing":{"prompt":"0","completion":"0"},
       "architecture":{"input_modalities":["text","image"]},"supported_parameters":["temperature"]},
      {"id":"openrouter/free","name":"Free router","context_length":4096,
       "pricing":{"prompt":"0","completion":"0"},"supported_parameters":["tools"]}
    ]}
    """.trimIndent()

    @Test
    fun onlyZeroPricedModelsAreKept() {
        val free = ModelCatalog.parseOpenRouterModels(modelsJson)
        assertEquals(4, free.size)
        assertTrue(free.none { it.id == "openai/gpt-4o" })
        assertTrue(free.all { it.provider == Provider.OPENROUTER })
        val qwen = free.first { it.id.startsWith("qwen/") }
        assertTrue(qwen.supportsTools)
        assertFalse(qwen.supportsVision)
        val gemma = free.first { it.id.startsWith("google/") }
        assertTrue(gemma.supportsVision)
        assertEquals(27.0, gemma.parameterBillions, 0.001)
    }

    @Test
    fun groqModelsSkipInactiveOnes() {
        val groq = ModelCatalog.parseGroqModels(
            """{"data":[
                {"id":"llama-3.3-70b-versatile","active":true,"context_window":131072},
                {"id":"retired-model","active":false}
            ]}""",
        )
        assertEquals(1, groq.size)
        assertEquals(Provider.GROQ, groq[0].provider)
    }

    @Test
    fun rankingPutsRouterFirstThenBiggerAndToolCapableModels() {
        val ranked = ModelCatalog.rank(ModelCatalog.parseOpenRouterModels(modelsJson))
        assertEquals("openrouter/free", ranked.first().id)
        assertEquals("qwen/qwen3-235b-a22b:free", ranked[1].id)
        assertEquals("meta-llama/llama-3.3-70b-instruct:free", ranked[2].id)
        assertEquals("google/gemma-3-27b-it:free", ranked[3].id)
    }

    @Test
    fun rankingIsStableForEqualScores() {
        val a = FreeModel("vendor/a-70b", Provider.OPENROUTER, parameterBillions = 70.0)
        val b = FreeModel("vendor/b-70b", Provider.OPENROUTER, parameterBillions = 70.0)
        val ranked = ModelCatalog.rank(listOf(b, a))
        assertEquals(listOf("vendor/a-70b", "vendor/b-70b"), ranked.map { it.id })
    }

    @Test
    fun visionTurnPrefersVisionModels() {
        val models = ModelCatalog.parseOpenRouterModels(modelsJson)
        val vision = ModelCatalog.forTurn(models, needsVision = true)
        assertTrue(vision.isNotEmpty())
        assertTrue(vision.all { it.supportsVision })
        val toolTurn = ModelCatalog.forTurn(models, needsTools = true)
        assertTrue(toolTurn.first().supportsTools)
    }

    @Test
    fun freeOnlyGuardBlocksPaidOpenRouterModels() {
        val catalog = ModelCatalog.parseOpenRouterModels(modelsJson)
        val freeIds = FreeOnlyGuard.freeIds(catalog)
        assertTrue(FreeOnlyGuard.allows(Provider.OPENROUTER, "openrouter/free", freeIds))
        assertTrue(FreeOnlyGuard.allows(Provider.OPENROUTER, "qwen/qwen3-235b-a22b:free", freeIds))
        assertFalse(FreeOnlyGuard.allows(Provider.OPENROUTER, "openai/gpt-4o", freeIds))
        // Other providers are not governed by the guard.
        assertTrue(FreeOnlyGuard.allows(Provider.GROQ, "llama-3.3-70b-versatile", freeIds))
    }

    @Test
    fun chainDropsPaidModelsWhenGuardIsOn() {
        val catalog = ModelCatalog.parseOpenRouterModels(modelsJson)
        val chain = ModelChain.build(
            primary = ModelSpec(Provider.OPENROUTER, "openai/gpt-4o"),
            fallbacks = listOf(ModelSpec(Provider.OPENROUTER, "meta-llama/llama-3.3-70b-instruct:free")),
            availableProviders = setOf(Provider.OPENROUTER),
            freeOnly = true,
            rotation = catalog,
            autoRotation = true,
        )
        assertTrue(chain.none { it.id == "openai/gpt-4o" })
        assertTrue(chain.any { it.id == "meta-llama/llama-3.3-70b-instruct:free" })
        // With the guard off the primary is kept.
        val unguarded = ModelChain.build(
            primary = ModelSpec(Provider.OPENROUTER, "openai/gpt-4o"),
            availableProviders = setOf(Provider.OPENROUTER),
            freeOnly = false,
        )
        assertEquals("openai/gpt-4o", unguarded.first().id)
    }

    @Test
    fun cooldownDurationFollowsFailureKind() {
        assertEquals(ModelCooldown.RATE_LIMIT_MS, ModelCooldown.durationFor(FailureKind.RATE_LIMIT))
        assertEquals(ModelCooldown.QUOTA_MS, ModelCooldown.durationFor(FailureKind.QUOTA))
        assertEquals(ModelCooldown.SERVER_MS, ModelCooldown.durationFor(FailureKind.SERVER))
        assertEquals(0L, ModelCooldown.durationFor(FailureKind.BAD_REQUEST))
    }

    @Test
    fun cooldownExpiresAfterItsWindow() {
        var now = 1_000L
        val cooldown = ModelCooldown { now }
        cooldown.mark("groq::a", 5_000L)
        assertTrue(cooldown.isCooling("groq::a"))
        now += 2_000L
        assertEquals(3_000L, cooldown.remainingMs("groq::a"))
        now += 4_000L
        assertFalse(cooldown.isCooling("groq::a"))
        assertTrue(cooldown.snapshot().isEmpty())
    }

    @Test
    fun rateLimitedModelIsSkippedOnTheNextCall() {
        var now = 1_000L
        val cooldown = ModelCooldown { now }
        var requests = 0
        val transport = FakeTransport { request, _ ->
            requests++
            if (request.body.contains("model-a")) {
                HttpResponse(429, """{"error":{"message":"Rate limit exceeded"}}""")
            } else {
                HttpResponse(
                    200,
                    """{"model":"model-b","choices":[{"message":{"content":"B가 답했어요"},"finish_reason":"stop"}]}""",
                )
            }
        }
        val caller = LlmCaller(transport, UsageSink.NONE, cooldown)
        val chain = listOf(ModelSpec(Provider.GROQ, "model-a"), ModelSpec(Provider.GROQ, "model-b"))
        val credentials = LlmCredentials(mapOf(Provider.GROQ to "k"))

        val first = caller.call(chain, listOf(ChatMessage(Role.USER, "hi")), emptyList(), credentials, stream = false)
        assertEquals("model-b", first.spec.id)
        assertEquals(2, requests)
        assertTrue(cooldown.isCooling("groq::model-a"))

        now += 60_000L
        requests = 0
        val second = caller.call(chain, listOf(ChatMessage(Role.USER, "hi")), emptyList(), credentials, stream = false)
        assertEquals("model-b", second.spec.id)
        assertEquals(1, requests)
        assertTrue(transport.requests.last().body.contains("model-b"))
    }
}
