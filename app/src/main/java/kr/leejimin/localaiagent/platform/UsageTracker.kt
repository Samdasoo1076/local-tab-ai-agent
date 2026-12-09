package kr.leejimin.localaiagent.platform

import android.content.Context
import kr.leejimin.localaiagent.core.CallRecord
import kr.leejimin.localaiagent.core.DayUsage
import kr.leejimin.localaiagent.core.OpenRouterKeyInfo
import kr.leejimin.localaiagent.core.Provider
import kr.leejimin.localaiagent.core.RateLimitInfo
import kr.leejimin.localaiagent.core.UsageBook
import kr.leejimin.localaiagent.core.UsageSink

/**
 * Persists per-provider daily usage in SharedPreferences and keeps the newest Groq rate-limit
 * headers, plus the last OpenRouter `/api/v1/key` answer.
 *
 * Every provider call — app chat, fallback hops and `/v1/chat/completions` bridge requests —
 * arrives here through [UsageSink].
 */
class UsageTracker(context: Context, private val prefs: Prefs) : UsageSink {

    private val store = context.applicationContext.getSharedPreferences("usage-tracker", Context.MODE_PRIVATE)

    @Synchronized
    override fun record(record: CallRecord) {
        val date = UsageBook.dateOf(System.currentTimeMillis())
        val current = readUsage()
        val next = UsageBook.record(
            store = current,
            provider = record.provider,
            date = date,
            outcome = record.outcome(),
            promptTokens = record.promptTokens ?: 0,
            completionTokens = record.completionTokens ?: 0,
        )
        writeUsage(current, next)
        RateLimitInfo.fromHeaders(record.headers, record.status ?: 200, System.currentTimeMillis())
            ?.let { saveRateLimit(record.provider, it) }
    }

    fun today(provider: Provider): DayUsage =
        UsageBook.today(readUsage(), provider, UsageBook.dateOf(System.currentTimeMillis()))

    fun todayAll(): Map<Provider, DayUsage> = UsageBook.allToday(readUsage(), UsageBook.dateOf(System.currentTimeMillis()))

    fun allTime(provider: Provider): DayUsage {
        val rows = readUsage().filterKeys { it.startsWith(UsageBook.key(provider, "")) }
        return rows.values.map { DayUsage.decode(it) }.fold(DayUsage.ZERO) { acc, day ->
            DayUsage(
                requests = acc.requests + day.requests,
                successes = acc.successes + day.successes,
                rateLimited = acc.rateLimited + day.rateLimited,
                promptTokens = acc.promptTokens + day.promptTokens,
                completionTokens = acc.completionTokens + day.completionTokens,
            )
        }
    }

    fun rateLimit(provider: Provider): RateLimitInfo? =
        RateLimitInfo.decode(store.getString(KEY_RATE_LIMIT + provider.wireName, null))

    private fun saveRateLimit(provider: Provider, info: RateLimitInfo) {
        store.edit().putString(KEY_RATE_LIMIT + provider.wireName, info.encode()).apply()
    }

    fun cachedOpenRouter(): Pair<OpenRouterKeyInfo, Long>? {
        val raw = store.getString(KEY_OPENROUTER_INFO, null) ?: return null
        val at = store.getLong(KEY_OPENROUTER_AT, 0L)
        return runCatching { OpenRouterKeyInfo.parse(raw) to at }.getOrNull()
    }

    /** Calls `GET /api/v1/key` with the saved OpenRouter key; throws on any failure. */
    fun fetchOpenRouterKeyInfo(): OpenRouterKeyInfo {
        val key = prefs.openRouterKey
        if (key.isBlank()) throw IllegalStateException("OpenRouter API 키를 먼저 넣어 주세요.")
        val result = HttpGet.fetch(
            OpenRouterKeyInfo.URL,
            headers = mapOf(
                "Authorization" to "Bearer $key",
                "Accept" to "application/json",
                "User-Agent" to "TabAgent-Android",
            ),
        )
        if (result.code !in 200..299) {
            val hint = when (result.code) {
                401 -> "키가 거부됐어요 (401)."
                403 -> "이 키로는 사용량을 볼 수 없어요 (403)."
                429 -> "요청이 너무 잦아요 (429). 잠시 뒤 다시."
                else -> "HTTP " + result.code
            }
            throw IllegalStateException(hint)
        }
        val info = OpenRouterKeyInfo.parse(result.body)
        store.edit()
            .putString(KEY_OPENROUTER_INFO, result.body)
            .putLong(KEY_OPENROUTER_AT, System.currentTimeMillis())
            .apply()
        return info
    }

    fun clearToday(provider: Provider) {
        val current = readUsage()
        val key = UsageBook.key(provider, UsageBook.dateOf(System.currentTimeMillis()))
        val next = LinkedHashMap(current)
        next.remove(key)
        writeUsage(current, next)
    }

    private fun readUsage(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        store.all.forEach { (k, v) -> if (k.startsWith(UsageBook.PREFIX) && v is String) out[k] = v }
        return out
    }

    private fun writeUsage(previous: Map<String, String>, next: Map<String, String>) {
        val edit = store.edit()
        previous.keys.filterNot { next.containsKey(it) }.forEach { edit.remove(it) }
        next.forEach { (k, v) -> edit.putString(k, v) }
        edit.apply()
    }

    companion object {
        private const val KEY_RATE_LIMIT = "ratelimit."
        private const val KEY_OPENROUTER_INFO = "openrouter_key_info"
        private const val KEY_OPENROUTER_AT = "openrouter_key_info_at"
    }
}
