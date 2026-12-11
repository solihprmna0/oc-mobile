package ai.opencode.mobilepro

import android.app.Application

class OpenCodeMobileProApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Per-app language is persisted by AppCompatDelegate itself
        // (setApplicationLocales from Settings) — nothing to re-apply here.
    }
}
