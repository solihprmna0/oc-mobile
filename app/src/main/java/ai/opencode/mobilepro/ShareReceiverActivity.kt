package ai.opencode.mobilepro

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity

/**
 * Transparent trampoline for ACTION_SEND (text/plain) shares.
 *
 * Theme: manifest declares `@style/Theme.OpenCodeMobilePro.Share` (AppCompat
 * translucent, no preview) — no runtime setTheme() needed. The activity only
 * forwards the shared text to [ShareBus], opens MainActivity, and finishes.
 */
class ShareReceiverActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val text = intent?.getStringExtra(Intent.EXTRA_TEXT)?.trim()
        if (!text.isNullOrBlank()) {
            ShareBus.emit(text)
        }

        startActivity(
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
        )
        finish()
    }
}
