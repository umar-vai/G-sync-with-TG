import Combine
import Foundation
import SQLite3

enum Status {
    static let pending = 0
    static let done = 1
    static let failed = 2
    static let tooLarge = 3
    static let ignored = 4
}

struct MediaItem {
    /// PHAsset.localIdentifier
    let key: String
    let isVideo: Bool
    let isLive: Bool
    let bucketId: String
    /// Unix seconds: when the app first saw it (creation date for what was there at setup).
    let dateAdded: Int64
    /// Unix milliseconds: when it was taken.
    let dateTaken: Int64
}

struct Folder {
    let bucketId: String
    let name: String
    let topicId: Int64?
    let enabled: Bool
}

struct FolderStat: Identifiable {
    let folder: Folder
    let total: Int
    let done: Int
    let pending: Int
    let failed: Int
    let tooLarge: Int
    let ignored: Int
    /// Newest asset of the folder, for the cover picture.
    let coverKey: String?
    var id: String { folder.bucketId }
}

struct Summary {
    var total = 0
    var done = 0
    var pending = 0
    var failed = 0
    var tooLarge = 0
    var ignored = 0
    var folders = 0
    /// Items that should end up in Telegram.
    var target: Int { done + pending + failed }
}

/// The upload bookkeeping, in SQLite (same tables as the Android app).
final class Db {
    static let shared = Db()

    /// Fires after every write, so screens can refresh.
    let changes = PassthroughSubject<Void, Never>()

    private var db: OpaquePointer?
    private let lock = NSRecursiveLock()
    private static let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)

    private init() {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let path = dir.appendingPathComponent("gallery.sqlite").path
        sqlite3_open_v2(path, &db, SQLITE_OPEN_CREATE | SQLITE_OPEN_READWRITE | SQLITE_OPEN_FULLMUTEX, nil)
        exec("PRAGMA journal_mode=WAL")
        migrate()
    }

    private func changed() { changes.send(()) }

    // MARK: low level

    final class Row {
        let s: OpaquePointer
        init(_ s: OpaquePointer) { self.s = s }
        func int(_ i: Int32) -> Int { Int(sqlite3_column_int64(s, i)) }
        func i64(_ i: Int32) -> Int64 { sqlite3_column_int64(s, i) }
        func isNull(_ i: Int32) -> Bool { sqlite3_column_type(s, i) == SQLITE_NULL }
        func optI64(_ i: Int32) -> Int64? { isNull(i) ? nil : i64(i) }
        func str(_ i: Int32) -> String {
            guard let c = sqlite3_column_text(s, i) else { return "" }
            return String(cString: c)
        }
        func optStr(_ i: Int32) -> String? { isNull(i) ? nil : str(i) }
    }

    private func prepare(_ sql: String) -> OpaquePointer? {
        var st: OpaquePointer?
        guard sqlite3_prepare_v2(db, sql, -1, &st, nil) == SQLITE_OK else {
            print("SQL error: \(String(cString: sqlite3_errmsg(db))) in \(sql)")
            return nil
        }
        return st
    }

    private func bind(_ st: OpaquePointer, _ args: [Any?]) {
        sqlite3_reset(st)
        sqlite3_clear_bindings(st)
        for (i, arg) in args.enumerated() {
            let idx = Int32(i + 1)
            guard let a = arg else { sqlite3_bind_null(st, idx); continue }
            switch a {
            case let v as Bool: sqlite3_bind_int64(st, idx, v ? 1 : 0)
            case let v as Int: sqlite3_bind_int64(st, idx, Int64(v))
            case let v as Int64: sqlite3_bind_int64(st, idx, v)
            case let v as String: sqlite3_bind_text(st, idx, v, -1, Db.transient)
            default: sqlite3_bind_null(st, idx)
            }
        }
    }

    /// Runs a write; returns the number of changed rows.
    @discardableResult
    private func exec(_ sql: String, _ args: [Any?] = []) -> Int {
        lock.lock(); defer { lock.unlock() }
        guard let st = prepare(sql) else { return 0 }
        defer { sqlite3_finalize(st) }
        bind(st, args)
        while sqlite3_step(st) == SQLITE_ROW {}
        return Int(sqlite3_changes(db))
    }

    private func query<T>(_ sql: String, _ args: [Any?] = [], _ map: (Row) -> T) -> [T] {
        lock.lock(); defer { lock.unlock() }
        guard let st = prepare(sql) else { return [] }
        defer { sqlite3_finalize(st) }
        bind(st, args)
        var out: [T] = []
        let row = Row(st)
        while sqlite3_step(st) == SQLITE_ROW { out.append(map(row)) }
        return out
    }

    private func scalar(_ sql: String, _ args: [Any?] = []) -> Int {
        query(sql, args) { $0.int(0) }.first ?? 0
    }

    private func migrate() {
        let version = scalar("PRAGMA user_version")
        if version < 1 {
            exec("""
                CREATE TABLE IF NOT EXISTS folders(
                  bucket_id TEXT PRIMARY KEY,
                  name TEXT NOT NULL,
                  topic_id INTEGER,
                  enabled INTEGER NOT NULL DEFAULT 1,
                  created_at INTEGER NOT NULL)
                """)
            exec("""
                CREATE TABLE IF NOT EXISTS media(
                  key TEXT PRIMARY KEY,
                  is_video INTEGER NOT NULL,
                  is_live INTEGER NOT NULL DEFAULT 0,
                  bucket_id TEXT NOT NULL,
                  name TEXT NOT NULL DEFAULT '',
                  size INTEGER NOT NULL DEFAULT 0,
                  date_added INTEGER NOT NULL,
                  date_taken INTEGER NOT NULL,
                  status INTEGER NOT NULL,
                  attempts INTEGER NOT NULL DEFAULT 0,
                  error TEXT,
                  message_id INTEGER,
                  uploaded_at INTEGER)
                """)
            exec("CREATE INDEX IF NOT EXISTS idx_media_status ON media(status, bucket_id, date_added)")
            exec("PRAGMA user_version=1")
        }
    }

    // MARK: scan

    /// Merges a Photos scan into the DB. [initial]: the first scan after setup (all of it is "old").
    @discardableResult
    func applyScan(_ items: [ScannedItem], initial: Bool, backupExisting: Bool, newFoldersEnabled: Bool) -> Int {
        lock.lock(); defer { lock.unlock() }
        let now = Int64(Date().timeIntervalSince1970)
        var added = 0
        exec("BEGIN")
        if let fIns = prepare("INSERT OR IGNORE INTO folders(bucket_id, name, topic_id, enabled, created_at) VALUES(?,?,NULL,?,?)"),
           let fRen = prepare("UPDATE folders SET name=? WHERE bucket_id=? AND name<>?"),
           let ins = prepare("""
               INSERT OR IGNORE INTO media(key, is_video, is_live, bucket_id, date_added, date_taken, status)
               VALUES(?,?,?,?,?,?,?)
               """),
           // A photo moved to another album before upload follows it.
           let move = prepare("""
               UPDATE media SET bucket_id=?, is_live=? WHERE key=? AND status<>\(Status.done) AND (bucket_id<>? OR is_live<>?)
               """) {
            var seen = Set<String>()
            for it in items where seen.insert(it.bucketId).inserted {
                bind(fIns, [it.bucketId, it.bucketName, newFoldersEnabled, now]); sqlite3_step(fIns)
                bind(fRen, [it.bucketName, it.bucketId, it.bucketName]); sqlite3_step(fRen)
            }
            let status = (!backupExisting && initial) ? Status.ignored : Status.pending
            for it in items {
                bind(ins, [it.key, it.isVideo, it.isLive, it.bucketId, initial ? it.creationSec : now, it.takenMs, status])
                sqlite3_step(ins)
                if sqlite3_changes(db) > 0 {
                    added += 1
                } else {
                    bind(move, [it.bucketId, it.isLive, it.key, it.bucketId, it.isLive]); sqlite3_step(move)
                }
            }
            [fIns, fRen, ins, move].forEach { sqlite3_finalize($0) }
        }
        exec("COMMIT")
        changed()
        return added
    }

    // MARK: queue

    /// Failed uploads get another chance (max 3 tries in total).
    func resetRetryableFailures() {
        exec("UPDATE media SET status=\(Status.pending) WHERE status=\(Status.failed) AND attempts<3")
        changed()
    }

    func retryAllFailed() {
        exec("UPDATE media SET status=\(Status.pending), attempts=0, error=NULL WHERE status=\(Status.failed)")
        changed()
    }

    func includeIgnored() {
        exec("UPDATE media SET status=\(Status.pending) WHERE status=\(Status.ignored)")
        changed()
    }

    /// Next items to upload, all from the same folder. New media goes before the old backlog.
    /// [excluding]: items already being prepared or sent.
    func nextBatch(limit: Int, newSinceSec: Int64, includeVideos: Bool, excluding: [String] = []) -> [MediaItem] {
        let video = includeVideos ? "" : " AND m.is_video=0"
        let skip = excluding.isEmpty ? "" : " AND m.key NOT IN (\(excluding.map { _ in "?" }.joined(separator: ",")))"
        let first = query("""
            SELECT m.bucket_id FROM media m JOIN folders f ON f.bucket_id=m.bucket_id
            WHERE m.status=\(Status.pending) AND f.enabled=1\(video)\(skip)
            ORDER BY (m.date_added >= ?) DESC, m.date_added ASC LIMIT 1
            """, excluding.map { $0 as Any? } + [newSinceSec]) { $0.str(0) }.first
        guard let first else { return [] }
        return query("""
            SELECT key, is_video, is_live, bucket_id, date_added, date_taken FROM media m
            WHERE status=\(Status.pending) AND bucket_id=?\(video)\(skip)
            ORDER BY date_added ASC LIMIT \(limit)
            """, ([first] + excluding).map { $0 as Any? }) {
            MediaItem(key: $0.str(0), isVideo: $0.int(1) == 1, isLive: $0.int(2) == 1, bucketId: $0.str(3),
                      dateAdded: $0.i64(4), dateTaken: $0.i64(5))
        }
    }

    func pendingCount(includeVideos: Bool) -> Int {
        let video = includeVideos ? "" : " AND m.is_video=0"
        return scalar("""
            SELECT COUNT(*) FROM media m JOIN folders f ON f.bucket_id=m.bucket_id
            WHERE m.status=\(Status.pending) AND f.enabled=1\(video)
            """)
    }

    func folder(_ bucketId: String) -> Folder? {
        query("SELECT bucket_id, name, topic_id, enabled FROM folders WHERE bucket_id=?", [bucketId]) {
            Folder(bucketId: $0.str(0), name: $0.str(1), topicId: $0.optI64(2), enabled: $0.int(3) == 1)
        }.first
    }

    func setTopic(_ bucketId: String, _ topicId: Int64?) {
        exec("UPDATE folders SET topic_id=? WHERE bucket_id=?", [topicId, bucketId])
        changed()
    }

    /// Folders that have a Telegram topic, biggest first.
    func albums() -> [(name: String, topicId: Int64)] {
        query("""
            SELECT f.name, f.topic_id FROM folders f LEFT JOIN media m ON m.bucket_id=f.bucket_id
            WHERE f.topic_id IS NOT NULL GROUP BY f.bucket_id
            ORDER BY SUM(m.status=\(Status.done)) DESC
            """) { (name: $0.str(0), topicId: $0.i64(1)) }
    }

    func clearAllTopics() {
        exec("UPDATE folders SET topic_id=NULL")
        changed()
    }

    func setFolderEnabled(_ bucketId: String, _ enabled: Bool) {
        exec("UPDATE folders SET enabled=? WHERE bucket_id=?", [enabled, bucketId])
        changed()
    }

    func setInfo(_ key: String, name: String, size: Int64) {
        exec("UPDATE media SET name=?, size=? WHERE key=?", [name, size, key])
    }

    func markDone(_ key: String, messageId: Int64) {
        exec("UPDATE media SET status=\(Status.done), message_id=?, uploaded_at=?, error=NULL WHERE key=?",
             [messageId, Int64(Date().timeIntervalSince1970 * 1000), key])
        changed()
    }

    func markFailed(_ key: String, _ error: String) {
        exec("UPDATE media SET status=\(Status.failed), attempts=attempts+1, error=? WHERE key=?", [String(error.prefix(300)), key])
        changed()
    }

    func markTooLarge(_ key: String) {
        exec("UPDATE media SET status=\(Status.tooLarge) WHERE key=?", [key])
        changed()
    }

    func delete(_ key: String) {
        exec("DELETE FROM media WHERE key=?", [key])
        changed()
    }

    // MARK: screens

    func summary() -> Summary {
        var s = query("""
            SELECT COUNT(*),
              SUM(status=\(Status.done)), SUM(status=\(Status.pending)), SUM(status=\(Status.failed)),
              SUM(status=\(Status.tooLarge)), SUM(status=\(Status.ignored))
            FROM media m JOIN folders f ON f.bucket_id=m.bucket_id WHERE f.enabled=1
            """) {
            Summary(total: $0.int(0), done: $0.int(1), pending: $0.int(2), failed: $0.int(3), tooLarge: $0.int(4), ignored: $0.int(5))
        }.first ?? Summary()
        s.folders = scalar("SELECT COUNT(*) FROM folders")
        return s
    }

    func folderStats() -> [FolderStat] {
        query("""
            SELECT f.bucket_id, f.name, f.topic_id, f.enabled,
              COUNT(m.key),
              SUM(m.status=\(Status.done)), SUM(m.status=\(Status.pending)), SUM(m.status=\(Status.failed)),
              SUM(m.status=\(Status.tooLarge)), SUM(m.status=\(Status.ignored)),
              (SELECT m2.key FROM media m2 WHERE m2.bucket_id=f.bucket_id ORDER BY m2.date_taken DESC LIMIT 1)
            FROM folders f LEFT JOIN media m ON m.bucket_id=f.bucket_id
            GROUP BY f.bucket_id
            HAVING COUNT(m.key) > 0
            ORDER BY f.enabled DESC, COUNT(m.key) DESC
            """) {
            FolderStat(
                folder: Folder(bucketId: $0.str(0), name: $0.str(1), topicId: $0.optI64(2), enabled: $0.int(3) == 1),
                total: $0.int(4), done: $0.int(5), pending: $0.int(6), failed: $0.int(7),
                tooLarge: $0.int(8), ignored: $0.int(9), coverKey: $0.optStr(10)
            )
        }
    }

    func wipe() {
        exec("DELETE FROM media")
        exec("DELETE FROM folders")
        changed()
    }
}
