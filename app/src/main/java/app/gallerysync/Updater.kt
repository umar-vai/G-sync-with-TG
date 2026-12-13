package app.gallerysync

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/**
 * Keeps the app up to date from the GitHub Releases of this project.
 * Checks twice a day; when a newer release has an APK, downloads it and hands it to Android's
 * package installer. Android asks the user to confirm the first time (and whenever it requires);
 * on Android 12+ later updates can install without a tap.
 * Turned off in builds for the Play Store (BuildConfig.SELF_UPDATE = false).
 */
object Updater {
    private const val REPO = "umar-vai/G-sync-with-TG"
    private const val TAG = "GallerySync"
    const val CHANNEL = "update"
    private const val NOTIF_ID = 77

    data class Release(val version: String, val notes: String, val apkUrl: String, val apkSize: Long, val page: String)

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object UpToDate : State
        data class Available(val release: Release) : State
        data class Downloading(val release: Release, val progress: Float) : State
        data class Installing(val release: Release) : State
        data class Failed(val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state
    private val lock = Mutex()

    /** Set by MainActivity, so the install prompt can open right away instead of as a notification. */
    @Volatile var inForeground = false

    val enabled: Boolean get() = BuildConfig.SELF_UPDATE

    fun schedule(ctx: Context) {
        if (!enabled) return
        val req = PeriodicWorkRequestBuilder<UpdateWorker>(12, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
            .build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("update", ExistingPeriodicWorkPolicy.KEEP, req)
    }

    /** Looks for a newer release. Returns it, or null when this is the newest. */
    suspend fun check(): Release? = withContext(Dispatchers.IO) {
        _state.value = State.Checking
        try {
            // version.json is a file attached to every release. Reading it through the download link
            // (not the GitHub API) avoids the API's 60-requests-per-hour limit, which phones sharing a
            // mobile operator's IP address would hit quickly.
            val conn = URL("https://github.com/$REPO/releases/latest/download/version.json").openConnection() as HttpURLConnection
            conn.setRequestProperty("User-Agent", "GallerySync-Android")
            conn.connectTimeout = 15_000
            conn.readTimeout = 15_000
            if (conn.responseCode == 404) {
                _state.value = State.UpToDate
                return@withContext null
            }
            if (conn.responseCode != 200) throw IllegalStateException("GitHub ${conn.responseCode}")
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val version = json.getString("version").removePrefix("v")
            if (!isNewer(version, BuildConfig.VERSION_NAME) && json.optInt("versionCode") <= BuildConfig.VERSION_CODE) {
                _state.value = State.UpToDate
                return@withContext null
            }
            val r = Release(
                version, json.optString("notes"),
                json.optString("apk").ifBlank { "https://github.com/$REPO/releases/download/v$version/GallerySync.apk" },
                json.optLong("size"), "https://github.com/$REPO/releases/tag/v$version",
            )
            _state.value = State.Available(r)
            r
        } catch (e: Exception) {
            Log.w(TAG, "Update check failed", e)
            _state.value = State.Failed("আপডেট খোঁজা যায়নি: ${e.message}")
            null
        }
    }

    /** "2.10" > "2.9"; extra parts count ("2.3.1" > "2.3"). */
    fun isNewer(remote: String, local: String): Boolean {
        fun parts(v: String) = v.split('.', '-', '+').map { it.toIntOrNull() ?: 0 }
        val a = parts(remote); val b = parts(local)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** Checks, downloads and starts installing. Safe to call from the background worker or a button. */
    suspend fun checkAndInstall(ctx: Context, userAsked: Boolean) {
        if (!enabled) return
        lock.withLock {
            val r = check() ?: return
            if (!userAsked) notifyAvailable(ctx, r)
            install(ctx, r)
        }
    }

    private suspend fun install(ctx: Context, r: Release) = withContext(Dispatchers.IO) {
        try {
            val apk = download(ctx, r)
            // Make sure it really is a newer build of this app before handing it to Android.
            val info = ctx.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)
                ?: throw IllegalStateException("ফাইলটা ঠিক APK নয়")
            if (info.packageName != ctx.packageName) throw IllegalStateException("অন্য অ্যাপের ফাইল")
            @Suppress("DEPRECATION")
            val newCode = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
            if (newCode <= BuildConfig.VERSION_CODE) {
                _state.value = State.UpToDate
                return@withContext
            }
            _state.value = State.Installing(r)
            commit(ctx, apk)
        } catch (e: Exception) {
            Log.w(TAG, "Update failed", e)
            _state.value = State.Failed("আপডেট নামানো যায়নি: ${e.message}")
        }
    }

    private fun download(ctx: Context, r: Release): File {
        val dir = File(ctx.cacheDir, "update").apply { mkdirs() }
        dir.listFiles()?.forEach { if (it.name != "v${r.version}.apk") it.delete() }
        val out = File(dir, "v${r.version}.apk")
        if (out.exists() && r.apkSize > 0 && out.length() == r.apkSize) return out
        val part = File(dir, "v${r.version}.part")
        var url = URL(r.apkUrl)
        var conn: HttpURLConnection
        // GitHub sends the file from another host: follow the redirects ourselves.
        var hops = 0
        while (true) {
            conn = url.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", "GallerySync-Android")
            conn.connectTimeout = 20_000
            conn.readTimeout = 30_000
            val code = conn.responseCode
            if (code in 300..399 && hops++ < 5) {
                url = URL(url, conn.getHeaderField("Location"))
                conn.disconnect()
                continue
            }
            if (code != 200) throw IllegalStateException("HTTP $code")
            break
        }
        val total = conn.contentLengthLong.takeIf { it > 0 } ?: r.apkSize
        conn.inputStream.use { input ->
            part.outputStream().use { output ->
                val buf = ByteArray(64 * 1024)
                var done = 0L
                var last = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    output.write(buf, 0, n)
                    done += n
                    if (done - last > 256 * 1024) {
                        last = done
                        _state.value = State.Downloading(r, if (total > 0) done.toFloat() / total else 0f)
                    }
                }
            }
        }
        if (total > 0 && part.length() != total) throw IllegalStateException("অসম্পূর্ণ ডাউনলোড")
        part.renameTo(out)
        return out
    }

    private fun commit(ctx: Context, apk: File) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            setSize(apk.length())
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { s ->
            s.openWrite("base.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                s.fsync(out)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pi = PendingIntent.getBroadcast(ctx, id, Intent(ctx, UpdateReceiver::class.java), flags)
            s.commit(pi.intentSender)
        }
    }

    private fun notifyAvailable(ctx: Context, r: Release) {
        val open = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE
        )
        notify(ctx, "নতুন আপডেট: ${r.version}", "নামানো হচ্ছে, তারপর ইনস্টল হবে", open)
    }

    fun notify(ctx: Context, title: String, text: String, intent: PendingIntent) {
        val n: Notification = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(intent)
            .setAutoCancel(true)
            .build()
        runCatching { ctx.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, n) }
    }

    internal fun onResult(ctx: Context, status: Int, message: String?, confirm: Intent?) {
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                if (confirm == null) return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (inForeground) {
                    runCatching { ctx.startActivity(confirm) }.onSuccess { return }
                }
                // In the background Android won't let us open the prompt: leave a notification for it.
                val pi = PendingIntent.getActivity(ctx, 1, confirm, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                notify(ctx, "আপডেট ইনস্টল করতে চাপুন", "Gallery Sync-এর নতুন ভার্সন তৈরি", pi)
            }
            PackageInstaller.STATUS_SUCCESS -> _state.value = State.UpToDate
            else -> _state.value = State.Failed("ইনস্টল হয়নি: ${message ?: status}")
        }
    }
}

class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        @Suppress("DEPRECATION")
        val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        else intent.getParcelableExtra(Intent.EXTRA_INTENT)
        Updater.onResult(ctx, status, msg, confirm)
    }
}

class UpdateWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        Updater.checkAndInstall(applicationContext, userAsked = false)
        return Result.success()
    }
}

/** Whether Android lets this app install updates (the "install unknown apps" switch). */
fun Context.canInstallUpdates(): Boolean =
    Build.VERSION.SDK_INT < 26 || packageManager.canRequestPackageInstalls()
