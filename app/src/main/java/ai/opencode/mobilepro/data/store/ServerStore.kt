package ai.opencode.mobilepro.data.store

import android.content.Context
import android.content.SharedPreferences
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import ai.opencode.mobilepro.data.model.AppJson
import ai.opencode.mobilepro.data.model.ServerProfile
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import java.util.Locale
import java.util.UUID

@Serializable
data class AppSettings(
    val languageTag: String = "system",
    val themeMode: String = "system",
    val terminalTheme: String = "catppuccin",
    val fontScale: Float = 1.0f,
    val extraKeys: String = "ESC,TAB,CTRL,ALT,-,/,|,~"
)

class ServerStore(private val ctx: Context) {
    private val prefs: SharedPreferences by lazy { openPrefs() }

    private fun openPrefs(): SharedPreferences {
        return try {
            val masterKey = MasterKey.Builder(ctx)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                ctx,
                "ocmp_servers",
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (_: Exception) {
            ctx.getSharedPreferences("ocmp_servers", Context.MODE_PRIVATE)
        }
    }

    private fun readAllProfiles(): List<ServerProfile> {
        val perKeys = prefs.all.keys.filter { it.startsWith("profile_") }
            .mapNotNull { prefs.getString(it, null) }
        if (perKeys.isNotEmpty()) {
            // Decode per entry: one corrupted profile must not wipe the rest.
            val combined = perKeys.mapNotNull { raw ->
                runCatching { AppJson.decodeFromString<ServerProfile>(raw) }.getOrNull()
            }
            if (combined.isNotEmpty()) return combined
        }
        // Legacy single-blob fallback
        val blob = prefs.getString("profiles", null) ?: prefs.getString("profiles_json", null)
        if (!blob.isNullOrBlank()) {
            return runCatching { AppJson.decodeFromString<List<ServerProfile>>(blob) }.getOrDefault(emptyList())
        }
        return emptyList()
    }

    fun profiles(): List<ServerProfile> = readAllProfiles()

    fun save(profile: ServerProfile) {
        val id = profile.id.ifBlank { UUID.randomUUID().toString() }
        val stored = if (id == profile.id) profile else profile.copy(id = id)
        prefs.edit().putString("profile_$id", AppJson.encodeToString(stored)).apply()
    }

    fun remove(id: String) {
        prefs.edit().remove("profile_$id").apply()
        if (activeId() == id) prefs.edit().remove("active_id").apply()
    }

    fun activeId(): String? = prefs.getString("active_id", null)?.takeIf { it.isNotBlank() }

    fun setActive(id: String) {
        prefs.edit().putString("active_id", id).apply()
    }

    fun settings(): AppSettings {
        val raw = prefs.getString("app_settings", null) ?: return AppSettings()
        return runCatching { AppJson.decodeFromString<AppSettings>(raw) }.getOrDefault(AppSettings())
    }

    fun saveSettings(s: AppSettings) {
        prefs.edit().putString("app_settings", AppJson.encodeToString(s)).apply()
    }

    fun exportJson(): String {
        val wrapper = JsonObject(
            mapOf(
                "profiles" to JsonArray(readAllProfiles().map { AppJson.encodeToJsonElement(it) }),
                "settings" to AppJson.encodeToJsonElement(settings())
            )
        )
        return wrapper.toString()
    }

    fun importJson(json: String): Int {
        return try {
            val parsed = AppJson.parseToJsonElement(json)
            // Accept either {profiles:[...],settings:{...}} or bare [...]
            val root = parsed as? JsonObject
            val profilesElement = root?.get("profiles") as? JsonArray
                ?: parsed as? JsonArray
                ?: return 0
            val decoded = profilesElement.mapNotNull {
                runCatching { AppJson.decodeFromJsonElement<ServerProfile>(it) }.getOrNull()
            }
            decoded.forEach { save(it) }
            (root?.get("settings") as? JsonObject)?.let { settingsObj ->
                runCatching { AppJson.decodeFromJsonElement<AppSettings>(settingsObj) }.getOrNull()?.let { saveSettings(it) }
            }
            decoded.size
        } catch (_: Exception) {
            0
        }
    }

    fun applyLanguage(tag: String) {
        applyLanguageTag(tag)
    }
}

fun applyLanguageTag(tag: String) {
    val normalized = tag.trim().lowercase()
    when (normalized) {
        "in", "id" -> AppCompatDelegate.setApplicationLocales(
            LocaleListCompat.forLanguageTags("in")
        )
        "en" -> AppCompatDelegate.setApplicationLocales(
            LocaleListCompat.forLanguageTags(Locale.ENGLISH.language)
        )
        else -> AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList())
    }
}

/** Contract helper: `fun applyLanguage(tag: String)` (top-level). */
fun applyLanguage(tag: String) = applyLanguageTag(tag)
