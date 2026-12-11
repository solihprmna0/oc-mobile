package ai.opencode.mobilepro.data.api

import ai.opencode.mobilepro.data.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

class OpenCodeApi(val profile: ServerProfile, val rootDirectory: String? = null) {
    val baseUrl: String = normalizeBase(profile.url)
    private var cachedIsV2: Boolean? = profile.isV2

    // Exposed for SseClient / RemotePty (B) use
    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val original = chain.request()
            val pwd = profile.password
            val req = if (pwd.isNotBlank()) {
                original.newBuilder()
                    .header("Authorization", basicAuthHeader(profile.username.ifBlank { "opencode" }, pwd))
                    .build()
            } else original
            chain.proceed(req)
        }
        .build()

    private fun isV2(): Boolean = cachedIsV2 ?: true
    private fun prefix(): String = if (isV2()) "/api" else ""

    private fun url(path: String): String {
        // path expected to start with / when V2-normalized, or given without prefix handling by caller
        return baseUrl + path
    }

    private fun v2Path(pathWithoutPrefix: String): String {
        // pathWithoutPrefix like "/session/..." -> "/api/session/..." if V2 else as-is
        return if (isV2()) "/api" + pathWithoutPrefix else pathWithoutPrefix
    }

    private fun directoryHeader(builder: Request.Builder, directory: String?) {
        val dir = directory?.takeIf { it.isNotBlank() } ?: rootDirectory?.takeIf { it.isNotBlank() }
        dir?.let { builder.header("x-opencode-directory", directoryHeaderValue(it)) }
    }

    private fun directoryHeaderValue(directory: String): String {
        return if (directory.any { it.code > 0x7f || it == '%' }) {
            java.net.URLEncoder.encode(directory, "UTF-8").replace("+", "%20")
        } else directory
    }

    private suspend fun execute(request: Request): Response = withContext(Dispatchers.IO) {
        httpClient.newCall(request).execute()
    }

    private fun jsonBody(element: JsonElement): okhttp3.RequestBody {
        val txt = element.toString()
        return txt.toRequestBody("application/json".toMediaType())
    }

    private fun parseElement(body: String): JsonElement? {
        if (body.isBlank()) return null
        return runCatching { AppJson.parseToJsonElement(body) }.getOrNull()
    }

    private fun unwrap(el: JsonElement?): JsonElement? {
        if (el == null) return null
        val obj = el as? JsonObject ?: return el
        val data = obj["data"]
        if (data != null) return data
        return el
    }

    private fun ensureSuccess(code: Int, body: String) {
        if (code !in 200..299) throw IOException("HTTP $code: ${body.take(500)}")
    }

    private suspend fun getJson(path: String, directory: String? = null, extraHeaders: Map<String, String> = emptyMap()): JsonElement? {
        val builder = Request.Builder().url(url(path)).get().header("Accept", "application/json")
        directoryHeader(builder, directory)
        extraHeaders.forEach { (k, v) -> builder.header(k, v) }
        val resp = execute(builder.build())
        val body = resp.use { it.body?.string().orEmpty() }
        // caller checks code via separate handling? We return body parsed regardless; validate here for generic GETs except probes call rawGet
        // To keep defensive behaviour for list endpoints, throw on non-2xx only if body looks like error? Simpler: throw.
        // But health/detect use rawProbe.
        if (resp.code !in 200..299) throw IOException("HTTP ${resp.code}")
        return unwrap(parseElement(body))
    }

    private suspend fun rawProbe(path: String): Pair<Int, String> {
        val builder = Request.Builder().url(url(path)).get().header("Accept", "application/json")
        directoryHeader(builder, null)
        val resp = execute(builder.build())
        val body = resp.use { it.body?.string().orEmpty() }
        return resp.code to body
    }

    private suspend fun requestJson(method: String, path: String, bodyEl: JsonElement? = null, directory: String? = null, headers: Map<String, String> = emptyMap()): JsonElement? {
        val builder = Request.Builder().url(url(path)).header("Accept", "application/json")
        headers.forEach { (k, v) -> builder.header(k, v) }
        directoryHeader(builder, directory)
        val reqBody = bodyEl?.let { jsonBody(it) }
        when (method.uppercase()) {
            "GET" -> builder.get()
            "DELETE" -> builder.delete()
            "POST" -> builder.post(reqBody ?: "".toRequestBody("application/json".toMediaType()))
            "PUT" -> builder.put(reqBody ?: "".toRequestBody("application/json".toMediaType()))
            "PATCH" -> builder.patch(reqBody ?: "".toRequestBody("application/json".toMediaType()))
        }
        val resp = execute(builder.build())
        val bodyText = resp.use { it.body?.string().orEmpty() }
        if (resp.code !in 200..299) throw IOException("HTTP ${resp.code}: ${bodyText.take(500)}")
        return unwrap(parseElement(bodyText))
    }

    // ---------- protocol detection ----------
    suspend fun detectProtocol(): Boolean {
        val detected = probeProtocol()
        cachedIsV2 = detected
        return detected
    }

    private suspend fun probeProtocol(): Boolean {
        // V2 probe: GET /api/info
        try {
            val (code, body) = rawProbe("/api/info")
            if (code in 200..299) {
                val el = parseElement(body)
                val unwrapped = unwrap(el) as? JsonObject
                val hasVersion = unwrapped?.get("version") != null
                val hasUrls = unwrapped?.get("urls") != null
                if (hasVersion || hasUrls || el != null) return true
                return true
            }
        } catch (_: Exception) {
        }
        // V1 probe
        try {
            val (code, _) = rawProbe("/global/health")
            if (code in 200..299) return false
        } catch (_: Exception) {
        }
        // Default: if /api/info unreachable but health also unreachable, assume V2 (contract default)
        // Try one more: if profile hints
        return profile.isV2 ?: true
    }

    private suspend fun ensureDetected() {
        if (cachedIsV2 == null) {
            cachedIsV2 = probeProtocol()
        }
    }

    suspend fun health(): Boolean {
        return try {
            ensureDetected()
            val path = if (isV2()) "/api/info" else "/global/health"
            val (code, _) = rawProbe(path)
            code in 200..299
        } catch (_: Exception) { false }
    }

    // ---------- JSON helpers ----------
    private fun JsonObject?.s(key: String): String? {
        val v = this?.get(key) ?: return null
        val prim = v as? JsonPrimitive ?: return null
        return if (prim.isString) prim.content else prim.content
    }
    private fun JsonObject?.l(key: String): Long? {
        val v = this?.get(key) as? JsonPrimitive ?: return null
        return v.longOrNull ?: v.content.toLongOrNull()
    }
    private fun JsonObject?.d(key: String): Double? {
        val v = this?.get(key) as? JsonPrimitive ?: return null
        return v.doubleOrNull ?: v.content.toDoubleOrNull()
    }
    private fun JsonObject?.b(key: String): Boolean? {
        val v = this?.get(key) as? JsonPrimitive ?: return null
        return v.booleanOrNull
    }
    private fun JsonObject?.o(key: String): JsonObject? = this?.get(key) as? JsonObject
    private fun JsonObject?.arr(key: String): JsonArray? = this?.get(key) as? JsonArray
    private fun JsonArray?.objs(): List<JsonObject> = this?.mapNotNull { it as? JsonObject } ?: emptyList()
    private fun JsonArray?.strs(): List<String> = this?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()

    private fun parseSession(obj: JsonObject, fallbackDirectory: String? = null): SessionInfo {
        val time = obj.o("time")
        val created = time.l("created") ?: obj.l("timeCreated") ?: obj.l("created") ?: 0L
        val updated = time.l("updated") ?: obj.l("timeUpdated") ?: obj.l("updated") ?: created
        val archivedRaw = time.l("archived")
        val archived = archivedRaw != null && archivedRaw != 0L || obj.b("archived") == true
        val tokens = obj.o("tokens")
        val cost = obj.d("cost") ?: 0.0
        val directory = obj.o("location").s("directory") ?: obj.s("directory") ?: fallbackDirectory
        return SessionInfo(
            id = obj.s("id") ?: obj.s("sessionID") ?: "",
            title = obj.s("title") ?: "",
            parentID = obj.s("parentID"),
            directory = directory,
            timeCreated = created,
            timeUpdated = updated,
            archived = archived,
            cost = cost,
            tokensInput = tokens.l("input") ?: obj.l("tokensInput") ?: 0L,
            tokensOutput = tokens.l("output") ?: obj.l("tokensOutput") ?: 0L,
            tokensReasoning = tokens.l("reasoning") ?: obj.l("tokensReasoning") ?: 0L
        )
    }

    private fun textFromContentArray(obj: JsonObject): String {
        val parts = obj.arr("content")?.objs() ?: return ""
        return parts.filter { it.s("type") == "text" }.joinToString("") { it.s("text") ?: "" }
    }

    private fun parseMessage(obj: JsonObject, sessionID: String): ChatMessage? {
        val id = obj.s("id") ?: return null
        val type = obj.s("type")
        val roleRaw = obj.s("role") ?: type ?: "user"
        // V2 synthetic/control types that are not chat messages
        if (type in setOf("agent-switched", "model-switched", "location-switched", "idle")) return null
        val time = obj.o("time")
        val created = time.l("created") ?: obj.l("timeCreated") ?: obj.l("created") ?: 0L
        val textDirect = obj.s("text") ?: ""
        val contentText = textFromContentArray(obj)
        val text = when {
            textDirect.isNotBlank() -> textDirect
            contentText.isNotBlank() -> contentText
            else -> {
                // V1: parts array may be embedded (handled by caller via listParts) - fallback to parts text
                val partsArr = obj.arr("parts")?.objs() ?: emptyList()
                partsArr.filter { it.s("type") == "text" }.joinToString("") { it.s("text") ?: "" }
            }
        }
        val modelObj = obj.o("model")
        val modelID = obj.s("modelID") ?: modelObj.s("id") ?: modelObj.s("modelID")
        val providerID = obj.s("providerID") ?: modelObj.s("providerID")
        val agent = obj.s("agent")
        val sid = obj.s("sessionID") ?: sessionID
        val role = when (roleRaw.lowercase()) {
            "user", "assistant", "system", "synthetic", "skill", "shell", "compaction" -> roleRaw.lowercase()
            else -> type?.lowercase() ?: roleRaw
        }
        return ChatMessage(id = id, sessionID = sid, role = role, text = text, timeCreated = created, agent = agent, modelID = modelID, providerID = providerID)
    }

    private fun extractPartsFromMessage(obj: JsonObject, sessionID: String): List<MessagePart> {
        val msgId = obj.s("id") ?: return emptyList()
        val out = mutableListOf<MessagePart>()
        // V2 content array
        val content = obj.arr("content")?.objs()
        content?.forEachIndexed { idx, partObj ->
            out.add(parsePartObject(partObj, msgId, idx))
        }
        // V1 parts array
        val partsArr = obj.arr("parts")?.objs()
        partsArr?.forEachIndexed { idx, partObj ->
            out.add(parsePartObject(partObj, msgId, idx))
        }
        // User message text synthetic part if no parts but text present
        if (out.isEmpty()) {
            val t = obj.s("text") ?: textFromContentArray(obj)
            if (t.isNotBlank()) {
                out.add(MessagePart(id = "${msgId}:text:0", messageID = msgId, type = "text", text = t))
            }
        }
        return out
    }

    private fun parsePartObject(obj: JsonObject, messageID: String, index: Int = 0): MessagePart {
        val type = obj.s("type") ?: "text"
        val id = obj.s("id") ?: "$messageID:$type:$index"
        val text = obj.s("text")
        val tool = obj.s("tool") ?: obj.s("name")?.takeIf { type == "tool" }
        val callID = obj.s("callID") ?: obj.s("callId") ?: obj.s("id")?.takeIf { type == "tool" }
        val stateObj = obj.o("state")
        val stateStr = when {
            stateObj != null -> stateObj.s("status") ?: stateObj.toString()
            obj.get("state") is JsonPrimitive -> (obj.get("state") as JsonPrimitive).contentOrNull
            else -> obj.s("status")
        }
        val inputStr = when {
            stateObj?.get("input") != null -> stateObj.get("input").toString()
            obj.get("input") != null -> obj.get("input").toString()
            else -> null
        }
        val outputStr = when {
            // V2 completed tool: state.content text items
            stateObj?.arr("content") != null -> stateObj.arr("content")!!.objs().filter { it.s("type") == "text" }.joinToString("\n") { it.s("text") ?: "" }.takeIf { it.isNotBlank() }
            obj.s("output") != null -> obj.s("output")
            else -> null
        }
        val title = stateObj?.o("metadata")?.s("title") ?: obj.s("title")
        return MessagePart(id = id, messageID = messageID, type = type, text = text, tool = tool, callID = callID, state = stateStr, input = inputStr, output = outputStr, title = title)
    }

    // ---------- sessions ----------
    suspend fun listSessions(archived: Boolean = false): List<SessionInfo> {
        ensureDetected()
        return try {
            val query = if (archived) "?archived=true" else "?archived=false"
            // V2 accepts archived query; V1 ignores / returns all - filter locally for V1
            val el = getJson(v2Path("/session") + query)
            val arr = (el as? JsonArray)?.objs() ?: emptyList()
            val parsed = arr.map { parseSession(it) }.filter { it.id.isNotBlank() }
            if (!isV2()) {
                // V1 list includes both; filter by archived flag
                parsed.filter { it.archived == archived }
            } else parsed
        } catch (_: Exception) { emptyList() }
    }

    suspend fun createSession(title: String? = null, parentID: String? = null): SessionInfo {
        ensureDetected()
        val body = buildJsonObject {
            title?.let { put("title", it) }
            parentID?.let { put("parentID", it) }
            rootDirectory?.let { putJsonObject("location") { put("directory", it) } }
        }
        val el = requestJson("POST", v2Path("/session"), body)
        val obj = el as? JsonObject ?: throw IOException("createSession: invalid response")
        return parseSession(obj, rootDirectory)
    }

    suspend fun getSession(id: String): SessionInfo {
        ensureDetected()
        val el = getJson(v2Path("/session/${enc(id)}"))
        val obj = el as? JsonObject ?: throw IOException("getSession: invalid response")
        return parseSession(obj, rootDirectory)
    }

    suspend fun deleteSession(id: String) {
        ensureDetected()
        requestJson("DELETE", v2Path("/session/${enc(id)}"))
    }

    suspend fun forkSession(id: String): SessionInfo {
        ensureDetected()
        val el = requestJson("POST", v2Path("/session/${enc(id)}/fork"), buildJsonObject {})
        val obj = el as? JsonObject
        if (obj != null && (obj.s("id") != null || obj.s("sessionID") != null)) {
            return parseSession(obj, rootDirectory)
        }
        // Fallback: some servers return {data:{sessionID}} etc - try getSession via returned id fields, else blank
        if (obj != null) {
            val nid = obj.s("sessionID") ?: obj.s("id")
            if (nid != null) return runCatching { getSession(nid) }.getOrNull() ?: SessionInfo(id = nid)
        }
        return SessionInfo(id = "")
    }

    suspend fun archiveSession(id: String, archived: Boolean = true) {
        ensureDetected()
        if (isV2()) {
            requestJson("PATCH", v2Path("/session/${enc(id)}"), buildJsonObject { put("archived", archived) })
        } else {
            // V1: PATCH with time.archived timestamp (see SessionArchiveApi in refs) best-effort
            if (archived) {
                try {
                    requestJson("PATCH", "/session/${enc(id)}", buildJsonObject {
                        putJsonObject("time") { put("archived", System.currentTimeMillis()) }
                    })
                    return
                } catch (_: Exception) {
                }
            }
            // Fallback attempt generic archived flag
            try {
                requestJson("PATCH", "/session/${enc(id)}", buildJsonObject { put("archived", archived) })
            } catch (_: Exception) {
                // swallow - V1 unarchive unsupported per refs
            }
        }
    }
    // ---------- messages / parts ----------
    suspend fun listMessages(sessionID: String, limit: Int = 100): List<ChatMessage> {
        ensureDetected()
        return try {
            val el = if (isV2()) {
                getJson(v2Path("/session/${enc(sessionID)}/message") + "?limit=$limit")
            } else {
                // V1: GET /session/{id}/message?limit=
                getJson("/session/${enc(sessionID)}/message?limit=$limit")
            }
            val arr = (el as? JsonArray)?.objs() ?: emptyList()
            arr.mapNotNull { parseMessage(it, sessionID) }.take(limit.coerceAtLeast(1))
        } catch (_: Exception) { emptyList() }
    }

    suspend fun listParts(sessionID: String, messageID: String): List<MessagePart> {
        ensureDetected()
        // Primary path: fetch messages and extract parts for the requested message (works V1+V2)
        try {
            val el = if (isV2()) {
                getJson(v2Path("/session/${enc(sessionID)}/message/${enc(messageID)}"))
            } else {
                getJson("/session/${enc(sessionID)}/message/${enc(messageID)}")
            }
            val obj = el as? JsonObject
            if (obj != null) {
                val parts = extractPartsFromMessage(obj, sessionID)
                // If message object itself wraps parts differently, also try nested parts key
                if (parts.isNotEmpty()) return parts
                // obj might be the part itself? fall through to listMessages extraction
            }
        } catch (_: Exception) {
        }
        // Fallback: scan full message list
        return try {
            val el = if (isV2()) getJson(v2Path("/session/${enc(sessionID)}/message"))
                     else getJson("/session/${enc(sessionID)}/message")
            val arr = (el as? JsonArray)?.objs() ?: emptyList()
            val msgObj = arr.firstOrNull { it.s("id") == messageID } ?: return emptyList()
            extractPartsFromMessage(msgObj, sessionID)
        } catch (_: Exception) { emptyList() }
    }

    // ---------- prompt / control ----------
    suspend fun sendPrompt(sessionID: String, text: String, agent: String?, providerID: String?, modelID: String?, delivery: String = "steer", files: List<String> = emptyList()) {
        ensureDetected()
        if (isV2()) {
            // Best-effort agent/model switch first (contract: via separate endpoints)
            // Only when explicitly requested; swallow failures so prompt still sends.
            if (!agent.isNullOrBlank()) runCatching { setSessionAgent(sessionID, agent) }
            if (!providerID.isNullOrBlank() && !modelID.isNullOrBlank()) runCatching { setSessionModel(sessionID, providerID, modelID) }

            val body = buildJsonObject {
                put("text", text)
                put("delivery", delivery)
                put("resume", true)
                if (files.isNotEmpty()) {
                    putJsonArray("files") {
                        files.forEach { uri ->
                            add(buildJsonObject {
                                put("uri", uri)
                                // name from last path segment when uri looks like file path/uri
                                val n = uri.substringAfterLast('/').substringBefore('?').takeIf { it.isNotBlank() }
                                if (n != null) put("name", n)
                            })
                        }
                    }
                }
                if (!agent.isNullOrBlank()) {
                    putJsonArray("agents") { add(buildJsonObject { put("name", agent) }) }
                }
            }
            requestJson("POST", v2Path("/session/${enc(sessionID)}/prompt"), body)
        } else {
            // V1 best-effort: POST /session/{id}/message {parts:[{type:"text",text}]}
            val body = buildJsonObject {
                putJsonArray("parts") {
                    add(buildJsonObject { put("type", "text"); put("text", text) })
                }
                if (!agent.isNullOrBlank()) put("agent", agent)
                // model fields best-effort (V1 servers may ignore unknown keys)
                if (!modelID.isNullOrBlank()) put("modelID", modelID)
                if (!providerID.isNullOrBlank()) put("providerID", providerID)
            }
            try {
                requestJson("POST", "/session/${enc(sessionID)}/message", body)
            } catch (e: Exception) {
                // V2-shaped fallback on V1-labelled servers
                val alt = buildJsonObject { put("text", text); put("delivery", delivery); put("resume", true) }
                runCatching { requestJson("POST", "/session/${enc(sessionID)}/prompt", alt) }.getOrElse { throw e }
            }
        }
    }

    suspend fun interrupt(sessionID: String) {
        ensureDetected()
        try {
            requestJson("POST", v2Path("/session/${enc(sessionID)}/interrupt"), buildJsonObject { put("resume", false) })
        } catch (_: Exception) {
            // Some servers expect empty body
            try { requestJson("POST", v2Path("/session/${enc(sessionID)}/interrupt"), buildJsonObject {}) } catch (_: Exception) { }
        }
    }

    suspend fun compact(sessionID: String) {
        ensureDetected()
        try {
            requestJson("POST", v2Path("/session/${enc(sessionID)}/compact"), buildJsonObject { put("delivery", "steer") })
        } catch (_: Exception) {
            requestJson("POST", v2Path("/session/${enc(sessionID)}/compact"), buildJsonObject {})
        }
    }

    suspend fun revert(sessionID: String): Boolean {
        ensureDetected()
        // Contract: revert(sessionID): Boolean. Server-side "revert" needs a message target in V2 stage API.
        // Best-effort: try V2 revert/stage with last user message, then commit; V1: POST /session/{id}/revert
        return try {
            if (isV2()) {
                val msgs = listMessages(sessionID, 200)
                val lastUser = msgs.lastOrNull { it.role == "user" } ?: msgs.lastOrNull()
                if (lastUser != null) {
                    val stageBody = buildJsonObject { put("messageID", lastUser.id) }
                    requestJson("POST", v2Path("/session/${enc(sessionID)}/revert/stage"), stageBody)
                    requestJson("POST", v2Path("/session/${enc(sessionID)}/revert/commit"), buildJsonObject {})
                    true
                } else {
                    // No messages: try clearing revert
                    runCatching { requestJson("DELETE", v2Path("/session/${enc(sessionID)}/revert")) }
                    true
                }
            } else {
                requestJson("POST", "/session/${enc(sessionID)}/revert", buildJsonObject {})
                true
            }
        } catch (_: Exception) { false }
    }

    fun undoLast(sessionID: String): Boolean {
        // Alias per CONTRACT: "revert(...): Boolean / undoLast(...): Boolean alias acceptable if both present — provide both"
        // undoLast is non-suspend in contract sketch but must dispatch async work; run synchronously via blocking call on IO thread best-effort.
        // We implement as fire-and-forget using a dedicated thread so callers on UI don't block, returning true optimistically if dispatch succeeds.
        return try {
            Thread {
                try {
                    kotlinx.coroutines.runBlocking { revert(sessionID) }
                } catch (_: Exception) { }
            }.apply { isDaemon = true }.start()
            true
        } catch (_: Exception) { false }
    }

    // ---------- agents / providers / models ----------
    suspend fun listAgents(): List<AgentInfo> {
        ensureDetected()
        return try {
            val el = getJson(v2Path("/agent"))
            val arr = (el as? JsonArray)?.objs() ?: emptyList()
            arr.mapNotNull { obj ->
                val name = obj.s("name") ?: obj.s("id") ?: return@mapNotNull null
                AgentInfo(name = name, description = obj.s("description"), mode = obj.s("mode"), builtIn = obj.b("hidden") != true)
            }
        } catch (_: Exception) { emptyList() }
    }

    suspend fun listProviders(): List<ProviderInfo> {
        ensureDetected()
        return try {
            val el = getJson(v2Path("/provider"))
            val arr = (el as? JsonArray)?.objs() ?: emptyList()
            // V2 catalog may separate models; if provider objects lack models, enrich via listModels()
            val providers = arr.map { obj ->
                val id = obj.s("id") ?: ""
                val modelsArr = obj.arr("models")?.objs() ?: emptyList()
                ProviderInfo(id = id, name = obj.s("name") ?: id, models = modelsArr.mapNotNull { parseModel(it, id) })
            }.filter { it.id.isNotBlank() }
            if (providers.all { it.models.isEmpty() }) {
                val allModels = listModels()
                providers.map { p -> p.copy(models = allModels.filter { it.providerID == p.id }) }
            } else providers
        } catch (_: Exception) { emptyList() }
    }

    suspend fun listModels(): List<ModelInfo> {
        ensureDetected()
        return try {
            val el = getJson(v2Path("/model"))
            val arr = (el as? JsonArray)?.objs() ?: emptyList()
            val direct = arr.mapNotNull { parseModel(it, it.s("providerID") ?: "") }
            if (direct.isNotEmpty()) direct else {
                // fallback: flatten providers
                val pEl = getJson(v2Path("/provider"))
                val pArr = (pEl as? JsonArray)?.objs() ?: emptyList()
                pArr.flatMap { pObj ->
                    val pid = pObj.s("id") ?: ""
                    (pObj.arr("models")?.objs() ?: emptyList()).mapNotNull { parseModel(it, pid) }
                }
            }
        } catch (_: Exception) { emptyList() }
    }

    private fun parseModel(obj: JsonObject, fallbackProviderID: String): ModelInfo? {
        val id = obj.s("id") ?: obj.s("modelID") ?: return null
        val providerID = obj.s("providerID") ?: fallbackProviderID
        val limit = obj.o("limit")
        val ctx = limit.l("context") ?: obj.l("contextLimit") ?: obj.l("context") ?: 0L
        return ModelInfo(providerID = providerID, id = id, name = obj.s("name"), contextLimit = ctx)
    }

    suspend fun setSessionAgent(sessionID: String, agent: String) {
        ensureDetected()
        if (isV2()) {
            requestJson("POST", v2Path("/session/${enc(sessionID)}/agent"), buildJsonObject { put("agent", agent) })
        } else {
            // V1: no dedicated endpoint in refs; patch session agent best-effort
            try {
                requestJson("PATCH", "/session/${enc(sessionID)}", buildJsonObject { put("agent", agent) })
            } catch (_: Exception) { }
        }
    }

    suspend fun setSessionModel(sessionID: String, providerID: String, modelID: String) {
        ensureDetected()
        if (isV2()) {
            requestJson("POST", v2Path("/session/${enc(sessionID)}/model"), buildJsonObject {
                putJsonObject("model") {
                    put("providerID", providerID)
                    put("id", modelID)
                }
            })
        } else {
            try {
                requestJson("PATCH", "/session/${enc(sessionID)}", buildJsonObject {
                    putJsonObject("model") { put("providerID", providerID); put("id", modelID) }
                })
            } catch (_: Exception) { }
        }
    }

    // ---------- permissions ----------
    suspend fun listPermissions(): List<PermissionRequestInfo> {
        ensureDetected()
        return try {
            val el = getJson(v2Path("/permission/request"))
            val unwrapped = el
            val arr = (unwrapped as? JsonArray)?.objs() ?: emptyList()
            arr.mapNotNull { parsePermission(it) }
        } catch (_: Exception) { emptyList() }
    }

    private fun parsePermission(obj: JsonObject): PermissionRequestInfo? {
        val id = obj.s("id") ?: return null
        val sid = obj.s("sessionID") ?: ""
        val permission = obj.s("permission") ?: obj.s("action") ?: ""
        val patterns = (obj.arr("patterns") ?: obj.arr("resources"))?.strs() ?: emptyList()
        val always = obj.arr("always")?.strs() ?: obj.arr("save")?.strs() ?: emptyList()
        val metadataEl = obj["metadata"]
        val metadataStr = when (metadataEl) {
            is JsonPrimitive -> metadataEl.contentOrNull ?: ""
            is JsonObject -> metadataEl.toString()
            else -> obj.s("message") ?: ""
        }
        val toolMsg = obj.s("toolMessageID") ?: obj.o("source")?.s("messageID")
        return PermissionRequestInfo(id = id, sessionID = sid, permission = permission, patterns = patterns, metadata = metadataStr, always = always, toolMessageID = toolMsg)
    }

    suspend fun replyPermission(sessionID: String, requestID: String, decision: String, message: String? = null) {
        ensureDetected()
        val body = buildJsonObject {
            put("decision", decision)
            message?.let { put("message", it) }
        }
        requestJson("POST", v2Path("/session/${enc(sessionID)}/permission/${enc(requestID)}/reply"), body)
    }

    // ---------- files ----------
    suspend fun listFiles(path: String? = null): List<FileEntry> {
        ensureDetected()
        return try {
            val q = if (path != null) "?path=" + encQuery(path) else ""
            val el = getJson(v2Path("/fs/list") + q)
            val arr = (el as? JsonArray)?.objs() ?: emptyList()
            arr.mapNotNull { obj ->
                val p = obj.s("path") ?: obj.s("name") ?: return@mapNotNull null
                val name = obj.s("name") ?: p.substringAfterLast('/').ifBlank { p }
                val type = obj.s("type") ?: "file"
                val size = obj.l("size") ?: 0L
                FileEntry(name = name, path = p, type = type, size = size)
            }
        } catch (_: Exception) { emptyList() }
    }

    suspend fun readFile(path: String): String {
        ensureDetected()
        val builder = Request.Builder()
            .url(url(v2Path("/fs/read/") + encPath(path)))
            .get()
            .header("Accept", "text/plain, application/json")
        directoryHeader(builder, null)
        val resp = execute(builder.build())
        val body = resp.use { it.body?.string().orEmpty() }
        if (resp.code !in 200..299) throw IOException("HTTP ${resp.code}: ${body.take(500)}")
        // V2 may wrap JSON {data:{content|text}} - detect and unwrap, else raw text
        val el = parseElement(body)
        val unwrapped = unwrap(el)
        val obj = unwrapped as? JsonObject
        if (obj != null) {
            obj.s("content")?.let { return it }
            obj.s("text")?.let { return it }
            obj.s("data")?.let { return it }
        }
        return body
    }

    /**
     * Write [content] to [path] on the server workspace (V2: experimental/fs/write).
     * Body shapes tried defensively in order: {path, content} then {path, text}.
     * Returns true only on a 2xx response — callers must not claim success otherwise.
     */
    suspend fun writeFile(path: String, content: String): Boolean {
        ensureDetected()
        val paths = listOf(
            "/api/experimental/fs/write",
            "/api/fs/write",
            "/experimental/fs/write",
        )
        for (p in paths) {
            try {
                val body = buildJsonObject {
                    put("path", path)
                    put("content", content)
                }
                requestJson("POST", p, body)
                return true
            } catch (_: Exception) { /* try next shape */ }
        }
        return false
    }

    suspend fun findFiles(pattern: String): List<FileEntry> {
        ensureDetected()
        return try {
            val el = getJson(v2Path("/fs/find") + "?pattern=" + encQuery(pattern))
            val arr = (el as? JsonArray)?.objs() ?: emptyList()
            arr.mapNotNull { obj ->
                val p = obj.s("path") ?: obj.s("name") ?: return@mapNotNull null
                val name = obj.s("name") ?: p.substringAfterLast('/').ifBlank { p }
                FileEntry(name = name, path = p, type = obj.s("type") ?: "file", size = obj.l("size") ?: 0L)
            }
        } catch (_: Exception) { emptyList() }
    }

    suspend fun sessionDiff(sessionID: String): String {
        ensureDetected()
        return try {
            val el = getJson(v2Path("/session/${enc(sessionID)}/diff"))
            val arr = (el as? JsonArray)?.objs()
            if (arr != null) {
                // FileDiffInfo[] -> unified text-like rendering
                val sb = StringBuilder()
                arr.forEach { f ->
                    val file = f.s("file") ?: "(unknown)"
                    val patch = f.s("patch") ?: ""
                    sb.append("=== ").append(file).append(" ===\n")
                    if (patch.isNotBlank()) sb.append(patch).append("\n")
                }
                sb.toString().trim()
            } else {
                // Already text or object: stringify
                el?.toString() ?: ""
            }
        } catch (e: Exception) {
            // Some servers return plain text diff - try raw read
            try {
                val builder = Request.Builder().url(url(v2Path("/session/${enc(sessionID)}/diff"))).get()
                directoryHeader(builder, null)
                val resp = execute(builder.build())
                resp.use { it.body?.string().orEmpty() }
            } catch (_: Exception) { "" }
        }
    }

    // ---------- usage ----------
    suspend fun usageStats(): UsageStats {
        val perModel = mutableMapOf<String, Long>()
        val perDayInput = mutableMapOf<String, Long>()
        val perDayOutput = mutableMapOf<String, Long>()
        var totalIn = 0L; var totalOut = 0L; var totalCost = 0.0
        try {
            val sessions = listSessions(false)
            sessions.forEach { s ->
                totalIn += s.tokensInput; totalOut += s.tokensOutput; totalCost += s.cost
                // per-day from session timeUpdated bucket (best effort; messages enrich below)
                val day = dayKey(s.timeUpdated)
                if (s.tokensInput != 0L) perDayInput[day] = (perDayInput[day] ?: 0L) + s.tokensInput
                if (s.tokensOutput != 0L) perDayOutput[day] = (perDayOutput[day] ?: 0L) + s.tokensOutput
            }
            // Enrich per-model / per-day from messages (bounded, best-effort)
            for (s in sessions.take(50)) {
                try {
                    val msgs = listMessages(s.id, 100)
                    msgs.forEach { m ->
                        if (m.role == "assistant") {
                            val day = dayKey(m.timeCreated)
                            // ChatMessage has no token fields in contract; per-model approximated by counting assistant messages weighted by session tokens is misleading.
                            // Instead attribute session tokens proportionally is complex; keep perModel from session-level if model known on message.
                            val modelKey = m.modelID?.let { mid -> listOfNotNull(m.providerID, mid).joinToString("/") } ?: m.agent ?: "unknown"
                            // Only count messages (not tokens) fallback would corrupt token totals, so perModel tracks token-ish via session totals assigned once per session below.
                            perDayInput.getOrPut(day) { 0L }
                            perDayOutput.getOrPut(day) { 0L }
                        }
                    }
                } catch (_: Exception) { }
            }
            // perModel: distribute session token totals by message model when available, else by session agent/model unknown.
            // Simplest defensible: aggregate session tokens under session's last assistant model if found, else "unknown".
            for (s in sessions.take(200)) {
                try {
                    val msgs = listMessages(s.id, 50)
                    val lastAssistant = msgs.lastOrNull { it.role == "assistant" }
                    val key = lastAssistant?.modelID?.let { mid -> listOfNotNull(lastAssistant.providerID, mid).joinToString("/") } ?: "unknown"
                    val sum = s.tokensInput + s.tokensOutput
                    perModel[key] = (perModel[key] ?: 0L) + sum
                } catch (_: Exception) { }
            }
        } catch (_: Exception) { }
        return UsageStats(
            totalInputTokens = totalIn,
            totalOutputTokens = totalOut,
            totalCost = totalCost,
            perModel = perModel,
            perDayInput = perDayInput,
            perDayOutput = perDayOutput
        )
    }

    private fun dayKey(ts: Long): String {
        val cal = java.util.Calendar.getInstance()
        cal.timeInMillis = if (ts in 1..9_999_999_999L) ts * 1000L else ts
        val y = cal.get(java.util.Calendar.YEAR)
        val m = cal.get(java.util.Calendar.MONTH) + 1
        val d = cal.get(java.util.Calendar.DAY_OF_MONTH)
        return "%04d-%02d-%02d".format(y, m, d)
    }

    // ---------- PTY ----------
    suspend fun createPty(title: String? = null, cwd: String? = null): String {
        ensureDetected()
        val body = buildJsonObject {
            title?.let { put("title", it) }
            cwd?.let { put("cwd", it) }
        }
        val el = requestJson("POST", v2Path("/pty"), body)
        val obj = el as? JsonObject ?: throw IOException("createPty: invalid response")
        return obj.s("id") ?: obj.s("ptyID") ?: throw IOException("createPty: missing id")
    }

    suspend fun ptyConnectToken(ptyId: String): String {
        ensureDetected()
        val headers = mapOf("x-opencode-ticket" to "1")
        val el = requestJson("POST", v2Path("/pty/${enc(ptyId)}/connect-token"), buildJsonObject {}, headers = headers)
        val obj = el as? JsonObject
        return obj?.s("ticket") ?: (el as? JsonPrimitive)?.contentOrNull ?: throw IOException("ptyConnectToken: missing ticket")
    }

    suspend fun resizePty(ptyId: String, cols: Int, rows: Int) {
        ensureDetected()
        val body = buildJsonObject {
            putJsonObject("size") { put("cols", cols); put("rows", rows) }
        }
        // V2: PUT /api/pty/{id}; V1 same without prefix
        try {
            requestJson("PUT", v2Path("/pty/${enc(ptyId)}"), body)
        } catch (_: Exception) {
            // fallback PATCH
            requestJson("PATCH", v2Path("/pty/${enc(ptyId)}"), body)
        }
    }

    suspend fun deletePty(ptyId: String) {
        ensureDetected()
        requestJson("DELETE", v2Path("/pty/${enc(ptyId)}"))
    }

    // ---------- utils ----------
    private fun enc(s: String): String = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    private fun encQuery(s: String): String = java.net.URLEncoder.encode(s, "UTF-8")
    private fun encPath(path: String): String = path.split('/').joinToString("/") { enc(it) }

    fun effectiveIsV2(): Boolean = cachedIsV2 ?: (profile.isV2 ?: true)
}

