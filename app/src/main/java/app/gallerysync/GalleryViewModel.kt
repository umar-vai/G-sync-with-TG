package app.gallerysync

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** State of the Gallery tab: the photos stored in Telegram. */
class GalleryViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = Prefs(app)
    private val db = Db.get(app)

    /** Album = a phone folder (Telegram topic). null = everything. */
    var albums by mutableStateOf<List<Pair<String, Long>>>(emptyList())
        private set
    var album by mutableStateOf<Pair<String, Long>?>(null)
        private set

    val items = mutableStateListOf<CloudItem>()
    var loading by mutableStateOf(false)
        private set
    var reachedEnd by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    /** Index of the photo open in the full-screen viewer, or null. */
    var viewing by mutableStateOf<Int?>(null)

    var columns by mutableStateOf(4)

    private var next: Long = 0
    private var job: Job? = null
    private var started = false

    fun start() {
        albums = db.albums()
        if (!started) {
            started = true
            loadMore()
        }
    }

    fun selectAlbum(a: Pair<String, Long>?) {
        if (a == album) return
        album = a
        reload()
    }

    fun reload() {
        job?.cancel()
        items.clear()
        next = 0
        reachedEnd = false
        error = null
        loading = false
        viewing = null
        albums = db.albums()
        loadMore()
    }

    fun loadMore() {
        if (loading || reachedEnd) return
        val chatId = prefs.chatId
        if (chatId == 0L) {
            reachedEnd = true
            return
        }
        loading = true
        error = null
        val topic = album?.second?.toInt()
        job = viewModelScope.launch {
            try {
                if (!Tg.awaitReady()) throw TgError(401, "Telegram-এ লগইন নেই")
                Tg.chatExists(chatId)
                val (page, from) = withContext(Dispatchers.IO) { CloudGallery.page(chatId, topic, next) }
                val known = items.mapTo(HashSet()) { it.messageId }
                items.addAll(page.filter { known.add(it.messageId) })
                if (from == null) reachedEnd = true else next = from
            } catch (e: TgError) {
                error = "Telegram থেকে আনা যায়নি: ${e.message}"
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Telegram থেকে আনা যায়নি: ${e.message}"
            } finally {
                loading = false
            }
        }
    }

    override fun onCleared() {
        // Leaving the gallery: drop old downloads so Telegram's cache doesn't grow.
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO + NonCancellable).launch { CloudGallery.trimCache() }
    }
}
