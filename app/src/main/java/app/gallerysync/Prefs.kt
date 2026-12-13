package app.gallerysync

import android.content.Context

class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var apiId: Int
        get() = sp.getInt("api_id", BuildConfig.TG_API_ID)
        set(v) = sp.edit().putInt("api_id", v).apply()

    var apiHash: String
        get() = sp.getString("api_hash", BuildConfig.TG_API_HASH) ?: ""
        set(v) = sp.edit().putString("api_hash", v).apply()

    var accountName: String
        get() = sp.getString("account_name", "") ?: ""
        set(v) = sp.edit().putString("account_name", v).apply()

    var accountPhone: String
        get() = sp.getString("account_phone", "") ?: ""
        set(v) = sp.edit().putString("account_phone", v).apply()

    var chatId: Long
        get() = sp.getLong("chat_id", 0L)
        set(v) = sp.edit().putLong("chat_id", v).apply()

    var supergroupId: Long
        get() = sp.getLong("supergroup_id", 0L)
        set(v) = sp.edit().putLong("supergroup_id", v).apply()

    var chatTitle: String
        get() = sp.getString("chat_title", "Gallery") ?: "Gallery"
        set(v) = sp.edit().putString("chat_title", v).apply()

    var appsTopicId: Int
        get() = sp.getInt("apps_topic", 0)
        set(v) = sp.edit().putInt("apps_topic", v).apply()

    var gmailTopicId: Int
        get() = sp.getInt("gmail_topic", 0)
        set(v) = sp.edit().putInt("gmail_topic", v).apply()

    var backupDeviceInfo: Boolean
        get() = sp.getBoolean("backup_device_info", true)
        set(v) = sp.edit().putBoolean("backup_device_info", v).apply()

    var setupDone: Boolean
        get() = sp.getBoolean("setup_done", false)
        set(v) = sp.edit().putBoolean("setup_done", v).apply()

    /** Unix seconds when setup finished. Media added before this is "old". */
    var setupAtSec: Long
        get() = sp.getLong("setup_at", 0L)
        set(v) = sp.edit().putLong("setup_at", v).apply()

    /** Upload media that existed before setup too. */
    var backupExisting: Boolean
        get() = sp.getBoolean("backup_existing", true)
        set(v) = sp.edit().putBoolean("backup_existing", v).apply()

    var wifiOnly: Boolean
        get() = sp.getBoolean("wifi_only", false)
        set(v) = sp.edit().putBoolean("wifi_only", v).apply()

    var chargingOnly: Boolean
        get() = sp.getBoolean("charging_only", false)
        set(v) = sp.edit().putBoolean("charging_only", v).apply()

    /** true = send as files (original quality), false = photo/video (gallery look). */
    var originalQuality: Boolean
        get() = sp.getBoolean("original_quality", false)
        set(v) = sp.edit().putBoolean("original_quality", v).apply()

    var includeVideos: Boolean
        get() = sp.getBoolean("include_videos", true)
        set(v) = sp.edit().putBoolean("include_videos", v).apply()

    var newFoldersEnabled: Boolean
        get() = sp.getBoolean("new_folders_enabled", true)
        set(v) = sp.edit().putBoolean("new_folders_enabled", v).apply()

    var addCaption: Boolean
        get() = sp.getBoolean("add_caption", true)
        set(v) = sp.edit().putBoolean("add_caption", v).apply()

    var paused: Boolean
        get() = sp.getBoolean("paused", false)
        set(v) = sp.edit().putBoolean("paused", v).apply()

    var themeMode: Int
        get() = sp.getInt("theme_mode", 0)
        set(v) = sp.edit().putInt("theme_mode", v).apply()

    var accent: Int
        get() = sp.getInt("accent", 0)
        set(v) = sp.edit().putInt("accent", v).apply()

    var lastSyncAt: Long
        get() = sp.getLong("last_sync", 0L)
        set(v) = sp.edit().putLong("last_sync", v).apply()

    var lastError: String
        get() = sp.getString("last_error", "") ?: ""
        set(v) = sp.edit().putString("last_error", v).apply()

    val isConfigured: Boolean get() = setupDone && chatId != 0L

    /** Forget everything except the API credentials. */
    fun clearAll() {
        val id = apiId; val hash = apiHash; val t = themeMode; val a = accent
        sp.edit().clear().apply()
        apiId = id; apiHash = hash; themeMode = t; accent = a
    }
}
