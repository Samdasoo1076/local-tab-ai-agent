package kr.leejimin.localaiagent.ui

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kr.leejimin.localaiagent.core.Skill

@Composable
fun SkillsScreen(vm: AgentViewModel) {
    val skills = vm.ui.skills
    val context = LocalContext.current
    var editing by remember { mutableStateOf<Skill?>(null) }
    var creating by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<Skill?>(null) }

    val pickMarkdown = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
            val name = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
            }.getOrNull()?.substringBeforeLast('.') ?: "imported-skill"
            if (text.isBlank()) vm.showToast("빈 파일이에요.") else vm.importSkill(text, name)
        }.onFailure { vm.showToast("파일을 읽지 못했어요: " + (it.message ?: "오류")) }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("스킬", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "켜 둔 스킬의 이름과 설명만 시스템 프롬프트(<available_skills>)에 들어가고, 필요할 때 skill_read로 전체 지침을 읽습니다.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Button(onClick = { creating = true }) { Text("새 스킬") }
            }
            Spacer(Modifier.height(6.dp))
            OutlinedButton(onClick = { pickMarkdown.launch(arrayOf("text/*", "application/octet-stream")) }) {
                Text(".md 파일 불러오기")
            }
        }

        items(skills, key = { it.id }) { skill ->
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(skill.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Switch(checked = skill.enabled, onCheckedChange = { vm.toggleSkill(skill.id, it) })
                    }
                    Text(
                        skill.description.ifBlank { "(설명 없음)" },
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(onClick = { editing = skill }) { Text("편집", fontSize = 12.sp) }
                        TextButton(onClick = { deleteTarget = skill }) { Text("삭제", fontSize = 12.sp) }
                    }
                }
            }
        }
    }

    if (creating || editing != null) {
        val base = editing
        var name by remember(base, creating) { mutableStateOf(base?.name ?: "") }
        var description by remember(base, creating) { mutableStateOf(base?.description ?: "") }
        var instructions by remember(base, creating) { mutableStateOf(base?.instructions ?: "") }
        var enabled by remember(base, creating) { mutableStateOf(base?.enabled ?: true) }
        var error by remember(base, creating) { mutableStateOf<String?>(null) }

        AlertDialog(
            onDismissRequest = { creating = false; editing = null },
            title = { Text(if (base == null) "새 스킬" else "스킬 편집") },
            text = {
                Column(Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it; error = null },
                        label = { Text("이름 (예: code-reviewer)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = description,
                        onValueChange = { description = it },
                        label = { Text("한 줄 설명") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = instructions,
                        onValueChange = { instructions = it },
                        label = { Text("지침 (instructions)") },
                        minLines = 6,
                        maxLines = 14,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("활성화", fontSize = 12.sp, modifier = Modifier.weight(1f))
                        Switch(checked = enabled, onCheckedChange = { enabled = it })
                    }
                    error?.let { Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (name.isBlank() || instructions.isBlank()) {
                        error = "이름과 지침을 모두 입력해 주세요."
                    } else if (base == null) {
                        val created = vm.createSkill(name, description, instructions, enabled)
                        if (created == null) error = "스킬을 저장하지 못했어요 (이름 중복?)." else creating = false
                    } else {
                        vm.updateSkill(base.copy(name = name, description = description, instructions = instructions, enabled = enabled))
                        editing = null
                    }
                }) { Text("저장") }
            },
            dismissButton = { TextButton(onClick = { creating = false; editing = null }) { Text("취소") } },
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("스킬 삭제") },
            text = { Text("'${target.name}' 스킬을 지웁니다. 되돌릴 수 없습니다.") },
            confirmButton = {
                TextButton(onClick = {
                    vm.deleteSkill(target.id)
                    deleteTarget = null
                }) { Text("삭제") }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("취소") } },
        )
    }
}
