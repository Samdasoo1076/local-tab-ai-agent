package kr.leejimin.localaiagent.core

/**
 * Per-API-key usage: local daily counters, Groq's rate-limit response headers and the
 * OpenRouter `/api/v1/key` payload.
 *
 * The counters and parsers are pure (string in, string out) so the daily rollover, token
 * accumulation and header/JSON parsing are unit-tested off-device. `platform/UsageTracker` only
 * supplies SharedPreferences and the clock.
 */
enum class UsageOutcome { SUCCESS, RATE_LIMITED, FAILURE }

enum class CallSource { APP, BRIDGE }

/** One day of one provider's local counters. */
data class DayUsage(
    val requests: Int = 0,
    val successes: Int = 0,
    val rateLimited: Int = 0,
    val promptTokens: Long = 0,
    val completionTokens: Long = 0,
) {
    val failures: Int get() = (requests - successes - rateLimited).coerceAtLeast(0)
    val totalTokens: Long get() = promptTokens + completionTokens

    fun plus(outcome: UsageOutcome, prompt: Int = 0, completion: Int = 0): DayUsage = when (outcome) {
        UsageOutcome.SUCCESS -> copy(
            requests = requests + 1,
            successes = successes + 1,
            promptTokens = promptTokens + prompt.coerceAtLeast(0),
            completionTokens = completionTokens + completion.coerceAtLeast(0),
        )
        UsageOutcome.RATE_LIMITED -> copy(requests = requests + 1, rateLimited = rateLimited + 1)
        UsageOutcome.FAILURE -> copy(requests = requests + 1)
    }

    fun encode(): String = listOf(requests, successes, rateLimited, promptTokens, completionTokens)
        .joinToString("|")

    companion object {
        val ZERO = DayUsage()

        fun decode(raw: String?): DayUsage {
            if (raw.isNullOrBlank()) return ZERO
            val parts = raw.split('|')
            fun int(index: Int): Int = parts.getOrNull(index)?.trim()?.toIntOrNull() ?: 0
            fun long(index: Int): Long = parts.getOrNull(index)?.trim()?.toLongOrNull() ?: 0L
            return DayUsage(
                requests = int(0).coerceAtLeast(0),
                successes = int(1).coerceAtLeast(0),
                rateLimited = int(2).coerceAtLeast(0),
                promptTokens = long(3).coerceAtLeast(0),
                completionTokens = long(4).coerceAtLeast(0),
            )
        }
    }
}

/**
 * The daily counter keys: `usage.<provider>.<yyyy-MM-dd>`. A new day simply means a new key, so
 * today's numbers start at zero while yesterday's row stays available.
 */
object UsageBook {
    const val PREFIX = "usage."
    const val KEEP_DAYS = 14

    fun key(provider: Provider, date: String): String = PREFIX + provider.wireName + "." + date

    fun dateOf(epochMillis: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String =
        java.time.Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDate().toString()

    fun today(
        store: Map<String, String>,
        provider: Provider,
        date: String,
    ): DayUsage = DayUsage.decode(store[key(provider, date)])

    /** Returns a copy of [store] with the request counted and stale days removed. */
    fun record(
        store: Map<String, String>,
        provider: Provider,
        date: String,
        outcome: UsageOutcome,
        promptTokens: Int = 0,
        completionTokens: Int = 0,
    ): Map<String, String> {
        val next = LinkedHashMap(store)
        val updated = today(next, provider, date).plus(outcome, promptTokens, completionTokens)
        next[key(provider, date)] = updated.encode()
        return prune(next, date)
    }

    fun allToday(store: Map<String, String>, date: String): Map<Provider, DayUsage> =
        Provider.entries.associateWith { today(store, it, date) }

    /** Drops rows older than [keepDays]; unparsable rows are dropped too. */
    fun prune(store: Map<String, String>, date: String, keepDays: Int = KEEP_DAYS): Map<String, String> {
        val cutoff = runCatching { java.time.LocalDate.parse(date).minusDays(keepDays.toLong()) }.getOrNull()
            ?: return store
        val next = LinkedHashMap<String, String>()
        for ((k, v) in store) {
            if (!k.startsWith(PREFIX)) {
                next[k] = v
                continue
            }
            val rest = k.removePrefix(PREFIX)
            val provider = rest.substringBefore('.')
            val day = rest.substringAfter('.', "")
            val parsed = runCatching { java.time.LocalDate.parse(day) }.getOrNull()
            if (parsed == null || Provider.fromWire(provider) == null) continue
            if (parsed.isBefore(cutoff)) continue
            next[k] = v
        }
        return next
    }
}

/** Groq (and OpenRouter on 429) rate-limit response headers. */
data class RateLimitInfo(
    val limitRequests: Int? = null,
    val remainingRequests: Int? = null,
    val limitTokens: Int? = null,
    val remainingTokens: Int? = null,
    val resetRequests: String? = null,
    val resetTokens: String? = null,
    val retryAfter: String? = null,
    val status: Int = 200,
    val capturedAt: Long = 0L,
) {
    val known: Boolean
        get() = limitRequests != null || remainingRequests != null || limitTokens != null || remainingTokens != null

    fun encode(): String = listOf(
        limitRequests?.toString() ?: "",
        remainingRequests?.toString() ?: "",
        limitTokens?.toString() ?: "",
        remainingTokens?.toString() ?: "",
        resetRequests ?: "",
        resetTokens ?: "",
        retryAfter ?: "",
        status.toString(),
        capturedAt.toString(),
    ).joinToString("|")

    companion object {
        const val HEADER_LIMIT_REQUESTS = "x-ratelimit-limit-requests"
        const val HEADER_REMAINING_REQUESTS = "x-ratelimit-remaining-requests"
        const val HEADER_LIMIT_TOKENS = "x-ratelimit-limit-tokens"
        const val HEADER_REMAINING_TOKENS = "x-ratelimit-remaining-tokens"
        const val HEADER_RESET_REQUESTS = "x-ratelimit-reset-requests"
        const val HEADER_RESET_TOKENS = "x-ratelimit-reset-tokens"
        const val HEADER_RETRY_AFTER = "retry-after"

        private fun Map<String, String>.lower(): Map<String, String> =
            entries.associate { (k, v) -> k.lowercase() to v }

        fun fromHeaders(headers: Map<String, String>, status: Int = 200, at: Long = 0L): RateLimitInfo? {
            if (headers.isEmpty()) return null
            val h = headers.lower()
            val info = RateLimitInfo(
                limitRequests = h[HEADER_LIMIT_REQUESTS]?.trim()?.toIntOrNull(),
                remainingRequests = h[HEADER_REMAINING_REQUESTS]?.trim()?.toIntOrNull(),
                limitTokens = h[HEADER_LIMIT_TOKENS]?.trim()?.toIntOrNull(),
                remainingTokens = h[HEADER_REMAINING_TOKENS]?.trim()?.toIntOrNull(),
                resetRequests = h[HEADER_RESET_REQUESTS]?.trim()?.ifBlank { null },
                resetTokens = h[HEADER_RESET_TOKENS]?.trim()?.ifBlank { null },
                retryAfter = h[HEADER_RETRY_AFTER]?.trim()?.ifBlank { null },
                status = status,
                capturedAt = at,
            )
            return if (info.known || info.retryAfter != null) info else null
        }

        fun decode(raw: String?): RateLimitInfo? {
            if (raw.isNullOrBlank()) return null
            val parts = raw.split('|')
            fun intAt(i: Int): Int? = parts.getOrNull(i)?.trim()?.toIntOrNull()
            fun textAt(i: Int): String? = parts.getOrNull(i)?.trim()?.ifBlank { null }
            val info = RateLimitInfo(
                limitRequests = intAt(0),
                remainingRequests = intAt(1),
                limitTokens = intAt(2),
                remainingTokens = intAt(3),
                resetRequests = textAt(4),
                resetTokens = textAt(5),
                retryAfter = textAt(6),
                status = intAt(7) ?: 200,
                capturedAt = parts.getOrNull(8)?.trim()?.toLongOrNull() ?: 0L,
            )
            return if (info.known || info.retryAfter != null) info else null
        }
    }
}

/** `GET https://openrouter.ai/api/v1/key` → `data` object (see OpenRouter API reference). */
data class OpenRouterFreeModelDaily(
    val used: Int? = null,
    val limit: Int? = null,
    val remaining: Int? = null,
)

data class OpenRouterRateLimit(val requests: Int? = null, val interval: String? = null)

data class OpenRouterKeyInfo(
    val label: String? = null,
    val usage: Double? = null,
    val limit: Double? = null,
    val limitRemaining: Double? = null,
    val limitReset: String? = null,
    val isFreeTier: Boolean? = null,
    val usageDaily: Double? = null,
    val usageWeekly: Double? = null,
    val usageMonthly: Double? = null,
    val freeModelDaily: OpenRouterFreeModelDaily? = null,
    /** Deprecated in the API docs but still sent by some keys; kept for display. */
    val rateLimit: OpenRouterRateLimit? = null,
) {
    companion object {
        const val URL = "https://openrouter.ai/api/v1/key"

        fun parse(body: String): OpenRouterKeyInfo {
            val root = Json.parse(body)
            val error = root["error"]
            if (error != null && !error.isNull) {
                val message = error["message"]?.asString() ?: error.asString() ?: "OpenRouter 오류"
                throw JsonException(message)
            }
            val data = root["data"]?.takeIf { !it.isNull } ?: root
            val freeRaw = data["free_model_daily_requests"]
            val free = when {
                freeRaw == null || freeRaw.isNull -> null
                freeRaw is Json.Num -> OpenRouterFreeModelDaily(limit = freeRaw.asInt())
                else -> OpenRouterFreeModelDaily(
                    used = freeRaw["used"]?.asInt(),
                    limit = freeRaw["limit"]?.asInt(),
                    remaining = freeRaw["remaining"]?.asInt(),
                )
            }
            val rateRaw = data["rate_limit"]
            val rate = if (rateRaw == null || rateRaw.isNull) null else OpenRouterRateLimit(
                requests = rateRaw["requests"]?.asInt(),
                interval = rateRaw["interval"]?.asString(),
            )
            return OpenRouterKeyInfo(
                label = data["label"]?.asString(),
                usage = data["usage"]?.asDouble(),
                limit = data["limit"]?.asDouble(),
                limitRemaining = data["limit_remaining"]?.asDouble(),
                limitReset = data["limit_reset"]?.asString(),
                isFreeTier = data["is_free_tier"]?.asBool(),
                usageDaily = data["usage_daily"]?.asDouble(),
                usageWeekly = data["usage_weekly"]?.asDouble(),
                usageMonthly = data["usage_monthly"]?.asDouble(),
                freeModelDaily = free,
                rateLimit = rate,
            )
        }
    }
}

/** One provider call, reported to the local usage ledger. */
data class CallRecord(
    val provider: Provider,
    val model: String,
    val ok: Boolean,
    val status: Int? = null,
    val promptTokens: Int? = null,
    val completionTokens: Int? = null,
    val headers: Map<String, String> = emptyMap(),
    val source: CallSource = CallSource.APP,
) {
    fun outcome(): UsageOutcome = when {
        ok -> UsageOutcome.SUCCESS
        status == 429 -> UsageOutcome.RATE_LIMITED
        else -> UsageOutcome.FAILURE
    }
}

/** Receives every provider call; the Android side persists them, tests count them. */
fun interface UsageSink {
    fun record(record: CallRecord)

    companion object {
        val NONE = UsageSink { }
    }
}

/** Rough token estimate used when a provider sends no usage block (streaming responses). */
object TokenEstimate {
    fun of(text: String?): Int {
        val length = text?.length ?: 0
        if (length == 0) return 0
        return (length + 3) / 4
    }
}
