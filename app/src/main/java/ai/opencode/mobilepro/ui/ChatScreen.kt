package ai.opencode.mobilepro.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import ai.opencode.mobilepro.R
import ai.opencode.mobilepro.ShareBus
import ai.opencode.mobilepro.data.model.ChatMessage
import ai.opencode.mobilepro.data.model.MessagePart

private val ChatSlashCommands = listOf(
    "/pair", "/compact", "/undo", "/redo", "/models", "/agents", "/new", "/fork", "/archive", "/diff"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(vm: OpenCodeViewModel, onOpenSettings: () -> Unit = {}) {
    val context = LocalContext.current
    val sessions by vm.sessions.collectAsState()
    val currentId by vm.currentSessionId.collectAsState()
    val messages by vm.messages.collectAsState()
    val partsByMessage by vm.partsByMessage.collectAsState()
    val agents by vm.agents.collectAsState()
    val models by vm.models.collectAsState()
    val providers by vm.providers.collectAsState()
    val selectedAgent by vm.selectedAgent.collectAsState()
    val selectedModel by vm.selectedModel.collectAsState()
    val isBusy by vm.isBusy.collectAsState()
    val isConnected by vm.isConnected.collectAsState()
    val sessionsLoading by vm.isLoading.collectAsState()
    val queue by vm.steerQueue.collectAsState()
    val pendingPermission by vm.pendingPermission.collectAsState()
    val scope = rememberCoroutineScope()

    var composer by remember { mutableStateOf("") }
    var attachments by remember { mutableStateOf<List<String>>(emptyList()) }
    var agentMenu by remember { mutableStateOf(false) }
    var modelMenu by remember { mutableStateOf(false) }
    var showPair by remember { mutableStateOf(false) }
    var pairText by remember { mutableStateOf("") }
    var showDiff by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    fun handleSlash(cmd: String): Boolean {
        return when (cmd) {
            "/compact" -> { vm.compact(); true }
            "/undo" -> { vm.undoLast(); true }
            "/redo" -> { vm.revertLast(); true }
            "/new" -> { vm.createSession(); true }
            "/fork" -> { currentId?.let { vm.forkSession(it) }; true }
            "/archive" -> { currentId?.let { vm.archiveSession(it, true) }; true }
            "/diff" -> { vm.loadDiff(); showDiff = true; true }
            "/pair" -> { showPair = true; true }
            "/models" -> { vm.refreshCatalog(); modelMenu = true; true }
            "/agents" -> { vm.refreshCatalog(); agentMenu = true; true }
            else -> false
        }
    }

    fun submit(delivery: String) {
        val text = composer.trim()
        if (text.isBlank() && attachments.isEmpty()) return
        if (text.startsWith("/")) {
            val cmd = text.substringBefore(" ").lowercase()
            if (handleSlash(cmd)) {
                composer = ""
                attachments = emptyList()
                return
            }
        }
        vm.sendPrompt(text, delivery = delivery, files = attachments)
        composer = ""
        attachments = emptyList()
    }

    val voiceLaunch = RememberVoiceLauncher { spoken ->
        composer = if (composer.isBlank()) spoken else "$composer $spoken"
    }
    val attachLaunch = RememberFilePickerLauncher { uris ->
        attachments = attachments + uris
    }

    // Live share/deep-link while chat is already on screen (onNewIntent path):
    // ShareBus.onText fires into the composer; cleared on dispose.
    DisposableEffect(Unit) {
        ShareBus.onText = { incoming ->
            if (incoming.isNotBlank()) {
                composer = if (composer.isBlank()) incoming else "$composer\n$incoming"
            }
        }
        onDispose { ShareBus.onText = null }
    }

    LaunchedEffect(Unit) {
        val pending = ShareBus.consume()
        if (!pending.isNullOrBlank()) {
            composer = if (composer.isBlank()) pending else "$composer\n$pending"
        }
        vm.refreshCatalog()
        vm.refreshPermissions()
        if (currentId == null && sessions.isNotEmpty()) vm.openSession(sessions.first().id)
    }

    LaunchedEffect(messages.size, partsByMessage) {
        val total = messages.size
        if (total > 0) {
            runCatching { listState.scrollToItem(total - 1) }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        ChatHeader(
            vm = vm,
            currentId = currentId,
            sessions = sessions,
            isBusy = isBusy,
            onOpenSettings = onOpenSettings,
            onRefresh = { vm.refreshSessions(); if (currentId != null) vm.openSession(currentId!!) }
        )

        if (sessionsLoading && messages.isEmpty()) {
            Box(modifier = Modifier.weight(1f).fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else if (messages.isEmpty()) {
            Box(modifier = Modifier.weight(1f).fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.no_active_session), style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(onClick = { vm.createSession() }) {
                        Text(stringResource(R.string.new_session))
                    }
                    if (!isConnected) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            stringResource(R.string.status_disconnected),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(messages, key = { "msg:${it.id}" }) { msg ->
                    MessageRow(
                        message = msg,
                        parts = partsByMessage[msg.id].orEmpty(),
                        onCopy = { text ->
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("message", text))
                            Toast.makeText(context, R.string.message_copied, Toast.LENGTH_SHORT).show()
                        }
                    )
                }
                if (isBusy) {
                    item(key = "thinking") {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                stringResource(R.string.thinking),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
        if (queue.isNotEmpty()) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                Text(
                    stringResource(R.string.queued_messages) + " (${queue.size})",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                queue.forEachIndexed { idx, q ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            q.text.take(80),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f), maxLines = 1
                        )
                        IconButton(onClick = { vm.removeQueued(idx) }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.delete))
                        }
                    }
                }
            }
        }

        if (attachments.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                attachments.forEachIndexed { idx, uri ->
                    AssistChip(
                        onClick = {
                            attachments = attachments.filterIndexed { i, _ -> i != idx }
                        },
                        label = { Text(uri.substringAfterLast("/").take(24)) }
                    )
                }
            }
        }

        // Composer
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { attachLaunch() }) {
                    Icon(Icons.Filled.AttachFile, contentDescription = stringResource(R.string.attach))
                }
                IconButton(onClick = { voiceLaunch() }) {
                    Icon(Icons.Filled.Mic, contentDescription = stringResource(R.string.voice))
                }
                Box(modifier = Modifier.weight(1f)) {
                    OutlinedTextField(
                        value = composer,
                        onValueChange = { composer = it },
                        placeholder = { Text(stringResource(R.string.composer_hint)) },
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 4
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                if (isBusy) {
                    IconButton(onClick = { vm.interrupt() }) {
                        Icon(Icons.Filled.Stop, contentDescription = stringResource(R.string.interrupt))
                    }
                }
                IconButton(onClick = { submit("steer") }, enabled = composer.isNotBlank() || attachments.isNotEmpty()) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = stringResource(R.string.send))
                }
            }

            val slashMatches = if (composer.startsWith("/")) {
                val prefix = composer.substringBefore(" ").lowercase()
                ChatSlashCommands.filter { it.startsWith(prefix) && it != prefix }
            } else emptyList()
            if (slashMatches.isNotEmpty()) {
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant, androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                        .padding(6.dp)
                ) {
                    slashMatches.forEach { cmd ->
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable { composer = cmd }.padding(vertical = 6.dp, horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(cmd, fontWeight = FontWeight.SemiBold)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                when (cmd) {
                                    "/pair" -> stringResource(R.string.slash_pair)
                                    "/new" -> stringResource(R.string.slash_new)
                                    "/fork" -> stringResource(R.string.slash_fork)
                                    "/archive" -> stringResource(R.string.slash_archive)
                                    "/diff" -> stringResource(R.string.slash_diff)
                                    "/compact" -> stringResource(R.string.compact)
                                    "/undo" -> stringResource(R.string.undo)
                                    "/models" -> stringResource(R.string.models)
                                    "/agents" -> stringResource(R.string.agents)
                                    else -> cmd
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box {
                    AssistChip(
                        onClick = { agentMenu = true },
                        label = { Text(selectedAgent ?: stringResource(R.string.agents)) }
                    )
                    DropdownMenu(expanded = agentMenu, onDismissRequest = { agentMenu = false }) {
                        agents.forEach { a ->
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(a.name + if (a.builtIn) " ★" else "")
                                        a.description?.takeIf { it.isNotBlank() }?.let {
                                            Text(it, style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                },
                                onClick = { agentMenu = false; vm.setAgent(a.name) }
                            )
                        }
                    }
                }
                Box {
                    AssistChip(
                        onClick = { modelMenu = true },
                        label = {
                            Text(
                                selectedModel?.let { "${it.providerID}/${it.id}" }
                                    ?: stringResource(R.string.models)
                            )
                        }
                    )
                    DropdownMenu(expanded = modelMenu, onDismissRequest = { modelMenu = false }) {
                        val allModels = models.ifEmpty {
                            providers.flatMap { p -> p.models.map { m -> m.copy(providerID = p.id) } }
                        }
                        if (allModels.isEmpty()) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.loading)) },
                                onClick = { vm.refreshCatalog() }
                            )
                        } else {
                            allModels.take(60).forEach { m ->
                                DropdownMenuItem(
                                    text = { Text("${m.providerID}/${m.id}") },
                                    onClick = { modelMenu = false; vm.setModel(m.providerID, m.id) }
                                )
                            }
                        }
                    }
                }
                if (isBusy) {
                    FilledTonalButton(onClick = { submit("queue") }) {
                        Text(stringResource(R.string.queue))
                    }
                    Button(onClick = { submit("steer") }) {
                        Text(stringResource(R.string.steer))
                    }
                } else {
                    Button(onClick = { submit("steer") }, enabled = composer.isNotBlank() || attachments.isNotEmpty()) {
                        Text(stringResource(R.string.send))
                    }
                }
            }
            if (isBusy) {
                Text(
                    stringResource(R.string.steering_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            // Sub-agent children of the current session.
            val children = sessions.filter { it.parentID == currentId && currentId != null }
            if (children.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    stringResource(R.string.subagents) + " (${children.size})",
                    style = MaterialTheme.typography.labelLarge
                )
                children.take(8).forEach { child ->
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { vm.openSession(child.id) }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("↳ ", color = MaterialTheme.colorScheme.primary)
                        Text(
                            child.title.ifBlank { stringResource(R.string.untitled_session) },
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f), maxLines = 1
                        )
                        Text(stringResource(R.string.open_subagent), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }

        val pending = pendingPermission
        if (pending != null) {
            AlertDialog(
                onDismissRequest = { vm.dismissPermissionDialog() },
                title = { Text(stringResource(R.string.permission_title)) },
                text = {
                    Column {
                        Text(stringResource(R.string.permission_body, pending.permission.ifBlank { pending.id }))
                        if (pending.patterns.isNotEmpty()) {
                            Text(pending.patterns.joinToString(", "), style = MaterialTheme.typography.bodySmall)
                        }
                        if (pending.metadata.isNotBlank()) {
                            Text(pending.metadata.take(400), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { vm.replyPermission(pending, "once") }) {
                        Text(stringResource(R.string.approve))
                    }
                },
                dismissButton = {
                    Row {
                        TextButton(onClick = { vm.replyPermission(pending, "always") }) {
                            Text(stringResource(R.string.always_allow))
                        }
                        TextButton(onClick = { vm.replyPermission(pending, "reject") }) {
                            Text(stringResource(R.string.reject), color = MaterialTheme.colorScheme.error)
                        }
                        TextButton(onClick = { vm.dismissPermissionDialog() }) {
                            Text(stringResource(R.string.cancel))
                        }
                    }
                }
            )
        }

        if (showPair) {
            AlertDialog(
                onDismissRequest = { showPair = false },
                title = { Text(stringResource(R.string.pair_button)) },
                text = {
                    Column {
                        Text(stringResource(R.string.pair_hint), style = MaterialTheme.typography.bodySmall)
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = pairText,
                            onValueChange = { pairText = it },
                            label = { Text(stringResource(R.string.pair_paste_label)) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            showPair = false
                            vm.pairFromText(pairText)
                            pairText = ""
                        }
                    ) { Text(stringResource(R.string.pair_button)) }
                },
                dismissButton = {
                    TextButton(onClick = { showPair = false }) { Text(stringResource(R.string.cancel)) }
                }
            )
        }

        if (showDiff) {
            val diff by vm.diffText.collectAsState()
            AlertDialog(
                onDismissRequest = { showDiff = false },
                title = { Text(stringResource(R.string.diff_title)) },
                text = {
                    if (diff.isBlank()) {
                        Text(stringResource(R.string.diff_empty))
                    } else {
                        Column(modifier = Modifier.fillMaxWidth().height(360.dp).verticalScroll(rememberScrollState())) {
                            Text(diff, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showDiff = false }) { Text(stringResource(R.string.ok)) }
                }
            )
        }
    }
}

@Composable
private fun ChatHeader(
    vm: OpenCodeViewModel,
    currentId: String?,
    sessions: List<ai.opencode.mobilepro.data.model.SessionInfo>,
    isBusy: Boolean,
    onOpenSettings: () -> Unit,
    onRefresh: () -> Unit
) {
    val current = sessions.firstOrNull { it.id == currentId }
    val parent = current?.parentID?.let { pid -> sessions.firstOrNull { it.id == pid } }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                current?.title?.ifBlank { stringResource(R.string.untitled_session) }
                    ?: stringResource(R.string.no_active_session),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold, maxLines = 1
            )
            if (parent != null) {
                Text(
                    stringResource(R.string.parent_session) + ": " +
                        parent.title.ifBlank { stringResource(R.string.untitled_session) },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable { vm.openSession(parent.id) }
                )
            }
            val model = current?.let { null }
            if (isBusy) {
                Text(
                    stringResource(R.string.thinking),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        IconButton(onClick = onRefresh) {
            Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.refresh))
        }
        Button(onClick = { vm.createSession() }) {
            Text("+ " + stringResource(R.string.new_session))
        }
    }
    HorizontalDivider()
}

@Composable
private fun MessageRow(message: ChatMessage, parts: List<MessagePart>, onCopy: (String) -> Unit) {
    val isUser = message.role.equals("user", ignoreCase = true)
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
            verticalAlignment = Alignment.Top
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(if (isUser) 0.88f else 1f),
                colors = CardDefaults.cardColors(
                    containerColor = if (isUser) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = message.agent ?: message.role,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        message.modelID?.let { mid ->
                            Text(
                                (message.providerID?.let { "$it/$mid" } ?: mid),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    if (message.text.isNotBlank()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(message.text, style = MaterialTheme.typography.bodyMedium)
                    }
                    parts.forEach { part ->
                        PartView(part = part)
                    }
                    if (message.text.isNotBlank() || parts.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        TextButton(onClick = { onCopy(message.text) }) {
                            Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(stringResource(R.string.copy_message), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PartView(part: MessagePart) {
    when (part.type.lowercase()) {
        "tool", "tool-call", "tool_call", "tool-use" -> {
            var expanded by remember(part.id) { mutableStateOf(false) }
            val output = part.output ?: ""
            val lines = output.lines()
            val title = part.title ?: part.tool ?: part.type
            Card(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(title, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                            val stateText = part.state?.takeIf { it.isNotBlank() }
                            if (stateText != null) {
                                Text(stateText, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        TextButton(onClick = { expanded = !expanded }) {
                            Text(
                                stringResource(
                                    if (expanded) R.string.tool_output_collapse else R.string.tool_output_expand
                                ),
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                    if (part.input != null) {
                        Text(
                            part.input.take(600),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (expanded) {
                        val visible = lines.take(500)
                        Text(
                            visible.joinToString("\n"),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.verticalScroll(rememberScrollState())
                        )
                        if (lines.size > 500) {
                            Text(
                                "… ${lines.size - 500} more lines",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else if (output.isNotBlank()) {
                        Text(
                            lines.take(3).joinToString("\n") + if (lines.size > 3) "\n…" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            "${output.length} chars",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
        "text" -> {
            val t = part.text?.takeIf { it.isNotBlank() }
            if (t != null) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(t, style = MaterialTheme.typography.bodyMedium)
            }
        }
        else -> {
            val t = (part.text ?: part.title ?: part.output)?.takeIf { it.isNotBlank() }
            if (t != null) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(t, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
