package ai.opencode.mobilepro.terminal

import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Local pseudoterminal session (`/system/bin/sh`) for the on-device shell.
 *
 * Primary path: the JNI bridge in `libocmp_pty.so` (`pty_bridge.c`), which does
 * `openpty()` + `fork()` + `execve("/system/bin/sh", …)` so the shell gets a real
 * controlling tty (job control, `SIGWINCH` on resize, echo/canonical handling by
 * the line discipline).
 *
 * Fallback path: if the native library cannot be loaded (e.g. an x86_64 emulator
 * image while `abiFilters` only ship arm ABIs, or any other load failure) a plain
 * [ProcessBuilder] pipe shell is spawned in the same cwd/environment. Input/output
 * go through pipes, so `resize()` is a no-op there — the public API is identical.
 *
 * Native methods are *instance* methods on this class (see the `native*` declarations
 * below). Instance natives avoid the overloaded-symbol mangling that pairs like
 * `resize(rows, cols)` / `resize(handle, rows, cols)` would need, and match the
 * already-kept ProGuard rule `-keepclasseswithmembernames … LocalPty { native <methods>; }`.
 * The JNI symbols are therefore:
 * `Java_ai_opencode_mobilepro_terminal_LocalPty_nativeCreate`, `…_nativeResize`,
 * `…_nativeWrite`, `…_nativeRead`, `…_nativeClose`, `…_nativeIsAlive`,
 * `…_nativePid`, `…_nativeWait`.
 *
 * All native calls for a session are serialised on [nativeLock]; in particular
 * `close()` cannot free the native handle while a `read`/`write` is in flight.
 * `awaitExit()` polls [isAlive] (short locked calls) instead of holding the lock
 * inside a blocking `waitpid`.
 */
class LocalPty private constructor(
    /** Native handle (`int64` pointer to the C session struct); `0` on the process fallback. */
    @JvmField val handle: Long,
    private val process: Process?,
) {
    private val nativeLock = Any()

    @Volatile
    private var closed = false

    @Volatile
    private var cachedExitCode: Int = Int.MIN_VALUE

    @Volatile
    private var latestRows: Int = 24

    @Volatile
    private var latestCols: Int = 80

    // ---- Process-fallback drain buffer (read thread -> readAvailable) ----
    private val fallbackLock = Any()
    private var fbData = ByteArray(DEFAULT_BUFFER_BYTES)
    private var fbStart = 0
    private var fbEnd = 0

    init {
        if (process != null) {
            val reader = Thread(
                {
                    try {
                        val input = process.inputStream
                        val buf = ByteArray(DEFAULT_BUFFER_BYTES)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            appendFallback(buf.copyOf(n))
                        }
                    } catch (_: Exception) {
                        // Stream closed / process destroyed: reader just ends.
                    }
                },
                "ocmp-localpty-reader",
            )
            reader.isDaemon = true
            reader.start()
        }
    }

    // ------------------------------------------------------------------
    // JNI bridge (implemented in pty_bridge.c; symbols documented above)
    // ------------------------------------------------------------------

    /** Forks the shell on a fresh pty; returns the handle, or `0` on failure. */
    private external fun nativeCreate(cwd: String, env: Array<String>, rows: Int, cols: Int): Long

    private external fun nativeResize(handle: Long, rows: Int, cols: Int): Boolean

    /** @return bytes written, or a negative value on error. */
    private external fun nativeWrite(handle: Long, data: ByteArray): Int

    /** Non-blocking drain of pending output; empty array when nothing is available. */
    private external fun nativeRead(handle: Long, maxBytes: Int): ByteArray

    private external fun nativeClose(handle: Long): Boolean

    private external fun nativeIsAlive(handle: Long): Boolean

    private external fun nativePid(handle: Long): Int

    /**
     * Waits for the child (blocking in C). This class only calls it after [isAlive]
     * has already reaped/reported the exit, so in practice it returns the cached
     * exit status immediately. Exit codes: normal exit → its code; killed by
     * signal N → `-N`; unknown → `-1`.
     */
    private external fun nativeWait(handle: Long): Int

    // ------------------------------------------------------------------
    // Public API (consumed by Agent C)
    // ------------------------------------------------------------------

    /** `true` while the shell process is running. */
    val isAlive: Boolean
        get() {
            if (closed) return false
            process?.let { return it.isAlive }
            if (handle == 0L) return false
            return synchronized(nativeLock) {
                if (closed) false
                else runCatching { nativeIsAlive(handle) }.getOrDefault(false)
            }
        }

    /** OS pid of the shell, or `0` when unknown (fallback on exotic runtimes). */
    fun pid(): Int {
        process?.let { return 0 } // Android Process exposes no pid(); unknown -> 0
        if (handle == 0L) return 0
        return synchronized(nativeLock) {
            if (closed) 0 else runCatching { nativePid(handle) }.getOrDefault(0)
        }
    }

    /** Writes user input (keystrokes, pasted text, escape sequences) to the shell. */
    fun writeInput(bytes: ByteArray) {
        if (bytes.isEmpty() || closed) return
        if (process != null) {
            synchronized(nativeLock) {
                if (closed) return
                try {
                    val out = process.outputStream
                    out.write(bytes)
                    out.flush()
                } catch (_: Exception) {
                    // Broken pipe etc.: the session is going away; awaitExit()/isAlive report it.
                }
            }
        } else {
            synchronized(nativeLock) {
                if (!closed && handle != 0L) {
                    runCatching { nativeWrite(handle, bytes) }
                }
            }
        }
    }

    /** Convenience overload for text input. */
    fun writeInput(text: String) = writeInput(text.toByteArray(Charsets.UTF_8))

    /**
     * Drains up to [max] bytes of shell output without blocking.
     * Returns an empty array when nothing is pending.
     */
    fun readAvailable(max: Int = DEFAULT_BUFFER_BYTES): ByteArray {
        val limit = max.coerceIn(1, MAX_READ_BYTES)
        if (process != null) {
            return synchronized(fallbackLock) { drainFallbackLocked(limit) }
        }
        if (handle == 0L) return ByteArray(0)
        return synchronized(nativeLock) {
            if (closed) ByteArray(0)
            else runCatching { nativeRead(handle, limit) }.getOrDefault(ByteArray(0))
        }
    }

    /** Updates the pty window size (native path sends `SIGWINCH` via the ioctl). */
    fun resize(rows: Int, cols: Int) {
        val r = rows.coerceIn(1, MAX_DIMENSION)
        val c = cols.coerceIn(1, MAX_DIMENSION)
        latestRows = r
        latestCols = c
        if (process != null || handle == 0L || closed) return
        synchronized(nativeLock) {
            if (!closed) runCatching { nativeResize(handle, r, c) }
        }
    }

    /**
     * Closes the session. Idempotent. Closing the pty master (or destroying the
     * fallback process) delivers `SIGHUP` to the shell. Does not block waiting
     * for the child to exit — use [awaitExit] for that.
     */
    fun close() {
        synchronized(nativeLock) {
            if (closed) return
            closed = true
            val proc = process
            if (proc != null) {
                runCatching { proc.outputStream.close() }
                runCatching { proc.destroy() }
                try {
                    if (!proc.waitFor(200, TimeUnit.MILLISECONDS)) {
                        runCatching { proc.destroyForcibly() }
                    }
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    runCatching { proc.destroyForcibly() }
                } catch (_: Exception) {
                    // Ignore: destroyForcibly above is the last resort.
                }
                cachedExitCode = runCatching { proc.exitValue() }.getOrDefault(Int.MIN_VALUE)
            } else if (handle != 0L) {
                runCatching { nativeClose(handle) }
            }
        }
    }

    /**
     * Blocks until the shell exits and returns its exit code (normal exit code,
     * `-signal` when killed by a signal, `-1` when unknown / already closed).
     * Safe to call repeatedly; the result is cached.
     */
    fun awaitExit(): Int {
        cachedExitCode.takeIf { it != Int.MIN_VALUE }?.let { return it }
        process?.let { proc ->
            val code = proc.waitFor()
            cachedExitCode = code
            return code
        }
        // Native: poll isAlive (short locked calls) so close() is never stuck
        // behind a blocking waitpid holding nativeLock.
        var interrupted = false
        while (isAlive) {
            try {
                Thread.sleep(10)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                interrupted = true
                break
            }
        }
        if (interrupted) return -1
        return synchronized(nativeLock) {
            cachedExitCode.takeIf { it != Int.MIN_VALUE } ?: run {
                val code = if (!closed && handle != 0L) {
                    runCatching { nativeWait(handle) }.getOrDefault(-1)
                } else {
                    -1
                }
                cachedExitCode = code
                code
            }
        }
    }

    // ------------------------------------------------------------------
    // Fallback buffer helpers
    // ------------------------------------------------------------------

    private fun appendFallback(chunk: ByteArray) {
        if (chunk.isEmpty()) return
        synchronized(fallbackLock) {
            val available = fbEnd - fbStart
            val needed = available + chunk.size
            if (needed > fbData.size) {
                var newSize = fbData.size
                while (newSize < needed) newSize *= 2
                val next = ByteArray(newSize)
                System.arraycopy(fbData, fbStart, next, 0, available)
                fbData = next
                fbStart = 0
                fbEnd = available
            } else if (fbEnd + chunk.size > fbData.size) {
                // Compact towards the front to make room at the tail.
                System.arraycopy(fbData, fbStart, fbData, 0, available)
                fbStart = 0
                fbEnd = available
            }
            System.arraycopy(chunk, 0, fbData, fbEnd, chunk.size)
            fbEnd += chunk.size
        }
    }

    private fun drainFallbackLocked(max: Int): ByteArray {
        val available = fbEnd - fbStart
        if (available <= 0) return ByteArray(0)
        val n = minOf(max, available)
        val out = fbData.copyOfRange(fbStart, fbStart + n)
        fbStart += n
        if (fbStart == fbEnd) {
            fbStart = 0
            fbEnd = 0
        }
        return out
    }

    companion object {
        private const val DEFAULT_BUFFER_BYTES = 8192
        private const val MAX_READ_BYTES = 256 * 1024
        private const val MAX_DIMENSION = 1000

        /**
         * `true` when `libocmp_pty.so` loaded successfully and the JNI pty path
         * is in use. `false` means [open] uses the ProcessBuilder fallback.
         */
        val nativeAvailable: Boolean = try {
            System.loadLibrary("ocmp_pty")
            true
        } catch (_: Throwable) {
            // UnsatisfiedLinkError (missing .so / wrong ABI), SecurityException, …
            false
        }

        /**
         * Opens a local shell.
         *
         * @param cwd working directory for the shell (typically `filesDir/home`);
         *            created if missing.
         * @param env extra environment (`KEY=VALUE` semantics via the map). Sensible
         *            defaults for `HOME`, `TERM=xterm-256color` and `PATH`
         *            (`<cwd>/bin:/system/bin:/system/xbin`) are filled in first and
         *            overridden by anything the caller passes.
         * @param rows terminal rows, @param cols terminal columns.
         */
        fun open(cwd: String, env: Map<String, String>, rows: Int = 24, cols: Int = 80): LocalPty {
            val safeRows = rows.coerceIn(1, MAX_DIMENSION)
            val safeCols = cols.coerceIn(1, MAX_DIMENSION)
            val effectiveCwd = cwd.ifBlank { "." }
            runCatching { File(effectiveCwd).mkdirs() }

            val merged = LinkedHashMap<String, String>()
            // Inherit the host process env first (ANDROID_ROOT, ANDROID_DATA, …:
            // the native execve child gets *only* this map), then our defaults,
            // then whatever the caller explicitly passes wins.
            merged.putAll(runCatching { System.getenv() }.getOrNull() ?: emptyMap())
            merged["HOME"] = effectiveCwd
            merged["TERM"] = "xterm-256color"
            merged["PATH"] = "$effectiveCwd/bin:/system/bin:/system/xbin"
            merged["SHELL"] = "/system/bin/sh"
            merged.putAll(env)

            if (nativeAvailable) {
                try {
                    // Instance native: a throwaway probe instance only exists to
                    // invoke nativeCreate(); create() itself uses no instance state.
                    val probe = LocalPty(handle = 0L, process = null)
                    val envArray = merged.entries.mapNotNull { (key, value) ->
                        if (key.isBlank() || key.contains('=') || key.contains('\n') || key.contains('\u0000')) {
                            null
                        } else {
                            key + "=" + value.replace('\n', ' ').replace('\u0000', ' ')
                        }
                    }.toTypedArray()
                    val h = probe.nativeCreate(effectiveCwd, envArray, safeRows, safeCols)
                    if (h != 0L) return LocalPty(handle = h, process = null)
                    // h == 0: native side failed (fork/openpty) — try the fallback below.
                } catch (_: Throwable) {
                    // Linkage/exec failure: fall through to the process fallback.
                }
            }
            return openWithProcess(effectiveCwd, merged)
        }

        private fun openWithProcess(cwd: String, env: Map<String, String>): LocalPty {
            val builder = ProcessBuilder(listOf("/system/bin/sh"))
            builder.directory(File(cwd))
            builder.redirectErrorStream(true)
            builder.environment().putAll(env)
            val proc = builder.start()
            return LocalPty(handle = 0L, process = proc)
        }
    }
}
