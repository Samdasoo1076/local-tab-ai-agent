package kr.leejimin.localaiagent.platform

import android.content.Context
import kr.leejimin.localaiagent.core.FreeModel
import kr.leejimin.localaiagent.core.ModelCatalog
import kr.leejimin.localaiagent.core.Provider

/**
 * Keeps the free-model catalog synced from OpenRouter and Groq.
 *
 * The raw JSON of both listings is cached in SharedPreferences, so the ranked list is available
 * offline and a refresh is one button (or an automatic refresh after a release build).
 */
class ModelCatalogService(context: Context, private val prefs: Prefs) {

    private val store = context.applicationContext.getSharedPreferences("model-catalog", Context.MODE_PRIVATE)

    @Volatile
    private var memo: List<FreeModel>? = null

    fun cachedAt(): Long = store.getLong(KEY_SYNCED_AT, 0L)

    fun cached(): List<FreeModel> {
        memo?.let { return it }
        val models = ArrayList<FreeModel>()
        runCatching {
            store.getString(KEY_OPENROUTER, null)?.let { models.addAll(ModelCatalog.parseOpenRouterModels(it)) }
        }
        runCatching {
            store.getString(KEY_GROQ, null)?.let { models.addAll(ModelCatalog.parseGroqModels(it)) }
        }
        val ranked = ModelCatalog.rank(models)
        memo = ranked
        return ranked
    }

    fun rotationForPrompt(): List<FreeModel> = cached()

    /** Fetches both listings and stores them. OpenRouter must succeed; Groq failure is reported. */
    fun sync(): SyncResult {
        val openRouterKey = prefs.openRouterKey
        val openRouterHeaders = LinkedHashMap<String, String>()
        openRouterHeaders["Accept"] = "application/json"
        openRouterHeaders["User-Agent"] = "TabAgent-Android"
        if (openRouterKey.isNotBlank()) openRouterHeaders["Authorization"] = "Bearer $openRouterKey"

        val openRouter = HttpGet.fetch("https://openrouter.ai/api/v1/models", openRouterHeaders, timeoutMs = 30_000, maxBytes = 6_000_000)
        if (openRouter.code !in 200..299) throw IllegalStateException("OpenRouter 모델 목록 실패 (HTTP ${openRouter.code})")
        val freeCount = ModelCatalog.parseOpenRouterModels(openRouter.body).size

        var groqCount = 0
        var groqError: String? = null
        val groqKey = prefs.groqKey
        if (groqKey.isNotBlank()) {
            val groq = runCatching {
                HttpGet.fetch(
                    "https://api.groq.com/openai/v1/models",
                    mapOf("Authorization" to "Bearer $groqKey", "Accept" to "application/json"),
                    20_000,
                    1_000_000,
                )
            }.getOrElse { HttpResult(0, "", emptyMap()) }
            if (groq.code in 200..299) {
                groqCount = ModelCatalog.parseGroqModels(groq.body).size
                store.edit().putString(KEY_GROQ, groq.body).apply()
            } else {
                groqError = "Groq 모델 목록 실패 (HTTP ${groq.code})"
            }
        } else {
            groqError = "Groq 키가 없어 Groq 목록은 건너뜁니다."
        }

        store.edit()
            .putString(KEY_OPENROUTER, openRouter.body)
            .putLong(KEY_SYNCED_AT, System.currentTimeMillis())
            .apply()
        memo = null
        return SyncResult(freeModels = freeCount, groqModels = groqCount, groqError = groqError)
    }

    fun rankedFree(): List<FreeModel> = ModelCatalog.rank(cached().filter { it.provider == Provider.OPENROUTER })

    fun rankedAll(): List<FreeModel> = ModelCatalog.rank(cached())

    data class SyncResult(val freeModels: Int, val groqModels: Int, val groqError: String?)

    companion object {
        private const val KEY_OPENROUTER = "openrouter_models_json"
        private const val KEY_GROQ = "groq_models_json"
        private const val KEY_SYNCED_AT = "models_synced_at"
    }
}
