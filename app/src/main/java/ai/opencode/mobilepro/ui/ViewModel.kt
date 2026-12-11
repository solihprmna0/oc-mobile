package ai.opencode.mobilepro.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ai.opencode.mobilepro.data.api.OpenCodeApi
import ai.opencode.mobilepro.data.api.PairingParser
import ai.opencode.mobilepro.data.api.buildManualProfile
import ai.opencode.mobilepro.data.api.redeemPairing
import ai.opencode.mobilepro.data.api.sseEvents
import ai.opencode.mobilepro.data.db.CachedMessage
import ai.opencode.mobilepro.data.db.CachedPart
import ai.opencode.mobilepro.data.db.CachedSession
import ai.opencode.mobilepro.data.db.DatabaseFactory
import ai.opencode.mobilepro.data.model.AgentInfo
import ai.opencode.mobilepro.data.model.ChatMessage
import ai.opencode.mobilepro.data.model.FileEntry
import ai.opencode.mobilepro.data.model.MessagePart
import ai.opencode.mobilepro.data.model.ModelInfo
import ai.opencode.mobilepro.data.model.PermissionRequestInfo
import ai.opencode.mobilepro.data.model.ProviderInfo
import ai.opencode.mobilepro.data.model.ServerProfile
import ai.opencode.mobilepro.data.model.SessionInfo
import ai.opencode.mobilepro.data.model.UsageStats
import ai.opencode.mobilepro.data.store.AppSettings
import ai.opencode.mobilepro.data.store.ServerStore
import ai.opencode.mobilepro.data.store.applyLanguage
import ai.opencode.mobilepro.service.ConnectionService
import ai.opencode.mobilepro.service.PermissionNotifications

/**
 * Real ViewModel backing all screens. StateFlows are consumed via collectAsState().
 * Networking goes through OpenCodeApi; SSE (sseEvents) keeps chat/sessions fresh.
 * Sessions/messages are also cached in Room (best-effort) so cold starts show data fast.
 */
class OpenCodeViewModel(application: Application) : AndroidViewModel(application) {

    private val store = ServerStore(application)
    private val db = DatabaseFactory.create(application)

    private val _profiles = MutableStateFlow<List<ServerProfile>>(emptyList())
    val profiles: StateFlow<List<ServerProfile>> = _profiles.asStateFlow()

    private val _activeProfile = MutableStateFlow<ServerProfile?>(null)
    val activeProfile: StateFlow<ServerProfile?> = _activeProfile.asStateFlow()

    private val _settings = MutableStateFlow(store.settings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _keepAlive = MutableStateFlow(false)
    val keepAlive: StateFlow<Boolean> = _keepAlive.asStateFlow()

    private val _sessions = MutableStateFlow<List<SessionInfo>>(emptyList())
    val sessions: StateFlow<List<SessionInfo>> = _sessions.asStateFlow()

    private val _currentSessionId = MutableStateFlow<String?>(null)
    val currentSessionId: StateFlow<String?> = _currentSessionId.asStateFlow()

    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val _partsByMessage = MutableStateFlow<Map<String, List<MessagePart>>>(emptyMap())
    val partsByMessage: StateFlow<Map<String, List<MessagePart>>> = _partsByMessage.asStateFlow()

    private val _agents = MutableStateFlow<List<AgentInfo>>(emptyList())
    val agents: StateFlow<List<AgentInfo>> = _agents.asStateFlow()

    private val _models = MutableStateFlow<List<ModelInfo>>(emptyList())
    val models: StateFlow<List<ModelInfo>> = _models.asStateFlow()

    private val _providers = MutableStateFlow<List<ProviderInfo>>(emptyList())
    val providers: StateFlow<List<ProviderInfo>> = _providers.asStateFlow()

    private val _selectedAgent = MutableStateFlow<String?>(null)
    val selectedAgent: StateFlow<String?> = _selectedAgent.asStateFlow()

    private val _selectedModel = MutableStateFlow<ModelInfo?>(null)
    val selectedModel: StateFlow<ModelInfo?> = _selectedModel.asStateFlow()

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _usage = MutableStateFlow<UsageStats?>(null)
    val usage: StateFlow<UsageStats?> = _usage.asStateFlow()

    private val _files = MutableStateFlow<List<FileEntry>>(emptyList())
    val files: StateFlow<List<FileEntry>> = _files.asStateFlow()

    private val _currentPath = MutableStateFlow<String?>(null)
    val currentPath: StateFlow<String?> = _currentPath.asStateFlow()

    private val _diffText = MutableStateFlow("")
    val diffText: StateFlow<String> = _diffText.asStateFlow()

    private val _pendingPermission = MutableStateFlow<PermissionRequestInfo?>(null)
    val pendingPermission: StateFlow<PermissionRequestInfo?> = _pendingPermission.asStateFlow()

    /** Queued prompts shown in ChatScreen; each entry is (text, delivery, files). */
    data class QueuedPrompt(val text: String, val delivery: String, val files: List<String>)

    private val _steerQueue = MutableStateFlow<List<QueuedPrompt>>(emptyList())
    val steerQueue: StateFlow<List<QueuedPrompt>> = _steerQueue.asStateFlow()

    private var sseJob: Job? = null
    private var api: OpenCodeApi? = null

    init {
        reloadProfiles()
    }

    // ---------- profiles / settings ----------

    fun reloadProfiles() {
        viewModelScope.launch(Dispatchers.IO) {
            val list = store.profiles()
            _profiles.value = list
            val active = list.firstOrNull { it.id == store.activeId() } ?: list.firstOrNull()
            _activeProfile.value = active
            if (active != null) bindProfile(active)
        }
    }

    fun selectServer(id: String) {
        val target = _profiles.value.firstOrNull { it.id == id } ?: return
        viewModelScope.launch(Dispatchers.IO) {
            store.setActive(id)
            _activeProfile.value = target
            bindProfile(target)
        }
    }

    fun removeServer(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            store.remove(id)
            val list = store.profiles()
            _profiles.value = list
            val active = list.firstOrNull { it.id == store.activeId() } ?: list.firstOrNull()
            _activeProfile.value = active
            if (active != null) bindProfile(active) else {
                api = null; sseJob?.cancel(); _isConnected.value = false
                _sessions.value = emptyList(); _messages.value = emptyList()
            }
        }
    }

    fun pairFromText(text: String, onResult: ((Boolean, String?) -> Unit)? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val link = PairingParser.parse(text)
                if (link == null) {
                    withContext(Dispatchers.Main) { onResult?.invoke(false, null) }
                    return@launch
                }
                val profile = redeemPairing(link)
                store.save(profile)
                store.setActive(profile.id)
                reloadProfiles()
                withContext(Dispatchers.Main) { onResult?.invoke(true, profile.name) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { onResult?.invoke(false, null) }
            }
        }
    }

    fun addManualServer(name: String, url: String, password: String, username: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val profile = buildManualProfile(name, url, password).copy(
                username = username.ifBlank { "opencode" }
            )
            store.save(profile)
            store.setActive(profile.id)
            reloadProfiles()
        }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch(Dispatchers.IO) {
            val current = store.settings()
            val updated = transform(current)
            store.saveSettings(updated)
            _settings.value = updated
            if (updated.languageTag != current.languageTag) {
                applyLanguage(updated.languageTag)
            }
        }
    }

    fun setKeepAlive(enabled: Boolean) {
        _keepAlive.value = enabled
        if (enabled) ConnectionService.start(getApplication()) else ConnectionService.stop(getApplication())
    }

    fun exportBackupJson(): String = store.exportJson()

    fun importBackupJson(json: String): Int {
        val count = store.importJson(json)
        if (count > 0) reloadProfiles()
        return count
    }

    fun currentApi(): OpenCodeApi? = api

    // ---------- binding / SSE ----------

    private fun bindProfile(profile: ServerProfile) {
        sseJob?.cancel()
        api = OpenCodeApi(profile)
        val current = api ?: return
        viewModelScope.launch(Dispatchers.IO) {
            _isLoading.value = true
            val isV2 = runCatching { current.detectProtocol() }.getOrDefault(profile.isV2 ?: true)
            try {
                _isConnected.value = runCatching { current.health() }.getOrDefault(false)
                refreshSessionsInternal(archived = false)
                refreshCatalogInternal()
                ensureSessionLoaded()
            } catch (_: Exception) {
                _isConnected.value = false
            } finally {
                _isLoading.value = false
            }
            startSse(profile, isV2)
        }
    }

    private fun startSse(profile: ServerProfile, isV2: Boolean) {
        sseJob?.cancel()
        sseJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                sseEvents(profile, isV2).collect { ev ->
                    _isConnected.value = true
                    when {
                        ev.type.contains("session.created") || ev.type.contains("session.updated") ||
                            ev.type.contains("session.deleted") || ev.type.contains("session.idle") ||
                            ev.type.contains("session.error") -> {
                            refreshSessionsInternal(archived = false)
                            if (ev.type.contains("session.idle")) {
                                _isBusy.value = false
                                drainQueue()
                            }
                        }
                        ev.type.contains("message.part") || ev.type.contains("message.updated") -> {
                            val sid = ev.sessionID ?: _currentSessionId.value
                            if (sid != null && sid == _currentSessionId.value) {
                                _isBusy.value = true
                                loadMessagesInternal(sid)
                            }
                        }
                        ev.type.contains("permission.asked") -> refreshPermissionsInternal()
                        ev.type.contains("permission.replied") -> _pendingPermission.value = null
                    }
                }
            } catch (_: Exception) {
                // sseEvents retries forever internally; cancellation lands here normally.
            }
        }
    }

    // ---------- sessions / chat ----------

    fun refreshSessions(showArchived: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) { refreshSessionsInternal(showArchived) }
    }

    private suspend fun refreshSessionsInternal(archived: Boolean) {
        val current = api ?: return
        _isLoading.value = true
        try {
            val list = runCatching { current.listSessions(archived) }.getOrDefault(emptyList())
            if (list.isNotEmpty()) {
                _sessions.value = list
                cacheSessions(list)
            } else {
                loadCachedSessions()
            }
        } catch (_: Exception) {
            loadCachedSessions()
        } finally {
            _isLoading.value = false
        }
    }

    fun openSession(id: String) {
        _currentSessionId.value = id
        viewModelScope.launch(Dispatchers.IO) {
            loadMessagesInternal(id)
            _isBusy.value = false
        }
    }

    fun createSession(title: String? = null) {
        val current = api ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { current.createSession(title) }.getOrNull()?.let { created ->
                _sessions.value = listOf(created) + _sessions.value.filter { it.id != created.id }
                cacheSessions(listOf(created))
                openSession(created.id)
            }
        }
    }

    fun forkSession(id: String) {
        val current = api ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { current.forkSession(id) }.getOrNull()?.let { forked ->
                _sessions.value = listOf(forked) + _sessions.value.filter { it.id != forked.id }
                cacheSessions(listOf(forked))
                openSession(forked.id)
            }
        }
    }

    fun archiveSession(id: String, archived: Boolean = true) {
        val current = api ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { current.archiveSession(id, archived) }
            _sessions.value = _sessions.value.map { s ->
                if (s.id == id) s.copy(archived = archived) else s
            }
            cacheSessions(_sessions.value.filter { it.id == id })
        }
    }

    fun deleteSession(id: String) {
        val current = api ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { current.deleteSession(id) }
            _sessions.value = _sessions.value.filter { it.id != id }
            if (_currentSessionId.value == id) {
                _currentSessionId.value = null
                _messages.value = emptyList()
                _partsByMessage.value = emptyMap()
            }
            runCatching { db.sessionDao().delete(_activeProfile.value?.id ?: "", id) }
        }
    }

    fun sendPrompt(text: String, delivery: String = "steer", files: List<String> = emptyList()) {
        val current = api ?: return
        val sid = _currentSessionId.value ?: run {
            // No session yet: create one first, then send.
            viewModelScope.launch(Dispatchers.IO) {
                runCatching { current.createSession(null) }.getOrNull()?.let { created ->
                    _sessions.value = listOf(created) + _sessions.value.filter { it.id != created.id }
                    _currentSessionId.value = created.id
                    sendPromptInternal(created.id, text, delivery, files)
                }
            }
            return
        }
        // Optimistic user bubble so the chat feels instant.
        val optimistic = ChatMessage(
            id = "local-" + System.currentTimeMillis(),
            sessionID = sid, role = "user", text = text, timeCreated = System.currentTimeMillis()
        )
        _messages.value = _messages.value + optimistic
        if (delivery == "queue" && _isBusy.value) {
            _steerQueue.value = _steerQueue.value + QueuedPrompt(text, delivery, files)
        } else {
            sendPromptInternal(sid, text, delivery, files)
        }
    }

    private fun sendPromptInternal(sid: String, text: String, delivery: String, files: List<String>) {
        val current = api ?: return
        _isBusy.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                current.sendPrompt(
                    sessionID = sid, text = text,
                    agent = _selectedAgent.value,
                    providerID = _selectedModel.value?.providerID,
                    modelID = _selectedModel.value?.id,
                    delivery = delivery, files = files
                )
                loadMessagesInternal(sid)
            } catch (_: Exception) {
                _isBusy.value = false
            }
        }
    }

    private fun drainQueue() {
        val next = _steerQueue.value.firstOrNull() ?: return
        _steerQueue.value = _steerQueue.value.drop(1)
        val sid = _currentSessionId.value ?: return
        sendPromptInternal(sid, next.text, "steer", next.files)
    }

    fun removeQueued(index: Int) {
        _steerQueue.value = _steerQueue.value.filterIndexed { i, _ -> i != index }
    }

    fun interrupt() {
        val current = api ?: return
        val sid = _currentSessionId.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { current.interrupt(sid) }
            _isBusy.value = false
            loadMessagesInternal(sid)
        }
    }

    fun compact() {
        val current = api ?: return
        val sid = _currentSessionId.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            _isBusy.value = true
            runCatching { current.compact(sid) }
            loadMessagesInternal(sid)
        }
    }

    fun undoLast() {
        val current = api ?: return
        val sid = _currentSessionId.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { current.revert(sid) }
            loadMessagesInternal(sid)
        }
    }

    fun revertLast() {
        val current = api ?: return
        val sid = _currentSessionId.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { current.revert(sid) }
            loadMessagesInternal(sid)
        }
    }

    // ---------- catalog / permissions ----------

    fun refreshCatalog() {
        viewModelScope.launch(Dispatchers.IO) { refreshCatalogInternal() }
    }

    private suspend fun refreshCatalogInternal() {
        val current = api ?: return
        val agents = runCatching { current.listAgents() }.getOrDefault(emptyList())
        if (agents.isNotEmpty()) _agents.value = agents
        val providers = runCatching { current.listProviders() }.getOrDefault(emptyList())
        if (providers.isNotEmpty()) _providers.value = providers
        val models = runCatching { current.listModels() }.getOrDefault(emptyList())
        if (models.isNotEmpty()) {
            _models.value = models
        } else if (providers.isNotEmpty()) {
            _models.value = providers.flatMap { p -> p.models.map { m -> m.copy(providerID = p.id) } }
        }
        if (_selectedAgent.value == null) _agents.value.firstOrNull()?.let { _selectedAgent.value = it.name }
        if (_selectedModel.value == null) _models.value.firstOrNull()?.let { _selectedModel.value = it }
    }

    fun setAgent(name: String) {
        _selectedAgent.value = name
        val current = api ?: return
        val sid = _currentSessionId.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { current.setSessionAgent(sid, name) }
        }
    }

    fun setModel(providerID: String, id: String) {
        _selectedModel.value = ModelInfo(providerID = providerID, id = id)
        val current = api ?: return
        val sid = _currentSessionId.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { current.setSessionModel(sid, providerID, id) }
        }
    }

    fun refreshPermissions() {
        viewModelScope.launch(Dispatchers.IO) { refreshPermissionsInternal() }
    }

    private suspend fun refreshPermissionsInternal() {
        val current = api ?: return
        runCatching { current.listPermissions() }.getOrNull()?.let { list ->
            _pendingPermission.value = list.firstOrNull()
            // Surface an actionable notification (Approve/Always/Reject) so a
            // permission asked while the app is in the background is answerable
            // without reopening it. Best-effort: notification permission may
            // not be granted yet on Android 13+.
            list.firstOrNull()?.let { req ->
                runCatching {
                    val title = _sessions.value.firstOrNull { it.id == req.sessionID }?.title.orEmpty()
                    PermissionNotifications.notify(getApplication(), req, title)
                }
            }
        }
    }

    fun replyPermission(req: PermissionRequestInfo, decision: String) {
        val current = api ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { current.replyPermission(req.sessionID, req.id, decision) }
            _pendingPermission.value = null
        }
    }

    fun dismissPermissionDialog() {
        _pendingPermission.value = null
    }

    // ---------- files / usage / diff ----------

    fun loadFiles(path: String?) {
        val current = api ?: return
        viewModelScope.launch(Dispatchers.IO) {
            _isLoading.value = true
            try {
                _files.value = runCatching { current.listFiles(path) }.getOrDefault(emptyList())
                _currentPath.value = path
            } finally { _isLoading.value = false }
        }
    }

    fun findFiles(pattern: String) {
        val current = api ?: return
        viewModelScope.launch(Dispatchers.IO) {
            _isLoading.value = true
            try {
                _files.value = runCatching { current.findFiles(pattern) }.getOrDefault(emptyList())
            } finally { _isLoading.value = false }
        }
    }

    fun loadDiff(sessionId: String? = null) {
        val current = api ?: return
        val sid = sessionId ?: _currentSessionId.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            _diffText.value = runCatching { current.sessionDiff(sid) }.getOrDefault("")
        }
    }

    fun loadUsage() {
        val current = api ?: return
        viewModelScope.launch(Dispatchers.IO) {
            _isLoading.value = true
            try {
                _usage.value = runCatching { current.usageStats() }.getOrNull()
            } finally { _isLoading.value = false }
        }
    }

    // ---------- internals ----------

    private fun ensureSessionLoaded() {
        val cur = _currentSessionId.value
        if (cur != null) {
            viewModelScope.launch(Dispatchers.IO) { loadMessagesInternal(cur) }
        } else {
            _sessions.value.firstOrNull()?.id?.let { openSession(it) }
        }
    }

    private suspend fun loadMessagesInternal(sessionID: String) {
        val current = api ?: return
        val msgs = runCatching { current.listMessages(sessionID, 100) }.getOrDefault(emptyList())
        val serverId = _activeProfile.value?.id ?: ""
        if (msgs.isNotEmpty()) {
            _messages.value = msgs
            val partsMap = mutableMapOf<String, List<MessagePart>>()
            for (m in msgs) {
                runCatching { current.listParts(sessionID, m.id) }.getOrNull()?.let { parts ->
                    if (parts.isNotEmpty()) partsMap[m.id] = parts
                }
            }
            _partsByMessage.value = partsMap
            cacheMessages(msgs, partsMap, serverId)
        } else {
            // Fall back to Room cache (works offline / cold start).
            runCatching {
                val cached = db.messageDao().messages(sessionID, serverId)
                cached.collectCount { list ->
                    _messages.value = list.map { cm ->
                        ChatMessage(id = cm.id, sessionID = cm.sessionID, role = cm.role, text = cm.text, timeCreated = cm.timeCreated)
                    }
                }
            }
        }
    }

    private suspend fun cacheSessions(list: List<SessionInfo>) {
        val serverId = _activeProfile.value?.id ?: return
        runCatching {
            db.sessionDao().upsertSessions(list.map { s ->
                CachedSession(
                    id = s.id, title = s.title, parentID = s.parentID, directory = s.directory,
                    timeUpdated = s.timeUpdated, archived = s.archived, cost = s.cost,
                    tokensInput = s.tokensInput, tokensOutput = s.tokensOutput,
                    serverId = serverId
                )
            })
        }
    }

    private suspend fun loadCachedSessions() {
        val serverId = _activeProfile.value?.id ?: return
        runCatching {
            db.sessionDao().sessions(serverId).collectCount { list ->
                if (list.isNotEmpty()) {
                    _sessions.value = list.map { c ->
                        SessionInfo(
                            id = c.id, title = c.title, parentID = c.parentID, directory = c.directory,
                            timeUpdated = c.timeUpdated, archived = c.archived, cost = c.cost,
                            tokensInput = c.tokensInput, tokensOutput = c.tokensOutput
                        )
                    }
                }
            }
        }
    }

    private suspend fun cacheMessages(
        msgs: List<ChatMessage>,
        partsMap: Map<String, List<MessagePart>>,
        serverId: String
    ) {
        runCatching {
            db.messageDao().upsertMessages(msgs.map { m ->
                CachedMessage(id = m.id, sessionID = m.sessionID, role = m.role, text = m.text, timeCreated = m.timeCreated, serverId = serverId)
            })
            val allParts = partsMap.values.flatten()
            if (allParts.isNotEmpty()) {
                db.partDao().upsertParts(allParts.map { p ->
                    CachedPart(id = p.id, messageID = p.messageID, type = p.type, textSummary = p.text?.take(512), tool = p.tool, state = p.state, serverId = serverId)
                })
            }
        }
    }

    override fun onCleared() {
        sseJob?.cancel()
        super.onCleared()
    }
}

/** Collects the first emission(s) of a Flow, then cancels — used for Room one-shot reads. */
private suspend fun <T> kotlinx.coroutines.flow.Flow<List<T>>.collectCount(block: (List<T>) -> Unit) {
    var count = 0
    collect { list ->
        block(list)
        count++
        if (count >= 1) throw kotlinx.coroutines.CancellationException("one-shot")
    }
}
