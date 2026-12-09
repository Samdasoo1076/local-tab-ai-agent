package kr.leejimin.localaiagent.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kr.leejimin.localaiagent.core.MemoryEntry

private val categories = listOf("profile", "taste", "schedule", "car", "project", "memo")

@Composable
fun MemoryScreen(vm: AgentViewModel) {
    val memories = vm.ui.memories
    var query by remember { mutableStateOf(vm.ui.memoryQuery) }
    var editing by remember { mutableStateOf<MemoryEntry?>(null) }
    var creating by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<MemoryEntry?>(null) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("기억", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "에이전트가 저장한 기억을 직접 보고 고칩니다. 끈 기억은 시스템 프롬프트에 들어가지 않습니다.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Button(onClick = { creating = true }) { Text("새 기억") }
            }
        }
        item {
            OutlinedTextField(
                value = query,
                onValueChange = {
                    query = it
                    vm.reloadMemories(it)
                },
                label = { Text("검색 (제목·내용·분류)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Text("총 ${memories.size}건", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        if (memories.isEmpty()) {
            item {
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "저장된 기억이 없습니다. '새 기억'으로 직접 추가하거나, 채팅에서 기억해 달라고 하면 에이전트가 memory_save로 저장합니다.",
                        fontSize = 12.sp,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            }
        }

        items(memories, key = { it.key }) { memory ->
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(memory.key, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(20.dp)) {
                            Text(memory.category, fontSize = 10.sp, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
                        }
                        Spacer(Modifier.width(6.dp))
                        Switch(
                            checked = memory.enabled,
                            onCheckedChange = { vm.toggleMemory(memory.key, it) },
                        )
                    }
                    Text(
                        memory.content,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(onClick = { editing = memory }) { Text("편집", fontSize = 12.sp) }
                        TextButton(onClick = { deleteTarget = memory }) { Text("삭제", fontSize = 12.sp) }
                    }
                }
            }
        }
    }

    if (creating || editing != null) {
        val base = editing
        var key by remember(base, creating) { mutableStateOf(base?.key ?: "") }
        var category by remember(base, creating) { mutableStateOf(base?.category ?: "memo") }
        var content by remember(base, creating) { mutableStateOf(base?.content ?: "") }
        var enabled by remember(base, creating) { mutableStateOf(base?.enabled ?: true) }

        AlertDialog(
            onDismissRequest = { creating = false; editing = null },
            title = { Text(if (base == null) "새 기억" else "기억 편집") },
            text = {
                Column(Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = key,
                        onValueChange = { key = it },
                        label = { Text("제목 (key)") },
                        singleLine = true,
                        enabled = base == null,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text("분류", fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        categories.forEach { option ->
                            FilterChip(
                                selected = category == option,
                                onClick = { category = option },
                                label = { Text(option, fontSize = 11.sp) },
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = content,
                        onValueChange = { content = it },
                        label = { Text("내용") },
                        minLines = 3,
                        maxLines = 10,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("시스템 프롬프트에 포함", fontSize = 12.sp, modifier = Modifier.weight(1f))
                        Switch(checked = enabled, onCheckedChange = { enabled = it })
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.saveMemory(key, category, content, enabled)
                    creating = false
                    editing = null
                }) { Text("저장") }
            },
            dismissButton = { TextButton(onClick = { creating = false; editing = null }) { Text("취소") } },
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("기억 삭제") },
            text = { Text("'${target.key}' 기억을 지웁니다. 되돌릴 수 없습니다.") },
            confirmButton = {
                TextButton(onClick = {
                    vm.deleteMemory(target.key)
                    deleteTarget = null
                }) { Text("삭제") }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("취소") } },
        )
    }
}
