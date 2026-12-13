import Combine
import Foundation
import UIKit

/// State of the backup, settings and setup screens.
final class AppModel: ObservableObject {
    let prefs = Prefs.shared
    private let db = Db.shared
    private var bag = Set<AnyCancellable>()

    @Published private(set) var setupDone: Bool
    @Published private(set) var summary = Summary()
    @Published private(set) var folders: [FolderStat] = []
    @Published private(set) var paused: Bool
    @Published private(set) var lastError: String
    @Published private(set) var settingsVersion = 0
    @Published private(set) var themeMode: ThemeMode
    @Published private(set) var accent: Accent

    // setup wizard
    @Published var step = 0
    @Published private(set) var loginBusy = false
    @Published var loginError: String?
    @Published private(set) var creating = false
    @Published private(set) var createError: String?

    init() {
        setupDone = prefs.setupDone
        paused = prefs.paused
        lastError = prefs.lastError
        themeMode = ThemeMode(rawValue: prefs.themeMode) ?? .system
        accent = Accent(rawValue: prefs.accent) ?? .blue
        Tg.shared.client() // start TDLib so the login state is known

        db.changes
            .throttle(for: .milliseconds(500), scheduler: DispatchQueue.main, latest: true)
            .sink { [weak self] in self?.reload() }
            .store(in: &bag)
        SyncState.shared.$state
            .map(\.running)
            .removeDuplicates()
            .sink { [weak self] running in
                guard let self, !running else { return }
                self.lastError = self.prefs.lastError
            }
            .store(in: &bag)
        reload()
    }

    func reload() {
        DispatchQueue.global(qos: .userInitiated).async {
            let s = Db.shared.summary()
            let f = Db.shared.folderStats()
            onMain {
                self.summary = s
                self.folders = f
            }
        }
    }

    func chooseTheme(_ m: ThemeMode) { themeMode = m; prefs.themeMode = m.rawValue }
    func chooseAccent(_ a: Accent) { accent = a; prefs.accent = a.rawValue }

    /// The app came to the front: pick up new photos and albums straight away.
    func onResume() {
        lastError = prefs.lastError
        guard setupDone, Permissions.hasAny else { return }
        Scheduler.shared.observePhotos()
        if !SyncEngine.isBusy {
            DispatchQueue.global(qos: .utility).async { MediaScanner.scanIntoDb() }
        }
        if !paused { Scheduler.shared.syncNow() }
    }

    func syncNow() {
        prefs.lastError = ""
        lastError = ""
        Scheduler.shared.syncNow(userAsked: true)
    }

    func togglePause() {
        paused.toggle()
        prefs.paused = paused
        if paused {
            Scheduler.shared.stopAll()
        } else {
            Scheduler.shared.scheduleBackground()
            Scheduler.shared.syncNow(userAsked: true)
        }
    }

    func setFolderEnabled(_ bucketId: String, _ enabled: Bool) {
        DispatchQueue.global().async {
            Db.shared.setFolderEnabled(bucketId, enabled)
            if enabled { Scheduler.shared.syncNow() }
        }
    }

    func updateSetting(reschedule: Bool = false, _ change: (Prefs) -> Void) {
        change(prefs)
        settingsVersion += 1
        if reschedule && setupDone && !paused {
            Scheduler.shared.scheduleBackground()
            Scheduler.shared.syncNow()
        }
    }

    func retryFailed() {
        DispatchQueue.global().async {
            Db.shared.retryAllFailed()
            Scheduler.shared.syncNow()
        }
    }

    func includeOldMedia() {
        prefs.backupExisting = true
        settingsVersion += 1
        DispatchQueue.global().async {
            Db.shared.includeIgnored()
            Scheduler.shared.syncNow()
        }
    }

    /// Log out of Telegram on this phone and start over. Uploaded files stay in Telegram.
    func logOut() {
        Scheduler.shared.stopAll()
        Task {
            Db.shared.wipe()
            await Tg.shared.logOut()
        }
        prefs.clearAll()
        paused = false
        setupDone = false
        step = 0
    }

    /// Opens the Gallery group in Telegram.
    func openGallery() {
        let sg = prefs.supergroupId
        let candidates = [sg != 0 ? "https://t.me/c/\(sg)/1" : nil, "tg://", "https://t.me/"].compactMap { $0 }
        func open(_ i: Int) {
            guard i < candidates.count, let url = URL(string: candidates[i]) else { return }
            UIApplication.shared.open(url) { ok in if !ok { open(i + 1) } }
        }
        open(0)
    }

    var backgroundRefreshOn: Bool { UIApplication.shared.backgroundRefreshStatus == .available }

    // MARK: login

    private func login(_ block: @escaping () async throws -> Void) {
        loginBusy = true
        loginError = nil
        Task {
            var err: String?
            do { try await block() } catch let e as TgError { err = Self.friendly(e) } catch { err = error.localizedDescription }
            let message = err
            onMain {
                self.loginError = message
                self.loginBusy = false
            }
        }
    }

    func submitPhone(_ phone: String) {
        let p = phone.trimmingCharacters(in: .whitespaces)
        guard p.hasPrefix("+"), p.filter(\.isNumber).count >= 8 else {
            loginError = "দেশের কোডসহ পুরো নম্বর লিখুন, যেমন +8801XXXXXXXXX"
            return
        }
        login { try await Tg.shared.submitPhone(p) }
    }
    func submitCode(_ c: String) { login { try await Tg.shared.submitCode(c) } }
    func submitPassword(_ p: String) { login { try await Tg.shared.submitPassword(p) } }
    func submitEmail(_ e: String) { login { try await Tg.shared.submitEmail(e) } }
    func submitEmailCode(_ c: String) { login { try await Tg.shared.submitEmailCode(c) } }
    func resendCode() { login { try await Tg.shared.resendCode() } }
    func changeNumber() { login { try await Tg.shared.restartLogin() } }

    private static func friendly(_ e: TgError) -> String {
        let m = e.message.uppercased()
        if m.contains("PHONE_NUMBER_INVALID") { return "নম্বরটা ঠিক নয়। দেশের কোডসহ লিখুন, যেমন +8801XXXXXXXXX" }
        if m.contains("PHONE_NUMBER_BANNED") { return "এই নম্বরটা Telegram-এ নিষিদ্ধ।" }
        if m.contains("PHONE_CODE_INVALID") { return "কোডটা ভুল। Telegram-এ আসা কোডটা আবার দেখে লিখুন।" }
        if m.contains("PHONE_CODE_EXPIRED") { return "কোডের মেয়াদ শেষ। \"আবার কোড পাঠান\" চাপুন।" }
        if m.contains("PASSWORD_HASH_INVALID") { return "পাসওয়ার্ড ভুল।" }
        if m.contains("API_ID_INVALID") || m.contains("API_ID_PUBLISHED_FLOOD") { return "API ID/Hash কাজ করছে না।" }
        if m.contains("FLOOD") || e.code == 429 {
            let wait = e.retryAfter > 0 ? "\(e.retryAfter / 60 + 1) মিনিট" : "কিছুক্ষণ"
            return "অনেকবার চেষ্টা হয়েছে। \(wait) পরে আবার চেষ্টা করুন।"
        }
        if m.contains("EMAIL") && m.contains("INVALID") { return "ইমেইল বা কোডটা ঠিক নয়।" }
        return e.message
    }

    /// Creates the Gallery group (archived), then starts the backup.
    func finishSetup() {
        creating = true
        createError = nil
        Task {
            do {
                if try await Tg.shared.prepareGallery() { Db.shared.clearAllTopics() }
                onMain {
                    let p = self.prefs
                    p.setupAtSec = Int64(Date().timeIntervalSince1970)
                    p.initialScanDone = false
                    p.paused = false
                    p.setupDone = true
                    self.paused = false
                    self.setupDone = true
                    self.creating = false
                    Scheduler.shared.observePhotos()
                    Scheduler.shared.scheduleBackground()
                    Scheduler.shared.syncNow(userAsked: true)
                }
            } catch {
                let msg = "Gallery তৈরি করা যায়নি: \(error.localizedDescription)"
                onMain {
                    self.createError = msg
                    self.creating = false
                }
            }
        }
    }
}
