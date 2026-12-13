import SwiftUI

struct SettingsView: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.palette) private var pal
    @Environment(\.scenePhase) private var phase
    @State private var confirmLogout = false
    @State private var refreshOn = UIApplication.shared.backgroundRefreshStatus == .available
    @State private var toast: String?

    var body: some View {
        let p = model.prefs // settings are re-read whenever model.settingsVersion changes
        NavigationStack {
            List {
                Section("দেখতে কেমন") { AppearancePicker() }

                Section("আপলোড") {
                    toggle("wifi", "শুধু Wi-Fi-তে", "মোবাইল ডাটা খরচ হবে না", p.wifiOnly, reschedule: true) { $0.wifiOnly = $1 }
                    toggle("bolt.fill", "শুধু চার্জে থাকলে", "ব্যাটারি বাঁচাতে", p.chargingOnly, reschedule: true) { $0.chargingOnly = $1 }
                    toggle("sparkles", "অরিজিনাল কোয়ালিটি", "ফাইল হিসেবে পাঠাবে, কোনো কমপ্রেশন নেই", p.originalQuality) { $0.originalQuality = $1 }
                    toggle("livephoto", "Live Photo হুবহু", "আসল ছবি + ভিডিও অংশ দুটোই যাবে, ফেরত আনলে Live Photo-ই হবে", p.keepLivePhotos) { $0.keepLivePhotos = $1 }
                    toggle("video", "ভিডিও আপলোড", "ভিডিওগুলোও ব্যাকআপ হবে (২ GB পর্যন্ত)", p.includeVideos, reschedule: true) { $0.includeVideos = $1 }
                    toggle("text.alignleft", "নাম ও তারিখ লিখুন", "প্রতিটা ছবির নিচে ফাইলের নাম আর তারিখ", p.addCaption) { $0.addCaption = $1 }
                    toggle("folder.badge.plus", "নতুন অ্যালবাম নিজে থেকে চালু", "নতুন অ্যালবাম পেলেই তার সেকশন খুলে আপলোড শুরু", p.newFoldersEnabled) { $0.newFoldersEnabled = $1 }
                }

                Section("ফাইল") {
                    if !p.backupExisting {
                        action("clock.arrow.circlepath", "পুরোনো ছবিগুলোও আপলোড করুন", "সেটআপের আগের ছবি ও ভিডিও যোগ হবে") { model.includeOldMedia() }
                    }
                    action("arrow.clockwise", "ব্যর্থ ফাইল আবার চেষ্টা করুন", "যেগুলো আপলোড হয়নি সেগুলো আবার পাঠাবে") { model.retryFailed() }
                }

                Section {
                    action("arrow.triangle.2.circlepath", "Background App Refresh",
                           refreshOn ? "চালু আছে ✓" : "বন্ধ — অ্যাপ বন্ধ থাকলে iPhone আপলোড করতে দেবে না") { openSystemSettings() }
                } header: {
                    Text("ফোন")
                } footer: {
                    Text("iPhone কোনো অ্যাপকে সবসময় ব্যাকগ্রাউন্ডে চলতে দেয় না। দ্রুত পুরো ব্যাকআপের জন্য অ্যাপ খুলে \"এখনই সিঙ্ক\" চাপুন: iOS 26-এ তারপর অ্যাপ থেকে বেরিয়ে গেলেও বা স্ক্রিন বন্ধ করলেও আপলোড শেষ পর্যন্ত চলতে থাকে। বাকিটা iPhone নিজে সুযোগমতো (সাধারণত রাতে চার্জে থাকলে) করে নেয়।")
                }

                Section("জায়গা") {
                    action("trash", "গ্যালারির ক্যাশ খালি করুন", "গ্যালারিতে দেখা ছবির কপি মুছবে। Telegram-এ রাখা ছবি থাকবে") {
                        Task {
                            await CloudGallery.trimCache(maxBytes: 0)
                            toast = "ক্যাশ খালি করা হলো"
                        }
                    }
                }

                Section {
                    info("অ্যাকাউন্ট", p.accountName.isEmpty ? "—" : p.accountName)
                    info("নম্বর", p.accountPhone.isEmpty ? "—" : "+\(p.accountPhone)")
                    info("গ্রুপ", p.chatTitle)
                    info("ভার্সন", Build.version)
                    Button(role: .destructive) { confirmLogout = true } label: {
                        Label("লগ আউট", systemImage: "rectangle.portrait.and.arrow.right")
                    }
                } header: {
                    Text("Telegram")
                } footer: {
                    Text("ছবি আর ভিডিও আপনার ফোন থেকে সরাসরি আপনার Telegram অ্যাকাউন্টে যায়, মাঝখানে অন্য কোনো সার্ভার নেই। ২ GB-এর বড় ফাইল (Premium থাকলে ৪ GB) Telegram নেয় না।")
                }
            }
            .scrollContentBackground(.hidden)
            .background(pal.background.ignoresSafeArea())
            .navigationTitle("সেটিংস")
            .overlay(alignment: .bottom) {
                if let toast {
                    Text(toast).font(.subheadline).padding(.horizontal, 16).padding(.vertical, 12)
                        .liquidGlass(Capsule())
                        .padding(.bottom, 12)
                        .task { try? await Task.sleep(nanoseconds: 2_000_000_000); self.toast = nil }
                }
            }
        }
        .onChange(of: phase) { _, ph in
            if ph == .active { refreshOn = UIApplication.shared.backgroundRefreshStatus == .available }
        }
        .alert("লগ আউট করবেন?", isPresented: $confirmLogout) {
            Button("লগ আউট", role: .destructive) { model.logOut() }
            Button("না", role: .cancel) {}
        } message: {
            Text("ব্যাকআপ বন্ধ হবে আর অ্যাপের হিসাব মুছে যাবে। Telegram-এ যা আপলোড হয়েছে সেগুলো Gallery-তেই থাকবে।")
        }
    }

    private func toggle(_ icon: String, _ title: String, _ text: String, _ value: Bool, reschedule: Bool = false,
                        _ set: @escaping (Prefs, Bool) -> Void) -> some View {
        Toggle(isOn: Binding(get: { value }, set: { v in model.updateSetting(reschedule: reschedule) { set($0, v) } })) {
            row(icon, title, text)
        }
        .listRowBackground(pal.card)
    }

    private func action(_ icon: String, _ title: String, _ text: String, _ run: @escaping () -> Void) -> some View {
        Button(action: run) { row(icon, title, text) }
            .buttonStyle(.plain)
            .listRowBackground(pal.card)
    }

    private func row(_ icon: String, _ title: String, _ text: String) -> some View {
        HStack(spacing: 14) {
            Image(systemName: icon).foregroundStyle(pal.accent).frame(width: 26)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.body.weight(.medium))
                Text(text).font(.footnote).foregroundStyle(.secondary)
            }
        }
        .padding(.vertical, 2)
    }

    private func info(_ label: String, _ value: String) -> some View {
        HStack {
            Text(label)
            Spacer()
            Text(value).foregroundStyle(.secondary)
        }
        .listRowBackground(pal.card)
    }
}

private struct AppearancePicker: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.palette) private var pal

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("থিম").font(.body.weight(.medium))
            LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 8) {
                ForEach(ThemeMode.allCases) { m in modeChip(m) }
            }
            Text("রং").font(.body.weight(.medium)).padding(.top, 6)
            HStack {
                ForEach(Accent.allCases) { a in
                    accentDot(a)
                    if a != Accent.allCases.last { Spacer() }
                }
            }
            Text("বেছে নেওয়া রং: \(model.accent.label)").font(.footnote).foregroundStyle(.secondary)
        }
        .padding(.vertical, 6)
        .listRowBackground(pal.card)
    }

    private func modeChip(_ m: ThemeMode) -> some View {
        let selected = model.themeMode == m
        let (bg, fg): (Color, Color) = {
            switch m {
            case .system: return (Color(.tertiarySystemFill), .primary)
            case .light: return (Color(hex: 0xF6F7FB), Color(hex: 0x12152A))
            case .dark: return (Color(hex: 0x181B2C), Color(hex: 0xECEEF7))
            case .black: return (.black, Color(hex: 0xECEEF7))
            }
        }()
        return Button { model.chooseTheme(m) } label: {
            HStack(spacing: 6) {
                if selected { Image(systemName: "checkmark").font(.caption.bold()) }
                Text(m.label).font(.subheadline.weight(.medium))
            }
            .foregroundStyle(fg)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 12)
            .background(bg, in: RoundedRectangle(cornerRadius: 14))
            .overlay(RoundedRectangle(cornerRadius: 14).stroke(selected ? pal.accent : pal.border, lineWidth: selected ? 2 : 1))
        }
        .buttonStyle(.plain)
    }

    private func accentDot(_ a: Accent) -> some View {
        let selected = model.accent == a
        let c = a.color(dark: pal.dark)
        return Button { model.chooseAccent(a) } label: {
            ZStack {
                Circle().fill(c).padding(selected ? 5 : 0)
                if selected {
                    Circle().stroke(Color.primary, lineWidth: 3)
                    Image(systemName: "checkmark").font(.caption.bold()).foregroundStyle(pal.dark ? Color(hex: 0x0B0F1F) : .white)
                }
            }
            .frame(width: 44, height: 44)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(a.label)
    }
}
