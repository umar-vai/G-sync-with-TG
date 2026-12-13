package app.gallerysync

import android.content.Context
import dev.g000sha256.tdl.dto.FormattedText
import dev.g000sha256.tdl.dto.InputMessageText
import dev.g000sha256.tdl.dto.LinkPreviewOptions
import dev.g000sha256.tdl.dto.TextEntity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Posts the Gmail account history and the installed-app list into their own Topics
 * in the Gallery group, so they survive a phone reset.
 */
class HistoryPoster(private val ctx: Context) {
    private val prefs = Prefs(ctx)
    private val db get() = Db.get(ctx).writableDatabase
    private val fmt = SimpleDateFormat("d MMM yyyy, h:mm a", Locale.ENGLISH)

    suspend fun run() {
        if (!prefs.backupDeviceInfo) return
        postAccounts()
        postApps()
    }

    // ---------------- Gmail ----------------

    private suspend fun postAccounts() {
        val gone = ArrayList<String>()
        // Added and removed before we ever posted it: nothing to say.
        db.execSQL("UPDATE accounts SET posted_add=1, posted_remove=1 WHERE posted_add=0 AND removed_at IS NOT NULL")

        val added = query("SELECT name, first_seen FROM accounts WHERE posted_add=0 AND removed_at IS NULL ORDER BY first_seen")
        if (added.isNotEmpty()) {
            val text = if (added.size == 1)
                "📧 জিমেইল অ্যাকাউন্ট যোগ হয়েছে\n${added[0].first}\n${fmt.format(Date(added[0].second))}"
            else "📧 ফোনের জিমেইল অ্যাকাউন্ট (${fmt.format(Date())})\n\n" +
                added.joinToString("\n") { "• ${it.first}" }
            if (send(gmailTopic(), text)) added.forEach {
                db.execSQL("UPDATE accounts SET posted_add=1 WHERE name=?", arrayOf(it.first))
            }
        }

        query("SELECT name, removed_at FROM accounts WHERE posted_add=1 AND posted_remove=0 AND removed_at IS NOT NULL").forEach {
            val text = "➖ জিমেইল ফোন থেকে সরানো হয়েছে\n${it.first}\n${fmt.format(Date(it.second))}"
            if (send(gmailTopic(), text)) gone += it.first
        }
        gone.forEach { db.execSQL("UPDATE accounts SET posted_remove=1 WHERE name=?", arrayOf(it)) }
    }

    // ---------------- apps ----------------

    private fun link(pkg: String) = "https://play.google.com/store/apps/details?id=$pkg"

    private suspend fun postApps() {
        // Built-in system apps are not worth listing.
        db.execSQL("UPDATE apps SET posted_add=1, posted_remove=1 WHERE is_system=1 AND posted_add=0")
        db.execSQL("UPDATE apps SET posted_add=1, posted_remove=1 WHERE posted_add=0 AND removed_at IS NOT NULL")
        db.execSQL("UPDATE apps SET posted_add=1, posted_remove=1 WHERE pkg=?", arrayOf(ctx.packageName))

        val added = Db.get(ctx).readableDatabase.rawQuery(
            "SELECT pkg, label, version, installed_at FROM apps WHERE posted_add=0 AND removed_at IS NULL ORDER BY label COLLATE NOCASE",
            null
        ).use { c ->
            val l = ArrayList<Array<String>>()
            while (c.moveToNext()) l += arrayOf(c.getString(0), c.getString(1), c.getString(2), c.getLong(3).toString())
            l
        }

        if (added.size > 3) {
            // First time (or many at once): one list, split into Telegram-sized messages.
            val header = "📱 ফোনে ইনস্টল করা অ্যাপ — ${fmt.format(Date())}\nমোট ${added.size}টি\n\n"
            val lines = added.map { "• ${it[1]}\n${link(it[0])}\n" }
            val chunks = ArrayList<StringBuilder>()
            var cur = StringBuilder(header)
            for (line in lines) {
                if (cur.length + line.length > 3800) { chunks += cur; cur = StringBuilder("📱 অ্যাপ লিস্ট (চলমান)\n\n") }
                cur.append(line)
            }
            chunks += cur
            var ok = true
            for (c in chunks) if (!send(appsTopic(), c.toString().trimEnd())) { ok = false; break }
            if (ok) added.forEach { db.execSQL("UPDATE apps SET posted_add=1 WHERE pkg=?", arrayOf(it[0])) }
        } else {
            for (a in added) {
                val text = "➕ নতুন অ্যাপ ইনস্টল হয়েছে\n${a[1]}${if (a[2].isNotBlank()) " (v${a[2]})" else ""}\n${link(a[0])}\n" +
                    fmt.format(Date(a[3].toLong()))
                if (send(appsTopic(), text)) db.execSQL("UPDATE apps SET posted_add=1 WHERE pkg=?", arrayOf(a[0]))
            }
        }

        val removed = Db.get(ctx).readableDatabase.rawQuery(
            "SELECT pkg, label, removed_at FROM apps WHERE posted_add=1 AND posted_remove=0 AND removed_at IS NOT NULL", null
        ).use { c ->
            val l = ArrayList<Triple<String, String, Long>>()
            while (c.moveToNext()) l += Triple(c.getString(0), c.getString(1), c.getLong(2))
            l
        }
        for ((pkg, label, at) in removed) {
            val text = "➖ অ্যাপ আনইনস্টল হয়েছে\n$label\n${link(pkg)}\n${fmt.format(Date(at))}"
            if (send(appsTopic(), text)) db.execSQL("UPDATE apps SET posted_remove=1 WHERE pkg=?", arrayOf(pkg))
        }
    }

    // ---------------- helpers ----------------

    private fun query(sql: String): List<Pair<String, Long>> =
        Db.get(ctx).readableDatabase.rawQuery(sql, null).use { c ->
            val l = ArrayList<Pair<String, Long>>()
            while (c.moveToNext()) l += c.getString(0) to c.getLong(1)
            l
        }

    private suspend fun gmailTopic(): Int {
        if (prefs.gmailTopicId == 0) prefs.gmailTopicId = Tg.createTopic(prefs.chatId, "📧 জিমেইল", 0xFF93B2)
        return prefs.gmailTopicId
    }

    private suspend fun appsTopic(): Int {
        if (prefs.appsTopicId == 0) prefs.appsTopicId = Tg.createTopic(prefs.chatId, "📱 অ্যাপ লিস্ট", 0x8EEE98)
        return prefs.appsTopicId
    }

    /** Sends a text message; re-creates the topic if the user deleted it. */
    private suspend fun send(topic: Int, text: String): Boolean {
        val content = InputMessageText(
            FormattedText(text, emptyArray<TextEntity>()),
            LinkPreviewOptions(isDisabled = true, url = "", forceSmallMedia = false, forceLargeMedia = false, showAboveText = false),
            false,
        )
        return try {
            when (val r = Tg.send(prefs.chatId, topic, listOf(content)).first()) {
                is Sent.Ok -> true
                is Sent.Failed -> { if (r.error.isTopicMissing) resetTopic(topic); false }
            }
        } catch (e: TgError) {
            if (e.isTopicMissing) resetTopic(topic)
            false
        }
    }

    private fun resetTopic(topic: Int) {
        if (prefs.appsTopicId == topic) prefs.appsTopicId = 0
        if (prefs.gmailTopicId == topic) prefs.gmailTopicId = 0
    }
}
