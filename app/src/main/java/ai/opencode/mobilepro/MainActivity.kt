package ai.opencode.mobilepro

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import ai.opencode.mobilepro.ui.AppRoot

/**
 * Bridge for hardware / volume keys to the terminal tab (Agent C).
 * The terminal registers [volumeHandler] while it is visible and clears it on dispose.
 * Handler signature: (keyCode, isDown) -> consumed.
 */
object TerminalKeyBus {
    @Volatile
    var volumeHandler: ((Int, Boolean) -> Boolean)? = null
}

/**
 * Bridge for incoming shared text (ACTION_SEND) and pairing deep links (ACTION_VIEW)
 * from intents handled by MainActivity / ShareReceiverActivity into the Compose UI.
 */
object ShareBus {
    @Volatile
    var pendingText: String? = null

    @Volatile
    var onText: ((String) -> Unit)? = null

    fun emit(text: String) {
        pendingText = text
        onText?.invoke(text)
    }

    fun consume(): String? {
        val t = pendingText
        pendingText = null
        return t
    }
}

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        setContent { AppRoot() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_SEND -> {
                intent.getStringExtra(Intent.EXTRA_TEXT)
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { ShareBus.emit(it) }
            }
            Intent.ACTION_VIEW -> {
                intent.dataString
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { ShareBus.emit(it) }
            }
        }
    }

    /**
     * Intercept volume keys before focused views (e.g. the terminal IME field) so the
     * terminal tab can turn them into escape sequences / Ctrl toggles while it is active.
     * When no terminal handler is registered they fall through to normal volume behaviour.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
            event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
        ) {
            val handler = TerminalKeyBus.volumeHandler
            if (handler != null) {
                val down = event.action == KeyEvent.ACTION_DOWN
                if (handler.invoke(event.keyCode, down)) {
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }
}
