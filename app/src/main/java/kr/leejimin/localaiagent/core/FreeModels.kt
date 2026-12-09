package kr.leejimin.localaiagent.core

/**
 * Free-model catalog, ranking, free-only guard and cooldowns.
 *
 * OpenRouter is asked for every model it serves; only models whose prompt *and* completion prices
 * are 0 (or whose id carries the `:free` suffix) are kept. The catalog is ranked by a quality
 * heuristic so the fallback chain tries the strongest free model first. A model that answers 429,
 * 402 or 5xx goes on a cooldown and is skipped without another request.
 */
data class FreeModel(
    val id: String,
    val provider: Provider,
    val name: String = id,
    val contextLength: Int = 0,
    val supportsTools: Boolean = false,
    val supportsVision: Boolean = false,
    val parameterBillions: Double = 0.0,
) {
    val key: String get() = provider.wireName + "::" + id
    val spec: ModelSpec get() = ModelSpec(provider, id, name)
}

object ModelCatalog {

    private val sizePattern = Regex("(\\d+(?:\\.\\d+)?)\\s*b(?![a-z0-9])", RegexOption.IGNORE_CASE)

    fun parameterSize(id: String): Double {
        val matches = sizePattern.findAll(id.lowercase()).mapNotNull { it.groupValues[1].toDoubleOrNull() }.toList()
        return matches.maxOrNull() ?: 0.0
    }

    /** OpenRouter `GET /api/v1/models`: keeps only pricing.prompt == 0 && pricing.completion == 0. */
    fun parseOpenRouterModels(body: String): List<FreeModel> {
        val root = Json.parse(body)
        return root["data"]?.asArray().orEmpty().mapNotNull { item ->
            val id = item["id"]?.asString()?.trim() ?: return@mapNotNull null
            if (id.isEmpty()) return@mapNotNull null
            val pricing = item["pricing"]
            val prompt = pricing?.get("prompt")?.asDouble()
            val completion = pricing?.get("completion")?.asDouble()
            val freeByPrice = prompt == 0.0 && completion == 0.0
            val freeByName = id == "openrouter/free" || id.endsWith(":free")
            if (!freeByPrice && !freeByName) return@mapNotNull null
            val parameters = item["supported_parameters"]?.asArray()?.mapNotNull { it.asString() }.orEmpty()
            val modalities = item["architecture"]?.get("input_modalities")?.asArray()?.mapNotNull { it.asString() }.orEmpty()
            FreeModel(
                id = id,
                provider = Provider.OPENROUTER,
                name = item["name"]?.asString() ?: id,
                contextLength = item["context_length"]?.asInt() ?: 0,
                supportsTools = parameters.any { it == "tools" || it == "tool_choice" },
                supportsVision = modalities.any { it == "image" },
                parameterBillions = parameterSize(id),
            )
        }.distinctBy { it.id }
    }

    /** Groq `GET /openai/v1/models`: every active model (Groq's free tier is the account plan). */
    fun parseGroqModels(body: String): List<FreeModel> {
        val root = Json.parse(body)
        return root["data"]?.asArray().orEmpty().mapNotNull { item ->
            val id = item["id"]?.asString()?.trim() ?: return@mapNotNull null
            if (id.isEmpty()) return@mapNotNull null
            if (item["active"]?.asBool() == false) return@mapNotNull null
            val lower = id.lowercase()
            FreeModel(
                id = id,
                provider = Provider.GROQ,
                name = item["owned_by"]?.asString() ?: id,
                contextLength = item["context_window"]?.asInt() ?: 0,
                supportsTools = item["supports_tools"]?.asBool() ?: true,
                supportsVision = item["supports_vision"]?.asBool() ?: (lower.contains("vision") || lower.contains("llama-4")),
                parameterBillions = parameterSize(id),
            )
        }.distinctBy { it.id }
    }

    /** Quality heuristic: bigger and newer reasoning families first, router and tool support on top. */
    fun score(model: FreeModel): Int {
        var score = (model.parameterBillions * 2).toInt()
        val id = model.id.lowercase()
        when {
            id == "openrouter/free" -> score += 900
            id.contains("deepseek-r1") -> score += 120
            id.contains("deepseek") -> score += 60
            id.contains("qwen3") -> score += 90
            id.contains("qwen") -> score += 50
            id.contains("gpt-oss") -> score += 80
            id.contains("llama-3.3") -> score += 70
            id.contains("llama-4") -> score += 75
            id.contains("gemma-3") -> score += 55
            id.contains("mistral") -> score += 40
        }
        if (model.supportsTools) score += 45
        if (model.supportsVision) score += 15
        if (model.contextLength >= 100_000) score += 20
        if (model.parameterBillions in 0.1..7.0) score -= 40
        return score
    }

    /** Ranked copy, strongest first; the `openrouter/free` router always leads. */
    fun rank(models: List<FreeModel>): List<FreeModel> =
        models.sortedWith(
            compareByDescending<FreeModel> { it.id == "openrouter/free" }
                .thenByDescending { score(it) }
                .thenByDescending { it.contextLength }
                .thenBy { it.id },
        )

    /** Chain candidates for one turn: vision turns use vision models, tool turns prefer tools. */
    fun forTurn(models: List<FreeModel>, needsVision: Boolean = false, needsTools: Boolean = false): List<FreeModel> {
        var ranked = rank(models)
        if (needsVision) {
            val vision = ranked.filter { it.supportsVision }
            if (vision.isNotEmpty()) ranked = vision
        }
        if (needsTools) {
            val withTools = ranked.filter { it.supportsTools }
            if (withTools.isNotEmpty()) ranked = withTools + ranked.filterNot { it.supportsTools }
        }
        return ranked
    }
}

object FreeOnlyGuard {
    /**
     * True when a call may go out under the free-only guard: OpenRouter models must be `:free`,
     * the router, or listed as zero-price in the synced catalog. Other providers are unrestricted.
     */
    fun allows(provider: Provider, modelId: String, freeCatalog: Set<String>): Boolean {
        if (provider != Provider.OPENROUTER) return true
        val id = modelId.trim()
        if (id == "openrouter/free") return true
        if (id.endsWith(":free")) return true
        return freeCatalog.contains(id)
    }

    fun freeIds(models: List<FreeModel>): Set<String> =
        models.filter { it.provider == Provider.OPENROUTER }.map { it.id }.toSet()
}

/** Model/provider cooldowns after 429/402/5xx, shared by every caller in the process. */
class ModelCooldown(private val now: () -> Long = System::currentTimeMillis) {

    private val until = LinkedHashMap<String, Long>()

    @Synchronized
    fun mark(key: String, durationMs: Long) {
        if (durationMs <= 0) return
        val target = now() + durationMs
        if (target > (until[key] ?: 0L)) until[key] = target
    }

    @Synchronized
    fun isCooling(key: String): Boolean = (until[key] ?: 0L) > now()

    @Synchronized
    fun remainingMs(key: String): Long = ((until[key] ?: 0L) - now()).coerceAtLeast(0L)

    @Synchronized
    fun clear() = until.clear()

    @Synchronized
    fun snapshot(): List<Pair<String, Long>> {
        val current = now()
        until.entries.removeAll { it.value <= current }
        return until.entries.map { it.key to it.value - current }.sortedByDescending { it.second }
    }

    companion object {
        const val RATE_LIMIT_MS = 10 * 60 * 1000L
        const val QUOTA_MS = 60 * 60 * 1000L
        const val SERVER_MS = 2 * 60 * 1000L
        const val AUTH_MS = 30 * 60 * 1000L

        fun durationFor(kind: FailureKind): Long = when (kind) {
            FailureKind.RATE_LIMIT -> RATE_LIMIT_MS
            FailureKind.QUOTA -> QUOTA_MS
            FailureKind.SERVER, FailureKind.TIMEOUT, FailureKind.NETWORK -> SERVER_MS
            FailureKind.AUTH -> AUTH_MS
            else -> 0L
        }
    }
}

/** Builds the ordered model chain with the free guard, rotation and cooldown applied. */
object ModelChain {

    fun build(
        primary: ModelSpec?,
        fallbacks: List<ModelSpec> = emptyList(),
        availableProviders: Set<Provider> = emptySet(),
        providerDefaults: Map<Provider, ModelSpec> = emptyMap(),
        freeOnly: Boolean = true,
        rotation: List<FreeModel> = emptyList(),
        autoRotation: Boolean = false,
        needsVision: Boolean = false,
        needsTools: Boolean = false,
        isCooling: (String) -> Boolean = { false },
    ): List<ModelSpec> {
        val freeIds = FreeOnlyGuard.freeIds(rotation)
        fun allowed(spec: ModelSpec): Boolean =
            !freeOnly || FreeOnlyGuard.allows(spec.provider, spec.id, freeIds)

        val rankedRotation = ModelCatalog.forTurn(rotation, needsVision, needsTools).map { it.spec }
        val candidates = ArrayList<ModelSpec>()
        primary?.let { candidates.add(it) }
        if (autoRotation && rankedRotation.isNotEmpty()) candidates.addAll(rankedRotation)
        candidates.addAll(fallbacks)
        FallbackPolicy.chain(
            primary = primary,
            fallbacks = fallbacks,
            availableProviders = availableProviders,
            providerDefaults = providerDefaults,
        ).forEach { candidates.add(it) }

        val ordered = LinkedHashSet<ModelSpec>()
        candidates.forEach { spec ->
            if (spec.id.isBlank()) return@forEach
            if (availableProviders.isNotEmpty() && spec.provider !in availableProviders) return@forEach
            if (!allowed(spec)) return@forEach
            ordered.add(spec)
        }
        var chain = ordered.toList()
        if (needsVision && rotation.isNotEmpty()) {
            val visionIds = rotation.filter { it.supportsVision }.map { it.id }.toSet()
            val visionOnly = chain.filter { it.provider != Provider.OPENROUTER || it.id in visionIds }
            if (visionOnly.isNotEmpty()) chain = visionOnly
        }
        val withoutCooling = chain.filterNot { isCooling(it.key) }
        // Everything cooling down: fall back to the full list rather than failing outright.
        return if (withoutCooling.isNotEmpty()) withoutCooling else chain
    }
}
