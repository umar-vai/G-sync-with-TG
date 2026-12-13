package app.gallerysync

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import dev.g000sha256.tdl.TdlResult
import dev.g000sha256.tdl.dto.File as TdFile
import dev.g000sha256.tdl.dto.Message
import dev.g000sha256.tdl.dto.MessageDocument
import dev.g000sha256.tdl.dto.MessagePhoto
import dev.g000sha256.tdl.dto.MessageTopicForum
import dev.g000sha256.tdl.dto.MessageVideo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/** One photo or video that is stored in the Telegram Gallery group. */
data class CloudItem(
    val messageId: Long,
    /** When it was taken (from the caption when there is one), in ms. */
    val takenAt: Long,
    val isVideo: Boolean,
    val durationSec: Int,
    val width: Int,
    val height: Int,
    /** Tiny blurry JPEG that Telegram sends inside the message: shown instantly. */
    val mini: ByteArray?,
    val thumb: TdFile?,
    /** The best version: the original file when it was sent as a file, otherwise Telegram's largest size. */
    val full: TdFile,
    val fileName: String,
    val mime: String,
    /** True when the original file was kept byte for byte (sent as a file). */
    val isOriginal: Boolean,
) {
    override fun equals(other: Any?) = other is CloudItem && other.messageId == messageId
    override fun hashCode() = messageId.hashCode()
}

/** Download state of one file. */
data class Download(val path: String?, val done: Long, val total: Long) {
    val progress: Float get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
}

/**
 * Reads the backup back from Telegram so it can be browsed like a gallery.
 * Only small previews are kept on the phone; full files are fetched when opened,
 * and [trimCache] keeps Telegram's file cache small.
 */
object CloudGallery {
    private val thumbSlots = Semaphore(6)

    /**
     * One page of media, newest first, starting below [fromMessageId] (0 = newest).
     * Returns the items and the id to continue from, or null when there is nothing older.
     */
    suspend fun page(chatId: Long, topicId: Int?, fromMessageId: Long): Pair<List<CloudItem>, Long?> {
        val c = Tg.client()
        var from = fromMessageId
        val out = ArrayList<CloudItem>()
        // Telegram may return fewer than asked; keep going until we have a screenful or reach the start.
        repeat(5) {
            val r = if (topicId != null) c.getForumTopicHistory(chatId, topicId, from, 0, 100)
            else c.getChatHistory(chatId, from, 0, 100, false)
            val msgs = r.orThrow().messages.filterNotNull()
            if (msgs.isEmpty()) return out to null
            msgs.mapNotNullTo(out) { parse(it) }
            from = msgs.last().id
            if (out.size >= 60) return out to from
        }
        return out to from
    }

    private val captionDate = SimpleDateFormat("d MMM yyyy, h:mm a", Locale.ENGLISH)

    private fun parse(m: Message): CloudItem? {
        val date = m.date * 1000L
        return when (val ct = m.content) {
            is MessagePhoto -> {
                val sizes = ct.photo.sizes.sortedBy { it.width.toLong() * it.height }
                val big = sizes.lastOrNull() ?: return null
                val small = sizes.firstOrNull { minOf(it.width, it.height) >= 240 } ?: big
                CloudItem(
                    m.id, takenAt(ct.caption.text, date), false, 0, big.width, big.height,
                    ct.photo.minithumbnail?.data, small.photo, big.photo,
                    fileName(ct.caption.text, "IMG_${m.id}.jpg"), "image/jpeg", false,
                )
            }
            is MessageVideo -> {
                val v = ct.video
                CloudItem(
                    m.id, takenAt(ct.caption.text, date), true, v.duration, v.width, v.height,
                    v.minithumbnail?.data, v.thumbnail?.file, v.video,
                    v.fileName.ifBlank { fileName(ct.caption.text, "VID_${m.id}.mp4") },
                    v.mimeType.ifBlank { "video/mp4" }, false,
                )
            }
            is MessageDocument -> {
                val d = ct.document
                val mime = d.mimeType.lowercase(Locale.ROOT)
                val isImage = mime.startsWith("image/")
                val isVideo = mime.startsWith("video/")
                if (!isImage && !isVideo) return null
                CloudItem(
                    m.id, takenAt(ct.caption.text, date), isVideo, 0,
                    d.thumbnail?.width ?: 0, d.thumbnail?.height ?: 0,
                    d.minithumbnail?.data, d.thumbnail?.file, d.document,
                    d.fileName.ifBlank { fileName(ct.caption.text, "FILE_${m.id}") }, mime, true,
                )
            }
            else -> null
        }
    }

    /** Captions look like "IMG_1234.jpg\n12 Dec 2026, 3:46 PM". */
    private fun takenAt(caption: String, fallback: Long): Long =
        caption.lineSequence().drop(1).firstOrNull()?.let {
            runCatching { synchronized(captionDate) { captionDate.parse(it.trim()) }?.time }.getOrNull()
        } ?: fallback

    private fun fileName(caption: String, fallback: String): String =
        caption.lineSequence().firstOrNull()?.trim()?.takeIf { '.' in it && it.length < 200 } ?: fallback

    /** Downloads a small preview and returns its path. Waits for a free slot so scrolling stays fast. */
    suspend fun thumbnail(file: TdFile): String? {
        file.local.path.takeIf { file.local.isDownloadingCompleted && File(it).exists() }?.let { return it }
        return thumbSlots.withPermit {
            when (val r = Tg.client().downloadFile(file.id, 8, 0, 0, true)) {
                is TdlResult.Success -> r.result.local.path.takeIf { r.result.local.isDownloadingCompleted }
                is TdlResult.Failure -> null
            }
        }
    }

    /** Downloads the full file, reporting progress, and ends when it is complete. */
    fun download(file: TdFile): Flow<Download> = flow {
        val c = Tg.client()
        val now = (c.getFile(file.id) as? TdlResult.Success)?.result ?: file
        if (now.local.isDownloadingCompleted && File(now.local.path).exists()) {
            emit(Download(now.local.path, now.size, now.size))
            return@flow
        }
        val updates = c.fileUpdates
            .map { it.file }
            .filter { it.id == file.id }
            .onStart { c.downloadFile(file.id, 32, 0, 0, false) }
            .takeWhile { !it.local.isDownloadingCompleted || it.local.path.isEmpty() }
        updates.collect { f -> emit(Download(null, f.local.downloadedSize, f.size.takeIf { it > 0 } ?: f.expectedSize)) }
        val done = (c.getFile(file.id) as? TdlResult.Success)?.result
        if (done != null && done.local.isDownloadingCompleted) emit(Download(done.local.path, done.size, done.size))
    }

    suspend fun cancel(file: TdFile) {
        runCatching { Tg.client().cancelDownloadFile(file.id, true) }
    }

    /**
     * Puts the downloaded file back into the phone's gallery (Pictures/Gallery Sync or Movies/Gallery Sync).
     * Returns the file name that was saved.
     */
    suspend fun saveToPhone(ctx: Context, item: CloudItem, path: String): String = withContext(Dispatchers.IO) {
        val src = File(path)
        val name = item.fileName
        val collection = if (item.isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val dir = (if (item.isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES) + "/Gallery Sync"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, item.mime)
            put(MediaStore.MediaColumns.DATE_TAKEN, item.takenAt)
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, dir)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        if (Build.VERSION.SDK_INT < 29) {
            // Older Android: write the file directly, then let the gallery know.
            @Suppress("DEPRECATION")
            val folder = File(Environment.getExternalStoragePublicDirectory(
                if (item.isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES), "Gallery Sync")
            folder.mkdirs()
            val out = File(folder, name)
            src.copyTo(out, overwrite = true)
            @Suppress("DEPRECATION")
            values.put(MediaStore.MediaColumns.DATA, out.absolutePath)
            ctx.contentResolver.insert(collection, values)
            return@withContext name
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(collection, values) ?: throw IllegalStateException("গ্যালারিতে জায়গা পাওয়া যায়নি")
        try {
            resolver.openOutputStream(uri)!!.use { out -> src.inputStream().use { it.copyTo(out) } }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        name
    }

    /**
     * Keeps Telegram's downloaded files small: everything not used for a week goes, and the
     * whole cache stays under [maxBytes]. Only files Telegram itself downloaded are touched;
     * the photos in the phone's own gallery are never deleted by this.
     */
    suspend fun trimCache(maxBytes: Long = 300L * 1024 * 1024) {
        if (!Tg.awaitReady(5_000)) return
        runCatching {
            Tg.client().optimizeStorage(
                maxBytes, 7 * 86_400, -1, 60,
                emptyArray(), LongArray(0), LongArray(0), false, 0,
            )
        }
    }
}
