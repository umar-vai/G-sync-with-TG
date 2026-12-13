package app.gallerysync

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat

data class ScannedItem(
    val key: String,
    val mediaId: Long,
    val isVideo: Boolean,
    val bucketId: String,
    val bucketName: String,
    val name: String,
    val size: Long,
    val mime: String,
    val dateAdded: Long,   // seconds
    val dateTaken: Long,   // millis, 0 if unknown
    val width: Int,
    val height: Int,
    val duration: Long,    // millis
    val path: String,
)

fun mediaUri(isVideo: Boolean, id: Long): Uri =
    ContentUris.withAppendedId(
        if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
        id
    )

object Permissions {
    fun required(): Array<String> = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
        )
        Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    private fun granted(ctx: Context, p: String) =
        ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

    fun hasFullMedia(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 33)
            granted(ctx, Manifest.permission.READ_MEDIA_IMAGES) && granted(ctx, Manifest.permission.READ_MEDIA_VIDEO)
        else granted(ctx, Manifest.permission.READ_EXTERNAL_STORAGE)

    fun hasPartialOnly(ctx: Context): Boolean =
        Build.VERSION.SDK_INT >= 34 && !hasFullMedia(ctx) &&
            granted(ctx, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)

    fun hasNotifications(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 33 || granted(ctx, Manifest.permission.POST_NOTIFICATIONS)
}

object MediaScanner {

    fun scan(ctx: Context, includeVideos: Boolean): List<ScannedItem> {
        val out = ArrayList<ScannedItem>(4096)
        scanCollection(ctx, false, out)
        if (includeVideos) scanCollection(ctx, true, out)
        return out
    }

    private fun scanCollection(ctx: Context, video: Boolean, out: MutableList<ScannedItem>) {
        val uri = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val projection = buildList {
            add(MediaStore.MediaColumns._ID)
            add(MediaStore.MediaColumns.BUCKET_ID)
            add(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
            add(MediaStore.MediaColumns.DISPLAY_NAME)
            add(MediaStore.MediaColumns.SIZE)
            add(MediaStore.MediaColumns.MIME_TYPE)
            add(MediaStore.MediaColumns.DATE_ADDED)
            add(MediaStore.MediaColumns.DATE_TAKEN)
            add(MediaStore.MediaColumns.WIDTH)
            add(MediaStore.MediaColumns.HEIGHT)
            @Suppress("DEPRECATION") add(MediaStore.MediaColumns.DATA)
            if (video) add(MediaStore.Video.VideoColumns.DURATION)
        }.toTypedArray()

        val cursor = try {
            ctx.contentResolver.query(uri, projection, null, null, "${MediaStore.MediaColumns.DATE_ADDED} ASC")
        } catch (e: SecurityException) {
            null
        } ?: return

        cursor.use { c ->
            val iId = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val iBucket = c.getColumnIndexOrThrow(MediaStore.MediaColumns.BUCKET_ID)
            val iBucketName = c.getColumnIndexOrThrow(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
            val iName = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val iSize = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            val iMime = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
            val iAdded = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
            val iTaken = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_TAKEN)
            val iW = c.getColumnIndexOrThrow(MediaStore.MediaColumns.WIDTH)
            val iH = c.getColumnIndexOrThrow(MediaStore.MediaColumns.HEIGHT)
            @Suppress("DEPRECATION") val iPath = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATA)
            val iDur = if (video) c.getColumnIndexOrThrow(MediaStore.Video.VideoColumns.DURATION) else -1

            while (c.moveToNext()) {
                val id = c.getLong(iId)
                val size = c.getLong(iSize)
                if (size <= 0) continue
                val bucketId = c.getString(iBucket) ?: "root"
                val bucketName = c.getString(iBucketName)?.takeIf { it.isNotBlank() } ?: "Others"
                val name = c.getString(iName) ?: "media_$id"
                out += ScannedItem(
                    key = (if (video) "v:" else "i:") + id,
                    mediaId = id,
                    isVideo = video,
                    bucketId = bucketId,
                    bucketName = bucketName,
                    name = name,
                    size = size,
                    mime = c.getString(iMime) ?: if (video) "video/mp4" else "image/jpeg",
                    dateAdded = c.getLong(iAdded),
                    dateTaken = if (c.isNull(iTaken)) 0L else c.getLong(iTaken),
                    width = c.getInt(iW),
                    height = c.getInt(iH),
                    duration = if (iDur >= 0 && !c.isNull(iDur)) c.getLong(iDur) else 0L,
                    path = c.getString(iPath) ?: "",
                )
            }
        }
    }
}
