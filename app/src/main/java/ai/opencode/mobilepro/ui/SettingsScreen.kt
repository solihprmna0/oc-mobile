package ai.opencode.mobilepro.ui

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ai.opencode.mobilepro.R
import ai.opencode.mobilepro.data.model.ServerProfile
import ai.opencode.mobilepro.data.store.AppSettings
import ai.opencode.mobilepro.data.store.ServerStore
import ai.opencode.mobilepro.data.store.applyLanguage
import ai.opencode.mobilepro.service.ConnectionService

@Composable
fun SettingsScreen(vm: OpenCodeViewModel, focusServers: Boolean = false) {
    val context = LocalContext.current
    val profiles by vm.profiles.collectAsState()
    val active by vm.activeProfile.collectAsState()
    val settings by vm.settings.collectAsState()
    val keepAlive by vm.keepAlive.collectAsState()

    var pairText by remember { mutableStateOf("") }
    var manualName by remember { mutableStateOf("") }
    var manualUrl by remember { mutableStateOf("") }
    var manualUser by remember { mutableStateOf("opencode") }
    var manualPass by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<ServerProfile?>(null) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var showDelete by remember { mutableStateOf<ServerProfile?>(null) }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            CoroutineScope(Dispatchers.IO).launch {
                val json = runCatching {
                    context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
                }.getOrNull().orEmpty()
                val count = if (json.isNotBlank()) vm.importBackupJson(json) else 0
                withContext(Dispatchers.Main) {
                    val msg = if (count > 0) {
                        context.getString(R.string.backup_imported, count)
                    } else {
                        context.getString(R.string.backup_failed)
                    }
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                }
            }
        }
    }
    val exportLauncher = RememberTextExportLauncher()

    fun launchQrScan() {
        val intent = Intent("com.google.zxing.client.android.SCAN").apply {
            putExtra("SCAN_MODE", "QR_CODE_MODE")
            putExtra("SAVE_HISTORY", false)
        }
        val result = runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
        if (!result) {
            Toast.makeText(context, R.string.pair_hint, Toast.LENGTH_LONG).show()
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        ScreenHeader(
            title = stringResource(R.string.settings_title),
            subtitle = stringResource(R.string.section_connection)
        )

        // Servers
        SectionTitle(stringResource(R.string.servers_title))
        if (profiles.isEmpty()) {
            Text(stringResource(R.string.servers_empty), style = MaterialTheme.typography.bodyMedium)
        } else {
            profiles.forEach { p ->
                val isActive = active?.id == p.id
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isActive) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(p.name.ifBlank { p.url }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                Text(p.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(
                                    (p.username.ifBlank { "opencode" }) + " • ${if (p.isV2 == true) "V2" else if (p.isV2 == false) "V1" else "?"}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (isActive) {
                                Icon(Icons.Filled.Check, contentDescription = stringResource(R.string.server_set_active))
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = { vm.selectServer(p.id) }) {
                                Text(stringResource(R.string.server_set_active))
                            }
                            TextButton(onClick = { editing = p }) {
                                Icon(Icons.Filled.Edit, contentDescription = null)
                                Text(stringResource(R.string.server_edit))
                            }
                            TextButton(onClick = {
                                CoroutineScope(Dispatchers.IO).launch {
                                    val ok = runCatching {
                                        ai.opencode.mobilepro.data.api.OpenCodeApi(p).health()
                                    }.getOrDefault(false)
                                    withContext(Dispatchers.Main) {
                                        testResult = if (ok) {
                                            context.getString(R.string.server_test_ok, p.name.ifBlank { p.url })
                                        } else {
                                            context.getString(R.string.server_test_failed)
                                        }
                                    }
                                }
                            }) { Text(stringResource(R.string.server_test)) }
                            TextButton(onClick = { showDelete = p }) {
                                Icon(Icons.Filled.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                                Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }
        testResult?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }

        // Pairing
        SectionTitle(stringResource(R.string.pair_button))
        Text(stringResource(R.string.pair_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(
            value = pairText,
            onValueChange = { pairText = it },
            label = { Text(stringResource(R.string.pair_paste_label)) },
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    if (pairText.isNotBlank()) {
                        vm.pairFromText(pairText) { ok, name ->
                            Toast.makeText(
                                context,
                                if (ok) context.getString(R.string.pair_success, name ?: "") else context.getString(R.string.pair_failed),
                                Toast.LENGTH_LONG
                            ).show()
                            if (ok) pairText = ""
                        }
                    }
                },
                enabled = pairText.isNotBlank()
            ) { Text(stringResource(R.string.pair_button)) }
            OutlinedButton(onClick = { launchQrScan() }) {
                Icon(Icons.Filled.QrCodeScanner, contentDescription = null)
                Spacer(modifier = Modifier.width(4.dp))
                Text(stringResource(R.string.pair_scan))
            }
        }

        HorizontalDivider()

        // Manual add
        SectionTitle(stringResource(R.string.add_server_manual))
        OutlinedTextField(
            value = manualName,
            onValueChange = { manualName = it },
            label = { Text(stringResource(R.string.server_name)) },
            placeholder = { Text(stringResource(R.string.server_name_hint)) },
            modifier = Modifier.fillMaxWidth(), singleLine = true
        )
        OutlinedTextField(
            value = manualUrl,
            onValueChange = { manualUrl = it },
            label = { Text(stringResource(R.string.server_url)) },
            placeholder = { Text(stringResource(R.string.server_url_hint)) },
            modifier = Modifier.fillMaxWidth(), singleLine = true
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = manualUser,
                onValueChange = { manualUser = it },
                label = { Text(stringResource(R.string.server_username)) },
                modifier = Modifier.weight(1f), singleLine = true
            )
            OutlinedTextField(
                value = manualPass,
                onValueChange = { manualPass = it },
                label = { Text(stringResource(R.string.server_password)) },
                modifier = Modifier.weight(1f), singleLine = true
            )
        }
        Button(
            onClick = {
                vm.addManualServer(manualName, manualUrl, manualPass, manualUser)
                manualName = ""; manualUrl = ""; manualPass = ""; manualUser = "opencode"
            },
            enabled = manualUrl.isNotBlank()
        ) { Text(stringResource(R.string.server_add)) }

        HorizontalDivider()

        // Appearance
        SectionTitle(stringResource(R.string.section_appearance))
        Text(stringResource(R.string.language), style = MaterialTheme.typography.titleSmall)
        RadioRow(
            label = stringResource(R.string.lang_system),
            selected = settings.languageTag == "system",
            onClick = {
                vm.updateSettings { it.copy(languageTag = "system") }
                runCatching { ServerStore(context).saveSettings(settings.copy(languageTag = "system")) }
                runCatching { applyLanguage("system") }
            }
        )
        RadioRow(
            label = stringResource(R.string.lang_en),
            selected = settings.languageTag == "en",
            onClick = {
                vm.updateSettings { it.copy(languageTag = "en") }
                runCatching { ServerStore(context).saveSettings(settings.copy(languageTag = "en")) }
                runCatching { applyLanguage("en") }
            }
        )
        RadioRow(
            label = stringResource(R.string.lang_in),
            selected = settings.languageTag == "in",
            onClick = {
                vm.updateSettings { it.copy(languageTag = "in") }
                runCatching { ServerStore(context).saveSettings(settings.copy(languageTag = "in")) }
                runCatching { applyLanguage("in") }
            }
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(stringResource(R.string.theme), style = MaterialTheme.typography.titleSmall)
        RadioRow(
            label = stringResource(R.string.theme_system),
            selected = settings.themeMode == "system",
            onClick = { vm.updateSettings { it.copy(themeMode = "system") } }
        )
        RadioRow(
            label = stringResource(R.string.theme_light),
            selected = settings.themeMode == "light",
            onClick = { vm.updateSettings { it.copy(themeMode = "light") } }
        )
        RadioRow(
            label = stringResource(R.string.theme_dark),
            selected = settings.themeMode == "dark",
            onClick = { vm.updateSettings { it.copy(themeMode = "dark") } }
        )

        HorizontalDivider()

        // Terminal
        SectionTitle(stringResource(R.string.section_terminal))
        Text(stringResource(R.string.terminal_theme), style = MaterialTheme.typography.titleSmall)
        listOf(
            "catppuccin" to R.string.term_theme_catppuccin,
            "dracula" to R.string.term_theme_dracula,
            "tokyonight" to R.string.term_theme_tokyonight,
            "gruvbox" to R.string.term_theme_gruvbox
        ).forEach { (key, res) ->
            RadioRow(
                label = stringResource(res),
                selected = settings.terminalTheme == key,
                onClick = { vm.updateSettings { it.copy(terminalTheme = key) } }
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        ExtraKeysEditor(vm = vm)

        HorizontalDivider()

        // Connection / keep-alive
        SectionTitle(stringResource(R.string.section_connection))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.keep_alive), style = MaterialTheme.typography.bodyMedium)
                Text(
                    stringResource(R.string.keep_alive_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = keepAlive,
                onCheckedChange = { enabled ->
                    vm.setKeepAlive(enabled)
                    if (enabled) ConnectionService.start(context) else ConnectionService.stop(context)
                }
            )
        }

        HorizontalDivider()

        // Backup
        SectionTitle(stringResource(R.string.section_data))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                val json = vm.exportBackupJson()
                if (json.isNotBlank()) {
                    exportLauncher("opencode-backup.json", json)
                    Toast.makeText(context, R.string.backup_exported, Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, R.string.backup_failed, Toast.LENGTH_LONG).show()
                }
            }) { Text(stringResource(R.string.backup_export)) }
            OutlinedButton(onClick = { importLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) }) {
                Text(stringResource(R.string.backup_import))
            }
        }

        HorizontalDivider()
        SectionTitle(stringResource(R.string.about_title))
        Text(stringResource(R.string.about_body), style = MaterialTheme.typography.bodySmall)
        Text(
            stringResource(R.string.version_name, "1.0.0"),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    editing?.let { original ->
        var name by remember(original.id) { mutableStateOf(original.name) }
        var url by remember(original.id) { mutableStateOf(original.url) }
        var user by remember(original.id) { mutableStateOf(original.username.ifBlank { "opencode" }) }
        var pass by remember(original.id) { mutableStateOf(original.password) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(stringResource(R.string.server_edit)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text(stringResource(R.string.server_name)) }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = url, onValueChange = { url = it }, label = { Text(stringResource(R.string.server_url)) }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = user, onValueChange = { user = it }, label = { Text(stringResource(R.string.server_username)) }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = pass, onValueChange = { pass = it }, label = { Text(stringResource(R.string.server_password)) }, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val edited = original.copy(
                        name = name.trim(), url = url.trim(),
                        username = user.trim().ifBlank { "opencode" }, password = pass.trim()
                    )
                    runCatching { ServerStore(context).save(edited) }
                    vm.reloadProfiles()
                    vm.selectServer(edited.id)
                    editing = null
                }) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = {
                TextButton(onClick = { editing = null }) { Text(stringResource(R.string.cancel)) }
            }
        )
    }

    showDelete?.let { target ->
        ConfirmDialog(
            title = stringResource(R.string.server_delete),
            body = target.name.ifBlank { target.url },
            confirmLabel = stringResource(R.string.delete),
            onConfirm = {
                vm.removeServer(target.id)
                showDelete = null
            },
            onDismiss = { showDelete = null }
        )
    }
}

@Composable
private fun ExtraKeysEditor(vm: OpenCodeViewModel) {
    val settings by vm.settings.collectAsState()
    var draft by remember(settings.extraKeys) { mutableStateOf(settings.extraKeys) }
    Column {
        Text(stringResource(R.string.extra_keys), style = MaterialTheme.typography.titleSmall)
        Text(
            stringResource(R.string.extra_keys_edit_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(4.dp))
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )
        Spacer(modifier = Modifier.height(4.dp))
        AssistChip(
            onClick = { vm.updateSettings { it.copy(extraKeys = draft) } },
            label = { Text(stringResource(R.string.file_save)) }
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
}

@Composable
private fun RadioRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Spacer(modifier = Modifier.width(8.dp))
        Text(label)
    }
}
