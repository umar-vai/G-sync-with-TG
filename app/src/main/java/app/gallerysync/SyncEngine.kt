package app.gallerysync

import android.content.Context
import android.graphics.Bitmap
import android.media.ThumbnailUtils
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import dev.g000sha256.tdl.dto.FormattedText
import dev.g000sha256.tdl.dto.InputDocument
import dev.g000sha256.tdl.dto.InputFileLocal
import dev.g000sha256.tdl.dto.InputMessageContent
import dev.g000sha256.tdl.dto.InputMessageDocument
import dev.g000sha256.tdl.dto.InputMessagePhoto
import dev.g000sha256.tdl.dto.InputMessageVideo
import dev.g000sha256.tdl.dto.InputPhoto
import dev.g000sha256.tdl.dto.InputThumbnail
import dev.g000sha256.tdl.dto.InputVideo
import dev.g000sha256.tdl.dto.TextEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Live state of the running sync, shown on the home screen. */
data class LiveState(
    val running: Boolean = false,
    val phase: String = "",
    val folderName: String? = null,
    val fileName: String? = null,
    val progress: Float = 0f,
    val sentThisRun: Int = 0,
    val waitingSec: Int = 0,
)

object SyncState {
    private val _state = MutableStateFlow(LiveState())
    val state: StateFlow<LiveState> = _state
    fun update(f: (LiveState) -> LiveState) { _state.value = f(_state.value) }
}

class FatalSyncError(message: String) : Exception(message)

private enum class Kind { PHOTO, VIDEO, DOCUMENT }

private class Part(val item: MediaItem, val kind: Kind)

class SyncEngine(private val ctx: Context) {

    sealed class Outcome {
        data object Done : Outcome()
        data object Busy : Outcome()
        data object NotReady : Outcome()
        data class Fatal(val message: String) : Outcome()
    }

    private val prefs = Prefs(ctx)
    private val db = Db.get(ctx)

    /** Scans the gallery and uploads everything pending. Progress is saved after every file. */
    suspend fun run(onNotify: (title: String, text: String, progress: Float) -> Unit): Outcome {
        if (!prefs.isConfigured || prefs.paused) return Outcome.NotReady
        if (!Permissions.hasFullMedia(ctx) && !Permissions.hasPartialOnly(ctx)) return Outcome.NotReady
        if (!lock.tryLock()) return Outcome.Busy
        SyncState.update { LiveState(running = true, phase = "Telegram-এ সংযোগ হচ্ছে…") }
        try {
            if (!Tg.awaitReady()) {
                return if (Tg.auth.value is Auth.Loading) Outcome.NotReady // TDLib still starting: try later
                else fatal("Telegram থেকে লগ আউট হয়ে গেছে। অ্যাপ খুলে আবার লগইন করুন।")
            }
            withContext(Dispatchers.IO) {
                ensureChat()
                // Gmail + app history first: it is small.
                SyncState.update { it.copy(phase = "অ্যাপ ও জিমেইলের তালিকা পাঠানো হচ্ছে…") }
                try { HistoryPoster(ctx).run() } catch (e: TgError) {
                    if (e.isLoggedOut) throw FatalSyncError("Telegram থেকে লগ আউট হয়ে গেছে। অ্যাপ খুলে আবার লগইন করুন।")
                }
                db.resetRetryableFailures()
                var rounds = 0
                while (true) {
                    scan()
                    var any = false
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        if (prefs.paused) return@withContext
                        val batch = db.nextBatch(10, prefs.setupAtSec, prefs.includeVideos)
                        if (batch.isEmpty()) break
                        any = true
                        processBatch(batch, onNotify)
                    }
                    // Rescan: photos taken while we were uploading get picked up too.
                    if (!any || ++rounds > 20) break
                }
            }
            prefs.lastSyncAt = System.currentTimeMillis()
            prefs.lastError = ""
            CloudGallery.trimCache() // keep Telegram's own file cache from growing
            return Outcome.Done
        } catch (e: FatalSyncError) {
            prefs.lastError = e.message ?: "সমস্যা হয়েছে"
            return Outcome.Fatal(prefs.lastError)
        } finally {
            Tg.onUpload = null
            SyncState.update { it.copy(running = false, phase = "", fileName = null, folderName = null, progress = 0f, waitingSec = 0) }
            lock.unlock()
        }
    }

    private fun fatal(msg: String): Outcome {
        prefs.lastError = msg
        return Outcome.Fatal(msg)
    }

    /** If the Gallery group was deleted, make a new one. */
    private suspend fun ensureChat() {
        SyncState.update { it.copy(phase = "Gallery দেখা হচ্ছে…") }
        val created = try {
            Tg.prepareGallery(prefs)
        } catch (e: TgError) {
            if (e.isLoggedOut) throw FatalSyncError("Telegram থেকে লগ আউট হয়ে গেছে। অ্যাপ খুলে আবার লগইন করুন।")
            if (e.retryAfter > 0 || e.code >= 500 || e.code == 0) return // temporary; sending will tell us more
            throw FatalSyncError("Gallery ঠিক করা যায়নি: ${e.message}")
        }
        if (created) {
            db.clearAllTopics()
            db.resetHistoryPosted()
        }
    }

    private fun scan() {
        SyncState.update { it.copy(phase = "নতুন ছবি খোঁজা হচ্ছে…") }
        val items = MediaScanner.scan(ctx, prefs.includeVideos)
        db.applyScan(items, prefs.setupAtSec, prefs.backupExisting, prefs.newFoldersEnabled)
    }

    private suspend fun processBatch(batch: List<MediaItem>, onNotify: (String, String, Float) -> Unit) {
        val folder = db.folder(batch.first().bucketId) ?: return
        val asFile = prefs.originalQuality
        val max = Tg.maxFileSize

        val ready = ArrayList<Part>()
        for (item in batch) {
            when {
                !readable(item) -> if (exists(item)) db.markFailed(item.key, "ফাইল পড়া যাচ্ছে না") else db.delete(item.key)
                item.size > max -> db.markTooLarge(item.key)
                else -> ready += Part(
                    item,
                    when {
                        asFile -> Kind.DOCUMENT
                        item.isVideo -> Kind.VIDEO
                        item.size > MAX_PHOTO -> Kind.DOCUMENT // Telegram photos are limited to 10 MB
                        else -> Kind.PHOTO
                    }
                )
            }
        }
        if (ready.isEmpty()) return

        // An album holds photos+videos together, or only files; big videos go alone so progress stays clear.
        val groups = ArrayList<List<Part>>()
        val media = ready.filter { it.kind != Kind.DOCUMENT }
        val docs = ready.filter { it.kind == Kind.DOCUMENT }
        for (list in listOf(media, docs)) {
            var cur = ArrayList<Part>()
            var bytes = 0L
            for (p in list) {
                if (cur.isNotEmpty() && (bytes + p.item.size > ALBUM_BYTES || cur.size == 10)) {
                    groups += cur; cur = ArrayList(); bytes = 0
                }
                cur += p; bytes += p.item.size
            }
            if (cur.isNotEmpty()) groups += cur
        }

        for (g in groups) {
            currentCoroutineContext().ensureActive()
            sendGroup(folder, g, onNotify)
        }
    }

    private suspend fun sendGroup(folder: Folder, parts: List<Part>, onNotify: (String, String, Float) -> Unit) {
        val label = if (parts.size == 1) parts[0].item.name else "${parts.size}টি ফাইল একসাথে"
        val total = parts.sumOf { it.item.size }.coerceAtLeast(1)
        val uploaded = HashMap<String, Long>()
        val paths = parts.map { it.item.path }.toSet()
        Tg.onUpload = { path, n ->
            if (path in paths) {
                synchronized(uploaded) { uploaded[path] = n }
                val sum = synchronized(uploaded) { uploaded.values.sum() }
                report(folder.name, label, (sum.toFloat() / total).coerceIn(0f, 1f), onNotify)
            }
        }
        report(folder.name, label, 0f, onNotify)

        val thumbs = ArrayList<File>()
        try {
            var topic = folder.topicId?.toInt() ?: createTopic(folder)
            val contents = parts.map { content(it, thumbs) }
            var results: List<Sent>? = null
            for (attempt in 0..2) {
                try {
                    results = Tg.send(prefs.chatId, topic, contents)
                    break
                } catch (e: TgError) {
                    when {
                        e.isTopicMissing -> { db.setTopic(folder.bucketId, null); topic = createTopic(folder) }
                        e.isLoggedOut -> throw FatalSyncError("Telegram থেকে লগ আউট হয়ে গেছে। অ্যাপ খুলে আবার লগইন করুন।")
                        e.isChatGone -> { ensureChat(); topic = createTopic(db.folder(folder.bucketId) ?: folder) }
                        e.isMediaProblem && parts.size > 1 -> break // try them one by one below
                        else -> { parts.forEach { onFailed(folder, it, e, onNotify) }; return }
                    }
                }
            }
            if (results == null) {
                for (p in parts) sendGroup(folder, listOf(p), onNotify)
                return
            }
            var topicGone = false
            results.forEachIndexed { i, r ->
                val p = parts[i]
                when (r) {
                    is Sent.Ok -> {
                        db.markDone(p.item.key, r.messageId)
                        SyncState.update { it.copy(sentThisRun = it.sentThisRun + 1) }
                    }
                    is Sent.Failed -> {
                        if (r.error.isTopicMissing) topicGone = true
                        onFailed(folder, p, r.error, onNotify)
                    }
                }
            }
            if (topicGone) db.setTopic(folder.bucketId, null)
        } finally {
            thumbs.forEach { it.delete() }
        }
    }

    private suspend fun onFailed(folder: Folder, p: Part, e: TgError, onNotify: (String, String, Float) -> Unit) {
        when {
            e.isLoggedOut -> throw FatalSyncError("Telegram থেকে লগ আউট হয়ে গেছে। অ্যাপ খুলে আবার লগইন করুন।")
            e.isTooLarge -> db.markTooLarge(p.item.key)
            // Telegram couldn't use it as a photo/video: send the original file instead.
            e.isMediaProblem && p.kind != Kind.DOCUMENT -> {
                val doc = Part(p.item, Kind.DOCUMENT)
                val thumbs = ArrayList<File>()
                try {
                    val topic = db.folder(folder.bucketId)?.topicId?.toInt() ?: createTopic(folder)
                    when (val r = Tg.send(prefs.chatId, topic, listOf(content(doc, thumbs))).first()) {
                        is Sent.Ok -> db.markDone(p.item.key, r.messageId)
                        is Sent.Failed -> db.markFailed(p.item.key, r.error.message)
                    }
                } catch (e2: TgError) {
                    db.markFailed(p.item.key, e2.message)
                } finally {
                    thumbs.forEach { it.delete() }
                }
            }
            e.retryAfter > 0 -> { delay(e.retryAfter * 1000L); db.markFailed(p.item.key, e.message) }
            else -> db.markFailed(p.item.key, e.message)
        }
    }

    private suspend fun createTopic(folder: Folder, retried: Boolean = false): Int {
        try {
            val color = TOPIC_COLORS[(folder.name.hashCode() and 0x7fffffff) % TOPIC_COLORS.size]
            val name = folder.name.ifBlank { "Other" }
            val id = Tg.createTopic(prefs.chatId, name, color)
            db.setTopic(folder.bucketId, id.toLong())
            return id
        } catch (e: TgError) {
            if (e.isLoggedOut) throw FatalSyncError("Telegram থেকে লগ আউট হয়ে গেছে। অ্যাপ খুলে আবার লগইন করুন।")
            if (e.isChatGone && !retried) {
                // The group itself is unusable (deleted, a channel, Topics off…): fix it and try once more.
                ensureChat()
                return createTopic(folder, retried = true)
            }
            throw FatalSyncError("\"${folder.name}\" ফোল্ডারের সেকশন বানানো যায়নি: ${e.message}")
        }
    }

    private fun content(p: Part, thumbs: MutableList<File>): InputMessageContent {
        val item = p.item
        val file = InputFileLocal(item.path)
        val caption = caption(item)
        return when (p.kind) {
            Kind.PHOTO -> InputMessagePhoto(
                photo = InputPhoto(file, null, null, IntArray(0), item.width, item.height),
                caption = caption, showCaptionAboveMedia = false, selfDestructType = null, hasSpoiler = false,
            )
            Kind.VIDEO -> {
                val thumb = videoThumb(item)?.also { thumbs += it.first }
                InputMessageVideo(
                    video = InputVideo(
                        video = file,
                        thumbnail = thumb?.let { InputThumbnail(InputFileLocal(it.first.absolutePath), it.second, it.third) },
                        cover = null,
                        startTimestamp = 0,
                        addedStickerFileIds = IntArray(0),
                        duration = (item.duration / 1000).toInt(),
                        width = item.width,
                        height = item.height,
                        supportsStreaming = true,
                    ),
                    caption = caption, showCaptionAboveMedia = false, selfDestructType = null, hasSpoiler = false,
                )
            }
            Kind.DOCUMENT -> InputMessageDocument(
                document = InputDocument(file, null, true),
                caption = caption,
            )
        }
    }

    /** A small JPEG preview so the video shows a picture in Telegram. */
    private fun videoThumb(item: MediaItem): Triple<File, Int, Int>? = try {
        val bmp: Bitmap? = if (Build.VERSION.SDK_INT >= 29) {
            ctx.contentResolver.loadThumbnail(item.uri, Size(320, 320), null)
        } else {
            @Suppress("DEPRECATION")
            ThumbnailUtils.createVideoThumbnail(item.path, MediaStore.Images.Thumbnails.MINI_KIND)
        }
        bmp?.let { b ->
            val scale = 320f / maxOf(b.width, b.height)
            val s = if (scale < 1f) Bitmap.createScaledBitmap(b, (b.width * scale).toInt(), (b.height * scale).toInt(), true) else b
            val dir = File(ctx.cacheDir, "thumbs").apply { mkdirs() }
            val f = File(dir, "v${item.mediaId}.jpg")
            FileOutputStream(f).use { s.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            Triple(f, s.width, s.height)
        }
    } catch (e: Exception) {
        null
    }

    private fun readable(item: MediaItem): Boolean = item.path.isNotEmpty() && File(item.path).canRead()

    private fun exists(item: MediaItem): Boolean = try {
        ctx.contentResolver.openAssetFileDescriptor(item.uri, "r")?.use { true } ?: false
    } catch (e: Exception) {
        false
    }

    private fun caption(item: MediaItem): FormattedText? {
        if (!prefs.addCaption) return null
        val t = if (item.dateTaken > 0) item.dateTaken else item.dateAdded * 1000
        return FormattedText(item.name + "\n" + dateFmt.format(Date(t)), emptyArray<TextEntity>())
    }

    private var lastNotify = 0L
    private fun report(folder: String, file: String, p: Float, onNotify: (String, String, Float) -> Unit) {
        SyncState.update { it.copy(phase = "আপলোড হচ্ছে", folderName = folder, fileName = file, progress = p) }
        val now = System.currentTimeMillis()
        if (now - lastNotify > 1000 || p >= 1f) {
            lastNotify = now
            val left = db.pendingCount(prefs.includeVideos)
            onNotify("$folder → Telegram", "$file · বাকি $left", p)
        }
    }

    companion object {
        val lock = Mutex()
        private const val MAX_PHOTO = 10L * 1024 * 1024
        private const val ALBUM_BYTES = 200L * 1024 * 1024
        private val dateFmt = SimpleDateFormat("d MMM yyyy, h:mm a", Locale.ENGLISH)
        private val TOPIC_COLORS = intArrayOf(0x6FB9F0, 0xFFD67E, 0xCB86DB, 0x8EEE98, 0xFF93B2, 0xFB6F5F)
    }
}
