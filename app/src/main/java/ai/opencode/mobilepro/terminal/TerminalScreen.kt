package ai.opencode.mobilepro.terminal

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import kotlin.math.abs

/**
 * A line in the terminal buffer with per-character run styling.
 * Each run represents a contiguous segment with the same attributes.
 */
data class TerminalLine(
    val text: String,
    val runs: List<Run> = emptyList(),
) {
    data class Run(
        val start: Int,      // column start (inclusive)
        val end: Int,        // column end (exclusive)
        val fg: Long = 0L,   // 0 = default
        val bg: Long = 0L,   // 0 = default
        val bold: Boolean = false,
        val underline: Boolean = false,
        val reverse: Boolean = false,
    )
}

/**
 * Terminal theme definition with full color palette.
 */
data class TerminalThemeDef(
    val name: String,
    val bg: Long,
    val fg: Long,
    val accent: Long,
    val cursor: Long = 0L,
    val selection: Long = 0L,
    val ansiNormal: LongArray = DEFAULT_ANSI_NORMAL,
    val ansiBright: LongArray = DEFAULT_ANSI_BRIGHT,
) {
    companion object {
        const val DEFAULT_NAME = "catppuccin"
    }
}

private val DEFAULT_ANSI_NORMAL = longArrayOf(
    0xFF000000L, 0xFF800000L, 0xFF008000L, 0xFF808000L,
    0xFF000080L, 0xFF800080L, 0xFF008080L, 0xFFC0C0C0L,
)
private val DEFAULT_ANSI_BRIGHT = longArrayOf(
    0xFF808080L, 0xFFFF0000L, 0xFF00FF00L, 0xFFFF0000L,
    0xFF0000FFL, 0xFFFF00FFL, 0xFF00FFFFL, 0xFFFFFFFFL,
)

/**
 * Predefined terminal themes matching popular color schemes.
 */
val TERMINAL_THEMES: Map<String, TerminalThemeDef> = mapOf(
    "catppuccin" to TerminalThemeDef(
        "catppuccin",
        bg = 0xFF1E1E2EL, fg = 0xFFCDD6F4L, accent = 0xFF89B4FAL,
        cursor = 0xFFF5E0DCL, selection = 0xFF585B70L
    ),
    "dracula" to TerminalThemeDef(
        "dracula",
        bg = 0xFF282A36L, fg = 0xFFF8F8F2L, accent = 0xFFBD93F9L,
        cursor = 0xFFF8F8F2L, selection = 0xFF44475AL
    ),
    "tokyonight" to TerminalThemeDef(
        "tokyonight",
        bg = 0xFF1A1B26L, fg = 0xFFC0CAF5L, accent = 0xFF7AA2F7L,
        cursor = 0xFF7AA2F7L, selection = 0xFF3B4261L
    ),
    "gruvbox" to TerminalThemeDef(
        "gruvbox",
        bg = 0xFF1D2021L, fg = 0xFFEBDBB2L, accent = 0xFFFABD2FL,
        cursor = 0xFFEBDBB2L, selection = 0xFF3C3836L
    ),
    "solarized-dark" to TerminalThemeDef(
        "solarized-dark",
        bg = 0xFF002B36L, fg = 0xFF839496L, accent = 0xFF268BD2L,
        cursor = 0xFF839496L, selection = 0xFF073642L
    ),
    "nord" to TerminalThemeDef(
        "nord",
        bg = 0xFF2E3440L, fg = 0xFFD8DEE9L, accent = 0xFF88C0D0L,
        cursor = 0xFF88C0D0L, selection = 0xFF3B4252L
    ),
    "one-dark" to TerminalThemeDef(
        "one-dark",
        bg = 0xFF282C34L, fg = 0xFFABB2BFL, accent = 0xFF61AFEF,
        cursor = 0xFF528BFF, selection = 0xFF3E4451L
    ),
)

fun terminalThemeByName(name: String?): TerminalThemeDef =
    TERMINAL_THEMES[name?.lowercase() ?: TerminalThemeDef.DEFAULT_NAME]
        ?: TERMINAL_THEMES.getValue(TerminalThemeDef.DEFAULT_NAME)

/**
 * High-performance terminal buffer with full CSI/ANSI parsing.
 * Maintains scrollback and current line with per-character attribute runs.
 */
class TerminalBuffer(val maxLines: Int = 5000) {

    @Volatile
    var cols: Int = DEFAULT_COLS
        set(value) { field = value.coerceIn(1, MAX_COLS) }

    @Volatile
    var rows: Int = DEFAULT_ROWS
        set(value) { field = value.coerceIn(1, MAX_ROWS) }

    @Volatile
    var version: Int = 0
        private set

    private val scrollback: ArrayDeque<TerminalLine> = ArrayDeque()
    private val currentLine = StringBuilder()
    private var cursorCol = 0
    private var cursorRow = 0
    private val currentRuns = ArrayList<Run>()

    // Parser state
    private val pendingBytes = ByteArray(4)
    private var pendingLen = 0
    private enum class ParseState { GROUND, ESCAPE, CSI, OSC, CHARSET }
    private var state = ParseState.GROUND
    private val csiParams = StringBuilder()
    private var csiIntermediate = false

    // Cursor style
    private var cursorStyle = CursorStyle.BLOCK
    private var cursorBlink = true
    private var savedCursorCol = 0
    private var savedCursorRow = 0
    private var savedRuns = ArrayList<Run>()

    private data class Run(
        val start: Int,
        val fg: Long = 0L,
        val bg: Long = 0L,
        val bold: Boolean = false,
        val underline: Boolean = false,
        val reverse: Boolean = false,
    )

    private enum class CursorStyle { BLOCK, UNDERLINE, BAR }

    init { require(maxLines >= 1) { "maxLines must be >= 1" } }

    @Synchronized
    fun append(data: ByteArray) {
        if (data.isEmpty()) return
        var i = 0
        while (i < data.size) {
            if (pendingLen > 0) {
                val need = utf8SequenceLength(pendingBytes[0].toInt() and 0xFF)
                pendingBytes[pendingLen] = data[i]
                pendingLen++
                i++
                if (pendingLen >= need) {
                    emitCodePoint(decodeUtf8(pendingBytes, pendingLen))
                    pendingLen = 0
                }
                continue
            }
            val b = data[i].toInt() and 0xFF
            when {
                b < 0x80 -> { emitAscii(b); i++ }
                b in 0xC2..0xDF || b in 0xE0..0xEF || b in 0xF0..0xF4 -> {
                    pendingBytes[0] = data[i]; pendingLen = 1; i++
                }
                else -> i++
            }
        }
        version++
    }

    @Synchronized
    fun text(): String {
        val sb = StringBuilder()
        for (line in scrollback) { sb.append(line.text); sb.append('\n') }
        sb.append(currentLine.toString())
        return sb.toString()
    }

    @Synchronized
    fun snapshot(): List<TerminalLine> {
        val out = ArrayList<TerminalLine>(scrollback.size + 1)
        out.addAll(scrollback)
        out.add(currentLineSnapshot())
        return out
    }

    @Synchronized
    fun lines(): List<String> = snapshot().map { it.text }

    @Synchronized
    fun clear() {
        scrollback.clear()
        currentLine.setLength(0)
        currentRuns.clear()
        cursorCol = 0
        cursorRow = 0
        pendingLen = 0
        state = ParseState.GROUND
        csiParams.setLength(0); csiIntermediate = false
        version++
    }

    /** Returns current cursor position (col, row) for scroll calculations */
    @Synchronized
    fun cursorPosition(): Pair<Int, Int> = cursorCol to cursorRow

    private fun utf8SequenceLength(lead: Int): Int = when (lead) {
        in 0x00..0x7F -> 1
        in 0xC2..0xDF -> 2
        in 0xE0..0xEF -> 3
        in 0xF0..0xF4 -> 4
        else -> 1
    }

    private fun decodeUtf8(bytes: ByteArray, length: Int): Int {
        if (length == 1) return bytes[0].toInt() and 0xFF
        return try {
            val decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE)
            val s = decoder.decode(java.nio.ByteBuffer.wrap(bytes, 0, length)).toString()
            if (s.isEmpty()) -1 else s.codePointAt(0)
        } catch (_: Exception) { -1 }
    }

    private fun emitCodePoint(codePoint: Int) {
        if (codePoint < 0) return
        if (codePoint < 0x80) { emitAscii(codePoint); return }
        putString(String(Character.toChars(codePoint)))
    }

    private fun emitAscii(b: Int) {
        when (state) {
            ParseState.GROUND -> when (b) {
                0x1B -> state = ParseState.ESCAPE
                0x0A -> { commitLine(); cursorRow++ }
                0x0D -> cursorCol = 0
                0x08 -> backspace()
                0x09 -> putString(String(CharArray(8 - (cursorCol % 8)) { ' ' }))
                0x07, 0x00 -> Unit
                in 0x20..0x7E -> putChar(b.toChar())
                else -> Unit
            }
            ParseState.ESCAPE -> when {
                b == '['.code -> { state = ParseState.CSI; csiParams.setLength(0); csiIntermediate = false }
                b == ']'.code -> state = ParseState.OSC
                b == '('.code || b == ')'.code || b == '*'.code || b == '+'.code -> state = ParseState.CHARSET
                b == 'c'.code -> { clear(); state = ParseState.GROUND }
                b == '7'.code -> saveCursor()
                b == '8'.code -> restoreCursor()
                b == 'D'.code -> { commitLine(); cursorRow++; state = ParseState.GROUND } // IND
                b == 'M'.code -> { state = ParseState.GROUND } // RI - reverse index (ignore for now)
                b == 'H'.code -> { cursorCol = 0; state = ParseState.GROUND } // HTS
                else -> state = ParseState.GROUND
            }
            ParseState.CSI -> when {
                b in 0x30..0x3F -> csiParams.append(b.toChar())
                b in 0x20..0x2F -> csiIntermediate = true
                b in 0x40..0x7E -> { handleCsi(b.toChar(), csiParams.toString(), csiIntermediate); state = ParseState.GROUND }
                b == 0x1B -> state = ParseState.ESCAPE
                else -> state = ParseState.GROUND
            }
            ParseState.OSC -> when (b) {
                0x07 -> state = ParseState.GROUND
                0x1B -> state = ParseState.ESCAPE
                else -> Unit
            }
            ParseState.CHARSET -> state = ParseState.GROUND
        }
    }

    private fun putChar(ch: Char) { putString(ch.toString()) }

    private fun putString(s: String) {
        if (s.isEmpty()) return
        val runAttrs = Run(
            start = cursorCol,
            fg = currentFg(), bg = currentBg(),
            bold = currentBold(), underline = currentUnderline(), reverse = currentReverse()
        )
        // Update or add run
        val lastIdx = currentRuns.indexOfLast { it.start <= cursorCol }
        if (lastIdx >= 0) {
            val existing = currentRuns[lastIdx]
            if (existing.fg != runAttrs.fg || existing.bg != runAttrs.bg ||
                existing.bold != runAttrs.bold || existing.underline != runAttrs.underline ||
                existing.reverse != runAttrs.reverse) {
                if (existing.start < cursorCol) {
                    currentRuns.add(lastIdx + 1, runAttrs)
                } else {
                    currentRuns[lastIdx] = runAttrs
                }
            }
        } else {
            currentRuns.add(0, runAttrs)
        }
        writeAtCursor(s)
        cursorCol += displayWidth(s)
        maybeWrap()
    }

    private fun writeAtCursor(s: String) {
        val width = displayWidth(s)
        while (currentLine.length < cursorCol) currentLine.append(' ')
        val endCol = cursorCol + width
        if (endCol <= currentLine.length) {
            val existing = currentLine.substring(cursorCol)
            if (displayWidth(existing) == width) {
                currentLine.replace(cursorCol, cursorCol + s.length, s)
            } else {
                val tail = substringByColumns(existing, width)
                currentLine.setLength(0)
                repeat(cursorCol) { currentLine.append(' ') }
                currentLine.append(s)
                currentLine.append(tail)
            }
        } else {
            currentLine.append(s)
        }
    }

    private fun substringByColumns(s: String, skipColumns: Int): String {
        var cols = 0; var i = 0
        while (i < s.length && cols < skipColumns) {
            val cp = s.codePointAt(i)
            cols += codePointWidth(cp)
            i += Character.charCount(cp)
        }
        return if (i >= s.length) "" else s.substring(i)
    }

    private fun backspace() {
        if (cursorCol <= 0) { cursorCol = 0; return }
        cursorCol--
        if (cursorCol < currentLine.length) {
            val ch = currentLine[cursorCol]
            if (ch != ' ') {
                if (Character.isHighSurrogate(ch) && cursorCol + 1 < currentLine.length &&
                    Character.isLowSurrogate(currentLine[cursorCol + 1])) {
                    currentLine.replace(cursorCol, cursorCol + 2, " ")
                } else {
                    currentLine.setCharAt(cursorCol, ' ')
                }
            }
        }
    }

    private fun commitLine() {
        scrollback.addLast(currentLineSnapshot())
        while (scrollback.size > maxLines) scrollback.removeFirst()
        currentLine.setLength(0)
        currentRuns.clear()
        cursorCol = 0
    }

    private fun maybeWrap() {
        val w = cols
        if (w > 0 && cursorCol >= w) commitLine()
    }

    private fun currentLineSnapshot(): TerminalLine {
        val raw = currentLine.toString()
        val text = raw.trimEnd()
        val runs = currentRuns.map { r ->
            val end = if (r == currentRuns.last()) text.length else currentRuns[currentRuns.indexOf(r) + 1].start
            TerminalLine.Run(r.start.coerceIn(0, text.length), end.coerceIn(r.start, text.length),
                r.fg, r.bg, r.bold, r.underline, r.reverse)
        }
        return TerminalLine(text = text, runs = runs)
    }

    private fun saveCursor() {
        savedCursorCol = cursorCol
        savedCursorRow = cursorRow
        savedRuns.clear(); savedRuns.addAll(currentRuns)
    }

    private fun restoreCursor() {
        cursorCol = savedCursorCol
        cursorRow = savedCursorRow
        currentRuns.clear(); currentRuns.addAll(savedRuns)
    }

    // Current attribute getters
    private var attrFg: Long = 0L
    private var attrBg: Long = 0L
    private var attrBold = false
    private var attrUnderline = false
    private var attrReverse = false

    private fun currentFg(): Long = attrFg
    private fun currentBg(): Long = attrBg
    private fun currentBold(): Boolean = attrBold
    private fun currentUnderline(): Boolean = attrUnderline
    private fun currentReverse(): Boolean = attrReverse

    private fun handleCsi(final: Char, rawParams: String, intermediate: Boolean) {
        if (intermediate) return
        val params = parseParams(rawParams)
        when (final) {
            'm' -> applySgr(params)
            'K' -> when (params.firstOrNull() ?: 0) {
                0 -> eraseFrom(cursorCol)
                1 -> eraseRange(0, cursorCol)
                2 -> { currentLine.setLength(0); currentRuns.clear(); cursorCol = 0 }
            }
            'J' -> when (params.firstOrNull() ?: 0) {
                0 -> eraseFrom(cursorCol)
                1 -> { /* erase from start to cursor - not implemented */ }
                2, 3 -> clear()
            }
            'H', 'f' -> { // Cursor position
                val row = (params.getOrNull(0) ?: 1) - 1
                val col = (params.getOrNull(1) ?: 1) - 1
                cursorRow = row.coerceIn(0, rows - 1)
                cursorCol = col.coerceIn(0, cols - 1)
            }
            'A' -> cursorRow = (cursorRow - (params.firstOrNull() ?: 1)).coerceAtLeast(0) // CUU
            'B' -> cursorRow = (cursorRow + (params.firstOrNull() ?: 1)).coerceAtMost(rows - 1) // CUD
            'C' -> cursorCol = (cursorCol + (params.firstOrNull() ?: 1)).coerceAtMost(cols - 1) // CUF
            'D' -> cursorCol = (cursorCol - (params.firstOrNull() ?: 1)).coerceAtLeast(0) // CUB
            'G' -> cursorCol = ((params.firstOrNull() ?: 1) - 1).coerceIn(0, cols - 1) // CHA
            'd' -> cursorRow = ((params.firstOrNull() ?: 1) - 1).coerceIn(0, rows - 1) // VPA
            's' -> saveCursor()
            'u' -> restoreCursor()
            'h', 'l' -> { /* SM/RM - set/reset mode - ignore for now */ }
            'c' -> { /* DA - device attributes - ignore */ }
            'n' -> { /* DSR - device status report - ignore */ }
            else -> Unit
        }
    }

    private fun parseParams(raw: String): List<Int> {
        if (raw.isEmpty()) return emptyList()
        return raw.split(';', ',').map { part ->
            if (part.isEmpty()) 0 else (part.trimStart('?', '>', '=', '<').toIntOrNull() ?: 0)
        }
    }

    private fun applySgr(params: List<Int>) {
        val codes = if (params.isEmpty()) listOf(0) else params
        var i = 0
        while (i < codes.size) {
            when (val code = codes[i]) {
                0 -> { attrFg = 0L; attrBg = 0L; attrBold = false; attrUnderline = false; attrReverse = false }
                1 -> attrBold = true
                4 -> attrUnderline = true
                7 -> attrReverse = true
                22 -> attrBold = false
                24 -> attrUnderline = false
                27 -> attrReverse = false
                in 30..37 -> attrFg = ansiColor(code - 30, bright = false)
                in 40..47 -> attrBg = ansiColor(code - 40, bright = false)
                in 90..97 -> attrFg = ansiColor(code - 90, bright = true)
                in 100..107 -> attrBg = ansiColor(code - 100, bright = true)
                39 -> attrFg = 0L
                49 -> attrBg = 0L
                38, 48 -> { i += parseExtendedColor(codes, i + 1, code == 38) }
                else -> Unit
            }
            i++
        }
    }

    private fun parseExtendedColor(codes: List<Int>, start: Int, isFg: Boolean): Int {
        if (start >= codes.size) return 0
        return when (codes[start]) {
            5 -> {
                val idx = codes.getOrNull(start + 1) ?: return 1
                val color = xterm256Color(idx)
                if (isFg) attrFg = color else attrBg = color
                2
            }
            2 -> {
                val r = codes.getOrNull(start + 1) ?: return 1
                val g = codes.getOrNull(start + 2) ?: return 2
                val b = codes.getOrNull(start + 3) ?: return 3
                val color = argb(r, g, b)
                if (isFg) attrFg = color else attrBg = color
                4
            }
            else -> 0
        }
    }

    private fun eraseFrom(col: Int) {
        if (col < currentLine.length) currentLine.setLength(col.coerceAtLeast(0))
        trimRunsFrom(col)
    }

    private fun eraseRange(from: Int, toExclusive: Int) {
        val fromI = from.coerceIn(0, currentLine.length)
        val toI = toExclusive.coerceIn(fromI, currentLine.length)
        for (idx in fromI until toI) currentLine.setCharAt(idx, ' ')
        trimRunsInRange(fromI, toI)
    }

    private fun trimRunsFrom(col: Int) {
        val keep = currentRuns.filter { it.start < col }
        currentRuns.clear(); currentRuns.addAll(keep)
    }

    private fun trimRunsInRange(from: Int, toExclusive: Int) {
        val keep = currentRuns.withIndex()
            .filter { (index, run) -> (if (index >= currentRuns.lastIndex) currentLine.length else currentRuns[index + 1].start) <= from || run.start >= toExclusive }
            .map { it.value }
        currentRuns.clear(); currentRuns.addAll(keep)
    }

    private fun argb(r: Int, g: Int, b: Int): Long {
        return (0xFFL shl 24) or (r.coerceIn(0, 255).toLong() shl 16) or
            (g.coerceIn(0, 255).toLong() shl 8) or b.coerceIn(0, 255).toLong()
    }

    private fun ansiColor(index: Int, bright: Boolean): Long {
        val base = if (bright) BRIGHT_ANSI else NORMAL_ANSI
        return if (index in base.indices) base[index] else 0L
    }

    private fun xterm256Color(index: Int): Long = when {
        index < 8 -> ansiColor(index, bright = false)
        index < 16 -> ansiColor(index - 8, bright = true)
        index < 232 -> {
            val n = index - 16
            val levels = intArrayOf(0, 95, 135, 175, 215, 255)
            argb(levels[n / 36], levels[(n % 36) / 6], levels[n % 6])
        }
        else -> { val v = 8 + (index - 232) * 10; argb(v, v, v) }
    }

    private fun displayWidth(s: String): Int {
        var w = 0; var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            w += codePointWidth(cp)
            i += Character.charCount(cp)
        }
        return w
    }

    private fun codePointWidth(cp: Int): Int = when {
        cp == 0 -> 0
        cp < 0x20 -> 0
        cp in 0x0300..0x036F -> 0
        isWideCodePoint(cp) -> 2
        else -> 1
    }

    private fun isWideCodePoint(cp: Int): Boolean = cp in 0x1100..0x115F ||
        cp in 0x2E80..0x303E || cp in 0x3041..0x33FF || cp in 0x3400..0x4DBF ||
        cp in 0x4E00..0x9FFF || cp in 0xA000..0xA4CF || cp in 0xAC00..0xD7A3 ||
        cp in 0xF900..0xFAFF || cp in 0xFE30..0xFE6F || cp in 0xFF00..0xFF60 ||
        cp in 0xFFE0..0xFFE6 || cp in 0x1F300..0x1F64F || cp in 0x1F900..0x1F9FF ||
        cp in 0x20000..0x2FFFD || cp in 0x30000..0x3FFFD

    companion object {
        const val DEFAULT_COLS = 80
        const val DEFAULT_ROWS = 24
        private const val MAX_COLS = 10_000
        private const val MAX_ROWS = 10_000
        private val NORMAL_ANSI = longArrayOf(
            0xFF000000L, 0xFF800000L, 0xFF008000L, 0xFF808000L,
            0xFF000080L, 0xFF800080L, 0xFF008080L, 0xFFC0C0C0L,
        )
        private val BRIGHT_ANSI = longArrayOf(
            0xFF808080L, 0xFFFF0000L, 0xFF00FF00L, 0xFFFF0000L,
            0xFF0000FFL, 0xFFFF00FFL, 0xFF00FFFFL, 0xFFFFFFFFL,
        )
    }
}

private fun Color.toArgbCompat(): Int {
    val r = (red * 255f).toInt().coerceIn(0, 255)
    val g = (green * 255f).toInt().coerceIn(0, 255)
    val b = (blue * 255f).toInt().coerceIn(0, 255)
    val a = (alpha * 255f).toInt().coerceIn(0, 255)
    return (a shl 24) or (r shl 16) or (g shl 8) or b
}

private fun terminalKeyToBytes(event: KeyEvent): ByteArray? = when (event.key) {
    Key.DirectionUp -> byteArrayOf(0x1B, '['.code.toByte(), 'A'.code.toByte())
    Key.DirectionDown -> byteArrayOf(0x1B, '['.code.toByte(), 'B'.code.toByte())
    Key.DirectionRight -> byteArrayOf(0x1B, '['.code.toByte(), 'C'.code.toByte())
    Key.DirectionLeft -> byteArrayOf(0x1B, '['.code.toByte(), 'D'.code.toByte())
    Key.Home -> byteArrayOf(0x1B, '['.code.toByte(), 'H'.code.toByte())
    Key.MoveEnd -> byteArrayOf(0x1B, '['.code.toByte(), 'F'.code.toByte())
    Key.Delete -> byteArrayOf(0x1B, '['.code.toByte(), '3'.code.toByte(), '~'.code.toByte())
    Key.Enter, Key.NumPadEnter -> byteArrayOf('\r'.code.toByte())
    Key.Backspace -> byteArrayOf(0x7F)
    Key.Tab -> byteArrayOf('\t'.code.toByte())
    Key.Escape -> byteArrayOf(0x1B)
    else -> null
}

/**
 * High-quality terminal view with per-run rendering, blinking cursor,
 * pinch zoom, smooth scrolling, and IME integration.
 */
@Composable
fun TerminalView(
    buffer: TerminalBuffer,
    theme: TerminalThemeDef,
    fontScale: Float = 1f,
    onInput: (ByteArray) -> Unit,
    modifier: Modifier = Modifier,
    onSizeChanged: ((cols: Int, rows: Int) -> Unit)? = null,
) {
    val bg = Color(theme.bg)
    val fgDefault = Color(theme.fg)
    val accent = Color(theme.accent)
    val cursorColor = if (theme.cursor != 0L) Color(theme.cursor) else accent
    val selectionColor = if (theme.selection != 0L) Color(theme.selection) else accent.copy(alpha = 0.3f)
    val density = LocalDensity.current

    var pinchScale by remember { mutableFloatStateOf(1f) }
    val effectiveFontScale = (fontScale * pinchScale).coerceIn(0.5f, 4f)
    val fontSizeSp = (13f * effectiveFontScale).coerceIn(6f, 52f)

    var linesVersion by remember { mutableIntStateOf(-1) }
    var renderedLines by remember { mutableStateOf<List<TerminalLine>>(emptyList()) }
    LaunchedEffect(buffer) {
        while (true) {
            val v = buffer.version
            if (v != linesVersion) {
                linesVersion = v
                renderedLines = buffer.snapshot()
            }
            delay(16) // ~60fps polling
        }
    }

    var viewportCols by remember { mutableIntStateOf(0) }
    var viewportRows by remember { mutableIntStateOf(0) }
    LaunchedEffect(viewportCols, viewportRows) {
        if (viewportCols > 0 && viewportRows > 0) {
            buffer.cols = viewportCols
            buffer.rows = viewportRows
            onSizeChanged?.invoke(viewportCols, viewportRows)
        }
    }

    var followBottom by remember { mutableStateOf(true) }
    var scrollOffsetPx by remember { mutableFloatStateOf(0f) }
    var contentHeightPx by remember { mutableFloatStateOf(0f) }
    var viewportHeightPx by remember { mutableFloatStateOf(0f) }
    val lineCount = renderedLines.size
    val lastLineText = renderedLines.lastOrNull()?.text ?: ""
    LaunchedEffect(lineCount, lastLineText) {
        if (followBottom) scrollOffsetPx = (contentHeightPx - viewportHeightPx).coerceAtLeast(0f)
    }

    // Blinking cursor state
    var cursorVisible by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(530) // Standard blink rate
            cursorVisible = !cursorVisible
        }
    }

    val focusRequester = remember { FocusRequester() }
    var imeValue by remember { mutableStateOf(TextFieldValue("", TextRange(0))) }

    Box(
        modifier = modifier
            .background(bg)
            .padding(4.dp)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val seq = terminalKeyToBytes(event)
                if (seq != null) { onInput(seq); true } else false
            },
        contentAlignment = Alignment.TopStart,
    ) {
        // Invisible IME conduit
        BasicTextField(
            value = imeValue,
            onValueChange = { newValue ->
                if (newValue.text.isNotEmpty()) {
                    onInput(newValue.text.toByteArray(Charsets.UTF_8))
                }
                imeValue = TextFieldValue("", TextRange(0))
            },
            textStyle = TextStyle(
                fontFamily = FontFamily.Monospace,
                fontSize = 1.sp,
                color = Color.Transparent,
                lineHeight = 1.sp,
            ),
            cursorBrush = SolidColor(Color.Transparent),
            modifier = Modifier
                .fillMaxSize()
                .focusRequester(focusRequester),
        )

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(buffer) {
                    detectTapGestures(
                        onTap = { focusRequester.requestFocus() },
                        onDoubleTap = { pinchScale = 1f },
                    )
                }
                .pointerInput(buffer) {
                    detectTransformGestures { _, _, zoom, _ ->
                        if (abs(zoom - 1f) > 0.001f) {
                            pinchScale = (pinchScale * zoom).coerceIn(0.5f, 4f)
                        }
                    }
                }
                .pointerInput(buffer) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        if (dragAmount.y != 0f) {
                            val maxScroll = (contentHeightPx - viewportHeightPx).coerceAtLeast(0f)
                            scrollOffsetPx = (scrollOffsetPx - dragAmount.y).coerceIn(0f, maxScroll)
                            followBottom = scrollOffsetPx >= maxScroll - 1f
                        }
                    }
                },
        ) {
            val padPx = with(density) { 4.dp.toPx() }
            viewportHeightPx = size.height
            val fontPx = with(density) { fontSizeSp.sp.toPx() }
            val lineHeightPx = fontPx * 1.3f // Slightly more line spacing

            val probe = Paint().apply {
                typeface = Typeface.MONOSPACE
                textSize = fontPx
                isAntiAlias = true
            }
            val measuredCharWidth = probe.measureText("M").takeIf { it > 0f } ?: (fontPx * 0.6f)
            val colsNow = ((size.width - padPx * 2) / measuredCharWidth).toInt().coerceIn(1, 500)
            val rowsNow = (size.height / lineHeightPx).toInt().coerceIn(1, 500)
            if (colsNow != viewportCols || rowsNow != viewportRows) {
                viewportCols = colsNow
                viewportRows = rowsNow
            }

            val lines = renderedLines
            contentHeightPx = lines.size * lineHeightPx
            val maxScroll = (contentHeightPx - size.height).coerceAtLeast(0f)
            if (scrollOffsetPx > maxScroll) scrollOffsetPx = maxScroll
            if (followBottom) scrollOffsetPx = maxScroll

            val firstVisible = (scrollOffsetPx / lineHeightPx).toInt().coerceAtLeast(0)
            val (cursorCol, cursorRow) = buffer.cursorPosition()

            drawIntoCanvas { canvas ->
                val native = canvas.nativeCanvas
                native.drawColor(bg.toArgbCompat())

                var y = padPx - scrollOffsetPx
                val textPaint = Paint(probe)

                for (idx in firstVisible until lines.size) {
                    val line = lines[idx]
                    val baseline = y + lineHeightPx * 0.8f

                    // Draw background runs first
                    if (line.runs.isNotEmpty()) {
                        for (run in line.runs) {
                            val runText = if (run.end > run.start && run.start < line.text.length) {
                                line.text.substring(run.start.coerceIn(0, line.text.length), run.end.coerceIn(run.start, line.text.length))
                            } else ""
                            if (runText.isNotEmpty()) {
                                // Background
                                val bgCol = if (run.bg != 0L) Color(run.bg) else if (run.reverse) fgDefault else bg
                                if (bgCol != bg) {
                                    val bgPaint = Paint().apply {
                                        color = bgCol.toArgbCompat()
                                        style = Paint.Style.FILL
                                    }
                                    val xStart = padPx + measuredCharWidth * run.start
                                    val xEnd = padPx + measuredCharWidth * run.end
                                    native.drawRect(xStart, y, xEnd, y + lineHeightPx, bgPaint)
                                }
                            }
                        }
                    }

                    // Draw text runs
                    if (line.runs.isNotEmpty()) {
                        for (run in line.runs) {
                            val runText = if (run.end > run.start && run.start < line.text.length) {
                                line.text.substring(run.start.coerceIn(0, line.text.length), run.end.coerceIn(run.start, line.text.length))
                            } else ""
                            if (runText.isNotEmpty()) {
                                val fgCol = if (run.fg != 0L) Color(run.fg) else if (run.reverse) bg else fgDefault
                                textPaint.color = fgCol.toArgbCompat()
                                textPaint.isFakeBoldText = run.bold
                                textPaint.setUnderlineText(run.underline)
                                val xStart = padPx + measuredCharWidth * run.start
                                native.drawText(runText, xStart, baseline, textPaint)
                            }
                        }
                    } else if (line.text.isNotEmpty()) {
                        // Fallback for lines without runs
                        textPaint.color = fgDefault.toArgbCompat()
                        textPaint.isFakeBoldText = false
                        textPaint.setUnderlineText(false)
                        native.drawText(line.text, padPx, baseline, textPaint)
                    }

                    y += lineHeightPx
                    if (y > size.height + lineHeightPx) break
                }

                // Draw blinking cursor
                if (cursorVisible && cursorRow >= firstVisible && cursorRow < lines.size) {
                    val cursorY = padPx + cursorRow * lineHeightPx - scrollOffsetPx
                    if (cursorY in -lineHeightPx..size.height) {
                        val cursorX = padPx + measuredCharWidth * cursorCol
                        // Check if there's a character at cursor position
                        val line = if (cursorRow < lines.size) lines[cursorRow] else null
                        val hasChar = line != null && cursorCol < line.text.length

                        if (line != null && hasChar) {
                            // Block cursor with inverted colors
                            val fill = Paint().apply {
                                color = cursorColor.toArgbCompat()
                                alpha = 180
                                style = Paint.Style.FILL
                            }
                            native.drawRect(cursorX, cursorY, cursorX + measuredCharWidth, cursorY + lineHeightPx, fill)
                            // Draw the character on top in inverse
                            if (cursorCol < line.text.length) {
                                val ch = line.text.substring(cursorCol, cursorCol + 1)
                                val invPaint = Paint(probe).apply {
                                    color = if (theme.cursor != 0L) bg.toArgbCompat() else fgDefault.toArgbCompat()
                                }
                                native.drawText(ch, cursorX, cursorY + lineHeightPx * 0.8f, invPaint)
                            }
                        } else {
                            // Hollow block cursor
                            val stroke = Paint().apply {
                                color = cursorColor.toArgbCompat()
                                style = Paint.Style.STROKE
                                strokeWidth = 2f
                            }
                            native.drawRect(cursorX, cursorY, cursorX + measuredCharWidth, cursorY + lineHeightPx, stroke)
                        }
                    }
                }
            }
        }
    }
}