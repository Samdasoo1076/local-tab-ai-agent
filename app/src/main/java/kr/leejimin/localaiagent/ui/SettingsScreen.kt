package kr.leejimin.localaiagent.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kr.leejimin.localaiagent.core.DayUsage
import kr.leejimin.localaiagent.core.GenParams
import kr.leejimin.localaiagent.core.ModelSpec
import kr.leejimin.localaiagent.core.OpenRouterKeyInfo
import kr.leejimin.localaiagent.core.Presets
import kr.leejimin.localaiagent.core.Provider
import kr.leejimin.localaiagent.core.SendWhileBusy
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val toolLabels = linkedMapOf(
    "web_search" to "웹 검색 (DuckDuckGo)",
    "web_fetch" to "웹 페이지 본문 읽기",
    "note_write" to "노트 저장",
    "note_read" to "노트 읽기",
    "note_list" to "노트 목록",
    "memory_save" to "기억 저장",
    "memory_search" to "기억 검색",
    "memory_delete" to "기억 삭제",
    "schedule_reminder" to "알림 예약",
    "get_current_time" to "현재 시각",
    "get_device_status" to "기기 상태",
    "project_list_files" to "프로젝트 파일 목록",
    "project_read_file" to "프로젝트 파일 읽기",
    "project_write_file" to "프로젝트 파일 쓰기",
    "project_search_text" to "프로젝트 텍스트 검색",
    "skill_read" to "스킬 지침 읽기",
)

@Composable
fun SettingsScreen(vm: AgentViewModel) {
    val settings = vm.ui.settings
    val update = vm.ui.update
    val usage = vm.ui.usage
    val catalog = vm.ui.catalog
    var clearDialog by remember { mutableStateOf(false) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Text("설정", fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text(
                "입력하는 즉시 저장됩니다. 왼쪽 위에서 채팅으로 돌아가세요.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        item {
            SectionCard("API 키 & 사용량", "OpenRouter는 필수에 가깝고, Groq·Gemini는 무료 한도가 막힐 때 자동으로 넘어갈 보조 키입니다.") {
                KeyField(
                    label = "OpenRouter API 키",
                    value = settings.openRouterKey,
                    hint = "sk-or-v1-…  (openrouter.ai/keys)",
                    onChange = { value -> vm.update { it.copy(openRouterKey = value) } },
                )
                UsageCard(Provider.OPENROUTER, usage) { vm.refreshUsage(fetchServer = true) }
                Spacer(Modifier.height(10.dp))
                KeyField(
                    label = "Groq API 키",
                    value = settings.groqKey,
                    hint = "gsk_…  (console.groq.com/keys) · 선택",
                    onChange = { value -> vm.update { it.copy(groqKey = value) } },
                )
                UsageCard(Provider.GROQ, usage) { vm.refreshUsage(fetchServer = false) }
                Spacer(Modifier.height(10.dp))
                KeyField(
                    label = "Google Gemini API 키",
                    value = settings.geminiKey,
                    hint = "AIza…  (aistudio.google.com/apikey) · 선택",
                    onChange = { value -> vm.update { it.copy(geminiKey = value) } },
                )
                UsageCard(Provider.GEMINI, usage) { vm.refreshUsage(fetchServer = false) }
            }
        }

        item {
            SectionCard("주력 모델", "이 모델이 1순위로 답합니다. 실패하면 아래 폴백 순서대로 넘어갑니다.") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Provider.entries.forEach { provider ->
                        FilterChip(
                            selected = settings.primaryProvider == provider,
                            onClick = { vm.setPrimaryProvider(provider) },
                            label = { Text(provider.displayName, fontSize = 12.sp) },
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                ModelPicker(
                    provider = settings.primaryProvider,
                    model = settings.primaryModel,
                    onPick = { model -> vm.update { it.copy(primaryModel = model) } },
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = settings.primaryModel,
                    onValueChange = { value -> vm.update { it.copy(primaryModel = value.trim()) } },
                    label = { Text("모델 ID 직접 입력") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                )
                Text(
                    "무료 모델은 제공자 사정에 따라 목록이 바뀝니다. 404가 나면 openrouter/free 처럼 현재 무료 모델로 바꿔 주세요.",
                    fontSize = 10.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }

        item {
            SectionCard("무료 모델 로테이션", "무료 모델만 호출하고, 한도가 막힌 모델은 쿨다운으로 건너뜁니다.") {
                SwitchRow(
                    title = "무료 전용 모드",
                    subtitle = "OpenRouter 유료 모델 호출 차단 (:free 또는 단가 0만 허용)",
                    checked = settings.freeOnly,
                    onChange = { value -> vm.update { it.copy(freeOnly = value) } },
                )
                SwitchRow(
                    title = "무료 모델 자동 로테이션 (성능 우선)",
                    subtitle = "동기화한 무료 모델을 성능순으로 줄 세워 폴백",
                    checked = settings.autoRotation,
                    onChange = { value -> vm.update { it.copy(autoRotation = value) } },
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { vm.syncModels() }, enabled = !catalog.loading) {
                        Text(if (catalog.loading) "동기화 중…" else "무료 모델 동기화")
                    }
                    OutlinedButton(onClick = { vm.clearCooldowns() }) { Text("쿨다운 해제") }
                }
                catalog.note?.let { Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.secondary, modifier = Modifier.padding(top = 6.dp)) }
                catalog.error?.let { Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 6.dp)) }
                Text(
                    if (catalog.syncedAt > 0) "동기화: " + timeAgo(catalog.syncedAt) + " · 모델 " + catalog.models.size + "개" else "아직 동기화 전 — 버튼을 눌러 무료 모델 목록을 받아오세요.",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
                if (catalog.models.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    catalog.models.take(10).forEachIndexed { index, model ->
                        Text(
                            "${index + 1}. ${model.id}" + (if (model.supportsTools) " · 도구" else "") + (if (model.supportsVision) " · 비전" else "") + (if (model.parameterBillions > 0) " · ${model.parameterBillions.toInt()}B" else ""),
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                        )
                    }
                }
                if (catalog.cooldowns.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text("쿨다운", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                    catalog.cooldowns.take(8).forEach { (key, remaining) ->
                        Text("· $key (" + (remaining / 1000 / 60) + "분 남음)", fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }

        item {
            SectionCard("폴백 순서", "위에서부터 시도합니다. 429·5xx·타임아웃이면 다음 모델, 키 오류면 그 제공자는 건너뜁니다.") {
                settings.fallbacks.forEachIndexed { index, spec ->
                    FallbackRow(
                        index = index,
                        spec = spec,
                        onUp = { vm.moveFallback(index, -1) },
                        onDown = { vm.moveFallback(index, 1) },
                        onRemove = { vm.removeFallback(spec) },
                        canUp = index > 0,
                        canDown = index < settings.fallbacks.lastIndex,
                    )
                }
                if (settings.fallbacks.isEmpty()) {
                    Text("폴백이 없습니다. 주력 모델이 막히면 다른 제공자의 기본 모델로 자동 전환합니다.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(8.dp))
                AddFallbackMenu(existing = settings.fallbacks, onAdd = { vm.addFallback(it) })
            }
        }

        item {
            SectionCard("생성 파라미터", "모델 호출에 그대로 전달됩니다. 값은 범위 안으로 자동 보정돼 저장됩니다.") {
                Text("temperature %.1f".format(settings.gen.temperature), fontSize = 12.sp)
                Slider(
                    value = settings.gen.temperature.toFloat(),
                    onValueChange = { value -> vm.setGen { gen -> gen.copy(temperature = value.toDouble()) } },
                    valueRange = GenParams.TEMPERATURE_MIN.toFloat()..GenParams.TEMPERATURE_MAX.toFloat(),
                    steps = 19,
                )
                Text("max_tokens ${settings.gen.maxTokens}", fontSize = 12.sp)
                Slider(
                    value = settings.gen.maxTokens.toFloat(),
                    onValueChange = { value -> vm.setGen { gen -> gen.copy(maxTokens = (value / 256).toInt() * 256) } },
                    valueRange = GenParams.MAX_TOKENS_MIN.toFloat()..GenParams.MAX_TOKENS_MAX.toFloat(),
                    steps = 62,
                )
                Text("top_p %.2f".format(settings.gen.topP), fontSize = 12.sp)
                Slider(
                    value = settings.gen.topP.toFloat(),
                    onValueChange = { value -> vm.setGen { gen -> gen.copy(topP = value.toDouble()) } },
                    valueRange = GenParams.TOP_P_MIN.toFloat()..GenParams.TOP_P_MAX.toFloat(),
                    steps = 8,
                )
                Text("요청 타임아웃 ${settings.gen.timeoutSeconds}초", fontSize = 12.sp)
                Slider(
                    value = settings.gen.timeoutSeconds.toFloat(),
                    onValueChange = { value -> vm.setGen { gen -> gen.copy(timeoutSeconds = value.toInt()) } },
                    valueRange = GenParams.TIMEOUT_MIN.toFloat()..GenParams.TIMEOUT_MAX.toFloat(),
                    steps = 26,
                )
                SwitchRow(
                    title = "자동 폴백",
                    subtitle = "실패하면 다음 모델로 넘어갑니다 (끄면 주력 모델만 사용)",
                    checked = settings.gen.autoFallback,
                    onChange = { value -> vm.setGen { gen -> gen.copy(autoFallback = value) } },
                )
                SwitchRow(
                    title = "추론(<think>) 블록 표시",
                    subtitle = "끄면 생각 과정을 숨기고 최종 답만 보여줍니다",
                    checked = settings.gen.showThink,
                    onChange = { value -> vm.setGen { gen -> gen.copy(showThink = value) } },
                )
            }
        }

        item {
            SectionCard("도구", "필요 없는 도구는 꺼 두면 모델이 부를 수 없습니다.") {
                SwitchRow(
                    title = "도구 사용 (전체)",
                    subtitle = "끄면 모든 내장 도구를 쓰지 않습니다",
                    checked = settings.toolsEnabled,
                    onChange = { value -> vm.update { it.copy(toolsEnabled = value) } },
                )
                Spacer(Modifier.height(6.dp))
                toolLabels.forEach { (name, label) ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(label, fontSize = 12.5.sp, modifier = Modifier.weight(1f))
                        Switch(
                            checked = settings.toolsEnabled && name !in settings.disabledTools,
                            enabled = settings.toolsEnabled,
                            onCheckedChange = { value -> vm.toggleTool(name, value) },
                        )
                    }
                }
            }
        }

        item {
            SectionCard("음성", "마이크로 말하고, 답변을 소리로 듣습니다.") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = settings.stt == "android",
                        onClick = { vm.update { it.copy(stt = "android") } },
                        label = { Text("Android 음성 인식", fontSize = 12.sp) },
                    )
                    FilterChip(
                        selected = settings.stt == "groq",
                        onClick = { vm.update { it.copy(stt = "groq") } },
                        label = { Text("Groq Whisper", fontSize = 12.sp) },
                    )
                }
                Text(
                    "Groq Whisper는 whisper-large-v3-turbo로 녹음을 전사합니다 (Groq 키 필요).",
                    fontSize = 10.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Spacer(Modifier.height(6.dp))
                SwitchRow(
                    title = "답변 자동 음성 읽기",
                    subtitle = "새 답변이 오면 한국어 TTS로 읽어 줍니다",
                    checked = settings.autoSpeak,
                    onChange = { value -> vm.update { it.copy(autoSpeak = value) } },
                )
            }
        }

        item {
            SectionCard("성격 · 호칭", "시스템 프롬프트로 말투와 역할을 바꿉니다.") {
                OutlinedTextField(
                    value = settings.callName,
                    onValueChange = { value -> vm.update { it.copy(callName = value) } },
                    label = { Text("사용자 호칭") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = settings.systemPrompt,
                    onValueChange = { value -> vm.update { it.copy(systemPrompt = value) } },
                    label = { Text("시스템 프롬프트") },
                    placeholder = { Text("예: 너는 지민님의 태블릿 비서다. 짧고 실용적으로, 필요하면 도구를 써서 확인한다.") },
                    minLines = 3,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "비워 두면 기본 성격(짧고 실용적인 개인 비서)이 쓰입니다.",
                    fontSize = 10.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }

        item {
            SectionCard("에이전트 동작", null) {
                SwitchRow(
                    title = "실시간 스트리밍",
                    subtitle = "답변이 생성되는 대로 화면에 표시",
                    checked = settings.stream,
                    onChange = { value -> vm.update { it.copy(stream = value) } },
                )
                Spacer(Modifier.height(6.dp))
                Text("연속 도구 호출 최대 ${settings.maxSteps}스텝", fontSize = 12.sp)
                Slider(
                    value = settings.maxSteps.toFloat(),
                    onValueChange = { value -> vm.update { it.copy(maxSteps = value.toInt()) } },
                    valueRange = 1f..12f,
                    steps = 10,
                )
                Spacer(Modifier.height(10.dp))
                Text("생성 중 전송 동작", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "답변이 아직 만들어지는 중에 전송을 누르면 어떻게 할지 정합니다.",
                    fontSize = 10.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                SendModeRow(
                    title = "대기 후 전송 (기본)",
                    subtitle = "현재 답변이 끝나면 대기열의 메시지를 이어서 보냅니다.",
                    selected = settings.sendWhileBusy == SendWhileBusy.QUEUE,
                    onSelect = { vm.update { it.copy(sendWhileBusy = SendWhileBusy.QUEUE) } },
                )
                SendModeRow(
                    title = "즉시 중단 후 전송",
                    subtitle = "지금 답변을 중단(부분 응답은 유지)하고 새 메시지를 바로 보냅니다.",
                    selected = settings.sendWhileBusy == SendWhileBusy.INTERRUPT,
                    onSelect = { vm.update { it.copy(sendWhileBusy = SendWhileBusy.INTERRUPT) } },
                )
            }
        }

        item {
            SectionCard("기억 · 프로젝트 · 스킬", "직접 관리하는 화면으로 이동합니다.") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { vm.go(Screen.MEMORY) }) { Text("기억 관리") }
                    Button(onClick = { vm.go(Screen.PROJECTS) }) { Text("프로젝트") }
                    Button(onClick = { vm.go(Screen.SKILLS) }) { Text("스킬") }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { clearDialog = true }) { Text("저장된 기억 모두 삭제") }
            }
        }

        item {
            SectionCard("앱 정보 & 업데이트", "GitHub Releases에서 새 APK를 받아 바로 설치합니다.") {
                Text("현재 버전 v${update.currentVersion}", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = { vm.checkForUpdate(false) }, enabled = !update.checking) {
                        Text(if (update.checking) "확인 중…" else "업데이트 확인")
                    }
                    if (update.newer) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = RoundedCornerShape(20.dp),
                        ) {
                            Text(
                                "새 버전 ${update.latestVersion}",
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
                update.error?.let {
                    Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 6.dp))
                }
                update.installStatus?.let {
                    val ok = it.startsWith("설치 완료")
                    Text(
                        it,
                        fontSize = 11.sp,
                        color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                update.diagnostics?.let {
                    Text(
                        it,
                        fontSize = 9.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                if (update.newer) {
                    update.notes?.takeIf { it.isNotBlank() }?.let { notes ->
                        Spacer(Modifier.height(8.dp))
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(notes.take(1200), fontSize = 11.sp, modifier = Modifier.padding(10.dp))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    when {
                        update.missingApk -> Text("릴리스에 .apk 파일이 없어 앱에서 설치할 수 없어요.", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.error)
                        update.downloadedPath == null -> {
                            Button(onClick = { vm.downloadUpdate() }, enabled = !update.downloading) {
                                Text(if (update.downloading) "다운로드 중 ${update.progress}%" else "다운로드 및 설치")
                            }
                            if (update.downloading) {
                                Spacer(Modifier.height(6.dp))
                                LinearProgressIndicator(progress = update.progress / 100f, modifier = Modifier.fillMaxWidth())
                            }
                        }
                        else -> Button(onClick = { vm.installUpdate() }) { Text("설치 시작") }
                    }
                    if (update.needsInstallPermission) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "출처를 알 수 없는 앱 설치를 허용해야 설치가 진행됩니다. 설정에서 이 앱의 '알 수 없는 앱 설치'를 켜 주세요.",
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Spacer(Modifier.height(6.dp))
                        Button(onClick = { vm.openInstallPermission() }) { Text("설정 열기") }
                    }
                } else if (!update.checking && update.checkedAt > 0) {
                    Text("최신 버전입니다.", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.secondary, modifier = Modifier.padding(top = 6.dp))
                }
                Text(
                    "확인 주소: github.com/Samdasoo1076/local-tab-ai-agent/releases",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }

        item {
            SectionCard("브리지 서버", null) {
                Text(
                    "설정 → 브리지 서버 화면에서 켜고, 같은 Wi-Fi의 폰 브라우저나 OpenCode에서 접속합니다.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Button(onClick = { vm.go(Screen.SERVER) }) { Text("서버 화면 열기") }
            }
        }

        item { Spacer(Modifier.height(24.dp)) }
    }

    if (clearDialog) {
        AlertDialog(
            onDismissRequest = { clearDialog = false },
            title = { Text("기억을 모두 삭제할까요?") },
            text = { Text("memory_save로 저장한 장기 기억이 전부 지워집니다. 대화 기록은 그대로 남습니다.") },
            confirmButton = {
                TextButton(onClick = {
                    vm.clearAllMemories()
                    clearDialog = false
                }) { Text("삭제") }
            },
            dismissButton = { TextButton(onClick = { clearDialog = false }) { Text("취소") } },
        )
    }
}

@Composable
private fun UsageCard(provider: Provider, usage: UsageUi, onRefresh: () -> Unit) {
    val today = usage.today[provider] ?: DayUsage.ZERO
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
    ) {
        Column(Modifier.padding(10.dp)) {
            when (provider) {
                Provider.OPENROUTER -> {
                    usage.openRouter?.let { info -> OpenRouterSummary(info, usage.openRouterAt) }
                        ?: Text("서버 사용량: 아직 조회 전", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    Button(onClick = onRefresh, enabled = !usage.loading) {
                        Text(if (usage.loading) "조회 중…" else "사용량 조회", fontSize = 12.sp)
                    }
                }
                Provider.GROQ -> {
                    val rateLimit = usage.rateLimits[provider]
                    if (rateLimit == null) {
                        Text("마지막 응답 헤더: 아직 없음 (한 번 대화하면 채워집니다)", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        Text(
                            "마지막 헤더 (" + timeAgo(rateLimit.capturedAt) + " · HTTP ${rateLimit.status})",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            "요청 ${rateLimit.remainingRequests ?: "?"} / ${rateLimit.limitRequests ?: "?"} 남음 · " +
                                "토큰 ${formatCount(rateLimit.remainingTokens)} / ${formatCount(rateLimit.limitTokens)} 남음",
                            fontSize = 11.5.sp,
                        )
                        (rateLimit.resetRequests ?: rateLimit.retryAfter)?.let {
                            Text("리셋/재시도: $it", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(onClick = onRefresh) { Text("새로고침", fontSize = 12.sp) }
                }
                Provider.GEMINI -> OutlinedButton(onClick = onRefresh) { Text("새로고침", fontSize = 12.sp) }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "오늘 앱 집계: 요청 ${today.requests} (성공 ${today.successes} · 429 ${today.rateLimited} · 실패 ${today.failures})",
                fontSize = 11.5.sp,
            )
            Text(
                "토큰 ${formatCount(today.totalTokens.toInt())} (입력 ${formatCount(today.promptTokens.toInt())} / 출력 ${formatCount(today.completionTokens.toInt())})",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            usage.error?.let {
                Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

@Composable
private fun OpenRouterSummary(info: OpenRouterKeyInfo, fetchedAt: Long) {
    Text("서버 키 사용량 (" + if (fetchedAtLbl(fetchedAt).isBlank()) "조회" else fetchedAtLbl(fetchedAt) + ") ", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(
        "크레딧 사용 " + usd(info.usage) + " · 한도 " + (info.limit?.let { usd(it) } ?: "무제한") +
            " · 남음 " + (info.limitRemaining?.let { usd(it) } ?: "-"),
        fontSize = 11.5.sp,
    )
    info.usageDaily?.let { Text("오늘 서버 크레딧: " + usd(it), fontSize = 11.sp) }
    info.freeModelDaily?.let { daily ->
        Text(
            "무료 모델 요청 " + (daily.used?.toString() ?: "?") + " / " + (daily.limit?.toString() ?: "?") +
                " (남은 " + (daily.remaining?.toString() ?: "?") + ")",
            fontSize = 11.5.sp,
        )
    }
    Text(
        "무료 티어: " + when (info.isFreeTier) {
            true -> "예"
            false -> "아니오"
            null -> "-"
        },
        fontSize = 11.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    info.rateLimit?.let { rate ->
        Text("레이트리밋(구): " + (rate.requests?.toString() ?: "?") + "회 / " + (rate.interval ?: "?"), fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun usd(value: Double?): String = if (value == null) "-" else "$" + "%.3f".format(value)

private fun formatCount(value: Int?): String = when {
    value == null -> "?"
    value >= 1_000_000 -> "%.1fM".format(value / 1_000_000.0)
    value >= 1_000 -> "%.1fk".format(value / 1_000.0)
    else -> value.toString()
}

private fun fetchedAtLbl(epoch: Long): String = if (epoch <= 0) "" else timeAgo(epoch)

internal fun timeAgo(epoch: Long): String {
    if (epoch <= 0) return ""
    val seconds = (System.currentTimeMillis() - epoch) / 1000
    return when {
        seconds < 60 -> "방금"
        seconds < 3600 -> "${seconds / 60}분 전"
        seconds < 86_400 -> "${seconds / 3600}시간 전"
        else -> Instant.ofEpochMilli(epoch).atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
    }
}

@Composable
private fun SectionCard(title: String, subtitle: String?, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            subtitle?.let {
                Text(it, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 3.dp))
            }
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}

@Composable
private fun KeyField(label: String, value: String, hint: String, onChange: (String) -> Unit) {
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        placeholder = { Text(hint, fontSize = 12.sp) },
        singleLine = true,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        trailingIcon = {
            TextButton(onClick = { visible = !visible }) {
                Text(if (visible) "숨기기" else "보기", fontSize = 11.sp)
            }
        },
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
    )
}

@Composable
private fun ModelPicker(provider: Provider, model: String, onPick: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
            Text(
                model.ifBlank { "모델 선택" },
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.weight(1f),
            )
            Text("▾")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            Presets.forProvider(provider).forEach { preset ->
                DropdownMenuItem(
                    text = { Text(preset, fontSize = 12.sp, fontFamily = FontFamily.Monospace) },
                    onClick = {
                        onPick(preset)
                        expanded = false
                    },
                )
            }
        }
    }
}

@Composable
private fun FallbackRow(
    index: Int,
    spec: ModelSpec,
    onUp: () -> Unit,
    onDown: () -> Unit,
    onRemove: () -> Unit,
    canUp: Boolean,
    canDown: Boolean,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
    ) {
        Row(
            Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("${index + 1}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(20.dp))
            Column(Modifier.weight(1f)) {
                Text(spec.id, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                Text(spec.provider.displayName, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = onUp, enabled = canUp, contentPadding = PaddingValues(2.dp), modifier = Modifier.size(30.dp)) {
                Text("↑", fontSize = 15.sp)
            }
            TextButton(onClick = onDown, enabled = canDown, contentPadding = PaddingValues(2.dp), modifier = Modifier.size(30.dp)) {
                Text("↓", fontSize = 15.sp)
            }
            IconButton(onClick = onRemove, modifier = Modifier.size(30.dp)) {
                Icon(Icons.Default.Close, contentDescription = "제거", modifier = Modifier.size(15.dp))
            }
        }
    }
}

@Composable
private fun AddFallbackMenu(existing: List<ModelSpec>, onAdd: (ModelSpec) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }) { Text("+ 폴백 모델 추가") }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            Provider.entries.forEach { provider ->
                Presets.forProvider(provider).forEach { id ->
                    val spec = ModelSpec(provider, id)
                    if (existing.none { it.key == spec.key }) {
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text(id, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                                    Text(provider.displayName, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            },
                            onClick = {
                                onAdd(spec)
                                expanded = false
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 13.5.sp)
            Text(subtitle, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** Radio row for the "생성 중 전송 동작" setting. */
@Composable
private fun SendModeRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clickable(onClick = onSelect),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onSelect)
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 13.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
            Text(subtitle, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
