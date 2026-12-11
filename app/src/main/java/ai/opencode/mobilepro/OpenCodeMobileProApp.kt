package ai.opencode.mobilepro

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.app.LocaleManagerCompat
import kotlinx.serialization.json.Json

/** App-wide JSON config (lenient, unknown keys ignored — server payloads vary V1/V2). */
val AppJson: Json = Json {
    ignoreUnknownKeys = true
    isLenient = true
    encodeDefaults = true
}

class OpenCodeMobileProApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Re-apply per-app language saved by settings (system|in|en).
        val prefs = getSharedPreferences("ocmp_prefs", MODE_PRIVATE)
        val tag = prefs.getString("language_tag", "system") ?: "system"
        val locales = when (tag) {
            "in" -> androidx.core.os.LocaleListCompat.create(java.util.Locale("in"))
            "en" -> androidx.core.os.LocaleListCompat.create(java.util.Locale.ENGLISH)
            else -> androidx.core.os.LocaleListCompat.getEmptyLocaleList()
        }
        AppCompatDelegate.setApplicationLocales(locales)
    }
}
