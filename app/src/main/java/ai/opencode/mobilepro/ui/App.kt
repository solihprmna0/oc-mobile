package ai.opencode.mobilepro.ui

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ai.opencode.mobilepro.R
import ai.opencode.mobilepro.TerminalKeyBus
import ai.opencode.mobilepro.data.model.ServerProfile
import ai.opencode.mobilepro.data.store.AppSettings
import ai.opencode.mobilepro.terminal.ExtraKeysBar
import ai.opencode.mobilepro.terminal.LocalPty
import ai.opencode.mobilepro.terminal.RemotePtyClient
import ai.opencode.mobilepro.terminal.RemotePtyHandle
import ai.opencode.mobilepro.terminal.TERMINAL_THEMES
import ai.opencode.mobilepro.terminal.TerminalBuffer
import ai.opencode.mobilepro.terminal.TerminalThemeDef
import ai.opencode.mobilepro.terminal.TerminalView
import ai.opencode.mobilepro.terminal.terminalThemeByName
import java.io.File

// =====================================================================
// Root
// =====================================================================

private enum class Tab(val route: String, @androidx.annotation.StringRes val labelRes: Int, val icon: ImageVector) {
    Chat("chat", R.string.tab_chat, Icons.AutoMirrored.Filled.Chat),
    Sessions("sessions", R.string.tab_sessions, Icons.AutoMirrored.Filled.List),
    Terminal("terminal", R.string.tab_terminal, Icons.Filled.Terminal),
    Files("files", R.string.tab_files, Icons.Filled.Folder),
    Dashboard("dashboard", R.string.tab_dashboard, Icons.Filled.Dashboard),
    Settings("settings", R.string.settings_title, Icons.Filled.Settings)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppRoot() {
    val vm: OpenCodeViewModel = viewModel()
    // Android 13+: POST_NOTIFICATIONS must be granted at runtime, otherwise
    // the keep-alive foreground service and permission notifications stay
    // invisible (manifest declaration alone is not enough). Request once.
    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* result is best-effort; notifications degrade silently if denied */ }
    LaunchedEffect(Unit) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            notifLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    val settings by vm.settings.collectAsState()
    val activeProfile by vm.activeProfile.collectAsState()
    val isConnected by vm.isConnected.collectAsState()
    var currentTab by remember { mutableStateOf(Tab.Chat) }
    val snackbarHostState = remember { SnackbarHostState() }

    OpenCodeMobileProTheme(themeMode = settings.themeMode) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isConnected) Color(0xFF22C55E) else Color(0xFFEF4444)
                                    )
                            )
                            Spacer(modifier = Modifier.size(8.dp))
                            Column {
                                Text(
                                    text = stringResource(R.string.app_name),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = activeProfile?.name?.ifBlank { activeProfile?.url.orEmpty() }
                                        ?: stringResource(R.string.status_disconnected),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        titleContentColor = MaterialTheme.colorScheme.onSurface
                    ),
                    actions = {
                        IconButton(onClick = { currentTab = Tab.Settings }) {
                            Icon(
                                Icons.Filled.Settings,
                                contentDescription = stringResource(R.string.settings_title)
                            )
                        }
                    }
                )
            },
            bottomBar = {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Tab.entries.forEach { tab ->
                        val selected = currentTab == tab
                        NavigationBarItem(
                            icon = { Icon(tab.icon, contentDescription = stringResource(tab.labelRes)) },
                            label = { Text(stringResource(tab.labelRes), style = MaterialTheme.typography.labelSmall) },
                            selected = selected,
                            onClick = { currentTab = tab },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        )
                    }
                }
            },
            snackbarHost = { SnackbarHost(snackbarHostState) }
        ) { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                when (currentTab) {
                    Tab.Chat -> ChatScreen(vm, onOpenSettings = { currentTab = Tab.Settings })
                    Tab.Sessions -> SessionsScreen(vm, onOpenSession = { currentTab = Tab.Chat })
                    Tab.Terminal -> TerminalTab(vm, modifier = Modifier.fillMaxSize())
                    Tab.Files -> FilesScreen(vm)
                    Tab.Dashboard -> DashboardScreen(vm)
                    Tab.Settings -> SettingsScreen(vm)
                }
            }
        }
    }
}

@Composable
fun ScreenHeader(title: String, subtitle: String? = null, modifier: Modifier = Modifier) {
    Column(modifier = modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(text = title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        subtitle?.let {
            Text(text = it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun ConfirmDialog(
    title: String,
    body: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier,
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = { Text(body, style = MaterialTheme.typography.bodyMedium) },
        confirmButton = {
            TextButton(onClick = { onConfirm(); onDismiss() }) {
                Text(confirmLabel, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}

@Composable
fun RememberTextExportLauncher(): (String, String) -> Unit {
    val context = LocalContext.current
    var pendingText by remember { mutableStateOf("") }
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
        onResult = { uri ->
            if (uri != null && pendingText.isNotBlank()) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { it.write(pendingText.toByteArray(Charsets.UTF_8)) }
                }.onSuccess {
                    Toast.makeText(context, R.string.backup_exported, Toast.LENGTH_SHORT).show()
                }.onFailure {
                    Toast.makeText(context, R.string.backup_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
    )
    return { fileName, text ->
        pendingText = text
        launcher.launch(fileName)
    }
}

@Composable
fun RememberVoiceLauncher(onResult: (String) -> Unit): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
            if (!spoken.isNullOrBlank()) onResult(spoken)
        }
    }
    return {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak…")
        }
        runCatching { launcher.launch(intent) }.onFailure {
            Toast.makeText(context, R.string.error_generic, Toast.LENGTH_SHORT).show()
        }
    }
}

@Composable
fun RememberFilePickerLauncher(onResult: (List<String>) -> Unit): () -> Unit {
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) onResult(uris.map { it.toString() })
    }
    return { launcher.launch(arrayOf("*/*")) }
}

// =====================================================================
// Terminal tab (local phone shell + remote VPS shell)
// =====================================================================

/** Live sessions shared with ExtraKeysBar (rendered above the panes). */
private var localPtyRef: LocalPty? = null
private var remoteHandleRef: RemotePtyHandle? = null
private var remoteScopeRef: kotlinx.coroutines.CoroutineScope? = null

private fun terminalWriteActive(bytes: ByteArray, mode: Int) {
    // mode 0 = Local phone shell, mode 1 = Remote VPS shell
    if (mode == 0) {
        runCatching { localPtyRef?.writeInput(bytes) }
    } else {
        val handle = remoteHandleRef
        val scope = remoteScopeRef
        if (handle != null && scope != null) {
            scope.launch(Dispatchers.IO) { runCatching { handle.send(bytes) } }
        }
    }
}

private fun extraKeyBytes(key: String, ctrl: Boolean, alt: Boolean): ByteArray {
    val raw: ByteArray = when (key.uppercase()) {
        "ESC" -> byteArrayOf(0x1B)
        "TAB" -> byteArrayOf(0x09)
        "ENTER", "CR" -> byteArrayOf(0x0D)
        "DEL", "BKSP", "BACKSPACE" -> byteArrayOf(0x7F)
        "UP" -> "[A".toByteArray(Charsets.UTF_8)
        "DOWN" -> "[B".toByteArray(Charsets.UTF_8)
        "RIGHT" -> "[C".toByteArray(Charsets.UTF_8)
        "LEFT" -> "[D".toByteArray(Charsets.UTF_8)
        "HOME" -> byteArrayOf(0x01)
        "END" -> byteArrayOf(0x05)
        "PGUP" -> "[5~".toByteArray(Charsets.UTF_8)
        "PGDN" -> "[6~".toByteArray(Charsets.UTF_8)
        else -> key.toByteArray(Charsets.UTF_8)
    }
    val prefixed = if (ctrl && raw.isNotEmpty()) {
        val b = raw[0].toInt() and 0xFF
        val ctrlByte = when {
            b in 0x40..0x5F -> (b - 0x40).toByte()
            b in 0x61..0x7A -> (b - 0x60).toByte()
            b == 0x5B -> 0x1B
            b == 0x5D -> 0x1D
            b == 0x5E -> 0x1E
            b == 0x5F -> 0x1F
            else -> raw[0]
        }
        byteArrayOf(ctrlByte) + raw.drop(1).toByteArray()
    } else raw
    return if (alt) byteArrayOf(0x1B) + prefixed else prefixed
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TerminalTab(vm: OpenCodeViewModel, modifier: Modifier = Modifier) {
    val settings by vm.settings.collectAsState()
    var mode by remember { mutableStateOf(0) } // 0 = Local (phone), 1 = Remote (VPS)
    var ctrlActive by remember { mutableStateOf(false) }
    var altActive by remember { mutableStateOf(false) }
    val keys = remember(settings.extraKeys) {
        settings.extraKeys.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            .ifEmpty { listOf("ESC", "TAB", "CTRL", "ALT", "-", "/", "|", "~") }
    }
    val termTheme: TerminalThemeDef = terminalThemeByName(settings.terminalTheme.ifBlank { "catppuccin" })
    val themeName = settings.terminalTheme.ifBlank { "catppuccin" }

    Column(modifier = modifier.fillMaxSize()) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 2.dp
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.tab_terminal),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = themeName.uppercase(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    val options = listOf(
                        stringResource(R.string.terminal_local) to Icons.Filled.PhoneAndroid,
                        stringResource(R.string.terminal_vps) to Icons.Filled.Cloud
                    )
                    options.forEachIndexed { idx, (label, icon) ->
                        SegmentedButton(
                            selected = mode == idx,
                            onClick = { mode = idx },
                            shape = SegmentedButtonDefaults.itemShape(index = idx, count = options.size),
                            icon = {
                                SegmentedButtonDefaults.Icon(active = mode == idx) {
                                    Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                            }
                        ) { Text(label, style = MaterialTheme.typography.labelLarge) }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (mode == 0) {
                LocalTerminalPane(
                    theme = termTheme, settings = settings,
                    ctrlActive = ctrlActive, altActive = altActive,
                    onToggleCtrl = { ctrlActive = !ctrlActive },
                    onToggleAlt = { altActive = !altActive }
                )
            } else {
                RemoteTerminalPane(vm = vm, theme = termTheme, settings = settings)
            }
        }

        ExtraKeysBar(
            keys = keys,
            ctrlActive = ctrlActive,
            altActive = altActive,
            onKey = { key ->
                when (key.uppercase()) {
                    "CTRL" -> ctrlActive = !ctrlActive
                    "ALT" -> altActive = !altActive
                    else -> {
                        val bytes = extraKeyBytes(key, ctrlActive, altActive)
                        terminalWriteActive(bytes, mode)
                        ctrlActive = false; altActive = false
                    }
                }
            },
            onToggleCtrl = { ctrlActive = !ctrlActive },
            onToggleAlt = { altActive = !altActive },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun LocalTerminalPane(
    theme: TerminalThemeDef,
    settings: AppSettings,
    ctrlActive: Boolean,
    altActive: Boolean,
    onToggleCtrl: () -> Unit,
    onToggleAlt: () -> Unit
) {
    val context = LocalContext.current
    val buffer = remember { TerminalBuffer() }
    var session by remember { mutableStateOf<LocalPty?>(null) }
    var alive by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    fun startShell() {
        scope.launch {
            val homeDir = File(context.filesDir, "home").apply { mkdirs() }
            val env = mapOf(
                "TERM" to "xterm-256color",
                "HOME" to homeDir.absolutePath,
                "PATH" to "/system/bin:/system/xbin:/data/data/com.termux/files/usr/bin:/data/local/tmp",
                "SHELL" to "/system/bin/sh",
                "PS1" to "\\u@\\h:\\w\\$ "
            )
            val pty = withContext(Dispatchers.IO) {
                runCatching { LocalPty.open(homeDir.absolutePath, env, 24, 80) }.getOrNull()
            }
            session = pty
            localPtyRef = pty
            alive = pty?.isAlive ?: false
            if (pty == null) {
                buffer.append(("\r\n" + context.getString(R.string.terminal_local_unavailable) + "\r\n").toByteArray(Charsets.UTF_8))
            } else {
                // Initial newline so the prompt appears immediately.
                runCatching { withContext(Dispatchers.IO) { pty.writeInput("\r\n".toByteArray(Charsets.UTF_8)) } }
                scope.launch(Dispatchers.IO) {
                    while (isActive && pty.isAlive) {
                        val data = runCatching { pty.readAvailable(8192) }.getOrDefault(ByteArray(0))
                        if (data.isNotEmpty()) {
                            buffer.append(data)
                            withContext(Dispatchers.Main) { tick++ }
                        } else {
                            delay(30)
                        }
                    }
                    withContext(Dispatchers.Main) { alive = false; tick++ }
                }
            }
        }
    }

    LaunchedEffect(Unit) { startShell() }

    DisposableEffect(Unit) {
        val handler: (Int, Boolean) -> Boolean = { keyCode, down ->
            if (!down) {
                false
            } else when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> { onToggleCtrl(); true }
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    val bytes = if (ctrlActive) byteArrayOf(0x01) else "[B".toByteArray(Charsets.UTF_8)
                    runCatching { session?.writeInput(bytes) }
                    true
                }
                else -> false
            }
        }
        TerminalKeyBus.volumeHandler = handler
        onDispose {
            if (TerminalKeyBus.volumeHandler == handler) TerminalKeyBus.volumeHandler = null
            // Clear the stale ref BEFORE nulling session (order matters:
            // after `session = null` the identity check can never match).
            if (localPtyRef == session) localPtyRef = null
            runCatching { session?.close() }
            session = null
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 1.dp
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.terminal_title_local),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (alive) Color(0xFF22C55E) else Color(0xFFEF4444))
                    )
                    Text(
                        text = if (alive) stringResource(R.string.terminal_connected)
                        else stringResource(R.string.terminal_disconnected),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    IconButton(onClick = { buffer.clear(); tick++ }) {
                        Icon(Icons.Filled.DeleteSweep, contentDescription = stringResource(R.string.terminal_clear))
                    }
                    IconButton(onClick = {
                        runCatching { session?.close() }
                        session = null; localPtyRef = null
                        startShell()
                    }) {
                        Icon(Icons.Filled.RestartAlt, contentDescription = stringResource(R.string.terminal_restart))
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            // tick is read to force recomposition alongside buffer.version polling
            val unused = tick
            TerminalView(
                buffer = buffer,
                theme = theme,
                fontScale = settings.fontScale,
                onInput = { bytes -> runCatching { session?.writeInput(bytes) } },
                modifier = Modifier.fillMaxSize(),
                onSizeChanged = { cols, rows -> runCatching { session?.resize(rows, cols) } }
            )
        }
    }
}

@Composable
private fun RemoteTerminalPane(
    vm: OpenCodeViewModel,
    theme: TerminalThemeDef,
    settings: AppSettings
) {
    val profile by vm.activeProfile.collectAsState()
    val context = LocalContext.current
    val buffer = remember { TerminalBuffer() }
    var ctrlActive by remember { mutableStateOf(false) }
    var connected by remember { mutableStateOf(false) }
    var connecting by remember { mutableStateOf(false) }
    var ptyId by remember { mutableStateOf<String?>(null) }
    var handle by remember { mutableStateOf<RemotePtyHandle?>(null) }
    val scope = rememberCoroutineScope()

    fun disconnect() {
        scope.launch {
            val h = handle
            val id = ptyId
            val api = vm.currentApi()
            runCatching { h?.close() }
            if (api != null && id != null) {
                runCatching { withContext(Dispatchers.IO) { api.deletePty(id) } }
            }
            handle = null
            remoteHandleRef = null
            remoteScopeRef = null
            connected = false
            ptyId = null
        }
    }

    fun connect() {
        val current = profile ?: return
        val api = vm.currentApi() ?: return
        if (connecting) return
        connecting = true
        scope.launch {
            try {
                val id = withContext(Dispatchers.IO) { api.createPty() }
                ptyId = id
                val client = RemotePtyClient(current, current.isV2 ?: true)
                val h = withContext(Dispatchers.IO) {
                    client.connect(id) { data -> buffer.append(data) }
                }
                handle = h
                remoteHandleRef = h
                remoteScopeRef = scope
                connected = true
            } catch (e: Exception) {
                connected = false
                buffer.append(("\r\n" + (e.message ?: "connect failed") + "\r\n").toByteArray(Charsets.UTF_8))
                Toast.makeText(context, R.string.error_generic, Toast.LENGTH_SHORT).show()
            } finally {
                connecting = false
            }
        }
    }

    LaunchedEffect(profile?.id) {
        if (profile != null && !connected && !connecting) connect()
    }

    DisposableEffect(Unit) {
        val volumeHandler: (Int, Boolean) -> Boolean = { keyCode, down ->
            if (!down) {
                false
            } else when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> { ctrlActive = !ctrlActive; true }
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    val bytes = if (ctrlActive) byteArrayOf(0x01) else "[B".toByteArray(Charsets.UTF_8)
                    val h = handle
                    if (h != null) {
                        scope.launch(Dispatchers.IO) { runCatching { h.send(bytes) } }
                    }
                    true
                }
                else -> false
            }
        }
        TerminalKeyBus.volumeHandler = volumeHandler
        onDispose {
            if (TerminalKeyBus.volumeHandler == volumeHandler) TerminalKeyBus.volumeHandler = null
            scope.launch { runCatching { handle?.close() } }
            if (remoteHandleRef == handle) { remoteHandleRef = null; remoteScopeRef = null }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 1.dp
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.terminal_title_vps),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    connecting -> Color(0xFFF59E0B)
                                    connected -> Color(0xFF22C55E)
                                    else -> Color(0xFFEF4444)
                                }
                            )
                    )
                    Text(
                        text = when {
                            connecting -> stringResource(R.string.terminal_connecting)
                            connected -> stringResource(R.string.terminal_connected)
                            else -> stringResource(R.string.terminal_disconnected)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    IconButton(onClick = { buffer.clear() }) {
                        Icon(Icons.Filled.DeleteSweep, contentDescription = stringResource(R.string.terminal_clear))
                    }
                    IconButton(onClick = { if (connected) disconnect() else connect() }) {
                        Icon(
                            if (connected) Icons.Filled.LinkOff else Icons.Filled.Link,
                            contentDescription = stringResource(
                                if (connected) R.string.terminal_disconnected else R.string.terminal_reconnect
                            )
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            TerminalView(
                buffer = buffer,
                theme = theme,
                fontScale = settings.fontScale,
                onInput = { bytes ->
                    val h = handle
                    if (h != null) {
                        scope.launch(Dispatchers.IO) { runCatching { h.send(bytes) } }
                    }
                },
                modifier = Modifier.fillMaxSize(),
                onSizeChanged = { cols, rows ->
                    runCatching { handle?.resize(cols, rows) }
                }
            )
        }
    }
}
