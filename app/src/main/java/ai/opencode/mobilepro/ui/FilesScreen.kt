package ai.opencode.mobilepro.ui

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ai.opencode.mobilepro.R
import java.security.MessageDigest

private fun isDirectoryEntry(entry: ai.opencode.mobilepro.data.model.FileEntry): Boolean =
    entry.type.equals("directory", ignoreCase = true) ||
        entry.type.equals("dir", ignoreCase = true) ||
        entry.path.endsWith("/")

private fun sha256(text: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { "%02x".format(it) }
}

@Composable
fun FilesScreen(vm: OpenCodeViewModel) {
    val context = LocalContext.current
    val files by vm.files.collectAsState()
    val currentPath by vm.currentPath.collectAsState()
    val isLoading by vm.isLoading.collectAsState()
    val currentSessionId by vm.currentSessionId.collectAsState()
    val diffText by vm.diffText.collectAsState()
    val scope = rememberCoroutineScope()

    var search by remember { mutableStateOf("") }
    var openPath by remember { mutableStateOf<String?>(null) }
    var openName by remember { mutableStateOf("") }
    var fileContent by remember { mutableStateOf("") }
    var originalHash by remember { mutableStateOf<String?>(null) }
    var conflict by remember { mutableStateOf(false) }
    var showDiff by remember { mutableStateOf(false) }
    var loadingFile by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { vm.loadFiles(null) }
    LaunchedEffect(currentSessionId) {
        if (currentSessionId != null) vm.loadDiff(currentSessionId!!)
    }

    fun openFile(path: String, name: String) {
        val api = vm.currentApi() ?: return
        loadingFile = true
        openPath = path
        openName = name
        scope.launch {
            try {
                val content = withContext(Dispatchers.IO) { api.readFile(path) }
                fileContent = content
                originalHash = sha256(content)
                conflict = false
            } catch (e: Exception) {
                Toast.makeText(context, R.string.file_read_failed, Toast.LENGTH_LONG).show()
                openPath = null
            } finally { loadingFile = false }
        }
    }

    fun saveFile(force: Boolean) {
        val path = openPath ?: return
        val api = vm.currentApi() ?: run {
            Toast.makeText(context, R.string.error_generic, Toast.LENGTH_SHORT).show()
            return
        }
        scope.launch {
            try {
                if (!force) {
                    val latest = withContext(Dispatchers.IO) { api.readFile(path) }
                    val latestHash = sha256(latest)
                    if (originalHash != null && latestHash != originalHash) {
                        conflict = true
                        Toast.makeText(context, R.string.file_conflict_title, Toast.LENGTH_LONG).show()
                        return@launch
                    }
                }
                // Direct server write (V2 experimental/fs/write). Only claim success on 2xx.
                val written = withContext(Dispatchers.IO) {
                    runCatching { api.writeFile(path, fileContent) }.getOrDefault(false)
                }
                if (written) {
                    originalHash = sha256(fileContent)
                    conflict = false
                    Toast.makeText(context, R.string.file_saved, Toast.LENGTH_SHORT).show()
                    vm.loadFiles(currentPath)
                } else {
                    Toast.makeText(context, R.string.error_generic, Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                Toast.makeText(context, e.message ?: context.getString(R.string.error_generic), Toast.LENGTH_LONG).show()
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        ScreenHeader(
            title = stringResource(R.string.files_title),
            subtitle = currentPath ?: "/"
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text(stringResource(R.string.find_hint)) },
                modifier = Modifier.weight(1f),
                singleLine = true
            )
            Spacer(modifier = Modifier.width(6.dp))
            IconButton(onClick = { vm.loadFiles(currentPath) }) {
                Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.refresh))
            }
            AssistChip(
                onClick = {
                    if (search.isNotBlank()) vm.findFiles(search)
                    else vm.loadFiles(currentPath)
                },
                label = { Text(stringResource(R.string.search_hint)) }
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row {
                if (currentPath != null) {
                    AssistChip(
                        onClick = {
                            val parent = currentPath!!.substringBeforeLast("/", missingDelimiterValue = "")
                            vm.loadFiles(parent.ifBlank { null })
                        },
                        label = { Text("↑ " + stringResource(R.string.files_up)) }
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                AssistChip(
                    onClick = {
                        if (currentSessionId != null) vm.loadDiff(currentSessionId!!)
                        showDiff = true
                    },
                    label = { Text(stringResource(R.string.diff_title)) }
                )
            }
            Text(
                text = currentPath ?: stringResource(R.string.files_title),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }

        if (isLoading && files.isEmpty()) {
            Box(modifier = Modifier.weight(1f).fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else if (openPath != null) {
            // File editor
            Column(modifier = Modifier.weight(1f).fillMaxSize().padding(horizontal = 12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        openName.ifBlank { openPath ?: "" },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        modifier = Modifier.weight(1f)
                    )
                    Row {
                        IconButton(onClick = { openPath?.let { openFile(it, openName) } }) {
                            Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.file_reload))
                        }
                        TextButton(onClick = { saveFile(false) }) {
                            Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(stringResource(R.string.file_save))
                        }
                        IconButton(onClick = {
                            openPath = null; fileContent = ""; originalHash = null; conflict = false
                        }) {
                            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.cancel))
                        }
                    }
                }
                Text(
                    openPath ?: "",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                if (loadingFile) {
                    Box(modifier = Modifier.weight(1f).fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                } else {
                    OutlinedTextField(
                        value = fileContent,
                        onValueChange = { fileContent = it },
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        textStyle = androidx.compose.ui.text.TextStyle(
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                        )
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = { saveFile(false) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(stringResource(R.string.file_save)) }
            }
        } else if (files.isEmpty()) {
            Box(modifier = Modifier.weight(1f).fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.files_empty))
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(files, key = { "file:${it.path}" }) { entry ->
                    val isDir = isDirectoryEntry(entry)
                    Card(
                        modifier = Modifier.fillMaxWidth().clickable {
                            if (isDir) {
                                vm.loadFiles(entry.path)
                            } else {
                                openFile(entry.path, entry.name)
                            }
                        },
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                if (isDir) Icons.Filled.Folder else Icons.Filled.Description,
                                contentDescription = null,
                                tint = if (isDir) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(entry.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                                Text(
                                    entry.path, style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1
                                )
                            }
                            if (entry.size > 0) {
                                Text(
                                    formatSize(entry.size),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (conflict && openPath != null) {
        AlertDialog(
            onDismissRequest = { conflict = false },
            title = { Text(stringResource(R.string.file_conflict_title)) },
            text = { Text(stringResource(R.string.file_conflict_body)) },
            confirmButton = {
                TextButton(onClick = {
                    conflict = false
                    openFile(openPath!!, openName)
                }) { Text(stringResource(R.string.file_reload)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    conflict = false
                    saveFile(true)
                }) { Text(stringResource(R.string.file_overwrite)) }
            }
        )
    }

    if (showDiff) {
        AlertDialog(
            onDismissRequest = { showDiff = false },
            title = { Text(stringResource(R.string.diff_title)) },
            text = {
                if (diffText.isBlank()) {
                    Text(stringResource(R.string.diff_empty))
                } else {
                    Box(modifier = Modifier.height(420.dp).verticalScroll(rememberScrollState())) {
                        diffText.lines().take(800).forEach { line ->
                            Text(
                                line,
                                style = MaterialTheme.typography.bodySmall,
                                color = when {
                                    line.startsWith("+") && !line.startsWith("+++") -> MaterialTheme.colorScheme.primary
                                    line.startsWith("-") && !line.startsWith("---") -> MaterialTheme.colorScheme.error
                                    else -> MaterialTheme.colorScheme.onSurface
                                },
                                modifier = Modifier.horizontalScroll(rememberScrollState())
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showDiff = false }) { Text(stringResource(R.string.ok)) }
            }
        )
    }
}

private fun formatSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> "${bytes / (1024 * 1024)} MB"
}
