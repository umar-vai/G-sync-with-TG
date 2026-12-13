import Foundation

/// Settings, kept in UserDefaults (the same keys and defaults as the Android app).
final class Prefs {
    static let shared = Prefs()
    private let d = UserDefaults.standard

    private func bool(_ k: String, _ def: Bool) -> Bool { d.object(forKey: k) == nil ? def : d.bool(forKey: k) }
    private func int(_ k: String) -> Int { d.integer(forKey: k) }
    private func i64(_ k: String) -> Int64 { (d.object(forKey: k) as? NSNumber)?.int64Value ?? 0 }
    private func str(_ k: String, _ def: String = "") -> String { d.string(forKey: k) ?? def }

    var accountName: String { get { str("account_name") } set { d.set(newValue, forKey: "account_name") } }
    var accountPhone: String { get { str("account_phone") } set { d.set(newValue, forKey: "account_phone") } }
    var chatId: Int64 { get { i64("chat_id") } set { d.set(NSNumber(value: newValue), forKey: "chat_id") } }
    var supergroupId: Int64 { get { i64("supergroup_id") } set { d.set(NSNumber(value: newValue), forKey: "supergroup_id") } }
    var chatTitle: String { get { str("chat_title", "Gallery") } set { d.set(newValue, forKey: "chat_title") } }

    var setupDone: Bool { get { bool("setup_done", false) } set { d.set(newValue, forKey: "setup_done") } }
    /// Unix seconds when setup finished.
    var setupAtSec: Int64 { get { i64("setup_at") } set { d.set(NSNumber(value: newValue), forKey: "setup_at") } }
    /// The first scan after setup has run: everything it found counts as "already on the phone".
    var initialScanDone: Bool { get { bool("initial_scan_done", false) } set { d.set(newValue, forKey: "initial_scan_done") } }

    /// Upload media that existed before setup too.
    var backupExisting: Bool { get { bool("backup_existing", true) } set { d.set(newValue, forKey: "backup_existing") } }
    var wifiOnly: Bool { get { bool("wifi_only", false) } set { d.set(newValue, forKey: "wifi_only") } }
    var chargingOnly: Bool { get { bool("charging_only", false) } set { d.set(newValue, forKey: "charging_only") } }
    /// true = send as files (original quality), false = photo/video (gallery look).
    var originalQuality: Bool { get { bool("original_quality", false) } set { d.set(newValue, forKey: "original_quality") } }
    /// Live Photos go as the original photo + its video, so they come back as a real Live Photo.
    var keepLivePhotos: Bool { get { bool("keep_live", true) } set { d.set(newValue, forKey: "keep_live") } }
    var includeVideos: Bool { get { bool("include_videos", true) } set { d.set(newValue, forKey: "include_videos") } }
    var newFoldersEnabled: Bool { get { bool("new_folders_enabled", true) } set { d.set(newValue, forKey: "new_folders_enabled") } }
    var addCaption: Bool { get { bool("add_caption", true) } set { d.set(newValue, forKey: "add_caption") } }
    var paused: Bool { get { bool("paused", false) } set { d.set(newValue, forKey: "paused") } }

    var themeMode: Int { get { int("theme_mode") } set { d.set(newValue, forKey: "theme_mode") } }
    var accent: Int { get { int("accent") } set { d.set(newValue, forKey: "accent") } }

    /// Unix seconds.
    var lastSyncAt: Double { get { d.double(forKey: "last_sync") } set { d.set(newValue, forKey: "last_sync") } }
    var lastError: String { get { str("last_error") } set { d.set(newValue, forKey: "last_error") } }

    var isConfigured: Bool { setupDone && chatId != 0 }

    /// Forget everything except the look.
    func clearAll() {
        let t = themeMode, a = accent
        if let domain = Bundle.main.bundleIdentifier { d.removePersistentDomain(forName: domain) }
        themeMode = t
        accent = a
    }
}
