package kr.leejimin.localaiagent.platform

import android.content.Context
import android.content.SharedPreferences
import kr.leejimin.localaiagent.core.*

/**
 * Persistent app settings. Keys, model order and generation parameters live in
 * SharedPreferences so the bridge service and the UI see one source of truth; [toAgentConfig]
 * maps them to the engine's pure config.
 */
class Prefs(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("local-ai-agent", Context.MODE_PRIVATE)

    var openRouterKey: String
        get() = prefs.getString(KEY_OPENROUTER, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_OPENROUTER, value.trim()).apply()

    var groqKey: String
        get() = prefs.getString(KEY_GROQ, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_GROQ, value.trim()).apply()

    var geminiKey: String
        get() = prefs.getString(KEY_GEMINI, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_GEMINI, value.trim()).apply()

    var primaryProvider: Provider
        get() = Provider.fromWire(prefs.getString(KEY_PRIMARY_PROVIDER, null)) ?: Provider.OPENROUTER
        set(value) = prefs.edit().putString(KEY_PRIMARY_PROVIDER, value.wireName).apply()

    var primaryModel: String
        get() = prefs.getString(KEY_PRIMARY_MODEL, null)
            ?: Presets.forProvider(primaryProvider).first()
        set(value) = prefs.edit().putString(KEY_PRIMARY_MODEL, value.trim()).apply()

    /** Ordered fallback list, stored as "provider::model" entries. */
    var fallbacks: List<ModelSpec>
        get() {
            val raw = prefs.getString(KEY_FALLBACKS, null)
            if (raw == null) return defaultFallbacks()
            return raw.split('\n').mapNotNull { ModelSpec.parse(it.trim()) }
        }
        set(value) {
            prefs.edit().putString(KEY_FALLBACKS, value.joinToString("\n") { it.key }).apply()
        }

    var systemPrompt: String
        get() = prefs.getString(KEY_PROMPT, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_PROMPT, value).apply()

    var callName: String
        get() = prefs.getString(KEY_CALL_NAME, null) ?: PromptBuilder.DEFAULT_CALL
        set(value) = prefs.edit().putString(KEY_CALL_NAME, value.trim().ifBlank { PromptBuilder.DEFAULT_CALL }).apply()

    /** temperature / max_tokens / top_p / timeout / auto-fallback / think display, one row. */
    var gen: GenParams
        get() = GenParams.fromWire(prefs.getString(KEY_GEN_PARAMS, null))
        set(value) = prefs.edit().putString(KEY_GEN_PARAMS, value.sanitized().toWire()).apply()

    var maxSteps: Int
        get() = prefs.getInt(KEY_MAX_STEPS, 6)
        set(value) = prefs.edit().putInt(KEY_MAX_STEPS, value.coerceIn(1, 12)).apply()

    var toolsEnabled: Boolean
        get() = prefs.getBoolean(KEY_TOOLS, true)
        set(value) = prefs.edit().putBoolean(KEY_TOOLS, value).apply()

    /** Names of built-in tools the user switched off. */
    var disabledTools: Set<String>
        get() = prefs.getString(KEY_DISABLED_TOOLS, "").orEmpty()
            .split('\n').map { it.trim() }.filter { it.isNotBlank() }.toSet()
        set(value) = prefs.edit().putString(KEY_DISABLED_TOOLS, value.sorted().joinToString("\n")).apply()

    var stream: Boolean
        get() = prefs.getBoolean(KEY_STREAM, true)
        set(value) = prefs.edit().putBoolean(KEY_STREAM, value).apply()

    var bridgeEnabled: Boolean
        get() = prefs.getBoolean(KEY_BRIDGE, false)
        set(value) = prefs.edit().putBoolean(KEY_BRIDGE, value).apply()

    var bridgePort: Int
        get() = prefs.getInt(KEY_PORT, 8765)
        set(value) = prefs.edit().putInt(KEY_PORT, value.coerceIn(1024, 65535)).apply()

    var onboarded: Boolean
        get() = prefs.getBoolean(KEY_ONBOARDED, false)
        set(value) = prefs.edit().putBoolean(KEY_ONBOARDED, value).apply()

    var activeConversation: Long
        get() = prefs.getLong(KEY_ACTIVE_CONV, -1L)
        set(value) = prefs.edit().putLong(KEY_ACTIVE_CONV, value).apply()

    /** "android" (SpeechRecognizer) or "groq" (Whisper via Groq API). */
    var sttProvider: String
        get() = prefs.getString(KEY_STT, "android") ?: "android"
        set(value) = prefs.edit().putString(KEY_STT, if (value == "groq") "groq" else "android").apply()

    var autoSpeak: Boolean
        get() = prefs.getBoolean(KEY_AUTO_SPEAK, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_SPEAK, value).apply()

    /** Free-only guard: OpenRouter calls must target :free/zero-price models. Default ON. */
    var freeOnly: Boolean
        get() = prefs.getBoolean(KEY_FREE_ONLY, true)
        set(value) = prefs.edit().putBoolean(KEY_FREE_ONLY, value).apply()

    /** Rotate through every synced free model, strongest first, instead of only the manual list. */
    var autoRotation: Boolean
        get() = prefs.getBoolean(KEY_AUTO_ROTATION, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_ROTATION, value).apply()

    /** What a send does while a response is streaming: queue it (default) or interrupt. */
    var sendWhileBusy: SendWhileBusy
        get() = SendWhileBusy.from(prefs.getString(KEY_SEND_WHILE_BUSY, SendWhileBusy.QUEUE.wire))
        set(value) = prefs.edit().putString(KEY_SEND_WHILE_BUSY, value.wire).apply()

    fun credentials(): LlmCredentials {
        val keys = LinkedHashMap<Provider, String>()
        openRouterKey.takeIf { it.isNotBlank() }?.let { keys[Provider.OPENROUTER] = it }
        groqKey.takeIf { it.isNotBlank() }?.let { keys[Provider.GROQ] = it }
        geminiKey.takeIf { it.isNotBlank() }?.let { keys[Provider.GEMINI] = it }
        return LlmCredentials(keys = keys, timeoutMs = gen.timeoutSeconds * 1000)
    }

    fun toAgentConfig(): AgentConfig {
        val parameters = gen.sanitized()
        return AgentConfig(
            primary = ModelSpec(primaryProvider, primaryModel),
            fallbacks = fallbacks,
            credentials = credentials(),
            systemPrompt = systemPrompt,
            callName = callName,
            temperature = parameters.temperature,
            maxTokens = parameters.maxTokens,
            topP = parameters.topP,
            maxSteps = maxSteps,
            allowTools = toolsEnabled,
            stream = stream,
            autoFallback = parameters.autoFallback,
            showThink = parameters.showThink,
            freeOnly = freeOnly,
            rotation = emptyList(),
            autoRotation = autoRotation,
        )
    }

    fun defaultFallbacks(): List<ModelSpec> = listOf(
        ModelSpec(Provider.OPENROUTER, "meta-llama/llama-3.3-70b-instruct:free"),
        ModelSpec(Provider.OPENROUTER, "qwen/qwen3-235b-a22b:free"),
        ModelSpec(Provider.GROQ, "llama-3.3-70b-versatile"),
        ModelSpec(Provider.GROQ, "llama-3.1-8b-instant"),
    )

    companion object {
        private const val KEY_OPENROUTER = "openrouter_key"
        private const val KEY_GROQ = "groq_key"
        private const val KEY_GEMINI = "gemini_key"
        private const val KEY_PRIMARY_PROVIDER = "primary_provider"
        private const val KEY_PRIMARY_MODEL = "primary_model"
        private const val KEY_FALLBACKS = "fallbacks"
        private const val KEY_PROMPT = "system_prompt"
        private const val KEY_CALL_NAME = "call_name"
        private const val KEY_GEN_PARAMS = "gen_params"
        private const val KEY_MAX_STEPS = "max_steps"
        private const val KEY_TOOLS = "tools_enabled"
        private const val KEY_DISABLED_TOOLS = "disabled_tools"
        private const val KEY_STREAM = "stream"
        private const val KEY_BRIDGE = "bridge_enabled"
        private const val KEY_PORT = "bridge_port"
        private const val KEY_ONBOARDED = "onboarded"
        private const val KEY_ACTIVE_CONV = "active_conversation"
        private const val KEY_STT = "stt_provider"
        private const val KEY_AUTO_SPEAK = "auto_speak"
        private const val KEY_FREE_ONLY = "free_only"
        private const val KEY_AUTO_ROTATION = "auto_rotation"
        private const val KEY_SEND_WHILE_BUSY = "send_while_busy"
    }
}
