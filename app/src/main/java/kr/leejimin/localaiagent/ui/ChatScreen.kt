package kr.leejimin.localaiagent.ui

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kr.leejimin.localaiagent.AgentApplication
import kr.leejimin.localaiagent.core.ChatMessage
import kr.leejimin.localaiagent.core.Role
import kr.leejimin.localaiagent.core.ToolInvocation
import kr.leejimin.localaiagent.platform.VoiceInput
import kr.leejimin.localaiagent.platform.WhisperRecorder

@Composable
fun ChatScreen(vm: AgentViewModel) {
    val ui = vm.ui
    var input by remember { mutableStateOf("") }
    var toolDetail by remember { mutableStateOf<ToolInvocation?>(null) }
    var recording by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val voice = remember { VoiceInput(context) }
    val whisper = remember { WhisperRecorder(context, AgentApplication.instance.prefs) }

    LaunchedEffect(ui.messages.size, ui.streamingText.length, ui.busy) {
        val count = listState.layoutInfo.totalItemsCount
        if (count > 0) listState.animateScrollToItem(count - 1)
    }

    fun startVoice() {
        if (ui.settings.stt == "groq") {
            runCatching { whisper.start() }
                .onSuccess { recording = true }
                .onFailure { vm.showToast(it.message ?: "녹음을 시작하지 못했어요") }
        } else {
            voice.start { text, error ->
                if (!text.isNullOrBlank()) input = (input + " " + text).trim()
                if (error != null) vm.showToast(error)
            }
        }
    }

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startVoice() else vm.showToast("마이크 권한을 허용해야 음성 입력을 쓸 수 있어요.")
    }

    fun toggleVoice() {
        if (ui.settings.stt == "groq" && recording) {
            recording = false
            scope.launch {
                val result = withContext(Dispatchers.IO) { runCatching { whisper.stopAndTranscribe() } }
                result.onSuccess { text -> input = (input + " " + text).trim() }
                    .onFailure { vm.showToast("Whisper 실패: " + (it.message ?: "오류")) }
            }
            return
        }
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (granted) startVoice() else micPermission.launch(Manifest.permission.RECORD_AUDIO)
    }

    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { vm.addAttachment(it) }
    }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { vm.addAttachment(it) }
    }

    Column(Modifier.fillMaxSize()) {
        if (!vm.hasKey()) {
            OnboardingBanner(onOpenSettings = { vm.go(Screen.SETTINGS) })
        }
        ui.activeProject?.let { project ->
            Surface(color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f)) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "📁 프로젝트: ${project.name} · ${project.folderLabel}" +
                            if (project.customInstructions.isNotBlank()) " · 지침 적용 중" else "",
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    TextButton(onClick = { vm.go(Screen.PROJECTS) }) { Text("관리", fontSize = 11.sp) }
                }
            }
        }
        ui.error?.let { message ->
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(0.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(message, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.weight(1f))
                    TextButton(onClick = { vm.dismissError() }) { Text("닫기", fontSize = 12.sp) }
                }
            }
        }
        ui.toast?.let { message ->
            Surface(color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(message, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = { vm.dismissToast() }) { Text("확인", fontSize = 11.sp) }
                }
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (ui.messages.isEmpty() && !ui.busy) {
                item { EmptyState(onPick = { input = it }) }
            }
            items(ui.messages.size) { index ->
                val message = ui.messages[index]
                if (message.role == Role.USER || message.role == Role.ASSISTANT) {
                    MessageBubble(
                        message = message,
                        onToolClick = { toolDetail = it },
                        speaking = ui.speaking,
                        onSpeak = { text -> if (ui.speaking) vm.stopSpeaking() else vm.speak(text) },
                    )
                }
            }
            if (ui.busy) {
                item {
                    AssistantShell {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                ui.statusText.ifBlank { "생각 중…" },
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (ui.streamingText.isNotBlank()) {
                            Spacer(Modifier.height(8.dp))
                            MarkdownText(ui.streamingText + " ▌", style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
        }

        ui.fallbackNote?.let {
            Text(
                it,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 2.dp),
            )
        }

        if (ui.attachments.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ui.attachments.forEachIndexed { index, attachment ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                (if (attachment.isImage) "🖼 " else "📄 ") + attachment.name,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 180.dp),
                            )
                            TextButton(onClick = { vm.removeAttachment(index) }) { Text("✕", fontSize = 11.sp) }
                        }
                    }
                }
            }
        }

        if (ui.queued.isNotEmpty()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "대기 ${ui.queued.size}",
                    fontSize = 10.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ui.queued.forEach { queued ->
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Row(
                            Modifier.padding(start = 10.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                queued.preview(),
                                fontSize = 11.sp,
                                maxLines = 1,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                            TextButton(
                                onClick = { vm.cancelQueued(queued.id) },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                            ) { Text("✕", fontSize = 11.sp) }
                        }
                    }
                }
            }
        }

        Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 3.dp) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                var attachOpen by remember { mutableStateOf(false) }
                Box {
                    TextButton(onClick = { attachOpen = true }, contentPadding = PaddingValues(4.dp)) {
                        Text("📎", fontSize = 20.sp)
                    }
                    DropdownMenu(expanded = attachOpen, onDismissRequest = { attachOpen = false }) {
                        DropdownMenuItem(text = { Text("사진 선택") }, onClick = {
                            attachOpen = false
                            pickImage.launch("image/*")
                        })
                        DropdownMenuItem(text = { Text("파일 선택") }, onClick = {
                            attachOpen = false
                            pickFile.launch("*/*")
                        })
                    }
                }
                TextButton(onClick = { toggleVoice() }, contentPadding = PaddingValues(4.dp)) {
                    Text(if (recording) "⏺" else "🎤", fontSize = 20.sp)
                }
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("메시지 입력 — 예: 웹에서 갤탭 S7 스펙 찾아서 정리해줘", fontSize = 14.sp) },
                    maxLines = 6,
                    shape = RoundedCornerShape(14.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = {
                        if (input.isNotBlank() || ui.attachments.isNotEmpty()) {
                            vm.send(input)
                            input = ""
                        }
                    }),
                )
                Spacer(Modifier.width(8.dp))
                if (ui.busy) {
                    OutlinedButton(
                        onClick = { vm.stopGeneration() },
                        shape = RoundedCornerShape(14.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        modifier = Modifier.height(52.dp),
                    ) { Text("■ 중단", fontSize = 12.sp) }
                }
                Button(
                    onClick = { vm.send(input); input = "" },
                    enabled = input.isNotBlank() || ui.attachments.isNotEmpty(),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.height(52.dp),
                ) { Text(if (ui.busy && ui.settings.sendWhileBusy == kr.leejimin.localaiagent.core.SendWhileBusy.QUEUE) "대기" else "전송") }
            }
        }
    }

    toolDetail?.let { invocation ->
        ToolDetailDialog(invocation) { toolDetail = null }
    }

    DisposableEffect(Unit) {
        onDispose {
            voice.stop()
            runCatching { whisper.cancel() }
        }
    }
}

@Composable
private fun OnboardingBanner(onOpenSettings: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.18f)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("먼저 API 키를 넣어 주세요", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Text(
                    "OpenRouter 키 하나면 바로 쓸 수 있어요. Groq 키를 넣으면 무료 한도에 걸릴 때 자동으로 넘어갑니다.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(10.dp))
            Button(onClick = onOpenSettings) { Text("설정 열기") }
        }
    }
}

@Composable
private fun EmptyState(onPick: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("✦", fontSize = 40.sp)
        Spacer(Modifier.height(10.dp))
        Text("무엇을 도와드릴까요?", fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(
            "이 태블릿 안에서 기억하고, 검색하고, 파일로 남기고, 알림을 예약합니다.",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(18.dp))
        val suggestions = listOf(
            "지금 기기 상태 알려줘",
            "내가 저장해둔 기억 보여줘",
            "웹에서 오늘 서울 날씨 검색해줘",
            "30분 뒤에 물 마시라고 알림 예약해줘",
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            suggestions.forEach { text ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.clickable { onPick(text) },
                ) {
                    Text(
                        text,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun AssistantShell(content: @Composable ColumnScope.() -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(18.dp, 18.dp, 18.dp, 6.dp),
            modifier = Modifier.widthIn(max = 760.dp),
        ) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), content = content)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageBubble(
    message: ChatMessage,
    onToolClick: (ToolInvocation) -> Unit,
    speaking: Boolean,
    onSpeak: (String) -> Unit,
) {
    val isUser = message.role == Role.USER
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            color = if (isUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
            contentColor = if (isUser) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
            shape = if (isUser) RoundedCornerShape(18.dp, 18.dp, 6.dp, 18.dp)
            else RoundedCornerShape(18.dp, 18.dp, 18.dp, 6.dp),
            modifier = Modifier
                .widthIn(max = if (isUser) 620.dp else 760.dp)
                .combinedClickable(
                    onClick = {},
                    onLongClick = {
                        clipboard.setText(AnnotatedString(message.content))
                        Toast.makeText(context, "메시지를 복사했어요", Toast.LENGTH_SHORT).show()
                    },
                ),
        ) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                if (message.attachments.isNotEmpty()) {
                    Text(
                        "📎 " + message.attachments.joinToString(", ") { it.name },
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                }
                if (isUser) {
                    Text(message.content, style = MaterialTheme.typography.bodyLarge)
                } else {
                    MarkdownText(message.content, style = MaterialTheme.typography.bodyLarge)
                }
                if (!isUser && (message.model != null || message.tools.isNotEmpty() || message.elapsedMs > 0)) {
                    Spacer(Modifier.height(9.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        message.model?.let { MetaPill(it, emphasized = true) }
                        message.provider?.let { MetaPill(it) }
                        if (message.elapsedMs > 0) {
                            MetaPill("%.1f초".format(message.elapsedMs / 1000.0))
                        }
                        if (message.tools.isNotEmpty()) {
                            ToolChips(message.tools, onToolClick)
                        }
                        if (!message.failed) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(20.dp),
                                modifier = Modifier.clickable { onSpeak(message.content) },
                            ) {
                                Text(
                                    if (speaking) "⏹ 정지" else "🔊 읽기",
                                    fontSize = 10.5.sp,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(20.dp),
                                modifier = Modifier.clickable {
                                    clipboard.setText(AnnotatedString(message.content))
                                    Toast.makeText(context, "메시지를 복사했어요", Toast.LENGTH_SHORT).show()
                                },
                            ) {
                                Text(
                                    "📋 복사",
                                    fontSize = 10.5.sp,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RowScope.ToolChips(tools: List<ToolInvocation>, onClick: (ToolInvocation) -> Unit) {
    tools.take(3).forEach { tool ->
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.clickable { onClick(tool) },
        ) {
            Text(
                "🛠 ${tool.name}",
                fontSize = 10.5.sp,
                color = if (tool.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    if (tools.size > 3) {
        MetaPill("+${tools.size - 3}")
    }
}

@Composable
private fun MetaPill(text: String, emphasized: Boolean = false) {
    Surface(
        color = if (emphasized) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
        else MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(20.dp),
    ) {
        Text(
            text,
            fontSize = 10.5.sp,
            color = if (emphasized) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ToolDetailDialog(tool: ToolInvocation, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("닫기") } },
        title = {
            Text(
                (if (tool.ok) "🛠 " else "⚠️ ") + tool.name,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
            )
        },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text("입력 (${tool.elapsedMs}ms)", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                ) {
                    Text(
                        tool.argumentsJson,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(8.dp).heightIn(max = 150.dp),
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text("출력", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                ) {
                    LazyColumn(Modifier.heightIn(max = 260.dp)) {
                        item {
                            Text(
                                tool.result,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(8.dp),
                            )
                        }
                    }
                }
            }
        },
    )
}
