package app.gallerysync

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

object Status {
    const val PENDING = 0
    const val DONE = 1
    const val FAILED = 2
    const val TOO_LARGE = 3
    const val IGNORED = 4
}

data class MediaItem(
    val key: String,
    val mediaId: Long,
    val isVideo: Boolean,
    val bucketId: String,
    val name: String,
    val size: Long,
    val mime: String,
    val dateAdded: Long,
    val dateTaken: Long,
    val width: Int,
    val height: Int,
    val duration: Long,
    val path: String,
) {
    val uri: Uri get() = mediaUri(isVideo, mediaId)
}

data class Folder(val bucketId: String, val name: String, val topicId: Long?, val enabled: Boolean)

data class FolderStat(
    val folder: Folder,
    val total: Int,
    val done: Int,
    val pending: Int,
    val failed: Int,
    val tooLarge: Int,
    val ignored: Int,
    val cover: Uri?,
)

data class Summary(
    val total: Int = 0,
    val done: Int = 0,
    val pending: Int = 0,
    val failed: Int = 0,
    val tooLarge: Int = 0,
    val ignored: Int = 0,
    val folders: Int = 0,
) {
    /** Items that should end up in Telegram. */
    val target: Int get() = done + pending + failed
}

class Db private constructor(ctx: Context) : SQLiteOpenHelper(ctx, "gallery.db", null, 3) {

    private val _changes = MutableStateFlow(0L)
    /** Bumped on every write, so screens can refresh. */
    val changes: StateFlow<Long> = _changes
    private fun changed() { _changes.value = _changes.value + 1 }
    fun notifyChanged() = changed()

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE folders(
                bucket_id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                topic_id INTEGER,
                enabled INTEGER NOT NULL DEFAULT 1,
                created_at INTEGER NOT NULL)"""
        )
        db.execSQL(
            """CREATE TABLE media(
                key TEXT PRIMARY KEY,
                media_id INTEGER NOT NULL,
                is_video INTEGER NOT NULL,
                bucket_id TEXT NOT NULL,
                name TEXT NOT NULL,
                size INTEGER NOT NULL,
                mime TEXT NOT NULL,
                date_added INTEGER NOT NULL,
                date_taken INTEGER NOT NULL,
                width INTEGER NOT NULL,
                height INTEGER NOT NULL,
                duration INTEGER NOT NULL,
                path TEXT NOT NULL DEFAULT '',
                status INTEGER NOT NULL,
                attempts INTEGER NOT NULL DEFAULT 0,
                error TEXT,
                message_id INTEGER,
                uploaded_at INTEGER)"""
        )
        db.execSQL("CREATE INDEX idx_media_status ON media(status, bucket_id, date_added)")
        DeviceInfo.createTables(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) { // the bot-based version: start fresh
            db.execSQL("DROP TABLE IF EXISTS media")
            db.execSQL("DROP TABLE IF EXISTS folders")
            onCreate(db)
        }
        DeviceInfo.createTables(db)
    }

    /** Merge a MediaStore scan into the DB. Returns the number of new items. */
    fun applyScan(items: List<ScannedItem>, setupAtSec: Long, backupExisting: Boolean, newFoldersEnabled: Boolean): Int {
        val db = writableDatabase
        var added = 0
        db.beginTransaction()
        try {
            val now = System.currentTimeMillis()
            val folderInsert = db.compileStatement(
                "INSERT OR IGNORE INTO folders(bucket_id, name, topic_id, enabled, created_at) VALUES(?,?,NULL,?,?)"
            )
            val folderRename = db.compileStatement("UPDATE folders SET name=? WHERE bucket_id=? AND name<>?")
            val seenFolders = HashSet<String>()
            for (it in items) {
                if (seenFolders.add(it.bucketId)) {
                    folderInsert.clearBindings()
                    folderInsert.bindString(1, it.bucketId)
                    folderInsert.bindString(2, it.bucketName)
                    folderInsert.bindLong(3, if (newFoldersEnabled) 1 else 0)
                    folderInsert.bindLong(4, now)
                    folderInsert.executeInsert()
                    folderRename.clearBindings()
                    folderRename.bindString(1, it.bucketName)
                    folderRename.bindString(2, it.bucketId)
                    folderRename.bindString(3, it.bucketName)
                    folderRename.executeUpdateDelete()
                }
            }

            val ins = db.compileStatement(
                """INSERT OR IGNORE INTO media(key, media_id, is_video, bucket_id, name, size, mime, date_added,
                   date_taken, width, height, duration, status, path) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)"""
            )
            // A file moved to another folder before upload follows its new folder.
            val move = db.compileStatement(
                "UPDATE media SET bucket_id=?, name=?, size=?, path=? WHERE key=? AND status<>${Status.DONE} AND (bucket_id<>? OR size<>? OR path<>?)"
            )
            for (it in items) {
                val status = if (!backupExisting && it.dateAdded < setupAtSec) Status.IGNORED else Status.PENDING
                ins.clearBindings()
                ins.bindString(1, it.key)
                ins.bindLong(2, it.mediaId)
                ins.bindLong(3, if (it.isVideo) 1 else 0)
                ins.bindString(4, it.bucketId)
                ins.bindString(5, it.name)
                ins.bindLong(6, it.size)
                ins.bindString(7, it.mime)
                ins.bindLong(8, it.dateAdded)
                ins.bindLong(9, it.dateTaken)
                ins.bindLong(10, it.width.toLong())
                ins.bindLong(11, it.height.toLong())
                ins.bindLong(12, it.duration)
                ins.bindLong(13, status.toLong())
                ins.bindString(14, it.path)
                if (ins.executeInsert() != -1L) {
                    added++
                } else {
                    move.clearBindings()
                    move.bindString(1, it.bucketId)
                    move.bindString(2, it.name)
                    move.bindLong(3, it.size)
                    move.bindString(4, it.path)
                    move.bindString(5, it.key)
                    move.bindString(6, it.bucketId)
                    move.bindLong(7, it.size)
                    move.bindString(8, it.path)
                    move.executeUpdateDelete()
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        changed()
        return added
    }

    /** Failed uploads get another chance (max 3 tries in total). */
    fun resetRetryableFailures() {
        writableDatabase.execSQL("UPDATE media SET status=${Status.PENDING} WHERE status=${Status.FAILED} AND attempts<3")
        changed()
    }

    fun retryAllFailed() {
        writableDatabase.execSQL("UPDATE media SET status=${Status.PENDING}, attempts=0, error=NULL WHERE status=${Status.FAILED}")
        changed()
    }

    fun includeIgnored() {
        writableDatabase.execSQL("UPDATE media SET status=${Status.PENDING} WHERE status=${Status.IGNORED}")
        changed()
    }

    /** Next items to upload, all from the same folder. New media goes before the old backlog. */
    fun nextBatch(limit: Int, newSinceSec: Long, includeVideos: Boolean): List<MediaItem> {
        val db = readableDatabase
        val videoFilter = if (includeVideos) "" else " AND m.is_video=0"
        val first = db.rawQuery(
            """SELECT m.bucket_id FROM media m JOIN folders f ON f.bucket_id=m.bucket_id
               WHERE m.status=${Status.PENDING} AND f.enabled=1$videoFilter
               ORDER BY (m.date_added >= ?) DESC, m.date_added ASC LIMIT 1""",
            arrayOf(newSinceSec.toString())
        ).use { if (it.moveToFirst()) it.getString(0) else null } ?: return emptyList()

        return db.rawQuery(
            """SELECT key, media_id, is_video, bucket_id, name, size, mime, date_added, date_taken, width, height, duration, path
               FROM media m WHERE status=${Status.PENDING} AND bucket_id=?$videoFilter
               ORDER BY date_added ASC LIMIT $limit""",
            arrayOf(first)
        ).use { c ->
            val list = ArrayList<MediaItem>()
            while (c.moveToNext()) {
                list += MediaItem(
                    key = c.getString(0),
                    mediaId = c.getLong(1),
                    isVideo = c.getInt(2) == 1,
                    bucketId = c.getString(3),
                    name = c.getString(4),
                    size = c.getLong(5),
                    mime = c.getString(6),
                    dateAdded = c.getLong(7),
                    dateTaken = c.getLong(8),
                    width = c.getInt(9),
                    height = c.getInt(10),
                    duration = c.getLong(11),
                    path = c.getString(12),
                )
            }
            list
        }
    }

    fun pendingCount(includeVideos: Boolean): Int {
        val videoFilter = if (includeVideos) "" else " AND m.is_video=0"
        return readableDatabase.rawQuery(
            """SELECT COUNT(*) FROM media m JOIN folders f ON f.bucket_id=m.bucket_id
               WHERE m.status=${Status.PENDING} AND f.enabled=1$videoFilter""", null
        ).use { if (it.moveToFirst()) it.getInt(0) else 0 }
    }

    fun folder(bucketId: String): Folder? =
        readableDatabase.rawQuery(
            "SELECT bucket_id, name, topic_id, enabled FROM folders WHERE bucket_id=?", arrayOf(bucketId)
        ).use { c ->
            if (c.moveToFirst()) Folder(c.getString(0), c.getString(1), if (c.isNull(2)) null else c.getLong(2), c.getInt(3) == 1)
            else null
        }

    fun setTopic(bucketId: String, topicId: Long?) {
        val cv = ContentValues().apply { if (topicId == null) putNull("topic_id") else put("topic_id", topicId) }
        writableDatabase.update("folders", cv, "bucket_id=?", arrayOf(bucketId))
        changed()
    }

    /** Folders that have a Telegram topic, biggest first: (name, topic id). */
    fun albums(): List<Pair<String, Long>> =
        readableDatabase.rawQuery(
            """SELECT f.name, f.topic_id FROM folders f LEFT JOIN media m ON m.bucket_id=f.bucket_id
               WHERE f.topic_id IS NOT NULL GROUP BY f.bucket_id
               ORDER BY SUM(m.status=${Status.DONE}) DESC""", null
        ).use { c ->
            val list = ArrayList<Pair<String, Long>>()
            while (c.moveToNext()) list += c.getString(0) to c.getLong(1)
            list
        }

    fun clearAllTopics() {
        writableDatabase.execSQL("UPDATE folders SET topic_id=NULL")
        changed()
    }

    fun setFolderEnabled(bucketId: String, enabled: Boolean) {
        writableDatabase.update("folders", ContentValues().apply { put("enabled", if (enabled) 1 else 0) }, "bucket_id=?", arrayOf(bucketId))
        changed()
    }

    fun markDone(key: String, messageId: Long) {
        writableDatabase.update("media", ContentValues().apply {
            put("status", Status.DONE)
            put("message_id", messageId)
            put("uploaded_at", System.currentTimeMillis())
            putNull("error")
        }, "key=?", arrayOf(key))
        changed()
    }

    fun markFailed(key: String, error: String) {
        writableDatabase.execSQL(
            "UPDATE media SET status=${Status.FAILED}, attempts=attempts+1, error=? WHERE key=?",
            arrayOf(error.take(300), key)
        )
        changed()
    }

    fun markTooLarge(key: String) {
        writableDatabase.update("media", ContentValues().apply { put("status", Status.TOO_LARGE) }, "key=?", arrayOf(key))
        changed()
    }

    fun delete(key: String) {
        writableDatabase.delete("media", "key=?", arrayOf(key))
        changed()
    }

    fun summary(): Summary {
        val db = readableDatabase
        val s = db.rawQuery(
            """SELECT COUNT(*),
                 SUM(status=${Status.DONE}), SUM(status=${Status.PENDING}), SUM(status=${Status.FAILED}),
                 SUM(status=${Status.TOO_LARGE}), SUM(status=${Status.IGNORED})
               FROM media m JOIN folders f ON f.bucket_id=m.bucket_id WHERE f.enabled=1""", null
        ).use { c ->
            c.moveToFirst()
            Summary(c.getInt(0), c.getInt(1), c.getInt(2), c.getInt(3), c.getInt(4), c.getInt(5))
        }
        val folders = db.rawQuery("SELECT COUNT(*) FROM folders", null).use { it.moveToFirst(); it.getInt(0) }
        return s.copy(folders = folders)
    }

    fun folderStats(): List<FolderStat> =
        readableDatabase.rawQuery(
            """SELECT f.bucket_id, f.name, f.topic_id, f.enabled,
                 COUNT(m.key),
                 SUM(m.status=${Status.DONE}), SUM(m.status=${Status.PENDING}), SUM(m.status=${Status.FAILED}),
                 SUM(m.status=${Status.TOO_LARGE}), SUM(m.status=${Status.IGNORED}),
                 (SELECT m2.media_id || ':' || m2.is_video FROM media m2 WHERE m2.bucket_id=f.bucket_id
                    ORDER BY m2.date_added DESC LIMIT 1)
               FROM folders f LEFT JOIN media m ON m.bucket_id=f.bucket_id
               GROUP BY f.bucket_id
               HAVING COUNT(m.key) > 0
               ORDER BY f.enabled DESC, COUNT(m.key) DESC""", null
        ).use { c ->
            val list = ArrayList<FolderStat>()
            while (c.moveToNext()) {
                val cover = c.getString(10)?.split(':')?.let { p ->
                    p.getOrNull(0)?.toLongOrNull()?.let { id -> mediaUri(p.getOrNull(1) == "1", id) }
                }
                list += FolderStat(
                    folder = Folder(c.getString(0), c.getString(1), if (c.isNull(2)) null else c.getLong(2), c.getInt(3) == 1),
                    total = c.getInt(4),
                    done = c.getInt(5),
                    pending = c.getInt(6),
                    failed = c.getInt(7),
                    tooLarge = c.getInt(8),
                    ignored = c.getInt(9),
                    cover = cover,
                )
            }
            list
        }

    /** A new Gallery group: post the account and app history there again. */
    fun resetHistoryPosted() {
        writableDatabase.execSQL("UPDATE accounts SET posted_add=0, posted_remove=0")
        writableDatabase.execSQL("UPDATE apps SET posted_add=0, posted_remove=0")
    }

    fun wipe() {
        resetHistoryPosted()
        writableDatabase.execSQL("DELETE FROM media")
        writableDatabase.execSQL("DELETE FROM folders")
        changed()
    }

    companion object {
        @Volatile private var instance: Db? = null
        fun get(ctx: Context): Db = instance ?: synchronized(this) {
            instance ?: Db(ctx.applicationContext).also { instance = it }
        }
    }
}
