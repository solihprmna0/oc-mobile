# OPENCODE MOBILE PRO — INTER-MODULE CONTRACT (binding for all sub-agents)

Root: `/data/workspace/OpenCodeMobilePro`, package `ai.opencode.mobilepro`.
Single module `:app`. Java 17, Kotlin 2.0.21, AGP 8.7.3, compileSdk/targetSdk 35, minSdk 28.
Deps already in `app/build.gradle.kts`: core-ktx, appcompat, lifecycle, activity-compose,
Compose BOM 2024.10.01 (material3, icons-extended), coroutines 1.9.0, kotlinx-serialization 1.7.3,
OkHttp 4.12 + okhttp-sse, Room 2.6.1 + KSP, security-crypto, Glance, ZXing core.
`namespace=ai.opencode.mobilepro`, `abiFilters=arm64-v8a, armeabi-v7a`, CMake at `app/src/main/cpp/CMakeLists.txt`.
DO NOT change gradle files. DO NOT edit other agents' files. Only create your assigned files.

## Verified server protocol (from reference repos in /data/tmp/opencode-refs)
- V2: `GET /api/info` (health), SSE `GET /api/event`, REST under `/api/...`, responses wrapped `{"data": ...}`.
  Prompt: `POST /api/session/{id}/prompt` body `{id, text, delivery:"steer"|"queue", resume:true, files:[{uri,name?}], agents:[{name}]}`.
  Also set agent/model via `POST /api/session/{id}/agent {agent}` and `POST /api/session/{id}/model {model:{providerID,id,variant?}}`.
  PTY: `POST /api/pty {title?,cwd?}` -> `{data:{id,...}}`; `POST /api/pty/{id}/connect-token` header `x-opencode-ticket: 1` -> `{data:{ticket}}`;
  WS `GET {ws}/api/pty/{id}/connect?ticket=...&cursor=...`; resize `PUT /api/pty/{id} {size:{cols,rows}}`; delete `DELETE /api/pty/{id}`.
  Permission: `GET /api/permission/request`; reply `POST /api/session/{sid}/permission/{rid}/reply {decision:"once"|"always"|"reject", message?}`.
  Files: `GET /api/fs/list?path=...`, `GET /api/fs/read/{path}` (path appended), `GET /api/fs/find?pattern=`; diff `GET /api/session/{id}/diff`.
  Pairing redeem: `GET {origin}/auth/connect/{code}` (no redirect, no auth) -> `{token}`; token becomes Basic password (user `opencode`).
- V1 fallback: `GET /global/health`, SSE `GET /global/event`, REST without `/api` prefix (`/session`, `/pty`, ...),
  prompt `POST /session/{id}/message {parts:[{type:"text",text}]}` (best effort), PTY ticket `POST /pty/{id}/connect-token`, WS `/pty/{id}/connect`.
- SSE events (both): type strings like `session.created`, `session.updated`, `session.idle`, `session.error`,
  `message.updated`, `message.part.updated`, `message.part.delta`, `permission.asked`, `permission.replied`,
  `server.connected`, `session.deleted`. Payload shape varies: `{type, properties|data}` — parse defensively with JsonObject.
- Auth: `Authorization: Basic base64(user:password)` where user=`opencode`, password = pairing token or `OPENCODE_SERVER_PASSWORD`.
- Pairing payload formats to decode (paste/QR/deep link): JSON `{"code","urls","name"?}`;
  `https://opencode.ai/pair#<base64url-json>`; `opencode://pair?code=..&url=..` (repeatable `url`, optional `name`);
  `{origin}/auth/connect/{code}` URL. Code charset `[A-Za-z0-9_-]+`. Never log codes/tokens.

## File ownership (create EXACTLY these; others forbidden)
- Agent A (data): `data/model/Models.kt`, `data/db/AppDatabase.kt` (+entities/daos in same file allowed),
  `data/store/ServerStore.kt`, `data/api/OpenCodeApi.kt`, `data/api/Pairing.kt`, `data/api/SseClient.kt`
- Agent B (terminal): `terminal/LocalPty.kt`, `terminal/TerminalScreen.kt` (emulator buffer+renderer),
  `terminal/RemotePty.kt`, `terminal/ExtraKeysBar.kt`, `app/src/main/cpp/CMakeLists.txt`, `app/src/main/cpp/pty_bridge.c`
- Agent C (UI): `ui/App.kt`, `ui/ChatScreen.kt`, `ui/SessionsScreen.kt`, `ui/SettingsScreen.kt`, `ui/DashboardScreen.kt`,
  `ui/FilesScreen.kt`, `ui/Theme.kt`, `service/ConnectionService.kt`, `service/PermissionReceiver.kt`,
  `widget/StatusWidget.kt`, `MainActivity.kt`, `ShareReceiverActivity.kt`
- Orchestrator (me): `AndroidManifest.xml`, `res/values/strings.xml`, `res/values-in/strings.xml`,
  launcher icons, `res/xml/widget_info.xml`, `res/xml/network_security_config.xml`, `res/xml/file_paths.xml`, README.

## Canonical model API (Agent A defines; B and C consume — signature must match exactly)
Package `ai.opencode.mobilepro.data.model` in `Models.kt`:
```kotlin
@Serializable data class ServerProfile(val id:String, val name:String, val url:String, val username:String="opencode",
  val password:String="", val alternateUrls:List<String>=emptyList(), val isV2:Boolean?=null, val lastConnectedAt:Long=0L)
@Serializable data class SessionInfo(val id:String, val title:String="", val parentID:String?=null,
  val directory:String?=null, val timeCreated:Long=0L, val timeUpdated:Long=0L, val archived:Boolean=false,
  val cost:Double=0.0, val tokensInput:Long=0L, val tokensOutput:Long=0L, val tokensReasoning:Long=0L)
@Serializable data class ChatMessage(val id:String, val sessionID:String, val role:String, val text:String="",
  val timeCreated:Long=0L, val agent:String?=null, val modelID:String?=null, val providerID:String?=null)
@Serializable data class MessagePart(val id:String, val messageID:String="", val type:String, val text:String?=null,
  val tool:String?=null, val callID:String?=null, val state:String?=null, val input:String?=null, val output:String?=null,
  val title:String?=null)
@Serializable data class AgentInfo(val name:String, val description:String?=null, val mode:String?=null, val builtIn:Boolean=true)
@Serializable data class ModelInfo(val providerID:String, val id:String, val name:String?=null, val contextLimit:Long=0L)
@Serializable data class ProviderInfo(val id:String, val name:String?=null, val models:List<ModelInfo>=emptyList())
@Serializable data class PermissionRequestInfo(val id:String, val sessionID:String, val permission:String="",
  val patterns:List<String>=emptyList(), val metadata:String="", val always:List<String>=emptyList(), val toolMessageID:String?=null)
@Serializable data class FileEntry(val name:String, val path:String, val type:String, val size:Long=0L)
@Serializable data class UsageStats(val totalInputTokens:Long, val totalOutputTokens:Long, val totalCost:Double,
  val perModel:Map<String,Long>, val perDayInput:Map<String,Long>, val perDayOutput:Map<String,Long>)
data class SseEvent(val type:String, val sessionID:String?, val messageID:String?, val part:MessagePart?,
  val text:String?, val raw:JsonObject)
```
Helpers in Models.kt: `fun Modifier.stableKey()` NOT here (UI). Models file must also contain:
`val AppJson = Json { ignoreUnknownKeys=true; isLenient=true; encodeDefaults=true }`

`data/api/OpenCodeApi.kt` class `OpenCodeApi(profile: ServerProfile, rootDirectory: String? = null)`:
- `suspend fun detectProtocol(): Boolean` (true=V2; probes /api/info then /global/health)
- `suspend fun health(): Boolean`
- `suspend fun listSessions(archived: Boolean=false): List<SessionInfo>`
- `suspend fun createSession(title: String?=null, parentID: String?=null): SessionInfo`
- `suspend fun getSession(id: String): SessionInfo`
- `suspend fun deleteSession(id: String)`
- `suspend fun forkSession(id: String): SessionInfo`
- `suspend fun archiveSession(id: String, archived: Boolean=true)`
- `suspend fun listMessages(sessionID: String, limit: Int=100): List<ChatMessage>`
- `suspend fun listParts(sessionID: String, messageID: String): List<MessagePart>`
- `suspend fun sendPrompt(sessionID: String, text: String, agent: String?, providerID: String?, modelID: String?, delivery: String="steer", files: List<String>=emptyList())` // files = file:// uris
- `suspend fun interrupt(sessionID: String)`
- `suspend fun compact(sessionID: String)`
- `suspend fun revert(sessionID: String): Boolean` / `fun undoLast(sessionID: String): Boolean` alias acceptable if both present — provide both.
- `suspend fun listAgents(): List<AgentInfo>`; `suspend fun listProviders(): List<ProviderInfo>`; `suspend fun listModels(): List<ModelInfo>`
- `suspend fun setSessionAgent(sessionID: String, agent: String)`; `suspend fun setSessionModel(sessionID: String, providerID: String, modelID: String)`
- `suspend fun listPermissions(): List<PermissionRequestInfo>`; `suspend fun replyPermission(sessionID: String, requestID: String, decision: String, message: String?=null)` // decision: once|always|reject
- `suspend fun listFiles(path: String?=null): List<FileEntry>`; `suspend fun readFile(path: String): String`; `suspend fun findFiles(pattern: String): List<FileEntry>`
- `suspend fun sessionDiff(sessionID: String): String`
- `suspend fun usageStats(): UsageStats` // aggregate from sessions+messages; best-effort, never throw on partial
- `suspend fun createPty(title: String?=null, cwd: String?=null): String` // returns pty id
- `suspend fun ptyConnectToken(ptyId: String): String`
- `suspend fun resizePty(ptyId: String, cols: Int, rows: Int)`
- `suspend fun deletePty(ptyId: String)`
- internal: OkHttp client with auth interceptor (Basic base64(user:pass) when password non-blank), timeouts 15s/30s,
  `normalizeBase(url)`: trim, strip trailing `/`, ensure scheme (default https if contains '.' else http... actually: if no scheme, prepend `https://`).
  V1 paths: strip `/api` prefix. V2 responses: unwrap `data` if present. All parse defensively (runCatching → defaults).

`data/api/Pairing.kt`:
- `object PairingParser { fun parse(text: String): PairingLink? }`
- `data class PairingLink(val origin: String, val code: String, val alternateOrigins: List<String>=emptyList(), val name: String?=null)`
- `suspend fun redeemPairing(link: PairingLink): ServerProfile` // GET /auth/connect/{code} per origin, first success wins; then GET /api/info for reported urls (best effort)
- `fun buildManualProfile(name: String, url: String, password: String): ServerProfile`

`data/api/SseClient.kt`:
- `class SseConnection(private val api: OpenCodeApi)` — hmm, simpler: object/function:
  `fun sseEvents(profile: ServerProfile, isV2: Boolean, directory: String?=null): Flow<SseEvent>` top-level fun in SseClient.kt,
  using OkHttp EventSources. Reconnect with exponential backoff 1s→30s inside the flow (retry forever while collecting).
  Parse each event JSON generically (type/properties|data/sessionID/messageID/part/text). Build `SseEvent`.

`data/db/AppDatabase.kt`: Room DB `Database` named `OpenCodeDatabase`, entities:
`CachedSession(id,title,parentID,directory,timeUpdated,archived,cost,tokensInput,tokensOutput,serverId)` PK id (composite with serverId: PK(id,serverId)),
`CachedMessage(id,sessionID,role,text,timeCreated,serverId)` PK id,
`CachedPart(id,messageID,type,textSummary,tool,state,serverId)` PK id.
DAOs: `sessionDao(): SessionDao`, `messageDao(): MessageDao`, `partDao(): PartDao` with Flow queries + suspend upserts + paged message query `messagesPaged(sessionID, limit, offset)`.
`object DatabaseFactory { fun create(ctx: Context): OpenCodeDatabase }` singleton in-memory instance.

`data/store/ServerStore.kt`: `class ServerStore(ctx: Context)` using EncryptedSharedPreferences ("ocmp_servers", MasterKey AES256_GCM) fallback to plain prefs on failure.
- `fun profiles(): List<ServerProfile>`; `fun save(profile: ServerProfile)`; `fun remove(id: String)`; `fun activeId(): String?`; `fun setActive(id: String)`
- `fun settings(): AppSettings`; `fun saveSettings(s: AppSettings)`
- `fun exportJson(): String`; `fun importJson(json: String): Int` (encrypted-settings compatible plain JSON of profiles+settings)
`data class AppSettings(val languageTag: String="system", val themeMode: String="system", val terminalTheme: String="catppuccin", val fontScale: Float=1.0f, val val... )` — define exactly:
`AppSettings(languageTag="system" /*system|in|en*/, themeMode="system" /*system|light|dark*/, terminalTheme="catppuccin" /*catppuccin|dracula|tokyonight|gruvbox*/, extraKeys: String="ESC,TAB,CTRL,ALT,-,/,|,~")` JSON-serializable.
Also `fun applyLanguage(tag: String)` helper: maps `in`→Locale("in"), `en`→Locale.ENGLISH, `system`→clear; uses AppCompatDelegate.setApplicationLocales.

## Terminal API (Agent B defines; C consumes)
Package `ai.opencode.mobilepro.terminal`:
- `class LocalPty` — JNI bridge. Companion loads `ocmp_pty`. Native: `create(rows,cols):Long`, `resize(handle,rows,cols)`,
  `write(handle, bytes: ByteArray)`, `read(handle, maxBytes): ByteArray` (non-blocking drain, empty=none), `close(handle)`, `isAlive(handle):Boolean`, `pid(handle):Int`.
  Also pure-Kotlin fallback: if native lib unavailable, spawn via `ProcessBuilder(listOf("/system/bin/sh"))` in filesDir/home with env TERM/PATH/HOME, redirectIO via threads — same public API:
  `class LocalPtySession(val handle: Long)` internal; public facade methods on LocalPty companion:
  `fun open(cwd: String, env: Map<String,String>, rows:Int, cols:Int): LocalPty` ; instance: `fun writeInput(bytes: ByteArray)`, `fun readAvailable(max:Int=8192): ByteArray`, `fun resize(rows:Int,cols:Int)`, `fun close()`, `val isAlive: Boolean`, `fun awaitExit(): Int`. Implement once with native-if-available else process fallback.
- `class TerminalBuffer(val maxLines: Int=5000)` in TerminalScreen.kt: ring buffer of lines; `fun append(data: ByteArray)`, `fun text(): String`, `fun lines(): List<String>`, `fun clear()`, `var cols/rows`. Handle \r, \n, backspace(0x08), ANSI CSI sequences minimally (strip SGR color codes but keep text; implement simple CSI parser: ignore seqs except cursor-up ignored). Must be thread-safe (synchronized). Also expose `snapshot(): List<TerminalLine>` where `data class TerminalLine(val text: String)`.
- `@Composable fun TerminalView(buffer: TerminalBuffer, theme: TerminalThemeDef, fontScale: Float=1f, onInput: (ByteArray)->Unit, modifier: Modifier=Modifier)` — Canvas/Text rendering, pinch-to-zoom adjusts internal font size state (remember), tap focuses hidden TextField for IME, volume keys handled by callback param? Volume handled in screen (Agent C) via activity dispatchKeyEvent → expose `fun terminalKeyEvent(...)`? Simpler: TerminalView takes `onVolumeKey: ((Int)->Unit)?` no — Agent C wraps. Keep TerminalView self-contained: Canvas draw lines with monospace, auto-scroll to bottom (scrollState), ime via BasicTextField with transparent text.
- `data class TerminalThemeDef(val name:String, val bg:Long, val fg:Long, val accent:Long)` + `val TERMINAL_THEMES: Map<String,TerminalThemeDef>` with keys catppuccin/dracula/tokyonight/gruvbox.
- `@Composable fun ExtraKeysBar(keys: List<String>, ctrlActive: Boolean, altActive: Boolean, onKey: (String)->Unit, onToggleCtrl: ()->Unit, onToggleAlt: ()->Unit, modifier: Modifier=Modifier)` — horizontal scrollable row of chips; CTRL/ALT toggleable active state.
- `class RemotePtyClient(profile: ServerProfile, isV2: Boolean)` in RemotePty.kt:
  `suspend fun connect(ptyId: String, onData: (ByteArray)->Unit): RemotePtyHandle` ; `RemotePtyHandle` interface/class with `suspend fun send(bytes: ByteArray)`, `fun resize(cols:Int,rows:Int)`, `suspend fun close()`.
  Implementation: OkHttp WebSocket to `{ws}/api/pty/{id}/connect?ticket=..` (V2) or `/pty/{id}/connect` (V1), ticket via OpenCodeApi. WS frames are text (server sends raw terminal output as text; also accept binary). Send input as text frames.
- C: `pty_bridge.c` implementing JNI for LocalPty natives using `openpty()`+`fork()`+`execve("/system/bin/sh",...)` fallback `posix_openpt/grantpt/unlockpt/forkpty` equivalents; store fd+pid in malloc struct keyed by handle (int64 cast). CMakeLists.txt: `add_library(ocmp_pty SHARED pty_bridge.c)`, link `log`.

## UI API (Agent C defines; orchestrator wires manifest only)
Package `ai.opencode.mobilepro` (MainActivity) + `ai.opencode.mobilepro.ui`:
- `class MainActivity : AppCompatActivity()` — setContent { AppRoot() }; handles volume keys → delegate to terminal via companion state holder `object TerminalKeyBus { var volumeHandler: ((Int, Boolean)->Boolean)? }` (down=true). Also handles ACTION_SEND share intents (EXTRA_TEXT) → passes to AppRoot via `object ShareBus { var pendingText: String? }` flow-ish var + callback.
- `@Composable fun AppRoot()` in ui/App.kt: Material3 theme (Theme.kt: `OpenCodeMobileProTheme(darkTheme, dynamicColor)`), bottom NavigationBar: Chat, Sesi, Terminal, File, Dasbor, Setelan (6 tabs). TopBar: server switcher dropdown + status dot + language quick icon. Holds `OpenCodeViewModel` (define in App.kt: class `OpenCodeViewModel(app: Application) : AndroidViewModel` with StateFlows: profiles, activeProfile, sessions, messages, partsByMessage, agents, models, providers, isConnected, isLoading, error, steerQueue; functions: selectServer, pairFromText, addManualServer, refreshSessions, openSession, sendPrompt(mode steer/queue), interrupt, replyPermission, loadFiles, usage). Persist via ServerStore + Room cache. SSE collection in viewModel init (reconnect handled inside SseClient flow).
- Screens: ChatScreen (LazyColumn stable keys, tool cards collapsed default w/ expand, composer with agent/model chips, attach file picker (OpenDocument), voice button (RecognizerIntent), slash autocomplete list for [/pair /compact /undo /redo /models /agents /new /fork /archive /diff], Steer/Queue buttons when busy, sub-agent drawer (children list from parentID), permission dialogs Approve/Reject), SessionsScreen (search, swipe? buttons: fork/archive/export/delete/open, sub-agent indent), FilesScreen (list/read/edit with conflict check via stored hash, diff viewer from sessionDiff), DashboardScreen (usage bars, per-model list, range chips 1H/7H/30H — use hours? label "1H/7H/30H" as given: treat as days filter approx: 1/7/30 days), SettingsScreen (server CRUD+pPair paste+QR scan button (ZXing via IntentIntegrator? simpler: manual paste field + "camera" launches own scan via ZXing CaptureActivity? Use com.google.zxing.integration.android.IntentIntegrator is in zxing-android-embedded NOT in deps — instead implement paste-field only + note; QR via external scanner intent `com.google.zxing.client.android.SCAN` if available), language radio (in/en/system → AppCompatDelegate), theme radio, terminal theme, extra-keys editor, export/import JSON (file picker), backup).
  - Terminal tab inside AppRoot (not separate file): segmented [Terminal VPS | Terminal Lokal]; local uses LocalPty+TerminalBuffer+TerminalView+ExtraKeysBar with .profile in filesDir/home; remote uses RemotePtyClient via OpenCodeApi createPty+ticket. Volume down/up = Ctrl toggle / arrow escape sequences when terminal tab active (via TerminalKeyBus).
- `service/ConnectionService.kt`: foreground service, PARTIAL_WAKE_LOCK, shows notification with server name/status; `companion fun start(ctx)/stop(ctx)`; started from AppRoot when a server is active (optional toggle in settings `keepAlive`).
- `service/PermissionReceiver.kt`: BroadcastReceiver actions `ai.opencode.mobilepro.APPROVE`/`REJECT` extras sessionID+requestID → launches coroutine reply via ServerStore active profile + OpenCodeApi; also posts/cancels notification. `class PermissionNotifications` helper object: `fun notify(ctx, req)` builds NotificationCompat? (androidx.core) with actions Setujui/Tolak (strings via ctx.getString(R.string.notif_approve) etc). PermissionReceiver used by manifest (orchestrator declares it).
- `widget/StatusWidget.kt`: GlanceAppWidget showing active server name + session count + last status; `class StatusWidgetReceiver : GlanceAppWidgetReceiver()`.
- `ShareReceiverActivity` : ComponentActivity? Make it `AppCompatActivity` transparent, reads ACTION_SEND text, sets ShareBus.pendingText, opens MainActivity.

State rules: all UI state `@Immutable`/`@Stable` where sensible; LazyColumn keys = message/part/session ids; tool output truncated collapsed (show first 3 lines + char count, expand on tap, chunk rendering cap 500 lines visible). Fonts: default. Vector icons from material-icons-extended only.
Strings: use `stringResource(R.string.xxx)` with keys the ORCHESTRATOR defines (see README contract: all keys used must exist in both values/ and values-in/; orchestrator will add any missing keys found by grep — but prefer listed keys: app_name, tab_chat, tab_sessions, tab_terminal, tab_files, tab_dashboard, tab_settings, server_switcher, status_connected, status_disconnected, status_connecting, pair_hint, pair_button, add_server_manual, server_name, server_url, server_password, composer_hint, send, steer, queue, interrupt, attach, voice, approve, reject, always_allow, sessions_empty, new_session, fork, archive, unarchive, delete, export, open, terminal_vps, terminal_local, extra_keys, language, lang_system, lang_en, lang_in, theme, theme_system, theme_light, theme_dark, terminal_theme, backup_export, backup_import, keep_alive, usage_title, usage_total_cost, usage_input, usage_output, range_1h, range_7h, range_30h, tool_output_expand, tool_output_collapse, subagents, permission_title, copied, error_generic, refresh, search_hint, models, agents, compact_done...). Orchestrator owns strings files — C uses R.string.* freely; build will reveal missing (fix by using only common ones + orchestrator adds).

## Build environment
ANDROID_HOME=/opt/android-sdk (platform 35, build-tools 35, NDK 27, cmake 3.22.1 installed).
Gradle wrapper generated by orchestrator AFTER settings exist. JDK 21. Use `./gradlew assembleDebug` to test compile of your files (whole project may fail due to other agents — that's ok, fix YOUR syntax errors by compiling; report final status honestly).
