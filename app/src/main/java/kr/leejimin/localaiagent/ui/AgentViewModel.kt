package kr.leejimin.localaiagent.ui

import android.app.Application
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kr.leejimin.localaiagent.AgentApplication
import kr.leejimin.localaiagent.core.*
import kr.leejimin.localaiagent.data.Conversation
import kr.leejimin.localaiagent.platform.AttachmentLoader
import kr.leejimin.localaiagent.platform.InstallPermissionException
import kr.leejimin.localaiagent.server.Bridge
import kr.leejimin.localaiagent.server.BridgeStatus
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

data class SettingsUi(
    val openRouterKey: String = "",
    val groqKey: String = "",
    val geminiKey: String = "",
    val primaryProvider: Provider = Provider.OPENROUTER,
    val primaryModel: String = "",
    val fallbacks: List<ModelSpec> = emptyList(),
    val systemPrompt: String = "",
    val callName: String = PromptBuilder.DEFAULT_CALL,
    val gen: GenParams = GenParams(),
    val maxSteps: Int = 6,
    val toolsEnabled: Boolean = true,
    val disabledTools: Set<String> = emptySet(),
    val stream: Boolean = true,
    val bridgePort: Int = 8765,
    val bridgeEnabled: Boolean = false,
    val stt: String = "android",
    val autoSpeak: Boolean = false,
    val freeOnly: Boolean = true,
    val autoRotation: Boolean = true,
    val sendWhileBusy: SendWhileBusy = SendWhileBusy.QUEUE,
)

data class UpdateUi(
    val currentVersion: String = "",
    val latestVersion: String? = null,
    val newer: Boolean = false,
    val notes: String? = null,
    val pageUrl: String? = null,
    val checking: Boolean = false,
    val downloading: Boolean = false,
    val progress: Int = 0,
    val downloadedPath: String? = null,
    val error: String? = null,
    val missingApk: Boolean = false,
    val needsInstallPermission: Boolean = false,
    val checkedAt: Long = 0L,
    /** Last line from the installer (PackageInstaller status or intent failure). */
    val installStatus: String? = null,
    /** File size, sha256, APK/installed version for a failed install. */
    val diagnostics: String? = null,
    /** "PackageInstaller" or the intent fallback, shown after starting the install. */
    val installMethod: String? = null,
)

data class UsageUi(
    val loading: Boolean = false,
    val error: String? = null,
    val openRouter: OpenRouterKeyInfo? = null,
    val openRouterAt: Long = 0L,
    val today: Map<Provider, DayUsage> = emptyMap(),
    val rateLimits: Map<Provider, RateLimitInfo?> = emptyMap(),
)

data class CatalogUi(
    val loading: Boolean = false,
    val error: String? = null,
    val models: List<FreeModel> = emptyList(),
    val syncedAt: Long = 0L,
    val cooldowns: List<Pair<String, Long>> = emptyList(),
    val note: String? = null,
)

data class ChatUi(
    val conversations: List<Conversation> = emptyList(),
    val activeId: Long? = null,
    val messages: List<ChatMessage> = emptyList(),
    val streamingText: String = "",
    val busy: Boolean = false,
    val statusText: String = "",
    val fallbackNote: String? = null,
    val error: String? = null,
    val settings: SettingsUi = SettingsUi(),
    val bridge: BridgeStatus = BridgeStatus(),
    val screen: Screen = Screen.CHAT,
    val update: UpdateUi = UpdateUi(),
    val usage: UsageUi = UsageUi(),
    val catalog: CatalogUi = CatalogUi(),
    val projects: List<Project> = emptyList(),
    val activeProject: Project? = null,
    val memories: List<MemoryEntry> = emptyList(),
    val memoryQuery: String = "",
    val skills: List<Skill> = emptyList(),
    val attachments: List<Attachment> = emptyList(),
    /** Messages waiting for the current answer to finish. */
    val queued: List<QueuedMessage> = emptyList(),
    val speaking: Boolean = false,
    val toast: String? = null,
)

enum class Screen { CHAT, SETTINGS, SERVER, PROJECTS, MEMORY, SKILLS }

class AgentViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = AgentApplication.instance
    private val prefs = graph.prefs
    private val db = graph.db
    private val main = Handler(Looper.getMainLooper())
    private val streamRaw = StringBuilder()

    /** Messages typed while a response streams. */
    private val queue = MessageQueue()
    private var activeJob: Job? = null

    /** Bumped on stop/new send so late engine events from an old run are ignored. */
    private var generation = 0L

    var ui by mutableStateOf(ChatUi())
        private set

    init {
        refreshAll()
        viewModelScope.launch {
            Bridge.status.collect { status -> ui = ui.copy(bridge = status) }
        }
        viewModelScope.launch { checkForUpdate(silent = true) }
        syncInstallStatus()
        viewModelScope.launch {
            kr.leejimin.localaiagent.platform.InstallStatusStore.status.collect { status ->
                if (status != null) {
                    ui = ui.copy(
                        update = ui.update.copy(
                            installStatus = status.describe(),
                            needsInstallPermission = false,
                        ),
                    )
                }
            }
        }
    }

    /** Reads the last installer answer saved before the process may have been killed. */
    fun syncInstallStatus() {
        val context = getApplication<Application>()
        val saved = runCatching { kr.leejimin.localaiagent.platform.InstallStatusStore.read(context) }.getOrNull()
        ui = ui.copy(
            update = ui.update.copy(
                installStatus = saved?.describe(),
                diagnostics = graph.updates.lastDiagnostics(),
            ),
        )
    }

    fun refreshAll() {
        val conversations = db.conversations()
        val active = prefs.activeConversation.takeIf { id -> conversations.any { it.id == id } }
            ?: conversations.firstOrNull()?.id
        active?.let { prefs.activeConversation = it }
        val project = active?.let { id -> conversations.firstOrNull { it.id == id }?.projectId }?.let { graph.projects.get(it) }
        ui = ui.copy(
            conversations = conversations,
            activeId = active,
            messages = active?.let { db.messages(it) } ?: emptyList(),
            settings = readSettings(),
            bridge = Bridge.status.value,
            projects = graph.projects.list(),
            activeProject = project,
            memories = db.memories(300),
            skills = graph.skills.list(),
            update = ui.update.copy(currentVersion = graph.updates.currentVersion()),
            usage = readUsage(),
            catalog = readCatalog(),
        )
    }

    private fun readSettings(): SettingsUi {
        val allTools = graph.tools.allDefs.map { it.name }
        val disabled = prefs.disabledTools.filter { it in allTools }.toSet()
        return SettingsUi(
            openRouterKey = prefs.openRouterKey,
            groqKey = prefs.groqKey,
            geminiKey = prefs.geminiKey,
            primaryProvider = prefs.primaryProvider,
            primaryModel = prefs.primaryModel,
            fallbacks = prefs.fallbacks,
            systemPrompt = prefs.systemPrompt,
            callName = prefs.callName,
            gen = prefs.gen,
            maxSteps = prefs.maxSteps,
            toolsEnabled = prefs.toolsEnabled,
            disabledTools = disabled,
            stream = prefs.stream,
            bridgePort = prefs.bridgePort,
            bridgeEnabled = prefs.bridgeEnabled,
            stt = prefs.sttProvider,
            autoSpeak = prefs.autoSpeak,
            freeOnly = prefs.freeOnly,
            autoRotation = prefs.autoRotation,
            sendWhileBusy = prefs.sendWhileBusy,
        )
    }

    private fun readUsage(): UsageUi = UsageUi(
        loading = ui.usage.loading,
        error = ui.usage.error,
        openRouter = graph.usage.cachedOpenRouter()?.first,
        openRouterAt = graph.usage.cachedOpenRouter()?.second ?: 0L,
        today = graph.usage.todayAll(),
        rateLimits = Provider.entries.associateWith { graph.usage.rateLimit(it) },
    )

    private fun readCatalog(): CatalogUi {
        val models = graph.catalog.rankedAll()
        return CatalogUi(
            loading = ui.catalog.loading,
            error = ui.catalog.error,
            models = models,
            syncedAt = graph.catalog.cachedAt(),
            cooldowns = graph.cooldowns.snapshot(),
            note = ui.catalog.note,
        )
    }

    fun hasKey(): Boolean = prefs.credentials().availableProviders().isNotEmpty()

    fun go(screen: Screen) {
        ui = ui.copy(screen = screen, toast = null)
    }

    fun dismissError() {
        ui = ui.copy(error = null)
    }

    fun showToast(message: String) {
        ui = ui.copy(toast = message)
    }

    fun dismissToast() {
        ui = ui.copy(toast = null)
    }

    // ---------------------------------------------------------------- conversations

    fun newConversation(projectId: Long? = ui.activeProject?.id) {
        val created = db.createConversation("새 대화", projectId)
        prefs.activeConversation = created.id
        ui = ui.copy(
            conversations = db.conversations(),
            activeId = created.id,
            messages = emptyList(),
            streamingText = "",
            screen = Screen.CHAT,
            error = null,
            activeProject = graph.projects.get(projectId),
        )
    }

    fun selectConversation(id: Long) {
        prefs.activeConversation = id
        val projectId = db.conversations().firstOrNull { it.id == id }?.projectId
        ui = ui.copy(
            activeId = id,
            messages = db.messages(id),
            screen = Screen.CHAT,
            streamingText = "",
            activeProject = graph.projects.get(projectId),
        )
    }

    fun deleteConversation(id: Long) {
        db.deleteConversation(id)
        if (ui.activeId == id) prefs.activeConversation = -1
        refreshAll()
    }

    fun clearActive() {
        val id = ui.activeId ?: return
        db.clearMessages(id)
        ui = ui.copy(messages = emptyList(), streamingText = "")
    }

    fun assignProject(conversationId: Long, projectId: Long?) {
        db.setConversationProject(conversationId, projectId)
        refreshAll()
        ui = ui.copy(activeProject = graph.projects.get(projectId))
    }

    // ---------------------------------------------------------------- attachments

    fun addAttachment(uri: Uri) {
        val context = getApplication<Application>()
        viewModelScope.launch {
            val attachment = withContext(Dispatchers.IO) {
                runCatching {
                    if (AttachmentLoader.looksLikeImage(context, uri)) {
                        AttachmentLoader.loadImage(context, uri)
                    } else {
                        AttachmentLoader.loadTextFile(context, uri)
                    }
                }
            }
            attachment.onSuccess { loaded ->
                ui = ui.copy(attachments = ui.attachments + loaded)
            }.onFailure { error ->
                ui = ui.copy(error = "첨부 실패: " + (error.message ?: "파일을 읽지 못했어요"))
            }
        }
    }

    fun removeAttachment(index: Int) {
        if (index in ui.attachments.indices) {
            ui = ui.copy(attachments = ui.attachments.filterIndexed { i, _ -> i != index })
        }
    }

    fun clearAttachments() {
        ui = ui.copy(attachments = emptyList())
    }

    // ---------------------------------------------------------------- chat

    /**
     * Sends a message. While a response is streaming this respects the user's setting:
     * [SendWhileBusy.QUEUE] (default) keeps the text in the queue and sends it when the current
     * answer ends; [SendWhileBusy.INTERRUPT] stops the running answer first.
     */
    fun send(text: String) {
        val trimmed = text.trim()
        val pending = ui.attachments
        if (trimmed.isEmpty() && pending.isEmpty()) return
        if (!hasKey()) {
            ui = ui.copy(error = "API 키가 없어요. 설정에서 OpenRouter 또는 Groq 키를 넣어 주세요.", screen = Screen.SETTINGS)
            return
        }
        if (ui.busy) {
            when (ui.settings.sendWhileBusy) {
                SendWhileBusy.INTERRUPT -> {
                    stopInternal()
                    startSend(trimmed, pending)
                }
                SendWhileBusy.QUEUE -> {
                    val queued = queue.enqueue(trimmed, pending)
                    if (queued != null) {
                        ui = ui.copy(
                            queued = queue.items(),
                            attachments = emptyList(),
                            toast = "생성 중 — 대기열에 #{${queued.id}}번으로 넣었어요. 지금 답변이 끝나면 이어서 보냅니다.",
                        )
                    }
                }
            }
            return
        }
        startSend(trimmed, pending)
    }

    /** Removes one queued message without sending it. */
    fun cancelQueued(id: Long) {
        if (queue.cancel(id)) ui = ui.copy(queued = queue.items())
    }

    fun clearQueued() {
        queue.clear()
        ui = ui.copy(queued = queue.items())
    }

    /** Stops the running answer. The partial text is kept as an assistant message so nothing the model
     * already wrote is lost; a queued message then starts automatically. */
    fun stopGeneration() {
        stopInternal()
        if (!queue.isEmpty) drainQueue()
    }

    private fun stopInternal() {
        if (!ui.busy) return
        generation++
        activeJob?.cancel()
        activeJob = null
        val partial = ui.streamingText.trim()
        val conversationId = ui.activeId
        if (partial.isNotEmpty() && conversationId != null) {
            val kept = ChatMessage(role = Role.ASSISTANT, content = partial)
            db.appendMessage(conversationId, kept)
            ui = ui.copy(messages = ui.messages + kept)
        }
        ui = ui.copy(busy = false, streamingText = "", statusText = "")
    }

    /** Pops the next queued message, if any, and sends it now. */
    private fun drainQueue() {
        if (ui.busy) return
        val next = queue.poll() ?: return
        ui = ui.copy(queued = queue.items())
        startSend(next.text, next.attachments)
    }

    private fun startSend(trimmed: String, pendingAttachments: List<Attachment>) {
        var conversationId = ui.activeId
        if (conversationId == null) {
            val created = db.createConversation(titleFor(trimmed.ifBlank { "첨부 파일" }), ui.activeProject?.id)
            conversationId = created.id
            prefs.activeConversation = created.id
            ui = ui.copy(activeId = created.id, conversations = db.conversations())
        } else if (ui.messages.isEmpty()) {
            db.renameConversation(conversationId, titleFor(trimmed.ifBlank { "첨부 파일" }))
        }
        val attachments = pendingAttachments
        val userMessage = ChatMessage(
            role = Role.USER,
            content = trimmed,
            attachments = attachments,
        )
        db.appendMessage(conversationId, userMessage)
        val history = ui.messages
        val activeId = conversationId
        val project = ui.activeProject

        ui = ui.copy(
            messages = ui.messages + userMessage,
            conversations = db.conversations(),
            busy = true,
            streamingText = "",
            statusText = "생각 중…",
            fallbackNote = null,
            error = null,
            attachments = emptyList(),
        )

        val config = prefs.toAgentConfig().copy(rotation = graph.catalog.rotationForPrompt())
        val memories = db.memories(100)
        val nowText = LocalDateTime.now().format(
            DateTimeFormatter.ofPattern("yyyy-MM-dd (E) HH:mm", Locale.KOREA),
        )
        val skills = graph.skills.list()
        graph.tools.activeProject = project
        streamRaw.setLength(0)

        val myGeneration = ++generation
        activeJob = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    graph.engine.run(
                        history = history,
                        userMessage = userMessage,
                        config = config,
                        memories = memories,
                        nowText = nowText,
                        project = project,
                        skills = skills,
                    ) { event -> main.post { if (myGeneration == generation) onEngineEvent(event, activeId) } }
                }
                graph.tools.activeProject = null
                result.message?.let { message ->
                    db.appendMessage(activeId, message)
                    ui = ui.copy(
                        messages = if (ui.activeId == activeId) ui.messages + message else ui.messages,
                        conversations = db.conversations(),
                        streamingText = "",
                        busy = false,
                        statusText = "",
                    )
                    if (prefs.autoSpeak && !message.failed) {
                        graph.speaker.speak(message.content)
                    }
                } ?: run {
                    ui = ui.copy(busy = false, streamingText = "", statusText = "")
                }
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                // Stopped by the user — the partial answer was kept in stopInternal().
            } catch (error: Throwable) {
                // Never leave the chat stuck in "busy" if the engine itself fails.
                ui = ui.copy(
                    busy = false,
                    streamingText = "",
                    statusText = "",
                    error = "응답 실패: " + (error.message ?: error.javaClass.simpleName),
                )
            } finally {
                graph.tools.activeProject = null
                if (myGeneration == generation) {
                    activeJob = null
                    if (!ui.busy) drainQueue()
                }
            }
        }
    }

    private fun onEngineEvent(event: AgentEvent, conversationId: Long) {
        when (event) {
            is AgentEvent.Delta -> {
                streamRaw.append(event.text)
                val shown = if (ui.settings.gen.showThink) streamRaw.toString() else ThinkBlocks.strip(streamRaw.toString())
                ui = ui.copy(streamingText = shown, statusText = "작성 중…")
            }
            is AgentEvent.Status -> ui = ui.copy(statusText = event.text)
            is AgentEvent.ToolStarted -> ui = ui.copy(statusText = "도구 실행: ${event.name}")
            is AgentEvent.ToolFinished -> ui = ui.copy(
                statusText = "도구 완료: ${event.invocation.name} (${event.invocation.elapsedMs}ms)",
            )
            is AgentEvent.FallbackHop -> ui = ui.copy(
                fallbackNote = "${event.attempt.spec.provider.displayName}/${event.attempt.spec.id} 실패 → 다음 모델로 전환",
            )
            is AgentEvent.Failed -> ui = ui.copy(error = event.message)
            is AgentEvent.Completed -> Unit
        }
    }

    private fun titleFor(text: String): String =
        text.replace('\n', ' ').trim().take(24).ifBlank { "새 대화" }

    // ---------------------------------------------------------------- speech

    fun speak(text: String) {
        graph.speaker.speak(text)
        ui = ui.copy(speaking = true)
    }

    fun stopSpeaking() {
        graph.speaker.stop()
        ui = ui.copy(speaking = false)
    }

    // ---------------------------------------------------------------- settings

    fun update(block: (SettingsUi) -> SettingsUi) {
        val next = block(ui.settings)
        ui = ui.copy(settings = next)
        prefs.openRouterKey = next.openRouterKey
        prefs.groqKey = next.groqKey
        prefs.geminiKey = next.geminiKey
        prefs.primaryProvider = next.primaryProvider
        prefs.primaryModel = next.primaryModel
        prefs.fallbacks = next.fallbacks
        prefs.systemPrompt = next.systemPrompt
        prefs.callName = next.callName
        prefs.gen = next.gen
        prefs.maxSteps = next.maxSteps
        prefs.toolsEnabled = next.toolsEnabled
        prefs.disabledTools = next.disabledTools
        prefs.stream = next.stream
        prefs.bridgePort = next.bridgePort
        prefs.sttProvider = next.stt
        prefs.autoSpeak = next.autoSpeak
        prefs.freeOnly = next.freeOnly
        prefs.autoRotation = next.autoRotation
        prefs.sendWhileBusy = next.sendWhileBusy
        if (next.bridgeEnabled != prefs.bridgeEnabled) prefs.bridgeEnabled = next.bridgeEnabled
    }

    fun setGen(block: (GenParams) -> GenParams) = update { it.copy(gen = block(it.gen).sanitized()) }

    fun toggleTool(name: String, enabled: Boolean) {
        update {
            it.copy(disabledTools = if (enabled) it.disabledTools - name else it.disabledTools + name)
        }
    }

    fun setPrimaryProvider(provider: Provider) {
        update {
            it.copy(
                primaryProvider = provider,
                primaryModel = Presets.forProvider(provider).first(),
                fallbacks = it.fallbacks.filterNot { f -> f.provider == provider && f.id == Presets.forProvider(provider).first() },
            )
        }
    }

    fun addFallback(spec: ModelSpec) {
        update { if (it.fallbacks.any { f -> f.key == spec.key }) it else it.copy(fallbacks = it.fallbacks + spec) }
    }

    fun removeFallback(spec: ModelSpec) {
        update { it.copy(fallbacks = it.fallbacks.filterNot { f -> f.key == spec.key }) }
    }

    fun moveFallback(index: Int, delta: Int) {
        update {
            val list = it.fallbacks.toMutableList()
            val target = index + delta
            if (index in list.indices && target in list.indices) {
                val item = list.removeAt(index)
                list.add(target, item)
            }
            it.copy(fallbacks = list)
        }
    }

    // ---------------------------------------------------------------- usage

    fun refreshUsage(fetchServer: Boolean = false) {
        ui = ui.copy(usage = readUsage().copy(loading = fetchServer, error = null))
        if (!fetchServer || prefs.openRouterKey.isBlank()) {
            ui = ui.copy(usage = readUsage())
            return
        }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { graph.usage.fetchOpenRouterKeyInfo() } }
            val local = readUsage()
            ui = ui.copy(
                usage = result.fold(
                    onSuccess = { local.copy(loading = false, openRouter = it, openRouterAt = System.currentTimeMillis(), error = null) },
                    onFailure = { local.copy(loading = false, error = "OpenRouter 사용량: " + (it.message ?: "조회 실패")) },
                ),
            )
        }
    }

    // ---------------------------------------------------------------- catalog / rotation

    fun syncModels() {
        ui = ui.copy(catalog = readCatalog().copy(loading = true, error = null, note = null))
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { graph.catalog.sync() } }
            val base = readCatalog()
            ui = ui.copy(
                catalog = result.fold(
                    onSuccess = { sync ->
                        base.copy(
                            loading = false,
                            error = null,
                            note = "무료 모델 ${sync.freeModels}개 · Groq ${sync.groqModels}개 동기화" +
                                (sync.groqError?.let { " (" + it + ")" } ?: ""),
                        )
                    },
                    onFailure = { base.copy(loading = false, error = "모델 동기화 실패: " + (it.message ?: "오류")) },
                ),
            )
        }
    }

    fun clearCooldowns() {
        graph.cooldowns.clear()
        ui = ui.copy(catalog = readCatalog().copy(cooldowns = emptyList(), note = "쿨다운을 모두 해제했어요."))
    }

    // ---------------------------------------------------------------- update

    fun checkForUpdate(silent: Boolean = false) {
        if (ui.update.checking) return
        ui = ui.copy(update = ui.update.copy(checking = true, error = null, currentVersion = graph.updates.currentVersion()))
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { graph.updates.checkLatest() } }
            result.onSuccess { info ->
                ui = ui.copy(
                    update = UpdateUi(
                        currentVersion = info.currentVersion,
                        latestVersion = info.latestVersion,
                        newer = info.newer,
                        notes = info.notes,
                        pageUrl = info.pageUrl,
                        checking = false,
                        missingApk = info.missingApk,
                        checkedAt = info.checkedAt,
                    ),
                )
            }.onFailure { error ->
                ui = ui.copy(
                    update = ui.update.copy(
                        checking = false,
                        error = if (silent) null else "업데이트 확인 실패: " + (error.message ?: "네트워크 오류"),
                    ),
                )
            }
        }
    }

    fun downloadUpdate() {
        if (ui.update.downloading) return
        if (ui.update.latestVersion == null) return
        // Re-check first so a release replaced between "확인" and "다운로드" is not installed stale.
        ui = ui.copy(update = ui.update.copy(downloading = true, progress = 0, error = null))
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val fresh = graph.updates.checkLatest()
                    val file = graph.updates.downloadApk(fresh.copy(apkUrl = fresh.apkUrl, apkName = fresh.apkName, apkSize = fresh.apkSize)) { percent ->
                        main.post { ui = ui.copy(update = ui.update.copy(progress = percent)) }
                    }
                    file
                }
            }
            result.onSuccess { file ->
                ui = ui.copy(
                    update = ui.update.copy(
                        downloading = false,
                        progress = 100,
                        downloadedPath = file.absolutePath,
                        needsInstallPermission = !graph.updates.canInstallPackages(),
                        diagnostics = graph.updates.describeApk(file),
                        installStatus = null,
                        error = null,
                    ),
                )
            }.onFailure { error ->
                ui = ui.copy(
                    update = ui.update.copy(downloading = false, error = "다운로드 실패: " + (error.message ?: "오류")),
                )
            }
        }
    }

    fun installUpdate() {
        val path = ui.update.downloadedPath ?: return
        try {
            val start = graph.updates.install(java.io.File(path))
            ui = ui.copy(
                update = ui.update.copy(
                    needsInstallPermission = false,
                    error = null,
                    installMethod = start.method,
                    diagnostics = graph.updates.describeApk(java.io.File(path)) + " · " + start.detail,
                    installStatus = "설치를 시작했어요 (${start.method}). 설치 화면에서 확인해 주세요.",
                ),
            )
        } catch (e: InstallPermissionException) {
            ui = ui.copy(update = ui.update.copy(needsInstallPermission = true, error = "설정에서 이 앱의 '알 수 없는 앱 설치'를 허용해 주세요."))
        } catch (e: Exception) {
            ui = ui.copy(
                update = ui.update.copy(
                    error = e.message ?: "설치를 시작하지 못했어요",
                    diagnostics = runCatching { graph.updates.describeApk(java.io.File(path)) }.getOrNull(),
                ),
            )
        }
    }

    fun openInstallPermission() {
        val context = getApplication<Application>()
        runCatching { context.startActivity(graph.updates.unknownSourcesIntent()) }
            .onFailure { ui = ui.copy(update = ui.update.copy(error = "설정 화면을 열지 못했어요")) }
    }

    // ---------------------------------------------------------------- projects

    fun createProject(name: String, description: String, instructions: String, folder: String): Project? =
        runCatching { graph.projects.create(name, description, instructions, folder) }
            .onSuccess { project ->
                ui = ui.copy(projects = graph.projects.list())
                showToast("프로젝트 '${project.name}'을 만들었어요.")
            }
            .onFailure { ui = ui.copy(error = it.message ?: "프로젝트를 만들지 못했어요") }
            .getOrNull()

    fun updateProject(project: Project): Project? =
        runCatching { graph.projects.update(project) }
            .onSuccess { ui = ui.copy(projects = graph.projects.list(), activeProject = it) }
            .onFailure { ui = ui.copy(error = it.message ?: "프로젝트를 저장하지 못했어요") }
            .getOrNull()

    fun deleteProject(id: Long) {
        graph.projects.delete(id)
        refreshAll()
        showToast("프로젝트를 삭제했어요.")
    }

    fun openProjectChat(projectId: Long) {
        newConversation(projectId)
        ui = ui.copy(activeProject = graph.projects.get(projectId), screen = Screen.CHAT)
    }

    // ---------------------------------------------------------------- memories

    fun reloadMemories(query: String = ui.memoryQuery) {
        ui = ui.copy(memories = if (query.isBlank()) db.memories(300) else db.searchMemories(query, 300), memoryQuery = query)
    }

    fun saveMemory(key: String, category: String, content: String, enabled: Boolean) {
        if (key.isBlank() || content.isBlank()) {
            ui = ui.copy(error = "제목(key)과 내용을 모두 입력해 주세요.")
            return
        }
        db.saveMemory(key.trim(), content.trim(), category.ifBlank { "memo" }, enabled)
        reloadMemories()
        showToast("기억을 저장했어요: $key")
    }

    fun toggleMemory(key: String, enabled: Boolean) {
        db.setMemoryEnabled(key, enabled)
        reloadMemories()
    }

    fun deleteMemory(key: String) {
        db.deleteMemory(key)
        reloadMemories()
        showToast("기억을 삭제했어요: $key")
    }

    // ---------------------------------------------------------------- skills

    fun createSkill(name: String, description: String, instructions: String, enabled: Boolean): Skill? =
        runCatching { graph.skills.create(name, description, instructions, enabled) }
            .onSuccess { ui = ui.copy(skills = graph.skills.list()) }
            .onFailure { ui = ui.copy(error = it.message ?: "스킬을 만들지 못했어요") }
            .getOrNull()

    fun updateSkill(skill: Skill): Skill? =
        runCatching { graph.skills.update(skill) }
            .onSuccess { ui = ui.copy(skills = graph.skills.list()) }
            .onFailure { ui = ui.copy(error = it.message ?: "스킬을 저장하지 못했어요") }
            .getOrNull()

    fun toggleSkill(id: Long, enabled: Boolean) {
        graph.skills.toggle(id, enabled)
        ui = ui.copy(skills = graph.skills.list())
    }

    fun deleteSkill(id: Long) {
        graph.skills.delete(id)
        ui = ui.copy(skills = graph.skills.list())
        showToast("스킬을 삭제했어요.")
    }

    fun importSkill(markdown: String, fallbackName: String): Skill? {
        val parsed = SkillMarkdown.parse(markdown, fallbackName)
        return createSkill(parsed.name, parsed.description, parsed.instructions, true)?.also {
            showToast("스킬 '${it.name}'을 가져왔어요.")
        }
    }

    // ---------------------------------------------------------------- bridge

    fun toggleBridge(enabled: Boolean) {
        val context = getApplication<Application>()
        if (enabled) {
            prefs.bridgeEnabled = true
            Bridge.start(context)
        } else {
            prefs.bridgeEnabled = false
            Bridge.stop(context)
        }
        ui = ui.copy(settings = ui.settings.copy(bridgeEnabled = enabled))
    }

    fun restartBridge() {
        val context = getApplication<Application>()
        Bridge.stop(context)
        main.postDelayed({ Bridge.start(context) }, 400)
    }

    fun refreshBridge() {
        Bridge.refreshStatus()
        ui = ui.copy(bridge = Bridge.status.value)
    }

    fun clearAllMemories() {
        db.memories(1000).forEach { db.deleteMemory(it.key) }
        reloadMemories()
    }
}
