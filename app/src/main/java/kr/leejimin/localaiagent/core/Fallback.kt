package kr.leejimin.localaiagent.core

/**
 * Decides which model runs next when a call fails.
 *
 * Policy:
 *  - Rate limit (429), 5xx, timeouts, network errors and exhausted quota fall over to the next
 *    model in the chain, including the next provider.
 *  - A 401/403 (bad key) or a quota error rules out that provider's remaining models for this
 *    request, so the chain jumps straight to the other provider.
 *  - A malformed request or a context-length error is not retried elsewhere: the same body would
 *    fail again.
 */
object FallbackPolicy {
    fun isRetryable(kind: FailureKind): Boolean = when (kind) {
        FailureKind.RATE_LIMIT,
        FailureKind.SERVER,
        FailureKind.TIMEOUT,
        FailureKind.NETWORK,
        FailureKind.QUOTA,
        FailureKind.UNKNOWN,
        FailureKind.BAD_RESPONSE -> true
        FailureKind.AUTH,
        FailureKind.BAD_REQUEST,
        FailureKind.CONTEXT -> false
    }

    /** True when the failure means the whole provider should be skipped for this request. */
    fun blocksProvider(kind: FailureKind): Boolean =
        kind == FailureKind.AUTH || kind == FailureKind.QUOTA

    /**
     * Builds the ordered candidate list: primary first, then the configured fallbacks, then a last
     * resort from any other configured provider that has a key.
     */
    fun chain(
        primary: ModelSpec?,
        fallbacks: List<ModelSpec>,
        availableProviders: Set<Provider>,
        providerDefaults: Map<Provider, ModelSpec> = emptyMap(),
    ): List<ModelSpec> {
        val ordered = ArrayList<ModelSpec>()
        fun add(spec: ModelSpec?) {
            if (spec == null) return
            if (spec.provider !in availableProviders) return
            if (spec.id.isBlank()) return
            if (ordered.any { it.key == spec.key }) return
            ordered.add(spec)
        }
        add(primary)
        fallbacks.forEach { add(it) }
        for (provider in Provider.entries) {
            if (provider !in availableProviders) continue
            if (ordered.none { it.provider == provider }) {
                add(providerDefaults[provider] ?: ModelSpec(provider, Presets.forProvider(provider).first()))
            }
        }
        return ordered
    }

    /** Picks the next candidate after [current] given a failure, skipping blocked providers. */
    fun next(
        chain: List<ModelSpec>,
        current: ModelSpec,
        kind: FailureKind,
        blockedProviders: Set<Provider> = emptySet(),
    ): ModelSpec? {
        val index = chain.indexOfFirst { it.key == current.key }
        val remaining = if (index < 0) chain else chain.drop(index + 1)
        return remaining.firstOrNull { it.provider !in blockedProviders }
    }

    /** Chooses the model that will answer the /v1 gateway request for a requested model name. */
    fun resolveRequestedModel(
        requested: String?,
        primary: ModelSpec?,
        availableProviders: Set<Provider>,
    ): ModelSpec? {
        val name = requested?.trim().orEmpty()
        if (name.isEmpty() || name == "auto" || name == "default" || name == "pickle") return primary
        // "openrouter/meta-llama/..." style prefixes map to a provider explicitly.
        for (provider in Provider.entries) {
            val prefix = provider.wireName + "/"
            if (name.startsWith(prefix, ignoreCase = true)) {
                val id = name.substring(prefix.length)
                if (id.isNotBlank() && provider in availableProviders) return ModelSpec(provider, id)
            }
        }
        Presets.all().firstOrNull { it.id == name && it.provider in availableProviders }?.let { return it }
        // An unknown id goes to the primary provider, which is what a single-provider proxy does.
        val target = primary?.provider ?: availableProviders.firstOrNull() ?: return null
        return ModelSpec(target, name)
    }
}
