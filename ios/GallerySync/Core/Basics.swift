import Foundation
import UIKit

/// TDLib speaks JSON; requests and answers are plain dictionaries.
typealias JSON = [String: Any]

extension Dictionary where Key == String, Value == Any {
    var tdType: String { str("@type") }
    func str(_ k: String) -> String { self[k] as? String ?? "" }
    func int(_ k: String) -> Int { Int(truncatingIfNeeded: i64(k)) }
    /// TDLib sends 64-bit numbers as strings, smaller ones as numbers.
    func i64(_ k: String) -> Int64 {
        if let n = self[k] as? NSNumber { return n.int64Value }
        if let s = self[k] as? String { return Int64(s) ?? 0 }
        return 0
    }
    func bool(_ k: String) -> Bool { (self[k] as? NSNumber)?.boolValue ?? false }
    func obj(_ k: String) -> JSON? { self[k] as? JSON }
    func arr(_ k: String) -> [JSON] { self[k] as? [JSON] ?? [] }
}

/// A value shared between threads.
final class Locked<T> {
    private var value: T
    private let lock = NSLock()
    init(_ value: T) { self.value = value }
    func get() -> T { lock.lock(); defer { lock.unlock() }; return value }
    func set(_ v: T) { lock.lock(); value = v; lock.unlock() }
    @discardableResult
    func mutate<R>(_ f: (inout T) -> R) -> R { lock.lock(); defer { lock.unlock() }; return f(&value) }
}

/// Limits how many things run at once (used for thumbnail downloads).
actor AsyncSemaphore {
    private var free: Int
    private var waiters: [CheckedContinuation<Void, Never>] = []
    init(_ n: Int) { free = n }
    func acquire() async {
        if free > 0 { free -= 1; return }
        await withCheckedContinuation { waiters.append($0) }
    }
    func release() {
        if waiters.isEmpty { free += 1 } else { waiters.removeFirst().resume() }
    }
}

enum Build {
    static var apiId: Int { Int(info("TGApiId")) ?? 0 }
    static var apiHash: String { info("TGApiHash") }
    static var version: String { info("CFBundleShortVersionString").isEmpty ? "1.0" : info("CFBundleShortVersionString") }
    private static func info(_ k: String) -> String {
        (Bundle.main.object(forInfoDictionaryKey: k) as? String)?.trimmingCharacters(in: .whitespaces) ?? ""
    }

    /// e.g. "iPhone15,2".
    static var deviceModel: String {
        var u = utsname()
        uname(&u)
        let id = withUnsafeBytes(of: &u.machine) { raw in
            String(decoding: raw.prefix(while: { $0 != 0 }), as: UTF8.self)
        }
        return id.isEmpty ? "iPhone" : id
    }

    static var systemVersion: String {
        let v = ProcessInfo.processInfo.operatingSystemVersion
        return "iOS \(v.majorVersion).\(v.minorVersion).\(v.patchVersion)"
    }
}

enum Dates {
    /// Captions look like "IMG_1234.HEIC\n12 Dec 2026, 3:46 PM" (same as the Android app).
    static let caption: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "d MMM yyyy, h:mm a"
        return f
    }()

    static let bangla = Locale(identifier: "bn_BD")

    static func relative(_ d: Date) -> String {
        let f = RelativeDateTimeFormatter()
        f.locale = bangla
        return f.localizedString(for: d, relativeTo: Date())
    }

    static func long(_ d: Date) -> String {
        let f = DateFormatter()
        f.locale = bangla
        f.dateFormat = "d MMMM yyyy, h:mm a"
        return f.string(from: d)
    }
}

func onMain(_ f: @escaping () -> Void) {
    if Thread.isMainThread { f() } else { DispatchQueue.main.async(execute: f) }
}

func fileSize(_ url: URL) -> Int64 {
    ((try? FileManager.default.attributesOfItem(atPath: url.path)[.size]) as? NSNumber)?.int64Value ?? 0
}

func openSystemSettings() {
    if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
}
