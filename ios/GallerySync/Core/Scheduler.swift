import BackgroundTasks
import Foundation
import Network
import Photos
import UIKit
import UserNotifications

/// Whether the user's Wi-Fi / charging rules allow uploading right now.
enum Conditions {
    static var allowed: Bool {
        let p = Prefs.shared
        if p.wifiOnly && !Scheduler.shared.onWifi { return false }
        if p.chargingOnly && !Scheduler.shared.charging { return false }
        return true
    }
}

enum Notifier {
    static func alert(title: String, body: String) {
        let c = UNMutableNotificationContent()
        c.title = title
        c.body = body
        c.sound = .default
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "alert", content: c, trigger: nil))
    }
}

/// Decides when uploads run. iOS does not let apps run whenever they like, so the app uses every
/// door iOS offers:
///
/// 1. While the app is open, uploads run at full speed, and new photos start uploading within seconds.
/// 2. When you leave the app mid-upload, iOS gives a little extra time to finish the current files.
/// 3. iOS 26+: "Sync now" (and leaving the app with photos still waiting) starts a background task
///    that iOS lets run to the end with a progress banner, even with the screen off.
/// 4. Background refresh / processing: iOS wakes the app now and then (most often at night while
///    charging on Wi-Fi) to upload what is left.
final class Scheduler: NSObject, PHPhotoLibraryChangeObserver {
    static let shared = Scheduler()
    static let refreshId = "app.gallerysync.ios.refresh"
    static let processingId = "app.gallerysync.ios.processing"
    static let continuedPrefix = "app.gallerysync.ios.upload"

    private let monitor = NWPathMonitor()
    private let path = Locked<NWPath?>(nil)
    private let batteryCharging = Locked(false)
    private var observing = false
    private var current: Task<Void, Never>?
    private var debounce: DispatchWorkItem?
    private let continuedRunning = Locked(false)

    var onWifi: Bool {
        guard let p = path.get() else { return true } // not known yet: let the upload try
        return p.status == .satisfied && !p.isExpensive
    }
    var online: Bool { path.get().map { $0.status == .satisfied } ?? true }
    var charging: Bool { batteryCharging.get() }

    // MARK: setup (at launch)

    func registerTasks() {
        BGTaskScheduler.shared.register(forTaskWithIdentifier: Self.refreshId, using: nil) { task in
            self.runBackgroundTask(task)
        }
        BGTaskScheduler.shared.register(forTaskWithIdentifier: Self.processingId, using: nil) { task in
            self.runBackgroundTask(task)
        }
    }

    func start() {
        monitor.pathUpdateHandler = { [weak self] p in
            let wasOnline = self?.online ?? false
            self?.path.set(p)
            if p.status == .satisfied && !wasOnline { self?.syncSoon(delay: 2) }
        }
        monitor.start(queue: DispatchQueue(label: "net"))

        UIDevice.current.isBatteryMonitoringEnabled = true
        updateBattery()
        NotificationCenter.default.addObserver(forName: UIDevice.batteryStateDidChangeNotification, object: nil, queue: .main) { [weak self] _ in
            self?.updateBattery()
            if Prefs.shared.chargingOnly && (self?.charging ?? false) { self?.syncSoon(delay: 2) }
        }
        observePhotos()
    }

    private func updateBattery() {
        let s = UIDevice.current.batteryState
        batteryCharging.set(s == .charging || s == .full)
    }

    /// New photos start uploading a few seconds after they appear (while the app is alive).
    func observePhotos() {
        guard !observing, Permissions.hasAny else { return }
        observing = true
        PHPhotoLibrary.shared().register(self)
    }

    func photoLibraryDidChange(_ changeInstance: PHChange) {
        syncSoon(delay: 5)
    }

    // MARK: running

    func syncSoon(delay: TimeInterval) {
        onMain {
            self.debounce?.cancel()
            let w = DispatchWorkItem { self.syncNow() }
            self.debounce = w
            DispatchQueue.main.asyncAfter(deadline: .now() + delay, execute: w)
        }
    }

    /// Starts an upload run in the app (if one isn't already going).
    func syncNow(userAsked: Bool = false) {
        onMain {
            let p = Prefs.shared
            guard p.isConfigured, !p.paused else { return }
            if userAsked, self.startContinued() { return }
            guard self.current == nil, !self.continuedRunning.get() else { return }
            // If the user leaves the app mid-upload, ask iOS for time to finish.
            let bg = Locked(UIBackgroundTaskIdentifier.invalid)
            func endBackground() {
                let id = bg.mutate { v -> UIBackgroundTaskIdentifier in let old = v; v = .invalid; return old }
                if id != .invalid { UIApplication.shared.endBackgroundTask(id) }
            }
            let task = Task {
                _ = await SyncEngine().run()
                onMain {
                    self.current = nil
                    endBackground()
                }
            }
            bg.set(UIApplication.shared.beginBackgroundTask(withName: "upload") {
                task.cancel() // iOS wants the time back; the rest continues later
                endBackground()
            })
            self.current = task
        }
    }

    func stopAll() {
        onMain {
            self.current?.cancel()
            self.current = nil
            BGTaskScheduler.shared.cancelAllTaskRequests()
        }
    }

    /// Called when the app goes to the background.
    func appDidEnterBackground() {
        scheduleBackground()
        // Photos still waiting: hand the work to a task iOS lets finish (iOS 26+).
        let p = Prefs.shared
        if p.isConfigured, !p.paused, Db.shared.pendingCount(includeVideos: p.includeVideos) > 0 {
            _ = startContinued()
        }
    }

    // MARK: background refresh / processing

    func scheduleBackground() {
        let p = Prefs.shared
        guard p.isConfigured, !p.paused else {
            BGTaskScheduler.shared.cancelAllTaskRequests()
            return
        }
        let refresh = BGAppRefreshTaskRequest(identifier: Self.refreshId)
        refresh.earliestBeginDate = Date(timeIntervalSinceNow: 15 * 60)
        try? BGTaskScheduler.shared.submit(refresh)

        let processing = BGProcessingTaskRequest(identifier: Self.processingId)
        processing.requiresNetworkConnectivity = true
        processing.requiresExternalPower = p.chargingOnly
        processing.earliestBeginDate = Date(timeIntervalSinceNow: 5 * 60)
        try? BGTaskScheduler.shared.submit(processing)
    }

    private func runBackgroundTask(_ task: BGTask) {
        scheduleBackground() // ask for the next one
        // Stop any in-app run so the two don't fight; the background run picks up from there.
        let work = Task { () -> SyncEngine.Outcome in
            while SyncEngine.isBusy { try? await Task.sleep(nanoseconds: 500_000_000) }
            return await SyncEngine().run()
        }
        task.expirationHandler = { work.cancel() }
        Task {
            let out = await work.value
            if case .fatal = out { task.setTaskCompleted(success: false) } else { task.setTaskCompleted(success: true) }
        }
    }

    // MARK: iOS 26 continued processing

    /// Returns true when iOS accepted a background upload task that runs to the end.
    private func startContinued() -> Bool {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *) { return submitContinued() }
        #endif
        return false
    }

    #if compiler(>=6.2)
    @available(iOS 26.0, *)
    private func submitContinued() -> Bool {
        guard !continuedRunning.get() else { return true }
        let id = "\(Self.continuedPrefix).\(UUID().uuidString)"
        let registered = BGTaskScheduler.shared.register(forTaskWithIdentifier: id, using: nil) { task in
            guard let task = task as? BGContinuedProcessingTask else {
                task.setTaskCompleted(success: false)
                return
            }
            self.continuedRunning.set(true)
            task.progress.totalUnitCount = 1000
            let work = Task { () -> SyncEngine.Outcome in
                // Let an in-app run that is just finishing step aside.
                self.onMainSync { self.current?.cancel() }
                while SyncEngine.isBusy { try? await Task.sleep(nanoseconds: 300_000_000) }
                return await SyncEngine { p in
                    task.updateTitle(p.title, subtitle: p.subtitle)
                    let whole = Double(p.done) + p.fraction
                    task.progress.completedUnitCount = Int64(min(1000, whole / Double(max(1, p.total)) * 1000))
                }.run()
            }
            task.expirationHandler = { work.cancel() }
            Task {
                let out = await work.value
                self.continuedRunning.set(false)
                task.progress.completedUnitCount = 1000
                if case .fatal = out { task.setTaskCompleted(success: false) } else { task.setTaskCompleted(success: true) }
            }
        }
        guard registered else { return false }
        let req = BGContinuedProcessingTaskRequest(identifier: id, title: "Gallery Sync", subtitle: "ছবি Telegram-এ যাচ্ছে")
        req.strategy = .fail // if iOS can't start it now, upload in the app instead
        do {
            try BGTaskScheduler.shared.submit(req)
            return true
        } catch {
            return false
        }
    }
    #endif

    private func onMainSync(_ f: () -> Void) {
        if Thread.isMainThread { f() } else { DispatchQueue.main.sync(execute: f) }
    }
}
