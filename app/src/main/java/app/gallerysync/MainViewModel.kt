package app.gallerysync

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.gallerysync.ui.Accent
import app.gallerysync.ui.ThemeMode

class MainViewModel(app: Application) : AndroidViewModel(app) {
    val prefs = Prefs(app)
    private val db = Db.get(app)
    private val ctx: Context get() = getApplication()

    // ---------- main screen ----------
    var setupDone by mutableStateOf(prefs.setupDone)
        private set
    private val _summary = MutableStateFlow(Summary())
    val summary: StateFlow<Summary> = _summary
    private val _folders = MutableStateFlow<List<FolderStat>>(emptyList())
    val folders: StateFlow<List<FolderStat>> = _folders
    val live: StateFlow<LiveState> = SyncState.state
    private val _accounts = MutableStateFlow<List<AccountRecord>>(emptyList())
    val accounts: StateFlow<List<AccountRecord>> = _accounts
    private val _apps = MutableStateFlow<List<AppRecord>>(emptyList())
    val apps: StateFlow<List<AppRecord>> = _apps
    var usageAccess by mutableStateOf(false)
        private set
    val auth: StateFlow<Auth> = Tg.auth
    var paused by mutableStateOf(prefs.paused)
        private set
    var lastError by mutableStateOf(prefs.lastError)
        private set
    var settingsVersion by mutableIntStateOf(0)
        private set
    var themeMode by mutableStateOf(ThemeMode.entries.getOrElse(prefs.themeMode) { ThemeMode.SYSTEM })
        private set
    var accent by mutableStateOf(Accent.entries.getOrElse(prefs.accent) { Accent.BLUE })
        private set

    fun chooseTheme(mode: ThemeMode) { themeMode = mode; prefs.themeMode = mode.ordinal }
    fun chooseAccent(a: Accent) { accent = a; prefs.accent = a.ordinal }

    init {
        Tg.client() // start TDLib so login state is known
        viewModelScope.launch {
            db.changes.collect {
                reload()
                delay(500)
            }
        }
        viewModelScope.launch {
            SyncState.state.collect { if (!it.running) lastError = prefs.lastError }
        }
    }

    private suspend fun reload() = withContext(Dispatchers.IO) {
        _summary.value = db.summary()
        _folders.value = db.folderStats()
        _accounts.value = DeviceInfo.accounts(ctx)
        _apps.value = DeviceInfo.apps(ctx)
    }

    fun accountChosen(name: String?, type: String?) {
        if (name.isNullOrBlank()) return
        viewModelScope.launch(Dispatchers.IO) { DeviceInfo.recordAccount(ctx, name, type ?: DeviceInfo.GOOGLE) }
    }

    fun refreshDevice() {
        usageAccess = DeviceInfo.hasUsageAccess(ctx)
        viewModelScope.launch(Dispatchers.IO) { DeviceInfo.snapshot(ctx) }
    }

    /** Called when the app comes to the front: pick up new folders straight away. */
    fun onResume() {
        lastError = prefs.lastError
        if (setupDone) refreshDevice()
        if (!setupDone || !Permissions.hasFullMedia(ctx) && !Permissions.hasPartialOnly(ctx)) return
        viewModelScope.launch(Dispatchers.IO) {
            if (!SyncEngine.lock.isLocked) {
                db.applyScan(MediaScanner.scan(ctx, prefs.includeVideos), prefs.setupAtSec, prefs.backupExisting, prefs.newFoldersEnabled)
            }
        }
        if (!paused) Scheduler.syncNow(ctx)
    }

    fun syncNow() {
        prefs.lastError = ""
        lastError = ""
        Scheduler.syncNow(ctx)
    }

    fun togglePause() {
        paused = !paused
        prefs.paused = paused
        if (paused) Scheduler.stopAll(ctx) else {
            Scheduler.ensureBackground(ctx, updateConstraints = true)
            Scheduler.syncNow(ctx)
        }
    }

    fun setFolderEnabled(bucketId: String, enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            db.setFolderEnabled(bucketId, enabled)
            if (enabled) Scheduler.syncNow(ctx)
        }
    }

    fun updateSetting(block: Prefs.() -> Unit, reschedule: Boolean = false) {
        prefs.block()
        settingsVersion++
        if (reschedule && setupDone && !paused) Scheduler.settingsChanged(ctx)
    }

    fun retryFailed() = viewModelScope.launch(Dispatchers.IO) {
        db.retryAllFailed(); Scheduler.syncNow(ctx)
    }

    fun includeOldMedia() = viewModelScope.launch(Dispatchers.IO) {
        prefs.backupExisting = true
        db.includeIgnored()
        settingsVersion++
        Scheduler.syncNow(ctx)
    }

    /** Log out of Telegram on this phone and start over. Uploaded files stay in Telegram. */
    fun logOut() {
        Scheduler.stopAll(ctx)
        viewModelScope.launch(Dispatchers.IO) {
            db.wipe()
            Tg.logOut()
        }
        prefs.clearAll()
        paused = false
        setupDone = false
        step = 0
    }

    // ---------- setup wizard ----------
    var step by mutableIntStateOf(0)
    var loginBusy by mutableStateOf(false)
        private set
    var loginError by mutableStateOf<String?>(null)
        private set
    var creating by mutableStateOf(false)
        private set
    var createError by mutableStateOf<String?>(null)
        private set

    private fun login(block: suspend () -> Unit) {
        loginBusy = true
        loginError = null
        viewModelScope.launch {
            try {
                block()
            } catch (e: TgError) {
                loginError = friendly(e)
            } finally {
                loginBusy = false
            }
        }
    }

    fun submitPhone(phone: String) {
        val p = phone.trim()
        if (!p.startsWith("+") || p.count { it.isDigit() } < 8) {
            loginError = "দেশের কোডসহ পুরো নম্বর লিখুন, যেমন +8801XXXXXXXXX"
            return
        }
        login { Tg.submitPhone(p) }
    }

    fun submitCode(code: String) = login { Tg.submitCode(code) }
    fun submitPassword(pw: String) = login { Tg.submitPassword(pw) }
    fun submitEmail(email: String) = login { Tg.submitEmail(email) }
    fun submitEmailCode(code: String) = login { Tg.submitEmailCode(code) }
    fun resendCode() = login { Tg.resendCode() }
    fun changeNumber() = login { Tg.restartLogin() }

    private fun friendly(e: TgError): String {
        val m = e.message.uppercase()
        return when {
            "PHONE_NUMBER_INVALID" in m -> "নম্বরটা ঠিক নয়। দেশের কোডসহ লিখুন, যেমন +8801XXXXXXXXX"
            "PHONE_NUMBER_BANNED" in m -> "এই নম্বরটা Telegram-এ নিষিদ্ধ।"
            "PHONE_CODE_INVALID" in m -> "কোডটা ভুল। Telegram-এ আসা কোডটা আবার দেখে লিখুন।"
            "PHONE_CODE_EXPIRED" in m -> "কোডের মেয়াদ শেষ। \"আবার কোড পাঠান\" চাপুন।"
            "PASSWORD_HASH_INVALID" in m -> "পাসওয়ার্ড ভুল।"
            "API_ID_INVALID" in m || "API_ID_PUBLISHED_FLOOD" in m -> "API ID/Hash কাজ করছে না।"
            "FLOOD" in m || e.code == 429 -> "অনেকবার চেষ্টা হয়েছে। ${if (e.retryAfter > 0) "${e.retryAfter / 60 + 1} মিনিট" else "কিছুক্ষণ"} পরে আবার চেষ্টা করুন।"
            "EMAIL" in m && "INVALID" in m -> "ইমেইল বা কোডটা ঠিক নয়।"
            else -> e.message
        }
    }

    fun isIgnoringBattery(): Boolean =
        (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(ctx.packageName)

    /** Creates the Gallery group (archived), then starts the backup. */
    fun finishSetup() {
        creating = true
        createError = null
        viewModelScope.launch {
            try {
                if (Tg.prepareGallery(prefs)) withContext(Dispatchers.IO) {
                    db.clearAllTopics()
                    db.resetHistoryPosted()
                }
                prefs.setupAtSec = System.currentTimeMillis() / 1000
                prefs.paused = false
                prefs.setupDone = true
                paused = false
                setupDone = true
                Scheduler.ensureBackground(ctx, updateConstraints = true)
                Scheduler.syncNow(ctx)
            } catch (e: TgError) {
                createError = "Gallery তৈরি করা যায়নি: ${e.message}"
            } finally {
                creating = false
            }
        }
    }

    /** Opens the Gallery group in Telegram. */
    fun openGallery(launch: (Intent) -> Unit) {
        val sg = prefs.supergroupId
        val intents = buildList {
            if (sg != 0L) add(Intent(Intent.ACTION_VIEW, Uri.parse("https://t.me/c/$sg/1")))
            ctx.packageManager.getLaunchIntentForPackage("org.telegram.messenger")?.let { add(it) }
            add(Intent(Intent.ACTION_VIEW, Uri.parse("https://t.me/")))
        }
        for (i in intents) {
            try { launch(i); return } catch (_: ActivityNotFoundException) {}
        }
    }
}
