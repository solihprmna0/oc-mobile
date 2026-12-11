package ai.opencode.mobilepro.terminal

import ai.opencode.mobilepro.data.api.OpenCodeApi
import ai.opencode.mobilepro.data.model.ServerProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Live connection to a remote (server-side) pseudoterminal.
 *
 * [send] writes input frames, [resize] asks the server to resize the pty,
 * [close] tears the socket down (and cancels the reconnect loop). Implementations
 * must be safe to call from any thread; [send] after [close] is a no-op.
 */
interface RemotePtyHandle {
    suspend fun send(bytes: ByteArray)
    fun resize(cols: Int, rows: Int)
    suspend fun close()
}

/**
 * Connects to server-side ptys over WebSocket.
 *
 * Protocol (per CONTRACT):
 *  - V2: ticket via `POST /api/pty/{id}/connect-token` (header
 *    `x-opencode-ticket: 1`) through [OpenCodeApi.ptyConnectToken], then
 *    `GET {ws}/api/pty/{id}/connect?ticket=…`.
 *  - V1: `GET {ws}/pty/{id}/connect` (with the Basic-auth header; no ticket
 *    fetch — V1 servers do not issue one, and trying costs a round-trip that
 *    can hang the connect path).
 *
 * Incoming frames are delivered to the `onData` callback given to [connect]:
 * text frames are decoded as UTF-8, binary frames are passed through raw.
 * Outgoing input is sent as text frames (the server speaks text).
 *
 * Failure handling: if the socket drops, [connect]'s reconnection loop retries
 * with exponential backoff (1s → 30s cap) and re-fetches the ticket each time,
 * until [RemotePtyHandle.close] is called. The public [connect] suspends only
 * until the *first* successful socket open (or a short timeout), then returns
 * the handle so the UI can start typing; later reconnects happen in the
 * background.
 *
 * @param profile the server to talk to (provides URL + credentials).
 * @param isV2 `true` for the `/api/…` protocol, `false` for the legacy one.
 *   When `null`, the server profile's own flag is used (`true` if unknown),
 *   mirroring the CONTRACT default.
 */
class RemotePtyClient(
    private val profile: ServerProfile,
    private val isV2: Boolean? = null,
) {
    private val effectiveV2: Boolean
        get() = isV2 ?: profile.isV2 ?: true

    /**
     * Opens (or re-opens) the WebSocket for [ptyId] and streams output into
     * [onData]. Suspends until the first successful connection; throws
     * [IOException] if the connection cannot be established within
     * [CONNECT_TIMEOUT_MS].
     */
    suspend fun connect(ptyId: String, onData: (ByteArray) -> Unit): RemotePtyHandle {
        val api = OpenCodeApi(profile)
        val handle = WebSocketRemotePtyHandle(
            api = api,
            profile = profile,
            ptyId = ptyId,
            isV2 = effectiveV2,
            onData = onData,
        )
        handle.start()
        val opened = withTimeoutOrNull(CONNECT_TIMEOUT_MS) {
            handle.awaitConnected()
        }
        if (opened != true) {
            handle.close()
            throw IOException("RemotePty: failed to connect to pty $ptyId within ${CONNECT_TIMEOUT_MS}ms")
        }
        return handle
    }

    private class WebSocketRemotePtyHandle(
        private val api: OpenCodeApi,
        private val profile: ServerProfile,
        private val ptyId: String,
        private val isV2: Boolean,
        private val onData: (ByteArray) -> Unit,
    ) : RemotePtyHandle {

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val started = AtomicBoolean(false)
        private val closedFlag = AtomicBoolean(false)

        @Volatile
        private var webSocket: WebSocket? = null

        @Volatile
        private var connectedOnce = false

        private val connectMutex = java.util.concurrent.locks.ReentrantLock()
        private val connectCondition = connectMutex.newCondition()

        private var reconnectJob: Job? = null

        fun start() {
            if (!started.compareAndSet(false, true)) return
            api.profile // (api holds profile; kept for parity with constructor)
            reconnectJob = scope.launch { runReconnectLoop() }
        }

        suspend fun awaitConnected(): Boolean {
            return withContext(Dispatchers.Default) {
                connectMutex.lock()
                try {
                    var deadline = System.nanoTime() + CONNECT_TIMEOUT_MS * 1_000_000L
                    while (!connectedOnce && !closedFlag.get() && System.nanoTime() < deadline) {
                        val remainingMs = ((deadline - System.nanoTime()) / 1_000_000L).coerceAtLeast(1L)
                        connectCondition.await(remainingMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                    }
                    connectedOnce && !closedFlag.get()
                } finally {
                    connectMutex.unlock()
                }
            }
        }

        private suspend fun runReconnectLoop() {
            var backoffMs = INITIAL_BACKOFF_MS
            while (!closedFlag.get() && scope.isActive) {
                val ok = tryOpenOnce()
                if (ok) {
                    backoffMs = INITIAL_BACKOFF_MS
                    // Socket is live; wait until it closes (listener nulls it).
                    while (!closedFlag.get() && webSocket != null && scope.isActive) {
                        delay(250)
                    }
                }
                if (closedFlag.get() || !scope.isActive) break
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
            }
        }

        private suspend fun tryOpenOnce(): Boolean {
            if (closedFlag.get() || !scope.isActive) return false
            // Reset per-attempt: without this, a reconnect would report success
            // from the previous connection before the new socket even opens.
            connectMutex.lock()
            try { connectedOnce = false } finally { connectMutex.unlock() }
            val wsUrl = try {
                buildWebSocketUrl()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                return false
            }
            val request = Request.Builder()
                .url(wsUrl)
                .header("Authorization", basicAuthHeader(profile))
                .build()
            val listener = object : WebSocketListener() {
                override fun onOpen(ws: WebSocket, response: Response) {
                    webSocket = ws
                    signalConnected()
                }

                override fun onMessage(ws: WebSocket, text: String) {
                    runCatching { onData(text.toByteArray(Charsets.UTF_8)) }
                }

                override fun onMessage(ws: WebSocket, bytes: ByteString) {
                    runCatching { onData(bytes.toByteArray()) }
                }

                override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                    // Normal close handshake in progress; let onClosed finish it.
                }

                override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                    if (webSocket === ws) webSocket = null
                }

                override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                    if (webSocket === ws) webSocket = null
                }
            }
            val socket = try {
                api.httpClient.newWebSocket(request, listener)
            } catch (_: Exception) {
                return false
            }
            webSocket = socket
            // Give the socket a brief chance to open before reporting failure
            // (onOpen fires on OkHttp's dispatcher, usually within ms).
            val deadline = System.nanoTime() + OPEN_GRACE_MS * 1_000_000L
            while (!closedFlag.get() && System.nanoTime() < deadline) {
                if (connectedOnce) return true
                if (webSocket == null) return false
                delay(50)
            }
            return connectedOnce
        }

        private fun signalConnected() {
            connectMutex.lock()
            try {
                connectedOnce = true
                connectCondition.signalAll()
            } finally {
                connectMutex.unlock()
            }
        }

        private suspend fun buildWebSocketUrl(): String {
            val base = api.baseUrl.trimEnd('/')
            val wsBase = when {
                base.startsWith("https://", ignoreCase = true) -> "wss://" + base.substring(8)
                base.startsWith("http://", ignoreCase = true) -> "ws://" + base.substring(7)
                base.startsWith("wss://", ignoreCase = true) -> base
                base.startsWith("ws://", ignoreCase = true) -> base
                else -> "wss://$base"
            }
            val path = if (isV2) "/api/pty/$ptyId/connect" else "/pty/$ptyId/connect"
            val url = StringBuilder(wsBase).append(path)
            if (isV2) {
                val ticket = withContext(Dispatchers.IO) { api.ptyConnectToken(ptyId) }
                url.append("?ticket=").append(UriEncode.encodeQueryComponent(ticket))
            }
            return url.toString()
        }

        override suspend fun send(bytes: ByteArray) {
            if (closedFlag.get() || bytes.isEmpty()) return
            val ws = webSocket ?: return
            val text = try {
                String(bytes, Charsets.UTF_8)
            } catch (_: Exception) {
                return
            }
            withContext(Dispatchers.Default) {
                runCatching { ws.send(text) }
            }
        }

        override fun resize(cols: Int, rows: Int) {
            if (closedFlag.get()) return
            val safeCols = cols.coerceIn(1, 1000)
            val safeRows = rows.coerceIn(1, 1000)
            scope.launch {
                runCatching {
                    withContext(Dispatchers.IO) { api.resizePty(ptyId, safeCols, safeRows) }
                }
            }
        }

        override suspend fun close() {
            if (!closedFlag.compareAndSet(false, true)) return
            runCatching { webSocket?.close(1000, "client closing") }
            webSocket = null
            reconnectJob?.cancel()
            scope.cancel()
            signalConnected()
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 15_000L
        private const val OPEN_GRACE_MS = 2_000L
        private const val INITIAL_BACKOFF_MS = 1_000L
        private const val MAX_BACKOFF_MS = 30_000L

        private fun basicAuthHeader(profile: ServerProfile): String {
            val user = profile.username.ifBlank { "opencode" }
            val password = profile.password
            val credentials = "$user:$password"
            val encoded = android.util.Base64.encodeToString(
                credentials.toByteArray(Charsets.UTF_8),
                android.util.Base64.NO_WRAP,
            )
            return "Basic $encoded"
        }

        internal object UriEncode {
            private const val HEX = "0123456789ABCDEF"

            fun encodeQueryComponent(value: String): String {
                val sb = StringBuilder(value.length)
                for (byte in value.toByteArray(Charsets.UTF_8)) {
                    val b = byte.toInt() and 0xFF
                    val ch = b.toChar()
                    val unreserved = ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' ||
                        ch == '-' || ch == '_' || ch == '.' || ch == '~'
                    if (unreserved) {
                        sb.append(ch)
                    } else {
                        sb.append('%').append(HEX[(b shr 4) and 0xF]).append(HEX[b and 0xF])
                    }
                }
                return sb.toString()
            }
        }
    }
}
