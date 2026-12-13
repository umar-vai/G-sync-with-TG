import SwiftUI
import UIKit
import UserNotifications

@main
struct GallerySyncApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var delegate
    @StateObject private var model = AppModel()
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup {
            RootView()
                .environmentObject(model)
        }
        .onChange(of: phase) { _, p in
            switch p {
            case .active: model.onResume()
            case .background: Scheduler.shared.appDidEnterBackground()
            default: break
            }
        }
    }
}

final class AppDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    func application(_ application: UIApplication,
                     didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        // Background tasks must be registered before launch finishes.
        Scheduler.shared.registerTasks()
        Scheduler.shared.start()
        UNUserNotificationCenter.current().delegate = self
        return true
    }

    // Show alerts even while the app is open.
    func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification,
                                withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void) {
        completionHandler([.banner, .list])
    }
}

struct RootView: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        let dark: Bool = {
            switch model.themeMode {
            case .system: return scheme == .dark
            case .light: return false
            case .dark, .black: return true
            }
        }()
        let pal = Palette.make(mode: model.themeMode, accent: model.accent, dark: dark)
        Group {
            if model.setupDone {
                MainTabs()
            } else {
                SetupView()
            }
        }
        .environment(\.palette, pal)
        .tint(pal.accent)
        .preferredColorScheme(model.themeMode == .system ? nil : (dark ? .dark : .light))
    }
}

struct MainTabs: View {
    @StateObject private var gallery = GalleryModel()
    @State private var tab = 0

    var body: some View {
        TabView(selection: $tab) {
            HomeView()
                .tabItem { Label("ব্যাকআপ", systemImage: "icloud.and.arrow.up") }
                .tag(0)
            GalleryView(model: gallery)
                .tabItem { Label("গ্যালারি", systemImage: "photo.on.rectangle") }
                .tag(1)
            SettingsView()
                .tabItem { Label("সেটিংস", systemImage: "gearshape") }
                .tag(2)
        }
        .minimizingTabBar()
    }
}
