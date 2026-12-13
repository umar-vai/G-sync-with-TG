import Combine
import Foundation

/// Live state of the running sync, shown on the home screen.
struct LiveState: Equatable {
    var running = false
    var phase = ""
    var folderName: String?
    var fileName: String?
    var progress: Double = 0
    var sentThisRun = 0
    var waitingSec = 0
}

final class SyncState: ObservableObject {
    static let shared = SyncState()
    @Published private(set) var state = LiveState()
    private let box = Locked(LiveState())

    var current: LiveState { box.get() }

    func update(_ f: (inout LiveState) -> Void) {
        let v = box.mutate { s -> LiveState in f(&s); return s }
        onMain { if self.state != v { self.state = v } }
    }
}

struct FatalSyncError: Error { let message: String }

/// Progress for the system's background-task banner.
struct SyncProgress {
    let title: String
    let subtitle: String
    let done: Int
    let total: Int
    /// Of the file(s) uploading right now.
    let fraction: Double
}

/// Scans the photo library and uploads everything pending. Progress is saved after every file.
///
/// Speed: while one batch uploads, the next batch is already being copied out of Photos
/// (and downloaded from iCloud when needed), so the network never waits for the disk.
final class SyncEngine {
    enum Outcome {
        case done, busy, notReady
        case fatal(String)
    }

    private static let flag = Locked(false)
    static var isBusy: Bool { flag.get() }

    static let loggedOut = "Telegram থেকে লগ আউট হয়ে গেছে। অ্যাপ খুলে আবার লগইন করুন।"
    private static let albumBytes: Int64 = 200 * 1024 * 1024
    private static let topicColors = [0x6FB9F0, 0xFFD67E, 0xCB86DB, 0x8EEE98, 0xFF93B2, 0xFB6F5F]

    private let prefs = Prefs.shared
    private let db = Db.shared
    private let onProgress: ((SyncProgress) -> Void)?
    private var totalAtStart = 0
    private let lastReport = Locked(Date.distantPast)

    init(onProgress: ((SyncProgress) -> Void)? = nil) {
        self.onProgress = onProgress
    }

    func run() async -> Outcome {
        guard prefs.isConfigured, !prefs.paused else { return .notReady }
        guard Permissions.hasAny else { return .notReady }
        guard Conditions.allowed else { return .notReady }
        let acquired = Self.flag.mutate { busy -> Bool in
            if busy { return false }
            busy = true
            return true
        }
        guard acquired else { return .busy }
        SyncState.shared.update { $0 = LiveState(running: true, phase: "Telegram-এ সংযোগ হচ্ছে…") }
        AssetExporter.clean()
        defer {
            Tg.shared.onUpload = nil
            AssetExporter.clean()
            SyncState.shared.update {
                $0.running = false; $0.phase = ""; $0.fileName = nil; $0.folderName = nil; $0.progress = 0; $0.waitingSec = 0
            }
            Self.flag.set(false)
        }

        do {
            guard await Tg.shared.awaitReady() else {
                if Tg.shared.authNow == .loading { return .notReady } // TDLib still starting: try later
                throw FatalSyncError(message: Self.loggedOut)
            }
            try await ensureChat()
            db.resetRetryableFailures()
            var rounds = 0
            outer: while true {
                SyncState.shared.update { $0.phase = "নতুন ছবি খোঁজা হচ্ছে…" }
                MediaScanner.scanIntoDb()
                totalAtStart = db.pendingCount(includeVideos: prefs.includeVideos) + SyncState.shared.current.sentThisRun
                var any = false
                var current = await prepareNext(excluding: [])
                while let batch = current {
                    if Task.isCancelled || prefs.paused || !Conditions.allowed {
                        batch.items.forEach { $0.discard() }
                        break outer
                    }
                    any = true
                    // Copy the next batch out of Photos while this one uploads.
                    let next = Task { await self.prepareNext(excluding: batch.keys) }
                    do {
                        try await send(batch)
                    } catch {
                        next.cancel()
                        (await next.value)?.items.forEach { $0.discard() }
                        throw error
                    }
                    current = await next.value
                }
                rounds += 1
                // Rescan: photos taken while we were uploading get picked up too.
                if !any || rounds > 20 { break }
            }
            try Task.checkCancellation()
            prefs.lastSyncAt = Date().timeIntervalSince1970
            prefs.lastError = ""
            await CloudGallery.trimCache() // keep Telegram's own file cache from growing
            return .done
        } catch let e as FatalSyncError {
            prefs.lastError = e.message
            Notifier.alert(title: "ব্যাকআপ থেমে গেছে", body: e.message)
            return .fatal(e.message)
        } catch {
            return .done // cancelled by iOS or offline: the next run continues where this one stopped
        }
    }

    // MARK: preparing

    private final class Batch {
        let folder: Folder
        let keys: [String]
        let items: [PreparedItem]
        init(folder: Folder, keys: [String], items: [PreparedItem]) {
            self.folder = folder; self.keys = keys; self.items = items
        }
    }

    private func prepareNext(excluding: [String]) async -> Batch? {
        let batch = db.nextBatch(limit: 10, newSinceSec: prefs.setupAtSec, includeVideos: prefs.includeVideos, excluding: excluding)
        guard let first = batch.first, let folder = db.folder(first.bucketId) else { return nil }
        let mode = ExportMode(original: prefs.originalQuality, keepLive: prefs.keepLivePhotos)
        let max = Tg.shared.maxFileSize
        var ready: [PreparedItem] = []
        var keys: [String] = []
        for item in batch {
            if Task.isCancelled { break }
            keys.append(item.key)
            switch await AssetExporter.prepare(item, mode: mode, maxSize: max) {
            case .ready(let p): ready.append(p)
            case .missing: db.delete(item.key) // deleted from the phone before it was uploaded
            case .tooLarge: db.markTooLarge(item.key)
            case .failed(let msg): db.markFailed(item.key, msg)
            }
        }
        return Batch(folder: folder, keys: keys, items: ready)
    }

    // MARK: sending

    private func send(_ batch: Batch) async throws {
        // An album holds photos+videos together, or only files. A Live Photo is two files.
        var groups: [[PreparedItem]] = []
        let media = batch.items.filter { $0.kind == .photo || $0.kind == .video }
        let docs = batch.items.filter { $0.kind == .document || $0.kind == .live }
        for list in [media, docs] {
            var cur: [PreparedItem] = []
            var count = 0
            var bytes: Int64 = 0
            for p in list {
                let n = p.kind == .live ? 2 : 1
                if !cur.isEmpty && (bytes + p.uploadBytes > Self.albumBytes || count + n > 10) {
                    groups.append(cur); cur = []; count = 0; bytes = 0
                }
                cur.append(p); count += n; bytes += p.uploadBytes
            }
            if !cur.isEmpty { groups.append(cur) }
        }
        for g in groups {
            try Task.checkCancellation()
            try await sendGroup(batch.folder, g)
        }
    }

    private static func fileKey(_ path: String) -> String {
        let u = URL(fileURLWithPath: path)
        return u.deletingLastPathComponent().lastPathComponent + "/" + u.lastPathComponent
    }

    private func sendGroup(_ folder: Folder, _ parts: [PreparedItem]) async throws {
        defer { parts.forEach { $0.discard() } }
        let label = parts.count == 1 ? parts[0].name : "\(parts.count)টি ফাইল একসাথে"
        let total = max(1, parts.reduce(Int64(0)) { $0 + $1.uploadBytes })
        let watched = Set(parts.flatMap { $0.uploadFiles }.map { Self.fileKey($0.url.path) })
        let uploaded = Locked([String: Int64]())
        Tg.shared.onUpload = { [weak self] path, n in
            let k = SyncEngine.fileKey(path)
            guard watched.contains(k) else { return }
            let sum = uploaded.mutate { m -> Int64 in m[k] = n; return m.values.reduce(0, +) }
            self?.report(folder.name, label, min(1, Double(sum) / Double(total)))
        }
        report(folder.name, label, 0, force: true)

        var topic: Int
        if let t = folder.topicId { topic = Int(t) } else { topic = try await createTopic(folder) }
        let contents = parts.flatMap { self.contents($0) }
        var results: [Sent]?
        attempts: for _ in 0..<3 {
            do {
                results = try await Tg.shared.send(chatId: prefs.chatId, topicId: topic, contents: contents)
                break
            } catch let e as TgError {
                if e.isTopicMissing {
                    db.setTopic(folder.bucketId, nil)
                    topic = try await createTopic(folder)
                } else if e.isLoggedOut {
                    throw FatalSyncError(message: Self.loggedOut)
                } else if e.isChatGone {
                    try await ensureChat()
                    topic = try await createTopic(db.folder(folder.bucketId) ?? folder)
                } else if e.isMediaProblem && parts.count > 1 {
                    break attempts // try them one by one below
                } else {
                    for p in parts { try await onFailed(folder, p, e) }
                    return
                }
            }
        }
        guard let results else {
            if parts.count == 1 {
                db.markFailed(parts[0].item.key, "পাঠানো যায়নি")
            } else {
                for p in parts { try await sendGroup(folder, [p]) }
            }
            return
        }

        var i = 0
        var topicGone = false
        for p in parts {
            let n = p.kind == .live ? 2 : 1
            let mine = Array(results[min(i, results.count)..<min(i + n, results.count)])
            i += n
            let firstError: TgError? = mine.compactMap { r -> TgError? in
                if case .failed(let e) = r { return e }
                return nil
            }.first
            if let e = firstError {
                if e.isTopicMissing { topicGone = true }
                try await onFailed(folder, p, e)
            } else if case .ok(let id)? = mine.first {
                db.markDone(p.item.key, messageId: id)
                SyncState.shared.update { $0.sentThisRun += 1 }
            } else {
                db.markFailed(p.item.key, "Telegram উত্তর দেয়নি")
            }
        }
        if topicGone { db.setTopic(folder.bucketId, nil) }
    }

    private func onFailed(_ folder: Folder, _ p: PreparedItem, _ e: TgError) async throws {
        if e.isLoggedOut { throw FatalSyncError(message: Self.loggedOut) }
        if e.isTooLarge { db.markTooLarge(p.item.key); return }
        if e.isMediaProblem && (p.kind == .photo || p.kind == .video) {
            // Telegram couldn't use it as a photo/video: send the original file instead.
            var doc = p
            doc.kind = .document
            do {
                let topic: Int
                if let t = db.folder(folder.bucketId)?.topicId { topic = Int(t) } else { topic = try await createTopic(folder) }
                let r = try await Tg.shared.send(chatId: prefs.chatId, topicId: topic, contents: contents(doc))
                switch r.first {
                case .ok(let id)?: db.markDone(p.item.key, messageId: id)
                case .failed(let e2)?: db.markFailed(p.item.key, e2.message)
                case nil: db.markFailed(p.item.key, e.message)
                }
            } catch let e2 as TgError {
                db.markFailed(p.item.key, e2.message)
            }
            return
        }
        if e.retryAfter > 0 { try await Task.sleep(nanoseconds: UInt64(e.retryAfter) * 1_000_000_000) }
        db.markFailed(p.item.key, e.message)
    }

    // MARK: chat and topics

    /// If the Gallery group was deleted, make a new one.
    private func ensureChat() async throws {
        SyncState.shared.update { $0.phase = "Gallery দেখা হচ্ছে…" }
        do {
            if try await Tg.shared.prepareGallery() { db.clearAllTopics() }
        } catch let e as TgError {
            if e.isLoggedOut { throw FatalSyncError(message: Self.loggedOut) }
            if e.retryAfter > 0 || e.code >= 500 || e.code == 0 { return } // temporary; sending will tell us more
            throw FatalSyncError(message: "Gallery ঠিক করা যায়নি: \(e.message)")
        }
    }

    private func createTopic(_ folder: Folder, retried: Bool = false) async throws -> Int {
        do {
            var h = 5381
            for b in folder.name.utf8 { h = (h &* 33) &+ Int(b) }
            let color = Self.topicColors[(h & 0x7fffffff) % Self.topicColors.count]
            let id = try await Tg.shared.createTopic(chatId: prefs.chatId, name: folder.name.isEmpty ? "Other" : folder.name, color: color)
            db.setTopic(folder.bucketId, Int64(id))
            return id
        } catch let e as TgError {
            if e.isLoggedOut { throw FatalSyncError(message: Self.loggedOut) }
            if e.isChatGone && !retried {
                // The group itself is unusable (deleted, a channel, Topics off…): fix it and try once more.
                try await ensureChat()
                return try await createTopic(folder, retried: true)
            }
            throw FatalSyncError(message: "\"\(folder.name)\" ফোল্ডারের সেকশন বানানো যায়নি: \(e.message)")
        }
    }

    // MARK: message contents

    private func local(_ url: URL) -> JSON { ["@type": "inputFileLocal", "path": url.path] }

    private func caption(_ name: String, _ date: Date, extra: String? = nil) -> JSON? {
        guard prefs.addCaption else { return nil }
        var text = name + "\n" + Dates.caption.string(from: date)
        if let extra { text += "\n" + extra }
        return ["@type": "formattedText", "text": text, "entities": [JSON]()]
    }

    private func document(_ url: URL, _ caption: JSON?) -> JSON {
        var j: JSON = ["@type": "inputMessageDocument", "document": local(url), "disable_content_type_detection": true]
        if let caption { j["caption"] = caption }
        return j
    }

    private func contents(_ p: PreparedItem) -> [JSON] {
        switch p.kind {
        case .photo:
            var j: JSON = [
                "@type": "inputMessagePhoto",
                "photo": local((p.jpeg ?? p.original).url),
                "added_sticker_file_ids": [Int](),
                "width": p.width,
                "height": p.height,
            ]
            if let c = caption(p.name, p.date) { j["caption"] = c }
            return [j]
        case .video:
            var j: JSON = [
                "@type": "inputMessageVideo",
                "video": local(p.original.url),
                "added_sticker_file_ids": [Int](),
                "duration": p.durationSec,
                "width": p.width,
                "height": p.height,
                "supports_streaming": true,
            ]
            if let t = p.thumb {
                j["thumbnail"] = ["@type": "inputThumbnail", "thumbnail": local(t.url), "width": t.width, "height": t.height] as JSON
            }
            if let c = caption(p.name, p.date) { j["caption"] = c }
            return [j]
        case .document:
            return [document(p.original.url, caption(p.name, p.date))]
        case .live:
            // Both originals, untouched: they carry the matching Live Photo id, so saving them
            // back to an iPhone gives the same Live Photo again.
            var out = [document(p.original.url, caption(p.name, p.date, extra: "Live Photo"))]
            if let v = p.paired { out.append(document(v.url, caption(p.pairedName ?? v.url.lastPathComponent, p.date))) }
            return out
        }
    }

    // MARK: progress

    private func report(_ folder: String, _ file: String, _ p: Double, force: Bool = false) {
        let now = Date()
        let due = lastReport.mutate { last -> Bool in
            guard force || p >= 1 || now.timeIntervalSince(last) > 0.3 else { return false }
            last = now
            return true
        }
        guard due else { return }
        SyncState.shared.update { $0.phase = "আপলোড হচ্ছে"; $0.folderName = folder; $0.fileName = file; $0.progress = p }
        if let onProgress {
            let sent = SyncState.shared.current.sentThisRun
            let total = max(totalAtStart, sent + 1)
            onProgress(SyncProgress(title: "\(folder) → Telegram", subtitle: "\(file) · বাকি \(total - sent)",
                                    done: sent, total: total, fraction: p))
        }
    }
}
