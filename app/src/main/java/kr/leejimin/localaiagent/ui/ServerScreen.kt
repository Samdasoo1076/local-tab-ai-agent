package kr.leejimin.localaiagent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Green = Color(0xFF3DDC84)
private val Amber = Color(0xFFFFB020)

@Composable
fun ServerScreen(vm: AgentViewModel) {
    val ui = vm.ui
    val status = ui.bridge
    val clipboard = LocalClipboardManager.current
    var portText by remember { mutableStateOf(ui.settings.bridgePort.toString()) }
    var copied by remember { mutableStateOf<String?>(null) }

    fun copy(label: String, text: String) {
        clipboard.setText(AnnotatedString(text))
        copied = label
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("브리지 서버", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text(
            "태블릿을 같은 Wi-Fi 안의 AI 허브로 만듭니다. 폰 브라우저에서 대화하거나, OpenCode 같은 도구의 API 주소로 쓸 수 있습니다.",
            fontSize = 12.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Surface(color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(10.dp).clip(CircleShape).background(if (status.running) Green else MaterialTheme.colorScheme.outline),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (status.running) "실행 중 · 포트 ${status.port}" else "중지됨",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(
                        checked = status.running,
                        onCheckedChange = { vm.toggleBridge(it) },
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "요청 ${status.requests}건 · 주소 ${status.address.ifBlank { "-" }}",
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                status.lastError?.let {
                    Text("최근 오류: $it", fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = portText,
                        onValueChange = { value -> portText = value.filter { ch -> ch.isDigit() }.take(5) },
                        label = { Text("포트") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.width(120.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(onClick = {
                        val port = portText.toIntOrNull()?.coerceIn(1024, 65535) ?: 8765
                        vm.update { it.copy(bridgePort = port) }
                        portText = port.toString()
                        vm.restartBridge()
                    }) { Text("적용 후 재시작") }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { vm.refreshBridge() }) { Text("새로고침") }
                }
            }
        }

        AddressCard(
            title = "웹 채팅 (폰 브라우저)",
            value = status.webUrl,
            note = "같은 Wi-Fi에서 이 주소를 열면 태블릿과 같은 대화·기억을 씁니다.",
            copied = copied == "web",
            onCopy = { copy("web", status.webUrl) },
        )

        AddressCard(
            title = "OpenCode 연동용 Base URL",
            value = status.baseUrl,
            note = "OpenAI 호환. OpenCode·Cline 등에서 baseURL을 이 주소로, API 키는 아무 값(예: local)으로 두세요.",
            copied = copied == "api",
            onCopy = { copy("api", status.baseUrl) },
        )

        Surface(color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text("OpenCode 설정 예시", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Spacer(Modifier.height(8.dp))
                CodeBlock(
                    """
                    # 터미널
                    export OPENAI_BASE_URL="${status.baseUrl}"
                    export OPENAI_API_KEY="local"

                    # opencode.json (provider 설정)
                    {
                      "provider": "openai",
                      "options": { "baseURL": "${status.baseUrl}", "apiKey": "local" },
                      "model": "auto"
                    }
                    """.trimIndent(),
                )
                Spacer(Modifier.height(6.dp))
                TextButton(onClick = {
                    copy("code", "export OPENAI_BASE_URL=\"${status.baseUrl}\"\nexport OPENAI_API_KEY=\"local\"")
                }) { Text("환경변수 복사") }
                Text(
                    "model에는 auto(설정된 주력 모델), openrouter/free, groq/llama-3.3-70b-versatile 처럼 제공자 접두사를 붙인 ID를 쓸 수 있습니다.",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Surface(color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text("제공하는 엔드포인트", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Spacer(Modifier.height(8.dp))
                Endpoint("GET", "/v1/models", "사용 가능한 모델 목록 (auto 포함)")
                Endpoint("POST", "/v1/chat/completions", "OpenAI 호환 · stream:true SSE · tools/tool_calls 패스스루")
                Endpoint("POST", "/api/chat", "앱 에이전트(도구·기억 포함) 스트리밍")
                Endpoint("GET", "/api/status", "모델 체인·키 상태·도구 목록")
                Endpoint("GET", "/", "웹 채팅 UI")
            }
        }

        Surface(
            color = Amber.copy(alpha = 0.10f),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp)) {
                Text("⚠️ 로컬망 전용 · 인증 없음", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = Amber)
                Text(
                    "같은 공유기에 연결된 기기는 누구든 이 서버에 접속해 API 키로 요청을 보낼 수 있습니다. 신뢰할 수 있는 Wi-Fi에서만 켜고, 공용 네트워크(카페·학교·호텔)에서는 끄세요.",
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Surface(color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text("지금 설정된 모델 체인", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Spacer(Modifier.height(8.dp))
                val config = ui.settings
                val chain = buildList {
                    add("1순위 · ${config.primaryProvider.displayName} / ${config.primaryModel}")
                    config.fallbacks.forEachIndexed { i, spec ->
                        add("${i + 2}순위 · ${spec.provider.displayName} / ${spec.id}")
                    }
                }
                chain.forEach { line ->
                    Text(line, fontSize = 12.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(vertical = 2.dp))
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "폴백은 설정 화면에서 순서를 바꿀 수 있습니다. 다른 제공자에 키만 있으면 그 제공자의 기본 무료 모델도 마지막에 자동으로 붙습니다.",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun AddressCard(
    title: String,
    value: String,
    note: String,
    copied: Boolean,
    onCopy: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Spacer(Modifier.height(8.dp))
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        value,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onCopy) { Text(if (copied) "복사됨 ✓" else "복사", fontSize = 12.sp) }
                }
            }
            Text(note, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

@Composable
private fun CodeBlock(text: String) {
    Surface(
        color = Color(0xFF0B1017),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            color = Color(0xFFB9D3E8),
            modifier = Modifier.padding(12.dp),
        )
    }
}

@Composable
private fun Endpoint(method: String, path: String, description: String) {
    Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            method,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Bold,
            color = if (method == "GET") Green else MaterialTheme.colorScheme.primary,
            modifier = Modifier.width(40.dp),
        )
        Column {
            Text(path, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
            Text(description, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
