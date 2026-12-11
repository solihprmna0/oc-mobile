package ai.opencode.mobilepro.data.api

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit
import ai.opencode.mobilepro.data.model.AppJson
import ai.opencode.mobilepro.data.model.ServerProfile

data class PairingLink(
    val origin: String,
    val code: String,
    val alternateOrigins: List<String> = emptyList(),
    val name: String? = null
)

object PairingParser {
    private val codeRegex = Regex("[A-Za-z0-9_-]+")

    fun parse(text: String): PairingLink? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null

        // JSON payload: {"code":"...","urls":[...],"name":...}
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            val link = parseJsonPayload(trimmed)
            if (link != null) return link
            // fall through - may still be some other JSON-ish input, but treat as invalid
            // continue to other parsers as fallback
        }

        // https://opencode.ai/pair#<base64url-json>
        if ((trimmed.startsWith("https://") || trimmed.startsWith("http://")) && trimmed.contains("#")) {
            val hashPart = trimmed.substringAfter("#", "")
            if (hashPart.isNotBlank()) {
                val decoded = decodeBase64Url(hashPart)
                if (decoded != null && decoded.trim().startsWith("{")) {
                    val link = parseJsonPayload(decoded)
                    if (link != null) return link
                }
            }
        }

        // opencode://pair?code=..&url=..&name=.. (also opencodeconnect://)
        if (trimmed.startsWith("opencode://") || trimmed.startsWith("opencodeconnect://")) {
            val link = parsePairDeepLink(trimmed)
            if (link != null) return link
        }

        // {origin}/auth/connect/{code}
        if (trimmed.contains("/auth/connect/")) {
            val normalized = normalizeOriginInput(trimmed)
            val parsed = parseAuthConnectUrl(normalized)
            if (parsed != null) return parsed
        }

        // Bare code only (no origin) - cannot redeem without origin, return null
        // Caller should handle bare code via manual URL entry.
        // But be permissive: if looks like code alone, return null per contract expectations.
        // (Contract says PairingLink has origin, so bare code without origin is not a valid link.)

        return null
    }

    private fun parseJsonPayload(jsonText: String): PairingLink? {
        return try {
            val obj = AppJson.parseToJsonElement(jsonText).jsonObject
            val code = (obj["code"] as? JsonPrimitive)?.contentOrNull?.trim() ?: return null
            if (!codeRegex.matches(code)) return null
            val urls = (obj["urls"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull {
                (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotBlank() }
                    ?.let { u -> normalizeOriginInput(u) }
            }?.filter { it.isNotBlank() }?.distinct() ?: emptyList()
            if (urls.isEmpty()) return null
            val sorted = urls.sortedBy { isLoopbackHost(it) }
            val name = (obj["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
            PairingLink(origin = sorted.first(), code = code, alternateOrigins = sorted.drop(1), name = name)
        } catch (_: Exception) {
            null
        }
    }

    private fun parsePairDeepLink(text: String): PairingLink? {
        return try {
            val queryIdx = text.indexOf('?')
            if (queryIdx < 0) return null
            val query = text.substring(queryIdx + 1)
            val params = query.split('&').mapNotNull { part ->
                val eq = part.indexOf('=')
                if (eq <= 0) null else part.substring(0, eq) to java.net.URLDecoder.decode(part.substring(eq + 1), "UTF-8")
            }.groupBy({ it.first }, { it.second })
            val code = params["code"]?.firstOrNull()?.trim() ?: return null
            if (!codeRegex.matches(code)) return null
            val urlsRaw = params["url"].orEmpty()
            val urls = urlsRaw.map { normalizeOriginInput(it) }.filter { it.isNotBlank() }.distinct()
            if (urls.isEmpty()) return null
            val sorted = urls.sortedBy { isLoopbackHost(it) }
            val name = params["name"]?.firstOrNull()?.trim()?.takeIf { it.isNotBlank() }
            PairingLink(origin = sorted.first(), code = code, alternateOrigins = sorted.drop(1), name = name)
        } catch (_: Exception) { null }
    }

    private fun parseAuthConnectUrl(text: String): PairingLink? {
        return try {
            val marker = "/auth/connect/"
            val idx = text.indexOf(marker)
            if (idx < 0) return null
            val originPart = text.substring(0, idx).trimEnd('/')
            val codePart = text.substring(idx + marker.length).substringBefore('?').substringBefore('#').trimEnd('/')
            if (!codeRegex.matches(codePart)) return null
            val origin = normalizeOriginInput(originPart)
            if (origin.isBlank()) return null
            PairingLink(origin = origin, code = codePart)
        } catch (_: Exception) { null }
    }

    private fun decodeBase64Url(input: String): String? {
        return try {
            val s = input.trim().replace('-', '+').replace('_', '/')
            val padded = s + "=".repeat((4 - s.length % 4) % 4)
            val bytes = Base64.decode(padded, Base64.DEFAULT)
            String(bytes, Charsets.UTF_8)
        } catch (_: Exception) {
            // Fallback with java.util.Base64 (JVM) - useful in tests / non-Android
            try {
                val s = input.trim().replace('-', '+').replace('_', '/')
                val padded = s + "=".repeat((4 - s.length % 4) % 4)
                val bytes = java.util.Base64.getDecoder().decode(padded)
                String(bytes, Charsets.UTF_8)
            } catch (_: Exception) { null }
        }
    }

    internal fun normalizeOriginInput(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return ""
        val withScheme = if (trimmed.contains("://")) trimmed else "http://$trimmed"
        val stripped = withScheme.trimEnd('/')
        return try {
            val uri = java.net.URI(stripped)
            val scheme = uri.scheme?.lowercase() ?: return ""
            if (scheme != "http" && scheme != "https") return ""
            if (uri.host.isNullOrBlank()) return ""
            StringBuilder().apply {
                append(scheme).append("://")
                if (uri.host.contains(':') && !uri.host.startsWith("[")) append("[").append(uri.host).append("]")
                else append(uri.host)
                if (uri.port != -1) append(":").append(uri.port)
                if (!uri.path.isNullOrBlank() && uri.path != "/") append(uri.path.trimEnd('/'))
            }.toString()
        } catch (_: Exception) {
            stripped
        }
    }

    private fun isLoopbackHost(url: String): Boolean {
        return try {
            val h = java.net.URI(url).host ?: return false
            h == "localhost" || h.startsWith("127.") || h == "::1"
        } catch (_: Exception) { false }
    }
}

suspend fun redeemPairing(link: PairingLink): ServerProfile {
    val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    val origins = listOf(link.origin) + link.alternateOrigins
    var lastError: Exception? = null

    for (origin in origins) {
        val base = origin.trimEnd('/')
        val url = "$base/auth/connect/${link.code}"
        val token = withContext(Dispatchers.IO) {
            runCatching {
                val request = Request.Builder()
                    .url(url)
                    .get()
                    .header("Accept", "application/json")
                    .build()
                client.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                    val el = AppJson.parseToJsonElement(body)
                    val obj = (el as? JsonObject)
                    val tokenFromRoot = (obj?.get("token") as? JsonPrimitive)?.contentOrNull
                    val dataObj = obj?.get("data") as? JsonObject
                    val tokenFromData = (dataObj?.get("token") as? JsonPrimitive)?.contentOrNull
                    tokenFromRoot ?: tokenFromData ?: throw IOException("missing token")
                }
            }.getOrNull()
        }
        if (!token.isNullOrBlank()) {
            // Best-effort refresh of reported urls via GET /api/info
            var alternateUrls = link.alternateOrigins
            var detectedV2: Boolean? = null
            val infoToken = token
            val reported = withContext(Dispatchers.IO) {
                runCatching {
                    val req = Request.Builder()
                        .url("$base/api/info")
                        .get()
                        .header("Authorization", basicAuthHeader("opencode", infoToken))
                        .build()
                    client.newCall(req).execute().use { resp ->
                        val bodyTxt = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) return@runCatching null
                        val el = AppJson.parseToJsonElement(bodyTxt)
                        val rootObj = el as? JsonObject
                        val dataObj = (rootObj?.get("data") as? JsonObject) ?: rootObj
                        val urlsArr = dataObj?.get("urls") as? kotlinx.serialization.json.JsonArray
                        urlsArr?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotBlank() } }
                    }
                }.getOrNull()
            }
            if (reported != null && reported.isNotEmpty()) {
                val normalized = reported.map { it.trimEnd('/') }.distinct()
                alternateUrls = normalized.filter { it != base }
                detectedV2 = true
            }
            val hostName = try { java.net.URI(base).host ?: "OpenCode" } catch (_: Exception) { "OpenCode" }
            val displayName = link.name ?: hostName
            return ServerProfile(
                id = java.util.UUID.randomUUID().toString(),
                name = displayName,
                url = base,
                username = "opencode",
                password = token,
                alternateUrls = alternateUrls,
                isV2 = detectedV2,
                lastConnectedAt = 0L
            )
        } else {
            lastError = IOException("redeem failed for origin (status unknown)")
        }
    }
    throw lastError ?: IOException("pairing redeem failed")
}

fun buildManualProfile(name: String, url: String, password: String): ServerProfile {
    val normalized = normalizeBase(url)
    val displayName = if (name.isBlank()) {
        try { java.net.URI(normalized).host ?: "Server" } catch (_: Exception) { "Server" }
    } else name.trim()
    return ServerProfile(
        id = java.util.UUID.randomUUID().toString(),
        name = displayName,
        url = normalized,
        username = "opencode",
        password = password,
        alternateUrls = emptyList(),
        isV2 = null,
        lastConnectedAt = 0L
    )
}

internal fun basicAuthHeader(user: String, password: String): String {
    val creds = "$user:$password"
    val encoded = android.util.Base64.encodeToString(creds.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
    return "Basic $encoded"
}

internal fun normalizeBase(url: String): String {
    var v = url.trim()
    if (v.isBlank()) return v
    if (!v.contains("://")) v = "https://$v"
    return v.trimEnd('/')
}