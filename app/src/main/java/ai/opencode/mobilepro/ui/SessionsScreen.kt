package ai.opencode.mobilepro.ui

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import ai.opencode.mobilepro.R
import ai.opencode.mobilepro.data.model.SessionInfo
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SessionsScreen(vm: OpenCodeViewModel, onOpenSession: (String) -> Unit) {
    val context = LocalContext.current
    val sessions by vm.sessions.collectAsState()
    val currentId by vm.currentSessionId.collectAsState()
    val isLoading by vm.isLoading.collectAsState()
    var query by remember { mutableStateOf("") }
    var showArchived by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<SessionInfo?>(null) }
    var createTitle by remember { mutableStateOf("") }
    var showCreate by remember { mutableStateOf(false) }
    val exportLauncher = RememberTextExportLauncher()

    LaunchedEffect(showArchived) { vm.refreshSessions(showArchived = showArchived) }

    val byId = remember(sessions) { sessions.associateBy { it.id } }
    fun depthOf(s: SessionInfo, seen: MutableSet<String> = mutableSetOf()): Int {
        if (s.parentID == null || !seen.add(s.id)) return 0
        val parent = byId[s.parentID] ?: return 1
        return 1 + depthOf(parent, seen)
    }

    val filtered = remember(sessions, query, showArchived) {
        val base = sessions.filter { s ->
            (showArchived || !s.archived) &&
                (query.isBlank() || s.title.contains(query, ignoreCase = true) ||
                    s.directory?.contains(query, ignoreCase = true) == true)
        }
        // Parents first, children indented right after their parent.
        val childrenOf = base.groupBy { it.parentID }
        val out = mutableListOf<SessionInfo>()
        val visited = mutableSetOf<String>()
        fun walk(s: SessionInfo, guard: Int) {
            if (guard > 20 || !visited.add(s.id)) return
            out.add(s)
            childrenOf[s.id]?.forEach { walk(it, guard + 1) }
        }
        base.filter { it.parentID == null || it.parentID !in byId }.forEach { walk(it, 0) }
        base.filter { it.id !in visited }.forEach { walk(it, 0) }
        out.ifEmpty { base }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            ScreenHeader(
                title = stringResource(R.string.tab_sessions),
                subtitle = if (currentId != null) {
                    sessions.firstOrNull { it.id == currentId }?.title?.ifBlank { stringResource(R.string.untitled_session) }
                } else null
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(stringResource(R.string.sessions_search_hint)) },
                    modifier = Modifier.weight(1f),
                    singleLine = true
                )
                Spacer(modifier = Modifier.width(6.dp))
                IconButton(onClick = { vm.refreshSessions(showArchived) }) {
                    Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.refresh))
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.show_archived), style = MaterialTheme.typography.labelMedium)
                Spacer(modifier = Modifier.width(8.dp))
                Switch(checked = showArchived, onCheckedChange = { showArchived = it })
            }

            if (isLoading && sessions.isEmpty()) {
                Box(modifier = Modifier.weight(1f).fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else if (filtered.isEmpty()) {
                Box(modifier = Modifier.weight(1f).fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(stringResource(R.string.sessions_empty), style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.height(8.dp))
                        Button(onClick = { showCreate = true }) {
                            Text(stringResource(R.string.new_session))
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(filtered, key = { "sess:${it.id}" }) { session ->
                        val depth = depthOf(session)
                        val isCurrent = session.id == currentId
                        Card(
                            modifier = Modifier.fillMaxWidth()
                                .padding(start = (depth * 18).dp)
                                .clickable { vm.openSession(session.id); onOpenSession(session.id) },
                            colors = CardDefaults.cardColors(
                                containerColor = if (isCurrent) MaterialTheme.colorScheme.primaryContainer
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
                                        text = (if (depth > 0) "↳ " else "") +
                                            session.title.ifBlank { stringResource(R.string.untitled_session) },
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (isCurrent) {
                                        Icon(
                                            Icons.Filled.Check,
                                            contentDescription = stringResource(R.string.open),
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    if (session.archived) {
                                        AssistChip(onClick = {}, label = { Text(stringResource(R.string.archive)) })
                                    }
                                }
                                session.directory?.takeIf { it.isNotBlank() }?.let { dir ->
                                    Text(
                                        dir, style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1
                                    )
                                }
                                Text(
                                    formatTime(session.timeUpdated),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    TextButton(onClick = { vm.openSession(session.id); onOpenSession(session.id) }) {
                                        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.padding(end = 2.dp))
                                        Text(stringResource(R.string.open))
                                    }
                                    TextButton(onClick = { vm.forkSession(session.id) }) {
                                        Text(stringResource(R.string.fork))
                                    }
                                    if (session.archived) {
                                        TextButton(onClick = { vm.archiveSession(session.id, false) }) {
                                            Text(stringResource(R.string.unarchive))
                                        }
                                    } else {
                                        TextButton(onClick = { vm.archiveSession(session.id, true) }) {
                                            Text(stringResource(R.string.archive))
                                        }
                                    }
                                    TextButton(
                                        onClick = {
                                            val text = buildSessionExport(session, vm)
                                            exportLauncher("session-${session.id}.json", text)
                                            Toast.makeText(context, R.string.session_exported, Toast.LENGTH_SHORT).show()
                                        }
                                    ) {
                                        Icon(Icons.Filled.IosShare, contentDescription = null)
                                        Text(stringResource(R.string.export))
                                    }
                                    TextButton(onClick = { confirmDelete = session }) {
                                        Icon(Icons.Filled.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                                        Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        FloatingActionButton(
            onClick = { showCreate = true },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp)
        ) {
            Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.new_session))
        }
    }

    if (showCreate) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showCreate = false },
            title = { Text(stringResource(R.string.new_session)) },
            text = {
                OutlinedTextField(
                    value = createTitle,
                    onValueChange = { createTitle = it },
                    label = { Text(stringResource(R.string.server_name)) },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showCreate = false
                    vm.createSession(title = createTitle.ifBlank { null })
                    createTitle = ""
                }) { Text(stringResource(R.string.new_session)) }
            },
            dismissButton = {
                TextButton(onClick = { showCreate = false }) { Text(stringResource(R.string.cancel)) }
            }
        )
    }

    confirmDelete?.let { target ->
        ConfirmDialog(
            title = stringResource(R.string.delete),
            body = target.title.ifBlank { stringResource(R.string.untitled_session) },
            confirmLabel = stringResource(R.string.delete),
            onConfirm = {
                vm.deleteSession(target.id)
                Toast.makeText(context, R.string.session_deleted, Toast.LENGTH_SHORT).show()
                confirmDelete = null
            },
            onDismiss = { confirmDelete = null }
        )
    }
}

private fun formatTime(ms: Long): String {
    if (ms <= 0L) return ""
    return SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault()).format(Date(ms))
}

private fun buildSessionExport(session: SessionInfo, vm: OpenCodeViewModel): String {
    val msgs = vm.messages.value
    val sb = StringBuilder()
    sb.appendLine("# ${session.title.ifBlank { session.id }}")
    sb.appendLine("id: ${session.id}")
    sb.appendLine("parent: ${session.parentID ?: "-"}")
    sb.appendLine("directory: ${session.directory ?: "-"}")
    sb.appendLine("updated: ${formatTime(session.timeUpdated)}")
    sb.appendLine()
    if (session.id == vm.currentSessionId.value && msgs.isNotEmpty()) {
        msgs.forEach { m ->
            sb.appendLine("## ${m.role}${m.agent?.let { " ($it)" } ?: ""}")
            sb.appendLine(m.text)
            sb.appendLine()
        }
    }
    return sb.toString()
}
