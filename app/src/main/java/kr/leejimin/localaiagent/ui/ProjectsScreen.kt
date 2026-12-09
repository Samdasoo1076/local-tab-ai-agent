package kr.leejimin.localaiagent.ui

import android.content.Intent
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kr.leejimin.localaiagent.core.Project
import kr.leejimin.localaiagent.core.ProjectRules

@Composable
fun ProjectsScreen(vm: AgentViewModel) {
    val projects = vm.ui.projects
    val context = LocalContext.current
    var editor by remember { mutableStateOf<Project?>(null) }
    var creating by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<Project?>(null) }
    var folder by remember { mutableStateOf("") }
    var folderPickForNew by remember { mutableStateOf(false) }

    val treePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            folder = uri.toString()
            if (folderPickForNew) vm.showToast("폴더 권한을 저장했어요. 이제 프로젝트를 저장하세요.")
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("프로젝트", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "프로젝트마다 지침과 소스 폴더를 갖습니다. 그 프로젝트의 대화에서는 지침이 자동으로 적용됩니다.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Button(onClick = {
                    folder = ""
                    creating = true
                }) { Text("새 프로젝트") }
            }
        }

        if (projects.isEmpty()) {
            item {
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "아직 프로젝트가 없습니다. '새 프로젝트'로 만들고 소스 폴더(SAF)를 연결하면 project_* 도구가 그 폴더를 직접 읽고 씁니다.",
                        fontSize = 12.sp,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            }
        }

        items(projects, key = { it.id }) { project ->
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(14.dp)) {
                    Text(project.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    if (project.description.isNotBlank()) {
                        Text(project.description, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text("📁 " + project.folderLabel, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (project.customInstructions.isNotBlank()) {
                        Text(
                            "지침: " + project.customInstructions.replace('\n', ' ').take(120),
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.secondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { vm.openProjectChat(project.id) }) { Text("이 프로젝트로 대화", fontSize = 12.sp) }
                        OutlinedButton(onClick = {
                            folder = project.sourceFolder
                            editor = project
                        }) { Text("편집", fontSize = 12.sp) }
                        TextButton(onClick = { deleteTarget = project }) { Text("삭제", fontSize = 12.sp) }
                    }
                }
            }
        }
    }

    if (creating || editor != null) {
        val base = editor
        var name by remember(base, creating) { mutableStateOf(base?.name ?: "") }
        var description by remember(base, creating) { mutableStateOf(base?.description ?: "") }
        var instructions by remember(base, creating) { mutableStateOf(base?.customInstructions ?: "") }
        var error by remember(base, creating) { mutableStateOf<String?>(null) }

        AlertDialog(
            onDismissRequest = { creating = false; editor = null },
            title = { Text(if (base == null) "새 프로젝트" else "프로젝트 편집") },
            text = {
                Column(Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it; error = null },
                        label = { Text("이름") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = description,
                        onValueChange = { description = it },
                        label = { Text("설명 (선택)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = instructions,
                        onValueChange = { instructions = it },
                        label = { Text("사용자 지정 지침 (Custom Instructions)") },
                        placeholder = { Text("예: 이 프로젝트는 PHP 8.2 백엔드다. 코드는 PSR-12를 따르고, 커밋 메시지는 한국어로 쓴다.") },
                        minLines = 4,
                        maxLines = 10,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(10.dp))
                    Text("소스 폴더", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (folder.isBlank()) "앱 기본 폴더 (filesDir/projects/project-<id>)" else folder,
                        fontSize = 10.5.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = { folderPickForNew = true; treePicker.launch(null) }) {
                            Text("폴더 선택", fontSize = 12.sp)
                        }
                        if (folder.isNotBlank()) {
                            TextButton(onClick = { folder = "" }) { Text("앱 기본", fontSize = 12.sp) }
                        }
                    }
                    ProjectRules.validate(name)?.let {
                        Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                    }
                    error?.let { Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val problem = ProjectRules.validate(name)
                    if (problem != null) {
                        error = problem
                    } else if (base == null) {
                        vm.createProject(name, description, instructions, folder)
                        creating = false
                    } else {
                        vm.updateProject(base.copy(description = description, customInstructions = instructions, sourceFolder = folder, name = name))
                        editor = null
                    }
                }) { Text("저장") }
            },
            dismissButton = { TextButton(onClick = { creating = false; editor = null }) { Text("취소") } },
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("'${target.name}' 삭제") },
            text = { Text("프로젝트만 지워지고 그 프로젝트의 대화 기록은 남습니다 (프로젝트 연결만 해제).") },
            confirmButton = {
                TextButton(onClick = {
                    vm.deleteProject(target.id)
                    deleteTarget = null
                }) { Text("삭제") }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("취소") } },
        )
    }
}
