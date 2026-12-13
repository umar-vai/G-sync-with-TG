import Foundation
import TDLibFramework

// MARK: - Errors and results

struct TgError: Error, LocalizedError {
    let code: Int
    let message: String

    init(code: Int, message: String) { self.code = code; self.message = message }
    init(_ j: JSON?) { self.init(code: j?.int("code") ?? 0, message: j?.str("message") ?? "Unknown error") }

    var errorDescription: String? { message }
    private var m: String { message.uppercased() }

    var retryAfter: Int {
        if let r = m.range(of: #"(RETRY AFTER|FLOOD_WAIT_)\s*\d+"#, options: .regularExpression) {
            return Int(String(m[r].filter(\.isNumber))) ?? 0
        }
        return code == 429 ? 5 : 0
    }
    private func has(_ parts: String...) -> Bool { parts.contains { m.contains($0) } }
    var isNotForum: Bool { has("NOT A FORUM", "CHANNEL_FORUM_MISSING") }
    var isTopicMissing: Bool { has("TOPIC_ID_INVALID", "TOPIC_DELETED", "MESSAGE_THREAD_INVALID", "TOPIC_NOT_FOUND", "TOPIC_CLOSED") }
    var isMediaProblem: Bool {
        has("PHOTO_", "IMAGE_PROCESS", "MEDIA_INVALID", "INVALID PHOTO", "VIDEO_", "DIMENSIONS", "MEDIA_EMPTY")
    }
    var isTooLarge: Bool { has("FILE_PARTS_INVALID", "TOO BIG", "TOO LARGE", "FILE_TOO_BIG") }
    var isChatGone: Bool {
        isNotForum || has("CHAT NOT FOUND", "CHANNEL_PRIVATE", "CHANNEL_INVALID", "CHAT_WRITE_FORBIDDEN", "PEER_ID_INVALID",
                          "SUPERGROUPS ONLY", "HAVE NO WRITE ACCESS", "NOT ENOUGH RIGHTS", "CHAT_ADMIN_REQUIRED",
                          "NEED ADMINISTRATOR RIGHTS", "CHAT IS NOT A SUPERGROUP")
    }
    var isLoggedOut: Bool { code == 401 || has("UNAUTHORIZED", "AUTH_KEY", "SESSION_REVOKED") }
}

/// Result of one uploaded message.
enum Sent {
    case ok(Int64)
    case failed(TgError)
}

/// Where the login is.
enum Auth: Equatable {
    case loading
    case waitPhone
    case waitCode(phone: String, inTelegram: Bool, length: Int)
    case waitPassword(hint: String)
    case waitEmail
    case waitEmailCode(pattern: String)
    case problem(String)
    case ready
    case loggingOut
}

// MARK: - The JSON client

/// One TDLib instance. Requests carry an "@extra" number so each answer finds its caller.
final class TdClient {
    let id: Int32
    var onUpdate: ((JSON) -> Void)?
    private let lock = NSLock()
    private var waiters: [Int: CheckedContinuation<JSON, Error>] = [:]
    private var counter = 0

    init() {
        id = td_create_client_id()
        TdReceiver.shared.add(self)
    }

    func send(_ request: JSON) async throws -> JSON {
        try await withCheckedThrowingContinuation { (cont: CheckedContinuation<JSON, Error>) in
            lock.lock()
            counter += 1
            let extra = counter
            waiters[extra] = cont
            lock.unlock()
            var r = request
            r["@extra"] = extra
            guard let data = try? JSONSerialization.data(withJSONObject: r),
                  let text = String(data: data, encoding: .utf8) else {
                lock.lock(); waiters[extra] = nil; lock.unlock()
                cont.resume(throwing: TgError(code: 400, message: "Bad request"))
                return
            }
            td_send(id, text)
        }
    }

    fileprivate func receive(_ obj: JSON) {
        if let extra = (obj["@extra"] as? NSNumber)?.intValue {
            lock.lock()
            let w = waiters.removeValue(forKey: extra)
            lock.unlock()
            if let w {
                if obj.tdType == "error" { w.resume(throwing: TgError(obj)) } else { w.resume(returning: obj) }
                return
            }
        }
        onUpdate?(obj)
    }

    func failAll() {
        lock.lock()
        let all = waiters
        waiters = [:]
        lock.unlock()
        all.values.forEach { $0.resume(throwing: TgError(code: 401, message: "Closed")) }
    }
}

/// td_receive must be called from one thread only; it delivers answers for every client.
final class TdReceiver {
    static let shared = TdReceiver()
    private let lock = NSLock()
    private var clients: [Int32: TdClient] = [:]
    private var thread: Thread?

    func add(_ c: TdClient) {
        lock.lock()
        defer { lock.unlock() }
        clients[c.id] = c
        if thread == nil {
            _ = td_execute(#"{"@type":"setLogVerbosityLevel","new_verbosity_level":1}"#)
            let t = Thread { [weak self] in self?.loop() }
            t.name = "tdlib"
            t.qualityOfService = .userInitiated
            thread = t
            t.start()
        }
    }

    func remove(_ id: Int32) {
        lock.lock(); clients[id] = nil; lock.unlock()
    }

    private func loop() {
        while true {
            guard let p = td_receive(10.0) else { continue }
            let text = String(cString: p)
            guard let data = text.data(using: .utf8),
                  let obj = (try? JSONSerialization.jsonObject(with: data)) as? JSON else { continue }
            let cid = Int32(truncatingIfNeeded: obj.i64("@client_id"))
            lock.lock()
            let c = clients[cid]
            lock.unlock()
            c?.receive(obj)
        }
    }
}

/// Waits for "message sent" updates, which may arrive before anyone waits for them.
private final class SendSlots {
    private let lock = NSLock()
    private var results: [Int64: Sent] = [:]
    private var waiters: [Int64: CheckedContinuation<Sent, Never>] = [:]

    func complete(_ id: Int64, _ r: Sent) {
        lock.lock()
        if let w = waiters.removeValue(forKey: id) {
            lock.unlock()
            w.resume(returning: r)
        } else {
            results[id] = r
            lock.unlock()
        }
    }

    func wait(_ id: Int64) async -> Sent {
        await withCheckedContinuation { (c: CheckedContinuation<Sent, Never>) in
            lock.lock()
            if let r = results.removeValue(forKey: id) {
                lock.unlock()
                c.resume(returning: r)
            } else {
                waiters[id] = c
                lock.unlock()
            }
        }
    }

    func failAll(_ e: TgError) {
        lock.lock()
        let all = waiters
        waiters = [:]
        results = [:]
        lock.unlock()
        all.values.forEach { $0.resume(returning: .failed(e)) }
    }
}

// MARK: - Telegram

/// One TDLib client for the whole app (screens and background uploads share it).
/// The user logs in with their own account, so files up to 2 GB (4 GB with Premium) can be sent.
final class Tg: ObservableObject {
    static let shared = Tg()

    @Published private(set) var auth: Auth = .loading
    private let authBox = Locked<Auth>(.loading)
    /// The login state, readable from any thread.
    var authNow: Auth { authBox.get() }

    private(set) var isPremium = false
    private let lock = NSLock()
    private var current: TdClient?
    private var paramsSentFor: Int32 = -1
    private let slots = SendSlots()
    private let uploadListener = Locked<((String, Int64) -> Void)?>(nil)
    private let fileObservers = Locked<[Int: [UUID: (JSON) -> Void]]>([:])

    /// Upload progress listener: (local file path, uploaded bytes).
    var onUpload: ((String, Int64) -> Void)? {
        get { uploadListener.get() }
        set { uploadListener.set(newValue) }
    }

    /// Largest file Telegram accepts from this account.
    var maxFileSize: Int64 { isPremium ? 4000 * 1024 * 1024 : 2000 * 1024 * 1024 }

    private func setAuth(_ a: Auth) {
        authBox.set(a)
        onMain { if self.auth != a { self.auth = a } }
    }

    @discardableResult
    func client() -> TdClient {
        lock.lock()
        defer { lock.unlock() }
        if let c = current { return c }
        let c = TdClient()
        current = c
        setAuth(.loading)
        c.onUpdate = { [weak self, weak c] u in
            guard let self, let c else { return }
            self.handle(c, u)
        }
        // TDLib starts working after its first request; the answer is the login state.
        Task { if let s = try? await c.send(["@type": "getAuthorizationState"]) { self.onAuthState(c, s) } }
        return c
    }

    @discardableResult
    func call(_ type: String, _ params: JSON = [:]) async throws -> JSON {
        var r = params
        r["@type"] = type
        return try await client().send(r)
    }

    private func handle(_ c: TdClient, _ u: JSON) {
        switch u.tdType {
        case "updateAuthorizationState":
            if let s = u.obj("authorization_state") { onAuthState(c, s) }
        case "updateMessageSendSucceeded":
            slots.complete(u.i64("old_message_id"), .ok(u.obj("message")?.i64("id") ?? 0))
        case "updateMessageSendFailed":
            slots.complete(u.i64("old_message_id"), .failed(TgError(u.obj("error"))))
        case "updateFile":
            guard let f = u.obj("file") else { return }
            let path = f.obj("local")?.str("path") ?? ""
            if !path.isEmpty, let l = onUpload { l(path, f.obj("remote")?.i64("uploaded_size") ?? 0) }
            let id = f.int("id")
            let list = fileObservers.mutate { $0[id].map { Array($0.values) } ?? [] }
            list.forEach { $0(f) }
        default:
            break
        }
    }

    private func onAuthState(_ c: TdClient, _ s: JSON) {
        switch s.tdType {
        case "authorizationStateWaitTdlibParameters":
            Task { await sendParameters(c) }
        case "authorizationStateWaitPhoneNumber":
            setAuth(.waitPhone)
        case "authorizationStateWaitCode":
            let info = s.obj("code_info")
            let type = info?.obj("type")
            let inTg = type?.tdType == "authenticationCodeTypeTelegramMessage"
            setAuth(.waitCode(phone: info?.str("phone_number") ?? "", inTelegram: inTg, length: inTg ? (type?.int("length") ?? 5) : 5))
        case "authorizationStateWaitPassword":
            setAuth(.waitPassword(hint: s.str("password_hint")))
        case "authorizationStateWaitEmailAddress":
            setAuth(.waitEmail)
        case "authorizationStateWaitEmailCode":
            setAuth(.waitEmailCode(pattern: s.obj("code_info")?.str("email_address_pattern") ?? ""))
        case "authorizationStateWaitRegistration":
            setAuth(.problem("এই নম্বরে কোনো Telegram অ্যাকাউন্ট নেই। আগে Telegram অ্যাপে অ্যাকাউন্ট খুলুন।"))
        case "authorizationStateReady":
            setAuth(.ready)
            Task {
                if let me = try? await c.send(["@type": "getMe"]) {
                    self.isPremium = me.bool("is_premium")
                    Prefs.shared.accountName = [me.str("first_name"), me.str("last_name")].filter { !$0.isEmpty }.joined(separator: " ")
                    Prefs.shared.accountPhone = me.str("phone_number")
                }
            }
        case "authorizationStateLoggingOut", "authorizationStateClosing":
            setAuth(.loggingOut)
        case "authorizationStateClosed":
            lock.lock()
            if current === c { current = nil }
            lock.unlock()
            TdReceiver.shared.remove(c.id)
            c.failAll()
            slots.failAll(TgError(code: 401, message: "Closed"))
            client() // a fresh client, so the login screen works again
        default:
            setAuth(.problem("এই লগইন পদ্ধতি সমর্থিত নয়। অফিসিয়াল Telegram অ্যাপ দিয়ে আবার চেষ্টা করুন।"))
        }
    }

    private func sendParameters(_ c: TdClient) async {
        let first: Bool = lock.withLock {
            if paramsSentFor == c.id { return false }
            paramsSentFor = c.id
            return true
        }
        if !first { return }
        guard Build.apiId != 0, !Build.apiHash.isEmpty else {
            setAuth(.problem("Telegram API ID/Hash বসানো নেই। ios/Config/Secrets.xcconfig দেখুন।"))
            return
        }
        let fm = FileManager.default
        var db = fm.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("tdlib")
        let files = fm.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("tdfiles")
        try? fm.createDirectory(at: db, withIntermediateDirectories: true)
        try? fm.createDirectory(at: files, withIntermediateDirectories: true)
        var noBackup = URLResourceValues()
        noBackup.isExcludedFromBackup = true
        try? db.setResourceValues(noBackup)
        do {
            _ = try await c.send([
                "@type": "setTdlibParameters",
                "use_test_dc": false,
                "database_directory": db.path,
                "files_directory": files.path,
                "database_encryption_key": "",
                "use_file_database": true,
                "use_chat_info_database": true,
                // No message database: an upload cut short by iOS is not re-sent behind our back.
                "use_message_database": false,
                "use_secret_chats": false,
                "api_id": Build.apiId,
                "api_hash": Build.apiHash,
                "system_language_code": "en",
                "device_model": Build.deviceModel,
                "system_version": Build.systemVersion,
                "application_version": Build.version,
            ])
        } catch {
            setAuth(.problem("Telegram চালু করা যায়নি: \(error.localizedDescription)"))
        }
    }

    /// Waits until we know whether the user is logged in.
    func awaitReady(timeout: TimeInterval = 30) async -> Bool {
        client()
        let end = Date().addingTimeInterval(timeout)
        while Date() < end {
            switch authNow {
            case .loading, .loggingOut:
                try? await Task.sleep(nanoseconds: 200_000_000)
            default:
                return authNow == .ready
            }
        }
        return false
    }

    // MARK: login

    func submitPhone(_ phone: String) async throws {
        try await call("setAuthenticationPhoneNumber", ["phone_number": phone.filter { $0.isNumber || $0 == "+" }])
    }
    func submitCode(_ code: String) async throws {
        try await call("checkAuthenticationCode", ["code": code.trimmingCharacters(in: .whitespaces)])
    }
    func submitPassword(_ pw: String) async throws { try await call("checkAuthenticationPassword", ["password": pw]) }
    func submitEmail(_ email: String) async throws {
        try await call("setAuthenticationEmailAddress", ["email_address": email.trimmingCharacters(in: .whitespaces)])
    }
    func submitEmailCode(_ code: String) async throws {
        try await call("checkAuthenticationEmailCode", [
            "code": ["@type": "emailAddressAuthenticationCode", "code": code.trimmingCharacters(in: .whitespaces)] as JSON,
        ])
    }
    func resendCode() async throws { try await call("resendAuthenticationCode") }
    /// Back to entering the phone number.
    func restartLogin() async throws { try await call("logOut") }
    func logOut() async { _ = try? await call("logOut") }

    // MARK: the Gallery group

    /// Creates the private "Gallery" group with Topics, and puts it in the Archive.
    func createGallery() async throws -> (chatId: Int64, supergroupId: Int64) {
        // Asking for a supergroup directly sometimes gives a channel (no Topics). A basic group
        // upgraded to a supergroup is always a group.
        let basic = try await call("createNewBasicGroupChat", ["user_ids": [Int64](), "title": "Gallery", "message_auto_delete_time": 0])
        let basicId = basic.i64("chat_id") != 0 ? basic.i64("chat_id") : basic.i64("id")
        let up = try await withFloodWait { try await self.call("upgradeBasicGroupChatToSupergroupChat", ["chat_id": basicId]) }
        let chatId = up.i64("id")
        let sg = up.obj("type")?.i64("supergroup_id") ?? 0
        _ = try? await call("setChatDescription", ["chat_id": chatId, "description": "ফোনের গ্যালারির ব্যাকআপ (Gallery Sync)"])
        try? await ensureForum(chatId)
        _ = try? await call("addChatToList", ["chat_id": chatId, "chat_list": ["@type": "chatListArchive"] as JSON])
        return (chatId, sg)
    }

    /// Telegram sometimes creates the group without Topics; switch them on if so.
    func ensureForum(_ chatId: Int64) async throws {
        let chat = try await call("getChat", ["chat_id": chatId])
        guard let type = chat.obj("type"), type.tdType == "chatTypeSupergroup" else { return }
        let sg = try await call("getSupergroup", ["supergroup_id": type.i64("supergroup_id")])
        if sg.bool("is_forum") { return }
        _ = try await withFloodWait {
            try await self.call("toggleSupergroupIsForum", ["supergroup_id": type.i64("supergroup_id"), "is_forum": true])
        }
    }

    /// nil when [chatId] can hold the backup (a group we own or manage, Topics on), otherwise why not.
    func galleryProblem(_ chatId: Int64) async throws -> String? {
        if chatId == 0 { return "কোনো Gallery নেই" }
        if !(try await chatExists(chatId)) { return "Gallery খুঁজে পাওয়া যায়নি" }
        let chat = try await call("getChat", ["chat_id": chatId])
        guard let type = chat.obj("type"), type.tdType == "chatTypeSupergroup" else {
            return "এটা সাধারণ গ্রুপ, Topics চালু করা যায় না"
        }
        if type.bool("is_channel") { return "এটা চ্যানেল, চ্যানেলে Topics হয় না" }
        let sg = try await call("getSupergroup", ["supergroup_id": type.i64("supergroup_id")])
        let st = sg.obj("status")
        switch st?.tdType {
        case "chatMemberStatusCreator":
            if !(st?.bool("is_member") ?? false) { return "আপনি গ্রুপ থেকে বেরিয়ে গেছেন" }
        case "chatMemberStatusAdministrator":
            if !(st?.obj("rights")?.bool("can_manage_topics") ?? false) { return "Topics বানানোর অনুমতি নেই" }
        default:
            return "আপনি এই গ্রুপের অ্যাডমিন নন"
        }
        if !sg.bool("is_forum") {
            do {
                _ = try await withFloodWait {
                    try await self.call("toggleSupergroupIsForum", ["supergroup_id": type.i64("supergroup_id"), "is_forum": true])
                }
            } catch let e as TgError {
                return "Topics চালু করা যায়নি: \(e.message)"
            }
        }
        return nil
    }

    /// Makes sure prefs point at a usable Gallery, making a new one if needed.
    /// Returns true when a new group was made (callers must forget old topics).
    func prepareGallery() async throws -> Bool {
        let prefs = Prefs.shared
        guard try await galleryProblem(prefs.chatId) != nil else { return false }
        let made = try await createGallery()
        if let p = try await galleryProblem(made.chatId) { throw TgError(code: 400, message: "নতুন Gallery-তেও সমস্যা: \(p)") }
        prefs.chatId = made.chatId
        prefs.supergroupId = made.supergroupId
        return true
    }

    /// Makes sure TDLib knows the chat (after an app restart). Returns false if it is gone.
    func chatExists(_ chatId: Int64) async throws -> Bool {
        if (try? await call("getChat", ["chat_id": chatId])) != nil { return true }
        _ = try? await call("loadChats", ["chat_list": ["@type": "chatListArchive"] as JSON, "limit": 200])
        _ = try? await call("loadChats", ["chat_list": ["@type": "chatListMain"] as JSON, "limit": 200])
        do {
            _ = try await call("getChat", ["chat_id": chatId])
            return true
        } catch let e as TgError where e.code == 400 {
            return false
        }
    }

    func createTopic(chatId: Int64, name: String, color: Int) async throws -> Int {
        func create() async throws -> Int {
            try await withFloodWait {
                let r = try await self.call("createForumTopic", [
                    "chat_id": chatId,
                    "name": String(name.prefix(128)),
                    "is_name_implicit": false,
                    "icon": ["@type": "forumTopicIcon", "color": color, "custom_emoji_id": 0] as JSON,
                ])
                let id = r.int("forum_topic_id")
                return id != 0 ? id : r.int("message_thread_id")
            }
        }
        do {
            return try await create()
        } catch let e as TgError where e.isNotForum {
            try await ensureForum(chatId)
            return try await create()
        }
    }

    // MARK: sending

    /// Sends 1 to 10 items (as an album when more than one) into the topic and waits until every
    /// file is fully uploaded. One result per message, in order. If the task is cancelled, the
    /// unfinished messages are deleted.
    func send(chatId: Int64, topicId: Int, contents: [JSON]) async throws -> [Sent] {
        let topic: JSON = ["@type": "messageTopicForum", "forum_topic_id": topicId]
        let options: JSON = ["@type": "messageSendOptions", "disable_notification": true, "from_background": true]
        let messages: [JSON] = try await withFloodWait {
            if contents.count == 1 {
                return [try await self.call("sendMessage", [
                    "chat_id": chatId, "topic_id": topic, "options": options, "input_message_content": contents[0],
                ])]
            }
            return try await self.call("sendMessageAlbum", [
                "chat_id": chatId, "topic_id": topic, "options": options, "input_message_contents": contents,
            ]).arr("messages")
        }
        let ids = messages.map { $0.i64("id") }
        let results: [Sent] = await withTaskCancellationHandler {
            var out: [Sent] = []
            for m in messages {
                if let st = m.obj("sending_state"), st.tdType == "messageSendingStateFailed" {
                    out.append(.failed(TgError(st.obj("error"))))
                } else {
                    out.append(await slots.wait(m.i64("id")))
                }
            }
            return out
        } onCancel: {
            Task {
                _ = try? await self.call("deleteMessages", ["chat_id": chatId, "message_ids": ids, "revoke": true])
                ids.forEach { self.slots.complete($0, .failed(TgError(code: 0, message: "Cancelled"))) }
            }
        }
        try Task.checkCancellation()
        return results
    }

    func withFloodWait<T>(_ block: () async throws -> T) async throws -> T {
        var tries = 0
        while true {
            do {
                return try await block()
            } catch let e as TgError {
                let wait = e.retryAfter
                guard wait > 0, tries < 20 else { throw e }
                tries += 1
                SyncState.shared.update { $0.waitingSec = wait }
                try await Task.sleep(nanoseconds: UInt64(wait) * 1_000_000_000 + 500_000_000)
                SyncState.shared.update { $0.waitingSec = 0 }
            }
        }
    }

    // MARK: files

    /// Calls [f] with every update of file [id] until removed.
    func observeFile(_ id: Int, _ f: @escaping (JSON) -> Void) -> UUID {
        let token = UUID()
        fileObservers.mutate { $0[id, default: [:]][token] = f }
        return token
    }

    func removeObserver(_ id: Int, _ token: UUID) {
        fileObservers.mutate {
            $0[id]?[token] = nil
            if $0[id]?.isEmpty == true { $0[id] = nil }
        }
    }
}
