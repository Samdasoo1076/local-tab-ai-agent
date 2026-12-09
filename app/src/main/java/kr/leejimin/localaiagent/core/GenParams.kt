package kr.leejimin.localaiagent.core

/**
 * Generation parameters exposed in Settings, with the same clamping everywhere (UI slider,
 * SharedPreferences and the engine) so a value can never reach a provider out of range.
 */
data class GenParams(
    val temperature: Double = 0.7,
    val maxTokens: Int = 2048,
    val topP: Double = 1.0,
    val timeoutSeconds: Int = 90,
    val autoFallback: Boolean = true,
    val showThink: Boolean = true,
) {
    fun sanitized(): GenParams = GenParams(
        temperature = clampTemperature(temperature),
        maxTokens = clampMaxTokens(maxTokens),
        topP = clampTopP(topP),
        timeoutSeconds = clampTimeout(timeoutSeconds),
        autoFallback = autoFallback,
        showThink = showThink,
    )

    /** `0.7|2048|1|90|1|1` — cheap to store in SharedPreferences, easy to test. */
    fun toWire(): String = listOf(
        formatDouble(clampTemperature(temperature)),
        clampMaxTokens(maxTokens).toString(),
        formatDouble(clampTopP(topP)),
        clampTimeout(timeoutSeconds).toString(),
        if (autoFallback) "1" else "0",
        if (showThink) "1" else "0",
    ).joinToString("|")

    companion object {
        const val TEMPERATURE_MIN = 0.0
        const val TEMPERATURE_MAX = 2.0
        const val MAX_TOKENS_MIN = 256
        const val MAX_TOKENS_MAX = 16384
        const val TOP_P_MIN = 0.1
        const val TOP_P_MAX = 1.0
        const val TIMEOUT_MIN = 30
        const val TIMEOUT_MAX = 300

        fun clampTemperature(value: Double): Double {
            if (value.isNaN()) return 0.7
            return (Math.round(value.coerceIn(TEMPERATURE_MIN, TEMPERATURE_MAX) * 10.0) / 10.0)
        }

        fun clampMaxTokens(value: Int): Int = value.coerceIn(MAX_TOKENS_MIN, MAX_TOKENS_MAX)

        fun clampTopP(value: Double): Double {
            if (value.isNaN()) return 1.0
            return (Math.round(value.coerceIn(TOP_P_MIN, TOP_P_MAX) * 100.0) / 100.0)
        }

        fun clampTimeout(value: Int): Int = value.coerceIn(TIMEOUT_MIN, TIMEOUT_MAX)

        fun fromWire(raw: String?, fallback: GenParams = GenParams()): GenParams {
            if (raw.isNullOrBlank()) return fallback
            val parts = raw.split('|')
            if (parts.size < 4) return fallback
            val defaults = fallback.sanitized()
            return GenParams(
                temperature = parts.getOrNull(0)?.trim()?.toDoubleOrNull() ?: defaults.temperature,
                maxTokens = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: defaults.maxTokens,
                topP = parts.getOrNull(2)?.trim()?.toDoubleOrNull() ?: defaults.topP,
                timeoutSeconds = parts.getOrNull(3)?.trim()?.toIntOrNull() ?: defaults.timeoutSeconds,
                autoFallback = parts.getOrNull(4)?.trim()?.let { it != "0" } ?: defaults.autoFallback,
                showThink = parts.getOrNull(5)?.trim()?.let { it != "0" } ?: defaults.showThink,
            ).sanitized()
        }

        private fun formatDouble(value: Double): String = if (value == Math.floor(value)) {
            value.toInt().toString()
        } else {
            value.toString().trimEnd('0').trimEnd('.')
        }
    }
}

/**
 * Removes `…` reasoning blocks from an answer for display when the user turned them off.
 * Streaming-safe: unfinished trailing blocks are dropped as well.
 */
object ThinkBlocks {
    private val complete = Regex("<think>([\\s\\S]*?)</think>", RegexOption.IGNORE_CASE)

    fun strip(text: String): String {
        if (text.isBlank()) return text
        var out = complete.replace(text, "")
        val open = out.indexOf("<think>", ignoreCase = true)
        if (open >= 0) out = out.substring(0, open)
        val alt = Regex("<thinking>([\\s\\S]*?)</thinking>", RegexOption.IGNORE_CASE).replace(out, "")
        val altOpen = alt.indexOf("<thinking>", ignoreCase = true)
        val trimmed = if (altOpen >= 0) alt.substring(0, altOpen) else alt
        return trimmed.trim()
    }

    fun hasThink(text: String): Boolean =
        text.contains("<think>", ignoreCase = true) || text.contains("<thinking>", ignoreCase = true)
}
