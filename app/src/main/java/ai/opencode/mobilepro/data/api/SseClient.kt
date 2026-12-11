package ai.opencode.mobilepro.data.api

import ai.opencode.mobilepro.data.model.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import java.util.concurrent.TimeUnit

fun sseEvents(profile: ServerProfile, isV2: Boolean, directory: String? = null): Flow<SseEvent> = channelFlow {
    var backoffMs = 1_000L
    val maxBackoffMs = 30_000L

    // Local client mirroring OpenCodeApi auth (Basic when password non-blank).
    // Declared OUTSIDE the try/finally below: a local declared inside `try`
    // is not visible in `finally` in Kotlin ("Unresolved reference 'client'").
    val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS) // SSE stream: no read timeout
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

    val base = normalizeBase(profile.url)
    val path = if (isV2) "/api/event" else "/global/event"
    var attemptUrl = base + path
    if (!directory.isNullOrBlank()) {
        attemptUrl += "?directory=" + java.net.URLEncoder.encode(directory, "UTF-8")
    }

    try {
    while (isActive) {
        // Latch completed on failure/close; awaited below so collector suspends (not polls).
        val done = CompletableDeferred<Unit>()
        var source: EventSource? = null
        try {
            val builder = Request.Builder()
                .url(attemptUrl)
                .header("Accept", "text/event-stream")
            if (!directory.isNullOrBlank()) {
                builder.header("x-opencode-directory", directoryHeaderValueForSse(directory))
            }
            val request = builder.build()
            val factory = EventSources.createFactory(client)
            source = factory.newEventSource(request, object : EventSourceListener() {
                override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                    val parsed = parseSseData(data, type) ?: return
                    trySend(parsed)
                    // Successful delivery resets backoff progress on next reconnect cycle only via outer var.
                    backoffMs = 1_000L
                }
                override fun onFailure(eventSource: EventSource, t: Throwable?, response: okhttp3.Response?) {
                    done.complete(Unit)
                }
                override fun onClosed(eventSource: EventSource) {
                    done.complete(Unit)
                }
                override fun onOpen(eventSource: EventSource, response: okhttp3.Response) {
                    super.onOpen(eventSource, response)
                }
            })
            done.await()
        } catch (e: kotlinx.coroutines.CancellationException) {
            source?.cancel()
            throw e
        } catch (_: Throwable) {
            // fall through to backoff/retry
        }
        source?.cancel()
        if (!isActive) break
        // Exponential backoff 1s -> 30s, retry forever while collecting.
        // Reset rule: a connection that delivered at least one event resets via onEvent above;
        // a connection that failed immediately keeps growing backoff.
        delay(backoffMs)
        backoffMs = (backoffMs * 2).coerceAtMost(maxBackoffMs)
    }
    } finally {
        // Runs even when the flow is cancelled mid-loop — otherwise the
        // OkHttp dispatcher threads leak on every restart of the SSE flow.
        client.dispatcher.executorService.shutdown()
    }
}

private fun directoryHeaderValueForSse(directory: String): String {
    return if (directory.any { it.code > 0x7f || it == '%' }) {
        java.net.URLEncoder.encode(directory, "UTF-8").replace("+", "%20")
    } else directory
}

private fun parseSseData(data: String, sseType: String?): SseEvent? {
    val trimmed = data.trim()
    if (trimmed.isEmpty()) return null
    // Heartbeats / comments may arrive as non-JSON; ignore
    val el = runCatching { AppJson.parseToJsonElement(trimmed) }.getOrNull() as? JsonObject ?: return null
    return buildSseEvent(el, sseType)
}

internal fun buildSseEvent(root: JsonObject, sseType: String? = null): SseEvent? {
    val type = (root["type"] as? JsonPrimitive)?.contentOrNull ?: sseType ?: return null
    val props = (root["properties"] as? JsonObject) ?: (root["data"] as? JsonObject) ?: root
    // sessionID resolution: nested props, else root info/session fields
    fun findString(obj: JsonObject, vararg keys: String): String? {
        for (k in keys) {
            val v = obj[k] as? JsonPrimitive
            val c = v?.contentOrNull
            if (!c.isNullOrBlank()) return c
        }
        return null
    }
    val sessionID = findString(props, "sessionID", "sessionId")
        ?: findString(root, "sessionID", "sessionId")
        ?: (props["session"] as? JsonObject)?.let { findString(it, "id", "sessionID") }
        ?: (props["info"] as? JsonObject)?.let { findString(it, "sessionID", "id") }
    val messageID = findString(props, "messageID", "assistantMessageID", "messageId")
        ?: findString(root, "messageID", "assistantMessageID")
        ?: (props["message"] as? JsonObject)?.let { findString(it, "id", "messageID") }
        ?: (props["info"] as? JsonObject)?.let { findString(it, "id") }

    // text: delta/text/content fields
    val text = findString(props, "delta", "text")
        ?: ((props["content"] as? JsonArray)?.firstOrNull() as? JsonObject)?.let { findString(it, "text", "delta") }
        ?: findString(root, "delta", "text")

    // part extraction: props.part || props.content(part-like) || root.part
    var part: MessagePart? = null
    val partObj = (props["part"] as? JsonObject)
        ?: (root["part"] as? JsonObject)
        ?: (props["content"] as? JsonObject)?.takeIf { it.containsKey("type") }
    if (partObj != null) {
        part = parseSsePart(partObj, messageID ?: "")
    } else if (type == "message.part.updated" || type == "message.updated") {
        // Some servers nest the updated part/message under properties.info / properties.message
        val nested = (props["info"] as? JsonObject) ?: (props["message"] as? JsonObject)
        if (nested != null) {
            // If nested looks like a part (has type text/tool...), parse as part; else try its parts/content
            val t = (nested["type"] as? JsonPrimitive)?.contentOrNull
            if (t != null && t in setOf("text", "tool", "reasoning", "file", "step-start", "step-finish")) {
                part = parseSsePart(nested, messageID ?: (nested["messageID"] as? JsonPrimitive)?.contentOrNull ?: "")
            } else {
                val arr = (nested["parts"] as? JsonArray) ?: (nested["content"] as? JsonArray)
                val first = (arr?.firstOrNull() as? JsonObject)
                if (first != null) part = parseSsePart(first, messageID ?: "")
            }
        }
    }

    // Refine text from part when delta events carry part text
    val finalText = text ?: part?.text
    return SseEvent(type = type, sessionID = sessionID, messageID = messageID, part = part, text = finalText, raw = root)
}

private fun parseSsePart(obj: JsonObject, messageID: String): MessagePart {
    fun s(key: String): String? = (obj[key] as? JsonPrimitive)?.contentOrNull
    val type = s("type") ?: "text"
    val id = s("id") ?: s("partID") ?: "${messageID}:$type:0"
    val text = s("text") ?: s("delta")
    val tool = s("tool") ?: s("name")?.takeIf { type == "tool" }
    val callID = s("callID") ?: s("callId")
    val stateObj = obj["state"] as? JsonObject
    val stateStr = (stateObj?.get("status") as? JsonPrimitive)?.contentOrNull
        ?: (obj["state"] as? JsonPrimitive)?.contentOrNull
        ?: s("status")
    val inputStr = stateObj?.get("input")?.toString() ?: obj["input"]?.toString()
    val outputStr = s("output") ?: run {
        val contentArr = stateObj?.get("content") as? JsonArray
        contentArr?.mapNotNull { (it as? JsonObject)?.let { o -> (o["text"] as? JsonPrimitive)?.contentOrNull } }?.joinToString("\n")?.takeIf { it.isNotBlank() }
    }
    val title = ((stateObj?.get("metadata") as? JsonObject)?.get("title") as? JsonPrimitive)?.contentOrNull ?: s("title")
    val msgId = s("messageID") ?: messageID
    return MessagePart(id = id, messageID = msgId, type = type, text = text, tool = tool, callID = callID, state = stateStr, input = inputStr, output = outputStr, title = title)
}
