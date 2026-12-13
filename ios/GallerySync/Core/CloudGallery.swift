import Foundation
import Photos
import UniformTypeIdentifiers

/// A file as TDLib knows it.
struct TdFile: Hashable {
    let id: Int
    let size: Int64
    let path: String
    let done: Bool

    init(_ j: JSON) {
        id = j.int("id")
        let s = j.i64("size")
        size = s > 0 ? s : j.i64("expected_size")
        path = j.obj("local")?.str("path") ?? ""
        done = j.obj("local")?.bool("is_downloading_completed") ?? false
    }

    var isOnDisk: Bool { done && !path.isEmpty && FileManager.default.fileExists(atPath: path) }
}

/// One photo or video stored in the Telegram Gallery group.
struct CloudItem: Identifiable, Equatable {
    let messageId: Int64
    let albumId: Int64
    /// When it was taken (from the caption when there is one).
    let takenAt: Date
    let isVideo: Bool
    let durationSec: Int
    let width: Int
    let height: Int
    /// Tiny blurry JPEG Telegram sends inside the message: shown instantly.
    let mini: Data?
    let thumb: TdFile?
    /// The best version: the original file when it was sent as a file, otherwise Telegram's largest size.
    let full: TdFile
    let fileName: String
    let mime: String
    /// The original file was kept byte for byte (sent as a file).
    let isOriginal: Bool
    /// The video half of a Live Photo.
    var pairedVideo: TdFile?

    var id: Int64 { messageId }
    var isLive: Bool { pairedVideo != nil }
    static func == (a: CloudItem, b: CloudItem) -> Bool { a.messageId == b.messageId }
}

struct Download {
    let path: String?
    let done: Int64
    let total: Int64
    var progress: Double { total > 0 ? min(1, Double(done) / Double(total)) : 0 }
}

/// Reads the backup back from Telegram so it can be browsed like a gallery. Only small previews
/// are kept on the phone; full files are fetched when opened, and [trimCache] keeps the cache small.
enum CloudGallery {
    private static let thumbSlots = AsyncSemaphore(6)

    /// One page of media, newest first, starting below [from] (0 = newest).
    /// Returns the items and the id to continue from, or nil when there is nothing older.
    static func page(chatId: Int64, topicId: Int?, from: Int64) async throws -> ([CloudItem], Int64?) {
        var from = from
        var out: [CloudItem] = []
        // Telegram may return fewer than asked; keep going until there is a screenful.
        for _ in 0..<5 {
            let r: JSON
            if let topicId {
                r = try await Tg.shared.call("getForumTopicHistory", [
                    "chat_id": chatId, "forum_topic_id": topicId, "from_message_id": from, "offset": 0, "limit": 100,
                ])
            } else {
                r = try await Tg.shared.call("getChatHistory", [
                    "chat_id": chatId, "from_message_id": from, "offset": 0, "limit": 100, "only_local": false,
                ])
            }
            let msgs = r.arr("messages")
            if msgs.isEmpty { return (mergeLive(out), nil) }
            out += msgs.compactMap(parse)
            from = msgs.last?.i64("id") ?? from
            if out.count >= 60 { return (mergeLive(out), from) }
        }
        return (mergeLive(out), from)
    }

    private static func parse(_ m: JSON) -> CloudItem? {
        let date = Date(timeIntervalSince1970: Double(m.i64("date")))
        let album = m.i64("media_album_id")
        guard let ct = m.obj("content") else { return nil }
        let caption = ct.obj("caption")?.str("text") ?? ""
        func mini(_ o: JSON?) -> Data? { (o?.obj("minithumbnail")?.str("data")).flatMap { Data(base64Encoded: $0) } }
        switch ct.tdType {
        case "messagePhoto":
            guard let photo = ct.obj("photo") else { return nil }
            let sizes = photo.arr("sizes").sorted { $0.int("width") * $0.int("height") < $1.int("width") * $1.int("height") }
            guard let big = sizes.last, let bigFile = big.obj("photo") else { return nil }
            let small = sizes.first { min($0.int("width"), $0.int("height")) >= 240 } ?? big
            return CloudItem(messageId: m.i64("id"), albumId: album, takenAt: takenAt(caption, date), isVideo: false,
                             durationSec: 0, width: big.int("width"), height: big.int("height"), mini: mini(photo),
                             thumb: small.obj("photo").map(TdFile.init), full: TdFile(bigFile),
                             fileName: fileName(caption, "IMG_\(m.i64("id")).jpg"), mime: "image/jpeg", isOriginal: false)
        case "messageVideo":
            guard let v = ct.obj("video"), let file = v.obj("video") else { return nil }
            let name = v.str("file_name")
            return CloudItem(messageId: m.i64("id"), albumId: album, takenAt: takenAt(caption, date), isVideo: true,
                             durationSec: v.int("duration"), width: v.int("width"), height: v.int("height"), mini: mini(v),
                             thumb: v.obj("thumbnail")?.obj("file").map(TdFile.init), full: TdFile(file),
                             fileName: name.isEmpty ? fileName(caption, "VID_\(m.i64("id")).mp4") : name,
                             mime: v.str("mime_type").isEmpty ? "video/mp4" : v.str("mime_type"), isOriginal: false)
        case "messageDocument":
            guard let d = ct.obj("document"), let file = d.obj("document") else { return nil }
            var mime = d.str("mime_type").lowercased()
            let name = d.str("file_name")
            if mime.isEmpty || mime == "application/octet-stream" {
                mime = UTType(filenameExtension: (name as NSString).pathExtension)?.preferredMIMEType ?? mime
            }
            let isImage = mime.hasPrefix("image/"), isVideo = mime.hasPrefix("video/")
            guard isImage || isVideo else { return nil }
            return CloudItem(messageId: m.i64("id"), albumId: album, takenAt: takenAt(caption, date), isVideo: isVideo,
                             durationSec: 0, width: d.obj("thumbnail")?.int("width") ?? 0, height: d.obj("thumbnail")?.int("height") ?? 0,
                             mini: mini(d), thumb: d.obj("thumbnail")?.obj("file").map(TdFile.init), full: TdFile(file),
                             fileName: name.isEmpty ? fileName(caption, "FILE_\(m.i64("id"))") : name, mime: mime, isOriginal: true)
        default:
            return nil
        }
    }

    /// A Live Photo was sent as photo + video files in one album with the same base name: show it as one.
    private static func mergeLive(_ items: [CloudItem]) -> [CloudItem] {
        func base(_ n: String) -> String { (n as NSString).deletingPathExtension.lowercased() }
        var out: [CloudItem] = []
        var i = 0
        while i < items.count {
            let a = items[i]
            if i + 1 < items.count {
                let b = items[i + 1]
                if a.albumId != 0, a.albumId == b.albumId, a.isOriginal, b.isOriginal, a.isVideo != b.isVideo,
                   base(a.fileName) == base(b.fileName) {
                    var still = a.isVideo ? b : a
                    still.pairedVideo = (a.isVideo ? a : b).full
                    out.append(still)
                    i += 2
                    continue
                }
            }
            out.append(a)
            i += 1
        }
        return out
    }

    /// Captions look like "IMG_1234.HEIC\n12 Dec 2026, 3:46 PM".
    private static func takenAt(_ caption: String, _ fallback: Date) -> Date {
        let lines = caption.split(separator: "\n", omittingEmptySubsequences: false)
        guard lines.count > 1 else { return fallback }
        return Dates.caption.date(from: lines[1].trimmingCharacters(in: .whitespaces)) ?? fallback
    }

    private static func fileName(_ caption: String, _ fallback: String) -> String {
        let first = caption.split(separator: "\n").first.map { $0.trimmingCharacters(in: .whitespaces) } ?? ""
        return first.contains(".") && first.count < 200 ? first : fallback
    }

    /// Downloads a small preview and returns its path. Waits for a free slot so scrolling stays fast.
    static func thumbnail(_ file: TdFile) async -> String? {
        if file.isOnDisk { return file.path }
        await thumbSlots.acquire()
        defer { Task { await thumbSlots.release() } }
        if Task.isCancelled { return nil }
        guard let r = try? await Tg.shared.call("downloadFile", [
            "file_id": file.id, "priority": 8, "offset": 0, "limit": 0, "synchronous": true,
        ]) else { return nil }
        let f = TdFile(r)
        return f.done ? f.path : nil
    }

    /// Downloads the full file, reporting progress; ends when it is complete.
    static func download(_ file: TdFile) -> AsyncStream<Download> {
        AsyncStream { cont in
            let token = Tg.shared.observeFile(file.id) { j in
                let f = TdFile(j)
                if f.done && !f.path.isEmpty {
                    cont.yield(Download(path: f.path, done: f.size, total: f.size))
                    cont.finish()
                } else {
                    cont.yield(Download(path: nil, done: j.obj("local")?.i64("downloaded_size") ?? 0, total: f.size))
                }
            }
            cont.onTermination = { _ in Tg.shared.removeObserver(file.id, token) }
            Task {
                if let now = try? await Tg.shared.call("getFile", ["file_id": file.id]), TdFile(now).isOnDisk {
                    let f = TdFile(now)
                    cont.yield(Download(path: f.path, done: f.size, total: f.size))
                    cont.finish()
                    return
                }
                if let r = try? await Tg.shared.call("downloadFile", [
                    "file_id": file.id, "priority": 32, "offset": 0, "limit": 0, "synchronous": false,
                ]), TdFile(r).isOnDisk {
                    let f = TdFile(r)
                    cont.yield(Download(path: f.path, done: f.size, total: f.size))
                    cont.finish()
                }
            }
        }
    }

    /// Downloads and waits for the whole file; returns its path.
    static func fetch(_ file: TdFile, progress: ((Double) -> Void)? = nil) async -> String? {
        for await d in download(file) {
            if let p = d.path { return p }
            progress?(d.progress)
        }
        return nil
    }

    static func cancel(_ file: TdFile) {
        Task { _ = try? await Tg.shared.call("cancelDownloadFile", ["file_id": file.id, "only_if_pending": false]) }
    }

    /// Puts the file back into the iPhone's Photos (album "Gallery Sync"). A Live Photo comes back as a Live Photo.
    static func saveToPhone(_ item: CloudItem, path: String, pairedPath: String?) async throws {
        let album: PHAssetCollection? = {
            let o = PHFetchOptions()
            o.predicate = NSPredicate(format: "title == %@", "Gallery Sync")
            return PHAssetCollection.fetchAssetCollections(with: .album, subtype: .any, options: o).firstObject
        }()
        func add(_ build: @escaping (PHAssetCreationRequest) -> Void) async throws {
            try await PHPhotoLibrary.shared().performChanges {
                let req = PHAssetCreationRequest.forAsset()
                req.creationDate = item.takenAt
                build(req)
                guard let ph = req.placeholderForCreatedAsset else { return }
                if let album {
                    PHAssetCollectionChangeRequest(for: album)?.addAssets([ph] as NSArray)
                } else {
                    PHAssetCollectionChangeRequest.creationRequestForAssetCollection(withTitle: "Gallery Sync").addAssets([ph] as NSArray)
                }
            }
        }
        func options(_ name: String, _ path: String) -> PHAssetResourceCreationOptions {
            let o = PHAssetResourceCreationOptions()
            o.originalFilename = name
            let ext = (name as NSString).pathExtension.isEmpty ? (path as NSString).pathExtension : (name as NSString).pathExtension
            o.uniformTypeIdentifier = UTType(filenameExtension: ext)?.identifier
            return o
        }
        let url = URL(fileURLWithPath: path)
        if let pairedPath, !item.isVideo {
            let base = (item.fileName as NSString).deletingPathExtension
            let videoName = base + "." + ((pairedPath as NSString).pathExtension.isEmpty ? "MOV" : (pairedPath as NSString).pathExtension)
            do {
                try await add { req in
                    req.addResource(with: .photo, fileURL: url, options: options(item.fileName, path))
                    req.addResource(with: .pairedVideo, fileURL: URL(fileURLWithPath: pairedPath), options: options(videoName, pairedPath))
                }
                return
            } catch {
                // Photos refused the pair (e.g. files from another phone): keep both as separate items.
                try await add { $0.addResource(with: .photo, fileURL: url, options: options(item.fileName, path)) }
                try await add { $0.addResource(with: .video, fileURL: URL(fileURLWithPath: pairedPath), options: options(videoName, pairedPath)) }
                return
            }
        }
        try await add { $0.addResource(with: item.isVideo ? .video : .photo, fileURL: url, options: options(item.fileName, path)) }
    }

    /// Keeps Telegram's downloaded files small: what wasn't used for a week goes, and the whole
    /// cache stays under [maxBytes]. The photos in the iPhone's own library are never touched.
    static func trimCache(maxBytes: Int64 = 300 * 1024 * 1024) async {
        guard await Tg.shared.awaitReady(timeout: 5) else { return }
        _ = try? await Tg.shared.call("optimizeStorage", [
            "size": maxBytes, "ttl": 7 * 86_400, "count": -1, "immunity_delay": 60,
            "file_types": [JSON](), "chat_ids": [Int64](), "exclude_chat_ids": [Int64](),
            "return_deleted_file_statistics": false, "chat_limit": 0,
        ])
    }
}
