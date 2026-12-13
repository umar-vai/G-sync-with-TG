package app.gallerysync

import android.content.Context
import android.os.Build
import dev.g000sha256.tdl.TdlClient
import dev.g000sha256.tdl.TdlResult
import dev.g000sha256.tdl.dto.AuthenticationCodeTypeTelegramMessage
import dev.g000sha256.tdl.dto.AuthorizationState
import dev.g000sha256.tdl.dto.AuthorizationStateClosed
import dev.g000sha256.tdl.dto.AuthorizationStateClosing
import dev.g000sha256.tdl.dto.AuthorizationStateLoggingOut
import dev.g000sha256.tdl.dto.AuthorizationStateReady
import dev.g000sha256.tdl.dto.AuthorizationStateWaitCode
import dev.g000sha256.tdl.dto.AuthorizationStateWaitEmailAddress
import dev.g000sha256.tdl.dto.AuthorizationStateWaitEmailCode
import dev.g000sha256.tdl.dto.AuthorizationStateWaitPassword
import dev.g000sha256.tdl.dto.AuthorizationStateWaitPhoneNumber
import dev.g000sha256.tdl.dto.AuthorizationStateWaitRegistration
import dev.g000sha256.tdl.dto.AuthorizationStateWaitTdlibParameters
import dev.g000sha256.tdl.dto.ChatListArchive
import dev.g000sha256.tdl.dto.ChatListMain
import dev.g000sha256.tdl.dto.ChatMemberStatusAdministrator
import dev.g000sha256.tdl.dto.ChatMemberStatusCreator
import dev.g000sha256.tdl.dto.ChatTypeSupergroup
import dev.g000sha256.tdl.dto.EmailAddressAuthenticationCode
import dev.g000sha256.tdl.dto.ForumTopicIcon
import dev.g000sha256.tdl.dto.InputMessageContent
import dev.g000sha256.tdl.dto.Message
import dev.g000sha256.tdl.dto.MessageSendOptions
import dev.g000sha256.tdl.dto.MessageSendingStateFailed
import dev.g000sha256.tdl.dto.MessageTopicForum
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** Where the login is. */
sealed interface Auth {
    data object Loading : Auth
    data object WaitPhone : Auth
    data class WaitCode(val phone: String, val inTelegram: Boolean, val length: Int) : Auth
    data class WaitPassword(val hint: String) : Auth
    data object WaitEmail : Auth
    data class WaitEmailCode(val pattern: String) : Auth
    data class Problem(val message: String) : Auth
    data object Ready : Auth
    data object LoggingOut : Auth
}

class TgError(val code: Int, override val message: String) : Exception(message) {
    private val m get() = message.uppercase(Locale.ROOT)
    val retryAfter: Int
        get() = Regex("(?:RETRY AFTER|FLOOD_WAIT_)\\s*(\\d+)").find(m)?.groupValues?.get(1)?.toIntOrNull()
            ?: if (code == 429) 5 else 0
    val isNotForum get() = "NOT A FORUM" in m || "CHANNEL_FORUM_MISSING" in m
    val isTopicMissing get() = "TOPIC_ID_INVALID" in m || "TOPIC_DELETED" in m || "MESSAGE_THREAD_INVALID" in m ||
        "TOPIC_NOT_FOUND" in m || "TOPIC_CLOSED" in m
    val isMediaProblem get() = "PHOTO_" in m || "IMAGE_PROCESS" in m || "MEDIA_INVALID" in m ||
        "INVALID PHOTO" in m || "VIDEO_" in m || "DIMENSIONS" in m || "MEDIA_EMPTY" in m
    val isTooLarge get() = "FILE_PARTS_INVALID" in m || "TOO BIG" in m || "TOO LARGE" in m || "FILE_TOO_BIG" in m
    val isChatGone get() = "CHAT NOT FOUND" in m || "CHANNEL_PRIVATE" in m || "CHANNEL_INVALID" in m ||
        "CHAT_WRITE_FORBIDDEN" in m || "PEER_ID_INVALID" in m || "SUPERGROUPS ONLY" in m || isNotForum ||
        "HAVE NO WRITE ACCESS" in m || "NOT ENOUGH RIGHTS" in m || "CHAT_ADMIN_REQUIRED" in m ||
        "NEED ADMINISTRATOR RIGHTS" in m || "CHAT IS NOT A SUPERGROUP" in m
    val isLoggedOut get() = code == 401 || "UNAUTHORIZED" in m || "AUTH_KEY" in m || "SESSION_REVOKED" in m
}

fun <T> TdlResult<T>.orThrow(): T = when (this) {
    is TdlResult.Success -> result
    is TdlResult.Failure -> throw TgError(code, message)
}

/** Result of one uploaded item. */
sealed interface Sent {
    data class Ok(val messageId: Long) : Sent
    data class Failed(val error: TgError) : Sent
}

/**
 * One TDLib client for the whole app (screens and background uploads share it).
 * The user logs in with their own Telegram account, so files up to 2 GB (4 GB with Premium) can be sent.
 */
object Tg {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var appCtx: Context
    @Volatile private var current: TdlClient? = null
    @Volatile private var paramsSentFor: TdlClient? = null

    private val _auth = MutableStateFlow<Auth>(Auth.Loading)
    val auth: StateFlow<Auth> = _auth

    @Volatile var isPremium = false
        private set

    private val pending = ConcurrentHashMap<Long, CompletableDeferred<Sent>>()

    /** Upload progress listener: (local file path, uploaded bytes). */
    @Volatile var onUpload: ((String, Long) -> Unit)? = null

    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
    }

    @Synchronized
    fun client(): TdlClient {
        current?.let { return it }
        val c = TdlClient.create()
        current = c
        _auth.value = Auth.Loading
        attach(c)
        return c
    }

    private fun attach(c: TdlClient) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            c.authorizationStateUpdates.collect { onAuthState(c, it.authorizationState) }
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            c.messageSendSucceededUpdates.collect { u -> slot(u.oldMessageId).complete(Sent.Ok(u.message.id)) }
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            c.messageSendFailedUpdates.collect { u ->
                slot(u.oldMessageId).complete(Sent.Failed(TgError(u.error.code, u.error.message)))
            }
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            c.fileUpdates.collect { u ->
                val path = u.file.local.path
                if (path.isNotEmpty()) onUpload?.invoke(path, u.file.remote.uploadedSize)
            }
        }
        scope.launch {
            c.setLogVerbosityLevel(1)
            // Updates sent before we subscribed are not replayed, so ask for the state directly too.
            (c.getAuthorizationState() as? TdlResult.Success)?.result?.let { onAuthState(c, it) }
        }
    }

    private fun slot(id: Long) = pending.getOrPut(id) { CompletableDeferred() }

    private suspend fun onAuthState(c: TdlClient, s: AuthorizationState) {
        when (s) {
            is AuthorizationStateWaitTdlibParameters -> sendParameters(c)
            is AuthorizationStateWaitPhoneNumber -> _auth.value = Auth.WaitPhone
            is AuthorizationStateWaitCode -> _auth.value = Auth.WaitCode(
                s.codeInfo.phoneNumber,
                s.codeInfo.type is AuthenticationCodeTypeTelegramMessage,
                (s.codeInfo.type as? AuthenticationCodeTypeTelegramMessage)?.length ?: 5,
            )
            is AuthorizationStateWaitPassword -> _auth.value = Auth.WaitPassword(s.passwordHint)
            is AuthorizationStateWaitEmailAddress -> _auth.value = Auth.WaitEmail
            is AuthorizationStateWaitEmailCode -> _auth.value = Auth.WaitEmailCode(s.codeInfo.emailAddressPattern)
            is AuthorizationStateWaitRegistration ->
                _auth.value = Auth.Problem("এই নম্বরে কোনো Telegram অ্যাকাউন্ট নেই। আগে Telegram অ্যাপে অ্যাকাউন্ট খুলুন।")
            is AuthorizationStateReady -> {
                _auth.value = Auth.Ready
                (c.getMe() as? TdlResult.Success)?.result?.let { me ->
                    isPremium = me.isPremium
                    Prefs(appCtx).accountName = listOf(me.firstName, me.lastName).filter { it.isNotBlank() }.joinToString(" ")
                    Prefs(appCtx).accountPhone = me.phoneNumber
                }
            }
            is AuthorizationStateLoggingOut, is AuthorizationStateClosing -> _auth.value = Auth.LoggingOut
            is AuthorizationStateClosed -> {
                synchronized(this) { if (current === c) current = null }
                pending.values.forEach { it.complete(Sent.Failed(TgError(401, "Closed"))) }
                pending.clear()
                // Start a fresh client so the login screen works again.
                client()
            }
            else -> _auth.value = Auth.Problem("এই লগইন পদ্ধতি সমর্থিত নয়। অফিসিয়াল Telegram অ্যাপ দিয়ে আবার চেষ্টা করুন।")
        }
    }

    private suspend fun sendParameters(c: TdlClient) {
        if (paramsSentFor === c) return
        paramsSentFor = c
        val prefs = Prefs(appCtx)
        val dir = File(appCtx.filesDir, "tdlib").apply { mkdirs() }
        val r = c.setTdlibParameters(
            useTestDc = false,
            databaseDirectory = dir.absolutePath,
            filesDirectory = File(appCtx.cacheDir, "tdfiles").absolutePath,
            databaseEncryptionKey = ByteArray(0),
            useFileDatabase = true,
            useChatInfoDatabase = true,
            // No message database: an upload interrupted by Android is not re-sent behind our back.
            useMessageDatabase = false,
            useSecretChats = false,
            apiId = prefs.apiId,
            apiHash = prefs.apiHash,
            systemLanguageCode = "en",
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}",
            systemVersion = "Android ${Build.VERSION.RELEASE}",
            applicationVersion = BuildConfig.VERSION_NAME,
        )
        if (r is TdlResult.Failure) _auth.value = Auth.Problem("Telegram চালু করা যায়নি: ${r.message}")
    }

    /** Waits until we know whether the user is logged in. */
    suspend fun awaitReady(timeoutMs: Long = 30_000): Boolean {
        client()
        val s = withTimeoutOrNull(timeoutMs) {
            auth.first { it !is Auth.Loading && it !is Auth.LoggingOut }
        }
        return s is Auth.Ready
    }

    // ---------- login ----------

    suspend fun submitPhone(phone: String) =
        client().setAuthenticationPhoneNumber(phone.filter { it.isDigit() || it == '+' }, null).orThrow()

    suspend fun submitCode(code: String) = client().checkAuthenticationCode(code.trim()).orThrow()
    suspend fun submitPassword(pw: String) = client().checkAuthenticationPassword(pw).orThrow()
    suspend fun submitEmail(email: String) = client().setAuthenticationEmailAddress(email.trim()).orThrow()
    suspend fun submitEmailCode(code: String) =
        client().checkAuthenticationEmailCode(EmailAddressAuthenticationCode(code.trim())).orThrow()

    suspend fun resendCode() = client().resendAuthenticationCode(null).orThrow()

    /** Go back to entering the phone number. */
    suspend fun restartLogin() {
        val c = current ?: return
        c.logOut()
    }

    suspend fun logOut() {
        current?.logOut()
    }

    // ---------- chat ----------

    /** Creates the private "Gallery" group with Topics, and puts it in the Archive. */
    suspend fun createGallery(): Pair<Long, Long> {
        val c = client()
        // createNewSupergroupChat sometimes gives back a channel (no Topics possible) and that channel
        // could not always be deleted, leaving an empty "Gallery" channel behind. So never ask for a
        // supergroup directly: make a basic group and upgrade it, which always yields a group.
        val basic = c.createNewBasicGroupChat(
            userIds = LongArray(0),
            title = "Gallery",
            messageAutoDeleteTime = 0,
        ).orThrow()
        val up = withFloodWait { c.upgradeBasicGroupChatToSupergroupChat(basic.chatId).orThrow() }
        val chatId = up.id
        val sg = (up.type as? ChatTypeSupergroup)?.supergroupId ?: 0L
        runCatching { c.setChatDescription(chatId, "ফোনের গ্যালারির ব্যাকআপ (Gallery Sync)") }
        runCatching { ensureForum(chatId) } // createTopic retries this too
        c.addChatToList(chatId, ChatListArchive())
        return chatId to sg
    }

    /** Telegram sometimes creates the group without Topics; switch them on if so. */
    suspend fun ensureForum(chatId: Long) {
        val c = client()
        val chat = c.getChat(chatId).orThrow()
        val sgId = (chat.type as? ChatTypeSupergroup)?.supergroupId ?: return
        val sg = c.getSupergroup(sgId).orThrow()
        if (sg.isForum) return
        withFloodWait { c.toggleSupergroupIsForum(sgId, true, false, false).orThrow() }
    }

    /**
     * Checks that [chatId] can hold the backup: a group (not a channel) that we own or manage, with Topics on.
     * Turns Topics on when they are off. Returns null when it is usable, otherwise the reason it is not.
     */
    suspend fun galleryProblem(chatId: Long): String? {
        if (chatId == 0L) return "কোনো Gallery নেই"
        if (!chatExists(chatId)) return "Gallery খুঁজে পাওয়া যায়নি"
        val c = client()
        val chat = c.getChat(chatId).orThrow()
        val type = chat.type as? ChatTypeSupergroup ?: return "এটা সাধারণ গ্রুপ, Topics চালু করা যায় না"
        if (type.isChannel) return "এটা চ্যানেল, চ্যানেলে Topics হয় না"
        val sg = c.getSupergroup(type.supergroupId).orThrow()
        when (val st = sg.status) {
            is ChatMemberStatusCreator -> if (!st.isMember) return "আপনি গ্রুপ থেকে বেরিয়ে গেছেন"
            is ChatMemberStatusAdministrator -> if (!st.rights.canManageTopics) return "Topics বানানোর অনুমতি নেই"
            else -> return "আপনি এই গ্রুপের অ্যাডমিন নন"
        }
        if (!sg.isForum) {
            val r = withFloodWait { c.toggleSupergroupIsForum(type.supergroupId, true, false, false) }
            if (r is TdlResult.Failure) return "Topics চালু করা যায়নি: ${r.message}"
        }
        return null
    }

    /**
     * Makes sure prefs point at a usable Gallery, making a new one if needed.
     * Returns true when a new group was made (callers must forget old topics).
     */
    suspend fun prepareGallery(prefs: Prefs): Boolean {
        val problem = galleryProblem(prefs.chatId) ?: return false
        android.util.Log.w("GallerySync", "Gallery unusable ($problem), making a new one")
        val (chatId, sg) = createGallery()
        galleryProblem(chatId)?.let { throw TgError(400, "নতুন Gallery-তেও সমস্যা: $it") }
        prefs.chatId = chatId
        prefs.supergroupId = sg
        prefs.appsTopicId = 0
        prefs.gmailTopicId = 0
        return true
    }

    /** Makes sure TDLib knows the chat (after an app restart). Returns false if it is gone. */
    suspend fun chatExists(chatId: Long): Boolean {
        val c = client()
        if (c.getChat(chatId) is TdlResult.Success) return true
        c.loadChats(ChatListArchive(), 200)
        c.loadChats(ChatListMain(), 200)
        return when (val r = c.getChat(chatId)) {
            is TdlResult.Success -> true
            is TdlResult.Failure -> if (r.code == 400) false else throw TgError(r.code, r.message)
        }
    }

    suspend fun createTopic(chatId: Long, name: String, color: Int): Int {
        suspend fun create() = withFloodWait {
            client().createForumTopic(chatId, name.take(128), false, ForumTopicIcon(color, 0)).orThrow().forumTopicId
        }
        return try {
            create()
        } catch (e: TgError) {
            if (!e.isNotForum) throw e
            ensureForum(chatId)
            create()
        }
    }

    // ---------- sending ----------

    private val sendOptions = MessageSendOptions(
        suggestedPostInfo = null,
        disableNotification = true,
        fromBackground = true,
        protectContent = false,
        allowPaidBroadcast = false,
        paidMessageStarCount = 0,
        updateOrderOfInstalledStickerSets = false,
        schedulingState = null,
        effectId = 0,
        sendingId = 0,
        onlyPreview = false,
    )

    /**
     * Sends 1 to 10 items (as an album when more than one) into the topic and waits until
     * every file is fully uploaded. Returns one result per item, in order.
     * If the upload is interrupted, the unfinished messages are cancelled.
     */
    suspend fun send(chatId: Long, topicId: Int, contents: List<InputMessageContent>): List<Sent> {
        val c = client()
        val topic = MessageTopicForum(topicId)
        val messages: List<Message> = withFloodWait {
            if (contents.size == 1) listOf(c.sendMessage(chatId, topic, null, sendOptions, null, contents[0]).orThrow())
            else c.sendMessageAlbum(chatId, topic, null, sendOptions, contents.toTypedArray()).orThrow().messages.filterNotNull()
        }
        val ids = messages.map { it.id }
        try {
            return messages.map { m ->
                val failed = m.sendingState as? MessageSendingStateFailed
                val r = if (failed != null) Sent.Failed(TgError(failed.error.code, failed.error.message)) else slot(m.id).await()
                pending.remove(m.id)
                r
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                c.deleteMessages(chatId, ids.toLongArray(), true)
                ids.forEach { pending.remove(it) }
            }
            throw e
        }
    }

    private suspend fun <T> withFloodWait(block: suspend () -> T): T {
        var tries = 0
        while (true) {
            try {
                return block()
            } catch (e: TgError) {
                val wait = e.retryAfter
                if (wait > 0 && tries++ < 20) {
                    SyncState.update { it.copy(waitingSec = wait) }
                    delay(wait * 1000L + 500)
                    SyncState.update { it.copy(waitingSec = 0) }
                } else throw e
            }
        }
    }

    /** Largest file Telegram accepts from this account. */
    val maxFileSize: Long get() = if (isPremium) 4000L * 1024 * 1024 else 2000L * 1024 * 1024
}
