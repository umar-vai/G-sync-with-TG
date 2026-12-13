package app.gallerysync

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Uploads everything that is pending. */
class SyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo("ব্যাকআপ শুরু হচ্ছে…", "", 0f)

    override suspend fun doWork(): Result {
        val prefs = Prefs(applicationContext)
        if (prefs.setupDone) DeviceInfo.snapshot(applicationContext)
        if (!prefs.isConfigured || prefs.paused) return Result.success()

        // Show the progress notification. Android may refuse this from the background;
        // the upload still runs, it just may be cut short and resumed later.
        runCatching { setForeground(foregroundInfo("ব্যাকআপ শুরু হচ্ছে…", "", 0f)) }

        return try {
            when (val out = SyncEngine(applicationContext).run { title, text, p ->
                runCatching { notificationManager().notify(NOTIF_PROGRESS, buildProgress(title, text, p)) }
            }) {
                is SyncEngine.Outcome.Fatal -> {
                    alert(out.message)
                    Result.failure()
                }
                else -> Result.success()
            }
        } catch (e: IOException) {
            Result.retry() // no internet / connection dropped
        }
    }

    private fun notificationManager() =
        applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        applicationContext, 0,
        Intent(applicationContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun buildProgress(title: String, text: String, p: Float): Notification =
        NotificationCompat.Builder(applicationContext, App.CHANNEL_SYNC)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setSilent(true)
            .setProgress(100, (p * 100).toInt(), p <= 0f)
            .setContentIntent(openAppIntent())
            .build()

    private fun foregroundInfo(title: String, text: String, p: Float): ForegroundInfo {
        val n = buildProgress(title, text, p)
        return if (Build.VERSION.SDK_INT >= 29)
            ForegroundInfo(NOTIF_PROGRESS, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(NOTIF_PROGRESS, n)
    }

    private fun alert(msg: String) {
        if (!Permissions.hasNotifications(applicationContext)) return
        val n = NotificationCompat.Builder(applicationContext, App.CHANNEL_ALERT)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("ব্যাকআপ থেমে গেছে")
            .setContentText(msg)
            .setStyle(NotificationCompat.BigTextStyle().bigText(msg))
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .build()
        runCatching { notificationManager().notify(NOTIF_ALERT, n) }
    }

    companion object {
        const val NOTIF_PROGRESS = 1001
        const val NOTIF_ALERT = 1002
    }
}

/** Fires as soon as a photo or video is added anywhere on the phone. */
class MediaTriggerWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val prefs = Prefs(applicationContext)
        if (prefs.isConfigured && !prefs.paused) {
            Scheduler.syncNow(applicationContext)
            Scheduler.armTrigger(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
        }
        return Result.success()
    }
}

object Scheduler {
    private const val SYNC = "sync"
    private const val PERIODIC = "periodic"
    private const val TRIGGER = "media-trigger"

    private fun constraints(prefs: Prefs) = Constraints.Builder()
        .setRequiredNetworkType(if (prefs.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .setRequiresCharging(prefs.chargingOnly)
        .build()

    fun syncNow(ctx: Context) {
        val prefs = Prefs(ctx)
        val req = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(constraints(prefs))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .apply { if (!prefs.chargingOnly) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST) }
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork(SYNC, ExistingWorkPolicy.KEEP, req)
    }

    fun armTrigger(ctx: Context, policy: ExistingWorkPolicy = ExistingWorkPolicy.REPLACE) {
        val c = Constraints.Builder()
            .addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)
            .addContentUriTrigger(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)
            .setTriggerContentUpdateDelay(5, TimeUnit.SECONDS)
            .setTriggerContentMaxDelay(30, TimeUnit.SECONDS)
            .build()
        val req = OneTimeWorkRequestBuilder<MediaTriggerWorker>().setConstraints(c).build()
        WorkManager.getInstance(ctx).enqueueUniqueWork(TRIGGER, policy, req)
    }

    /** Start (or refresh) all background watchers. */
    fun ensureBackground(ctx: Context, updateConstraints: Boolean = false) {
        val prefs = Prefs(ctx)
        if (prefs.paused) return
        val periodic = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(constraints(prefs))
            .build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
            PERIODIC,
            if (updateConstraints) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP,
            periodic
        )
        armTrigger(ctx, ExistingWorkPolicy.KEEP)
    }

    fun settingsChanged(ctx: Context) {
        WorkManager.getInstance(ctx).cancelUniqueWork(SYNC)
        ensureBackground(ctx, updateConstraints = true)
        syncNow(ctx)
    }

    fun stopAll(ctx: Context) {
        WorkManager.getInstance(ctx).apply {
            cancelUniqueWork(SYNC)
            cancelUniqueWork(PERIODIC)
            cancelUniqueWork(TRIGGER)
        }
    }
}
