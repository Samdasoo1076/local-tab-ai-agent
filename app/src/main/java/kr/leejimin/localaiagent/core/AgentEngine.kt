package kr.leejimin.localaiagent.core

/** Settings the engine needs, decoupled from Android storage. */
data class AgentConfig(
    val primary: ModelSpec? = ModelSpec(Provider.OPENROUTER, "openrouter/free"),
    val fallbacks: List<ModelSpec> = listOf(
        ModelSpec(Provider.OPENROUTER, "meta-llama/llama-3.3-70b-instruct:free"),
        ModelSpec(Provider.OPENROUTER, "qwen/qwen3-235b-a22b:free"),
        ModelSpec(Provider.GROQ, "llama-3.3-70b-versatile"),
        ModelSpec(Provider.GROQ, "llama-3.1-8b-instant"),
    ),
    val credentials: LlmCredentials = LlmCredentials(),
    val systemPrompt: String = "",
    val callName: String = PromptBuilder.DEFAULT_CALL,
    val temperature: Double = OpenAi.DEFAULT_TEMPERATURE,
    val maxTokens: Int? = null,
    val topP: Double = 1.0,
    val maxSteps: Int = 6,
    val allowTools: Boolean = true,
    val stream: Boolean = true,
    val autoFallback: Boolean = true,
    val showThink: Boolean = true,
    val projectId: Long? = null,
    val freeOnly: Boolean = false,
    val rotation: List<FreeModel> = emptyList(),
    val autoRotation: Boolean = true,
) {
    fun chain(needsVision: Boolean = false, needsTools: Boolean = false): List<ModelSpec> = ModelChain.build(
        primary = primary,
        fallbacks = fallbacks,
        availableProviders = credentials.availableProviders(),
        providerDefaults = mapOf(
            Provider.OPENROUTER to ModelSpec(Provider.OPENROUTER, Presets.openRouter.first()),
            Provider.GROQ to ModelSpec(Provider.GROQ, Presets.groq.first()),
            Provider.GEMINI to ModelSpec(Provider.GEMINI, Presets.gemini.first()),
        ),
        freeOnly = freeOnly,
        rotation = rotation,
        autoRotation = autoRotation,
        needsVision = needsVision,
        needsTools = needsTools,
    ).let { full ->
        if (!autoFallback) full.filter { it.key == primary?.key } else full
    }


    fun hasAnyKey(): Boolean = credentials.availableProviders().isNotEmpty()
}

sealed class AgentEvent {
    data class Status(val text: String) : AgentEvent()
    data class Delta(val text: String) : AgentEvent()
    data class FallbackHop(val attempt: LlmCaller.Attempt) : AgentEvent()
    data class ToolStarted(val name: String, val arguments: String) : AgentEvent()
    data class ToolFinished(val invocation: ToolInvocation) : AgentEvent()
    data class Completed(val message: ChatMessage) : AgentEvent()
    data class Failed(val message: String) : AgentEvent()
}

data class AgentResult(
    val message: ChatMessage?,
    val history: List<ChatMessage>,
    val error: String? = null,
)

/**
 * Runs the multi-step tool loop: model answer -> tool calls -> tool results -> model answer, up to
 * [AgentConfig.maxSteps] hops. Tools may be requested natively (tool_calls) or, for weaker free
 * models, as JSON text, which [TextToolCalls] recovers.
 */
class AgentEngine(
    private val caller: LlmCaller,
    private val toolBox: ToolBox = EmptyToolBox,
    private val now: () -> Long = System::currentTimeMillis,
) {
    fun run(
        history: List<ChatMessage>,
        userMessage: ChatMessage,
        config: AgentConfig,
        memories: List<MemoryEntry> = emptyList(),
        nowText: String = "",
        project: Project? = null,
        skills: List<Skill> = emptyList(),
        onEvent: (AgentEvent) -> Unit = {},
    ): AgentResult {
        val needsVision = userMessage.attachments.any { it.isImage }
        val chain = config.chain(needsVision = needsVision, needsTools = config.allowTools)
        if (!config.hasAnyKey()) {
            val msg = "API 키가 없어요. 설정에서 OpenRouter 또는 Groq 키를 넣어 주세요."
            val assistant = ChatMessage(Role.ASSISTANT, msg, elapsedMs = 0, failed = true)
            onEvent(AgentEvent.Failed(msg))
            onEvent(AgentEvent.Completed(assistant))
            return AgentResult(assistant, history + assistant, msg)
        }
        val system = PromptBuilder.build(
            persona = config.systemPrompt.ifBlank { PromptBuilder.DEFAULT_PERSONA },
            callName = config.callName,
            memories = memories,
            toolNames = if (config.allowTools) toolBox.defs.map { it.name } else emptyList(),
            nowKst = nowText,
            project = project,
            skills = skills,
        )
        val working = ArrayList<ChatMessage>()
        working.add(ChatMessage(Role.SYSTEM, system))
        working.addAll(history.filter { it.role != Role.SYSTEM })
        working.add(userMessage)

        val toolsUsed = ArrayList<ToolInvocation>()
        val startedAt = now()
        var lastModel: String? = null
        var lastProvider: String? = null
        val streamBuffer = StringBuilder()
        var streamed = false

        fun stream(delta: String) {
            streamBuffer.append(delta)
            streamed = true
            onEvent(AgentEvent.Delta(delta))
        }

        var step = 0
        while (step < config.maxSteps.coerceIn(1, 12)) {
            step++
            onEvent(AgentEvent.Status(if (step == 1) "생각 중…" else "도구 결과 반영 중… (${step - 1}단계)"))
            val outcome = try {
                caller.call(
                    chain = chain,
                    messages = working,
                    tools = if (config.allowTools) toolBox.openAiTools() else emptyList(),
                    credentials = config.credentials,
                    temperature = config.temperature,
                    maxTokens = config.maxTokens,
                    topP = config.topP,
                    stream = config.stream,
                    onDelta = if (config.stream) ::stream else null,
                    onAttempt = { onEvent(AgentEvent.FallbackHop(it)) },
                )
            } catch (e: ProviderException) {
                val partial = streamBuffer.toString()
                val message = buildString {
                    append(e.message ?: "요청 실패")
                    if (e.kind == FailureKind.RATE_LIMIT) append("\n(무료 모델 사용량 한도일 수 있어요. 잠시 뒤 다시 시도하거나 설정에서 다른 키를 넣어 주세요.)")
                    if (needsVision && (e.kind == FailureKind.BAD_REQUEST || e.kind == FailureKind.UNKNOWN || e.kind == FailureKind.BAD_RESPONSE)) {
                        append("\n(이미지 첨부를 지원하지 않는 모델일 수 있어요. 설정 → 무료 모델 동기화 후 '비전' 표시가 있는 모델을 1순위로 두거나 자동 로테이션을 켜 보세요.)")
                    }
                }
                val assistant = ChatMessage(
                    role = Role.ASSISTANT,
                    content = if (partial.isBlank()) message else partial + "\n\n⚠️ " + message,
                    model = lastModel,
                    provider = lastProvider,
                    elapsedMs = now() - startedAt,
                    tools = toolsUsed,
                    failed = true,
                )
                onEvent(AgentEvent.Completed(assistant))
                return AgentResult(assistant, working + assistant, message)
            }

            lastModel = outcome.turn.model ?: outcome.spec.id
            lastProvider = outcome.spec.provider.displayName
            // Some providers echo no model name: keep the one we actually asked for.
            if (outcome.turn.model.isNullOrBlank()) lastModel = outcome.spec.id

            val text = if (streamed) streamBuffer.toString() else outcome.turn.content
            streamBuffer.setLength(0)
            streamed = false

            var calls = outcome.turn.toolCalls
            var content = text
            if (calls.isEmpty() && content.isNotBlank()) {
                val parsed = TextToolCalls.parse(content, toolBox.defs.map { it.name }.toSet())
                if (parsed.calls.isNotEmpty()) {
                    calls = parsed.calls
                    content = parsed.content
                }
            }

            if (calls.isEmpty() || !config.allowTools) {
                val assistant = ChatMessage(
                    role = Role.ASSISTANT,
                    content = finish(content, config.showThink),
                    model = lastModel,
                    provider = lastProvider,
                    elapsedMs = now() - startedAt,
                    tools = toolsUsed,
                )
                onEvent(AgentEvent.Completed(assistant))
                return AgentResult(assistant, working + assistant)
            }

            val assistantTurn = ChatMessage(
                role = Role.ASSISTANT,
                content = content,
                toolCalls = calls,
                model = lastModel,
                provider = lastProvider,
            )
            working.add(assistantTurn)

            for (call in calls) {
                onEvent(AgentEvent.ToolStarted(call.name, call.argumentsJson))
                val toolStart = now()
                val args = call.arguments()
                val output = try {
                    toolBox.execute(call.name, args)
                } catch (e: Exception) {
                    "도구 오류: " + (e.message ?: e.javaClass.simpleName)
                }
                val invocation = ToolInvocation(
                    id = call.id,
                    name = call.name,
                    argumentsJson = call.argumentsJson,
                    result = output,
                    ok = !output.startsWith("도구 오류"),
                    elapsedMs = now() - toolStart,
                )
                toolsUsed.add(invocation)
                onEvent(AgentEvent.ToolFinished(invocation))
                working.add(
                    ChatMessage(
                        role = Role.TOOL,
                        content = output.take(MAX_TOOL_RESULT),
                        toolCallId = call.id,
                        name = call.name,
                    ),
                )
            }
        }

        // Step budget exhausted: ask for a wrap-up without tools so the user still gets an answer.
        return try {
            val outcome = caller.call(
                chain = chain,
                messages = working + ChatMessage(
                    Role.SYSTEM,
                    "도구 호출 한도(최대 ${config.maxSteps}스텝)에 도달했다. 지금까지 확인한 내용으로 최종 답변을 작성해라.",
                ),
                tools = emptyList(),
                credentials = config.credentials,
                temperature = config.temperature,
                maxTokens = config.maxTokens,
                topP = config.topP,
                stream = config.stream,
                onDelta = if (config.stream) ::stream else null,
            )
            val assistant = ChatMessage(
                role = Role.ASSISTANT,
                content = finish(if (streamed) streamBuffer.toString() else outcome.turn.content, config.showThink),
                model = outcome.turn.model ?: outcome.spec.id,
                provider = outcome.spec.provider.displayName,
                elapsedMs = now() - startedAt,
                tools = toolsUsed,
            )
            onEvent(AgentEvent.Completed(assistant))
            AgentResult(assistant, working + assistant)
        } catch (e: ProviderException) {
            val assistant = ChatMessage(
                role = Role.ASSISTANT,
                content = "도구 단계를 마쳤지만 최종 답변을 만들지 못했어요: " + (e.message ?: "오류"),
                model = lastModel,
                provider = lastProvider,
                elapsedMs = now() - startedAt,
                tools = toolsUsed,
                failed = true,
            )
            onEvent(AgentEvent.Completed(assistant))
            AgentResult(assistant, working + assistant, e.message)
        }
    }

    private fun finish(text: String, showThink: Boolean): String {
        val raw = if (showThink) text else ThinkBlocks.strip(text)
        return raw.trim().ifBlank { "(빈 응답)" }
    }

    companion object {
        const val MAX_TOOL_RESULT = 6_000
    }
}
