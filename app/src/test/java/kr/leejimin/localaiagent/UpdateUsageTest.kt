package kr.leejimin.localaiagent

import kr.leejimin.localaiagent.core.*
import org.junit.Assert.*
import org.junit.Test

/** In-app update: SemVer comparison and the GitHub Releases payload. */
class UpdateCoreTest {

    @Test
    fun semverParsesPrefixesAndCompares() {
        assertEquals(SemVer.Version(1, 0, 1), SemVer.parse("v1.0.1"))
        assertEquals(SemVer.Version(2, 3, 4), SemVer.parse("V2.3.4+build7"))
        assertEquals(SemVer.Version(1, 0, 0), SemVer.parse("1"))
        assertNull(SemVer.parse("latest"))
        assertNull(SemVer.parse(""))

        assertTrue(SemVer.isNewer("v1.0.2", "1.0.1"))
        assertTrue(SemVer.isNewer("1.1.0", "1.0.9"))
        assertFalse(SemVer.isNewer("1.0.1", "1.0.1"))
        assertFalse(SemVer.isNewer("1.0.0", "1.0.1"))
        assertFalse(SemVer.isNewer("not-a-version", "1.0.1"))
        // A release outranks its own pre-releases.
        assertTrue(SemVer.isNewer("1.0.1", "1.0.1-beta"))
        assertFalse(SemVer.isNewer("1.0.1-beta", "1.0.1"))
        assertTrue(SemVer.isNewer("1.1.0-beta", "1.0.9"))
    }

    @Test
    fun releaseParsesTagNotesAndApkAsset() {
        val json = """
        {
          "tag_name": "v1.0.2",
          "name": "v1.0.2",
          "body": "인앱 자가 업데이트 + 사용량 표시",
          "html_url": "https://github.com/Samdasoo1076/local-tab-ai-agent/releases/tag/v1.0.2",
          "published_at": "2026-12-10T01:00:00Z",
          "prerelease": false,
          "draft": false,
          "assets": [
            {"name": "local-tab-ai-agent-1.0.2-universal.apk", "browser_download_url": "https://example.com/u.apk", "size": 7000000, "content_type": "application/vnd.android.package-archive"},
            {"name": "local-tab-ai-agent-1.0.2-debug.apk", "browser_download_url": "https://example.com/d.apk", "size": 8000000}
          ]
        }
        """.trimIndent()
        val release = GitHubRelease.parse(json)
        assertEquals("v1.0.2", release.tagName)
        assertEquals("인앱 자가 업데이트 + 사용량 표시", release.notes)
        assertEquals("https://example.com/u.apk", release.apkAsset()?.downloadUrl)
        assertTrue(release.isNewerThan("1.0.1"))
        assertFalse(release.isNewerThan("1.0.2"))
        assertFalse(release.isNewerThan("1.1.0"))
    }

    @Test
    fun releaseWithoutApkIsReportedNotInstalled() {
        val release = GitHubRelease.parse("""{"tag_name":"v2.0.0","assets":[]}""")
        assertNull(release.apkAsset())
        assertTrue(release.isNewerThan("1.0.1"))
    }

    @Test
    fun githubErrorPayloadThrows() {
        assertThrows(JsonException::class.java) {
            GitHubRelease.parse("""{"message":"Not Found"}""")
        }
    }

    @Test
    fun releaseCheckPointsAtTheRealRepository() {
        assertEquals(
            "https://api.github.com/repos/Samdasoo1076/local-tab-ai-agent/releases/latest",
            UpdateConfig.LATEST_RELEASE_URL,
        )
        assertEquals("local-ai-agent-1.0.2.apk", UpdatePaths.apkFileName("v1.0.2"))
    }
}

/** Usage tracking: local daily counters, Groq headers and the OpenRouter key payload. */
class UsageCoreTest {

    @Test
    fun dayUsageCountsOutcomesAndTokens() {
        var usage = DayUsage.ZERO
        usage = usage.plus(UsageOutcome.SUCCESS, prompt = 120, completion = 80)
        usage = usage.plus(UsageOutcome.RATE_LIMITED)
        usage = usage.plus(UsageOutcome.FAILURE)

        assertEquals(3, usage.requests)
        assertEquals(1, usage.successes)
        assertEquals(1, usage.rateLimited)
        assertEquals(1, usage.failures)
        assertEquals(200, usage.totalTokens.toInt())
        assertEquals(usage, DayUsage.decode(usage.encode()))
    }

    @Test
    fun countersRollOverToANewDayAndOldRowsArePruned() {
        var store = emptyMap<String, String>()
        store = UsageBook.record(store, Provider.GROQ, "2026-12-08", UsageOutcome.SUCCESS, 10, 5)
        store = UsageBook.record(store, Provider.GROQ, "2026-12-09", UsageOutcome.SUCCESS, 20, 10)
        store = UsageBook.record(store, Provider.GROQ, "2026-12-09", UsageOutcome.RATE_LIMITED)

        val yesterday = UsageBook.today(store, Provider.GROQ, "2026-12-08")
        val today = UsageBook.today(store, Provider.GROQ, "2026-12-09")
        assertEquals(1, yesterday.requests)
        assertEquals(15, yesterday.totalTokens.toInt())
        assertEquals(2, today.requests)
        assertEquals(1, today.rateLimited)
        assertEquals(30, today.totalTokens.toInt())

        // 20 days later the old rows disappear but the new day starts empty.
        val later = UsageBook.prune(store, "2026-12-29")
        assertNull(later[UsageBook.key(Provider.GROQ, "2026-12-08")])
        assertEquals(DayUsage.ZERO, UsageBook.today(later, Provider.GROQ, "2026-12-29"))
    }

    @Test
    fun allTodayCoversEveryProvider() {
        val store = UsageBook.record(emptyMap(), Provider.OPENROUTER, "2026-12-09", UsageOutcome.SUCCESS, 3, 4)
        val all = UsageBook.allToday(store, "2026-12-09")
        assertEquals(1, all.getValue(Provider.OPENROUTER).requests)
        assertEquals(0, all.getValue(Provider.GEMINI).requests)
    }

    @Test
    fun groqRateLimitHeadersAreParsedCaseInsensitively() {
        val headers = mapOf(
            "X-RateLimit-Remaining-Requests" to "8",
            "x-ratelimit-limit-requests" to "20",
            "X-RATELIMIT-REMAINING-TOKENS" to "4900",
            "X-RateLimit-Limit-Tokens" to "6000",
            "x-ratelimit-reset-requests" to "1m30s",
            "retry-after" to "12",
        )
        val info = RateLimitInfo.fromHeaders(headers, status = 429, at = 1000L)
        assertNotNull(info)
        assertEquals(20, info!!.limitRequests)
        assertEquals(8, info.remainingRequests)
        assertEquals(4900, info.remainingTokens)
        assertEquals(6000, info.limitTokens)
        assertEquals("1m30s", info.resetRequests)
        assertEquals(429, info.status)
        assertEquals("12", info.retryAfter)
        assertEquals(info, RateLimitInfo.decode(info.encode()))

        assertNull(RateLimitInfo.fromHeaders(mapOf("content-type" to "application/json")))
    }

    @Test
    fun openRouterKeyResponseParsesTheDocumentedShape() {
        val json = """
        {"data":{
          "label":"sk-or-v1-...6ed",
          "limit":500,
          "limit_reset":"weekly",
          "limit_remaining":406.54,
          "usage":420.006,
          "usage_daily":1.25,
          "usage_weekly":9.5,
          "usage_monthly":42.0,
          "is_free_tier":true,
          "free_model_daily_requests":{"used":812,"limit":1000,"remaining":188},
          "rate_limit":{"requests":20,"interval":"10s"}
        }}
        """.trimIndent()
        val info = OpenRouterKeyInfo.parse(json)
        assertEquals(420.006, info.usage!!, 0.0001)
        assertEquals(500.0, info.limit!!, 0.0001)
        assertEquals(406.54, info.limitRemaining!!, 0.0001)
        assertEquals("weekly", info.limitReset)
        assertEquals(true, info.isFreeTier)
        assertEquals(1.25, info.usageDaily!!, 0.0001)
        assertEquals(812, info.freeModelDaily!!.used)
        assertEquals(1000, info.freeModelDaily!!.limit)
        assertEquals(188, info.freeModelDaily!!.remaining)
        assertEquals(20, info.rateLimit!!.requests)
        assertEquals("10s", info.rateLimit!!.interval)
    }

    @Test
    fun openRouterKeyWithoutLimitIsUnlimited() {
        val info = OpenRouterKeyInfo.parse("""{"data":{"usage":0.5,"limit":null,"limit_remaining":null,"is_free_tier":false}}""")
        assertNull(info.limit)
        assertNull(info.freeModelDaily)
        assertEquals(false, info.isFreeTier)
    }

    @Test
    fun openRouterKeyErrorIsSurfaced() {
        assertThrows(JsonException::class.java) {
            OpenRouterKeyInfo.parse("""{"error":{"message":"No auth credentials found"}}""")
        }
    }

    @Test
    fun callerReportsUsageAndHeadersToTheSink() {
        val records = ArrayList<CallRecord>()
        val transport = FakeTransport { _, _ ->
            HttpResponse(
                200,
                """{"model":"llama-test","choices":[{"message":{"content":"ok"},"finish_reason":"stop"}],"usage":{"prompt_tokens":11,"completion_tokens":7}}""",
                mapOf("x-ratelimit-remaining-requests" to "9"),
            )
        }
        val caller = LlmCaller(transport, UsageSink { records.add(it) })
        caller.call(
            chain = listOf(ModelSpec(Provider.GROQ, "llama-test")),
            messages = listOf(ChatMessage(Role.USER, "hi")),
            tools = emptyList(),
            credentials = LlmCredentials(mapOf(Provider.GROQ to "k")),
            stream = false,
        )
        assertEquals(1, records.size)
        val record = records.first()
        assertTrue(record.ok)
        assertEquals(Provider.GROQ, record.provider)
        assertEquals(11, record.promptTokens)
        assertEquals(7, record.completionTokens)
        assertEquals("9", record.headers["x-ratelimit-remaining-requests"])
        assertEquals(UsageOutcome.SUCCESS, record.outcome())
    }

    @Test
    fun failedCallIsCountedAsRateLimited() {
        val records = ArrayList<CallRecord>()
        val transport = FakeTransport { _, _ -> HttpResponse(429, """{"error":{"message":"Rate limit exceeded"}}""") }
        val caller = LlmCaller(transport, UsageSink { records.add(it) })
        runCatching {
            caller.call(
                chain = listOf(ModelSpec(Provider.GROQ, "llama-test")),
                messages = listOf(ChatMessage(Role.USER, "hi")),
                tools = emptyList(),
                credentials = LlmCredentials(mapOf(Provider.GROQ to "k")),
                stream = false,
            )
        }
        assertEquals(1, records.size)
        assertEquals(UsageOutcome.RATE_LIMITED, records.first().outcome())
    }
}

/** Generation parameters: clamping and the stored wire form. */
class GenParamsTest {

    @Test
    fun clampsOutOfRangeValues() {
        val sanitized = GenParams(temperature = 3.5, maxTokens = 99_999, topP = 0.0, timeoutSeconds = 5).sanitized()
        assertEquals(2.0, sanitized.temperature, 0.0001)
        assertEquals(16384, sanitized.maxTokens)
        assertEquals(0.1, sanitized.topP, 0.0001)
        assertEquals(30, sanitized.timeoutSeconds)
        assertEquals(256, GenParams(maxTokens = 1).sanitized().maxTokens)
        assertEquals(300, GenParams(timeoutSeconds = 9999).sanitized().timeoutSeconds)
    }

    @Test
    fun roundTripsThroughWireForm() {
        val params = GenParams(temperature = 1.3, maxTokens = 4096, topP = 0.55, timeoutSeconds = 120, autoFallback = false, showThink = false)
        val restored = GenParams.fromWire(params.toWire())
        assertEquals(1.3, restored.temperature, 0.0001)
        assertEquals(4096, restored.maxTokens)
        assertEquals(0.55, restored.topP, 0.0001)
        assertEquals(120, restored.timeoutSeconds)
        assertFalse(restored.autoFallback)
        assertFalse(restored.showThink)
    }

    @Test
    fun garbageFallsBackToDefaults() {
        val restored = GenParams.fromWire("nonsense")
        assertEquals(GenParams(), restored)
        assertEquals(GenParams(), GenParams.fromWire(null))
    }

    @Test
    fun thinkBlocksAreStrippedForDisplay() {
        val answer = "<think>고민중…</think>최종 답입니다."
        assertEquals("최종 답입니다.", ThinkBlocks.strip(answer))
        assertEquals("최종 답입니다.", ThinkBlocks.strip("최종 답입니다.<think>아직 쓰는 중"))
    }
}
