package kr.leejimin.localaiagent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kr.leejimin.localaiagent.data.Conversation

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppRoot(vm: AgentViewModel) {
    val ui = vm.ui
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    BoxWithConstraints {
        val wide = maxWidth >= 860.dp
        if (wide) {
            Row(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                Sidebar(vm, ui, Modifier.width(300.dp).fillMaxHeight())
                VerticalDivider()
                ScreenContent(vm, Modifier.weight(1f))
            }
        } else {
            ModalNavigationDrawer(
                drawerState = drawerState,
                drawerContent = {
                    ModalDrawerSheet(Modifier.width(300.dp)) {
                        Sidebar(vm, ui, Modifier.fillMaxHeight(), onNavigate = {
                            scope.launch { drawerState.close() }
                        })
                    }
                },
            ) {
                Scaffold(
                    containerColor = MaterialTheme.colorScheme.background,
                    topBar = {
                        TopAppBar(
                            title = {
                                Column {
                                    Text(titleFor(ui.screen), fontWeight = FontWeight.Bold, fontSize = 18.sp)
                                    val sub = ui.messages.lastOrNull()?.model
                                    if (sub != null && ui.screen == Screen.CHAT) {
                                        Text(sub, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            },
                            navigationIcon = {
                                IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                    Icon(Icons.Default.Menu, contentDescription = "메뉴")
                                }
                            },
                            actions = {
                                if (ui.update.newer) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.errorContainer,
                                        shape = RoundedCornerShape(20.dp),
                                        modifier = Modifier.clickable { vm.go(Screen.SETTINGS) },
                                    ) {
                                        Text(
                                            "⬆ 업데이트",
                                            fontSize = 10.5.sp,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                        )
                                    }
                                    Spacer(Modifier.width(6.dp))
                                }
                                if (ui.screen == Screen.CHAT) {
                                    IconButton(onClick = { vm.newConversation() }) {
                                        Icon(Icons.Default.Add, contentDescription = "새 대화")
                                    }
                                }
                                IconButton(onClick = { vm.go(Screen.SETTINGS) }) {
                                    Icon(Icons.Default.Settings, contentDescription = "설정")
                                }
                            },
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = MaterialTheme.colorScheme.surface,
                            ),
                        )
                    },
                ) { padding ->
                    Box(Modifier.padding(padding)) { ScreenContent(vm, Modifier.fillMaxSize()) }
                }
            }
        }
    }
}

private fun titleFor(screen: Screen): String = when (screen) {
    Screen.CHAT -> "탭 에이전트"
    Screen.SETTINGS -> "설정"
    Screen.SERVER -> "브리지 서버"
    Screen.PROJECTS -> "프로젝트"
    Screen.MEMORY -> "기억"
    Screen.SKILLS -> "스킬"
}

@Composable
private fun ScreenContent(vm: AgentViewModel, modifier: Modifier = Modifier) {
    Box(modifier) {
        when (vm.ui.screen) {
            Screen.CHAT -> ChatScreen(vm)
            Screen.SETTINGS -> SettingsScreen(vm)
            Screen.SERVER -> ServerScreen(vm)
            Screen.PROJECTS -> ProjectsScreen(vm)
            Screen.MEMORY -> MemoryScreen(vm)
            Screen.SKILLS -> SkillsScreen(vm)
        }
    }
}

@Composable
private fun Sidebar(
    vm: AgentViewModel,
    ui: ChatUi,
    modifier: Modifier = Modifier,
    onNavigate: () -> Unit = {},
) {
    Column(
        modifier
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 14.dp, vertical = 18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(34.dp).clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) { Text("✦", fontSize = 17.sp) }
            Spacer(Modifier.width(10.dp))
            Column {
                Text("탭 에이전트", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Text(
                    ui.settings.primaryModel.ifBlank { "모델 미설정" },
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = { vm.newConversation(); onNavigate() },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
        ) {
            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("새 대화")
        }
        Spacer(Modifier.height(14.dp))
        Text(
            "대화 기록 ${ui.conversations.size}",
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
        )
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            items(ui.conversations, key = { it.id }) { conversation: Conversation ->
                ConversationRow(
                    conversation = conversation,
                    selected = conversation.id == ui.activeId,
                    onClick = { vm.selectConversation(conversation.id); onNavigate() },
                    onDelete = { vm.deleteConversation(conversation.id) },
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        Spacer(Modifier.height(8.dp))
        NavRow("설정", ui.screen == Screen.SETTINGS) { vm.go(Screen.SETTINGS); onNavigate() }
        NavRow("프로젝트", ui.screen == Screen.PROJECTS) { vm.go(Screen.PROJECTS); onNavigate() }
        NavRow("기억", ui.screen == Screen.MEMORY) { vm.go(Screen.MEMORY); onNavigate() }
        NavRow("스킬", ui.screen == Screen.SKILLS) { vm.go(Screen.SKILLS); onNavigate() }
        if (ui.update.newer) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp).clickable { vm.go(Screen.SETTINGS); onNavigate() },
            ) {
                Text(
                    "⬆ 새 버전 " + (ui.update.latestVersion ?: "") + " — 업데이트",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                )
            }
        }
        NavRow(
            "브리지 서버",
            ui.screen == Screen.SERVER,
            trailing = {
                Box(
                    Modifier.size(8.dp).clip(CircleShape).background(
                        if (ui.bridge.running) androidx.compose.ui.graphics.Color(0xFF3DDC84)
                        else MaterialTheme.colorScheme.outline,
                    ),
                )
            },
        ) { vm.go(Screen.SERVER); onNavigate() }
        Spacer(Modifier.height(4.dp))
        Text(
            if (ui.bridge.running) ui.bridge.baseUrl else "브리지 꺼짐",
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 10.dp),
        )
    }
}

@Composable
private fun ConversationRow(
    conversation: Conversation,
    selected: Boolean,
    onClick: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        color = if (selected) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Row(
            Modifier.padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    conversation.title,
                    fontSize = 13.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    "${conversation.messageCount}개 메시지",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(30.dp)) {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = "삭제",
                    modifier = Modifier.size(15.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun NavRow(
    label: String,
    selected: Boolean,
    trailing: @Composable (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    Surface(
        color = if (selected) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, fontSize = 13.5.sp, modifier = Modifier.weight(1f))
            trailing?.invoke()
        }
    }
}

@Composable
fun RefreshIcon(onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(Icons.Default.Refresh, contentDescription = "새로고침")
    }
}
