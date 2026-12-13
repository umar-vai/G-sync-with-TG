package app.gallerysync

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.VideoFrameDecoder

class App : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_SYNC, "ব্যাকআপ চলছে", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "ছবি ও ভিডিও আপলোডের অগ্রগতি"
                    setShowBadge(false)
                }
            )
            nm.createNotificationChannel(
                NotificationChannel(Updater.CHANNEL, "আপডেট", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "অ্যাপের নতুন ভার্সন এলে জানানো হবে"
                }
            )
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ALERT, "সতর্কবার্তা", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "ব্যাকআপ থেমে গেলে জানানো হবে"
                }
            )
        }
        Tg.init(this)
        Updater.schedule(this)
        // Keep the background watchers alive after app updates/restarts.
        if (Prefs(this).setupDone) Scheduler.ensureBackground(this)
    }

    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .components { add(VideoFrameDecoder.Factory()) }
            .crossfade(true)
            .build()

    companion object {
        const val CHANNEL_SYNC = "sync"
        const val CHANNEL_ALERT = "alert"
    }
}
