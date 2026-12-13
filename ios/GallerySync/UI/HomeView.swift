import Photos
import SwiftUI

struct HomeView: View {
    @EnvironmentObject private var model: AppModel
    @ObservedObject private var sync = SyncState.shared
    @Environment(\.palette) private var pal

    var body: some View {
        let live = sync.state
        ScrollView {
            VStack(spacing: 12) {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Gallery Sync").font(.title2.bold())
                        Text("Telegram → \(model.prefs.chatTitle)").font(.subheadline).foregroundStyle(.secondary)
                    }
                    Spacer()
                    Button("খুলুন") { model.openGallery() }.liquidGlassButton()
                }
                StatusCard(live: live)
                if !model.lastError.isEmpty && !live.running {
                    ErrorBanner(text: model.lastError) { model.syncNow() }
                }
                if Permissions.hasLimited {
                    LimitedBanner()
                }
                StatsRow(s: model.summary)
                HStack(spacing: 8) {
                    Text("ফোল্ডার").font(.headline)
                    Text("\(model.folders.count)").foregroundStyle(.secondary)
                    Spacer()
                }
                .padding(.top, 8)
                .padding(.leading, 4)
                if model.folders.isEmpty {
                    Text("ফোল্ডার খোঁজা হচ্ছে…").foregroundStyle(.secondary).frame(maxWidth: .infinity, alignment: .leading).padding(4)
                }
                ForEach(model.folders) { f in
                    FolderRow(f: f, active: live.running && live.folderName == f.folder.name) {
                        model.setFolderEnabled(f.folder.bucketId, $0)
                    }
                }
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 8)
        }
        .background(pal.background.ignoresSafeArea())
    }
}

private struct StatusCard: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.palette) private var pal
    let live: LiveState

    var body: some View {
        let s = model.summary
        let on = pal.onAccent
        let target = s.target
        let fraction = target > 0 ? Double(s.done) / Double(target) : 0
        let allDone = target > 0 && s.pending == 0 && s.failed == 0
        let (title, sub): (String, String) = {
            if model.paused { return ("ব্যাকআপ বন্ধ আছে", "চালু করলে আবার শুরু হবে") }
            if live.waitingSec > 0 { return ("একটু বিরতি", "Telegram \(live.waitingSec) সেকেন্ড অপেক্ষা করতে বলেছে") }
            if live.running, let file = live.fileName { return ("আপলোড হচ্ছে", "\(live.folderName ?? "") · \(file)") }
            if live.running { return ("খোঁজা হচ্ছে", live.phase) }
            if allDone { return ("সব ব্যাকআপ হয়ে গেছে", lastSyncText) }
            if target == 0 { return ("প্রস্তুত", "ছবি খোঁজা হচ্ছে…") }
            return ("\(s.pending)টি বাকি আছে", waitingReason)
        }()

        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 18) {
                ZStack {
                    Circle().stroke(on.opacity(0.18), lineWidth: 9)
                    Circle()
                        .trim(from: 0, to: fraction)
                        .stroke(on, style: StrokeStyle(lineWidth: 9, lineCap: .round))
                        .rotationEffect(.degrees(-90))
                        .animation(.easeInOut, value: fraction)
                    if allDone {
                        Image(systemName: "checkmark.circle.fill").font(.system(size: 34)).foregroundStyle(on)
                    } else {
                        Text("\(Int(fraction * 100))%").font(.system(size: 22, weight: .bold)).foregroundStyle(on)
                    }
                }
                .frame(width: 92, height: 92)
                VStack(alignment: .leading, spacing: 4) {
                    Text(title).font(.title3.bold()).foregroundStyle(on)
                    Text(sub).font(.subheadline).foregroundStyle(on.opacity(0.85)).lineLimit(2)
                    Text("\(s.done) / \(target) ফাইল").font(.footnote.weight(.medium)).foregroundStyle(on.opacity(0.85)).padding(.top, 2)
                }
                Spacer(minLength: 0)
            }
            if live.running && live.fileName != nil {
                Bar(value: live.progress, color: on, track: on.opacity(0.2), height: 6).padding(.top, 16)
            }
            GlassGroup(spacing: 10) { HStack(spacing: 10) {
                Button {
                    model.syncNow()
                } label: {
                    Label(live.running ? "চলছে…" : "এখনই সিঙ্ক", systemImage: "arrow.triangle.2.circlepath")
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 12)
                        .foregroundStyle(model.paused || live.running ? on.opacity(0.7) : pal.accent)
                        .liquidGlass(RoundedRectangle(cornerRadius: 14, style: .continuous),
                                     tint: model.paused || live.running ? nil : on, interactive: true)
                }
                .disabled(model.paused || live.running)
                Button {
                    model.togglePause()
                } label: {
                    Label(model.paused ? "চালু করুন" : "থামান", systemImage: model.paused ? "play.fill" : "pause.fill")
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 12)
                        .foregroundStyle(on)
                        .liquidGlass(RoundedRectangle(cornerRadius: 14, style: .continuous), interactive: true, clear: true)
                }
            } }
            .buttonStyle(.plain)
            .font(.subheadline.weight(.semibold))
            .padding(.top, 16)
        }
        .padding(20)
        .background(pal.accent, in: RoundedRectangle(cornerRadius: 28, style: .continuous))
    }

    private var waitingReason: String {
        let p = model.prefs
        if !model.lastError.isEmpty { return "একটা সমস্যায় থেমে আছে — নিচে দেখুন" }
        if p.wifiOnly && p.chargingOnly { return "Wi-Fi আর চার্জিং-এর অপেক্ষায়" }
        if p.wifiOnly { return "Wi-Fi পেলেই আপলোড শুরু হবে" }
        if p.chargingOnly { return "চার্জে দিলে আপলোড শুরু হবে" }
        return "অ্যাপ খুললে বা \"এখনই সিঙ্ক\" চাপলে আপলোড হবে"
    }

    private var lastSyncText: String {
        let at = model.prefs.lastSyncAt
        return at == 0 ? "নতুন ছবি এলেই আপলোড হবে" : "শেষ সিঙ্ক " + Dates.relative(Date(timeIntervalSince1970: at))
    }
}

private struct ErrorBanner: View {
    let text: String
    let onRetry: () -> Void
    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: "exclamationmark.circle").foregroundStyle(.red)
            Text(text).font(.subheadline).frame(maxWidth: .infinity, alignment: .leading)
            Button("আবার চেষ্টা", action: onRetry).font(.subheadline.weight(.semibold))
        }
        .padding(14)
        .background(Color.red.opacity(0.12), in: RoundedRectangle(cornerRadius: 18))
    }
}

private struct LimitedBanner: View {
    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: "photo.badge.exclamationmark").foregroundStyle(Color.warning)
            Text("আপনি শুধু কিছু ছবির অনুমতি দিয়েছেন। সব ছবি ব্যাকআপ করতে সেটিংসে \"Full Access\" দিন।")
                .font(.subheadline).frame(maxWidth: .infinity, alignment: .leading)
            Button("খুলুন") { openSystemSettings() }.font(.subheadline.weight(.semibold))
        }
        .padding(14)
        .background(Color.warning.opacity(0.12), in: RoundedRectangle(cornerRadius: 18))
    }
}

private struct StatsRow: View {
    let s: Summary
    @Environment(\.palette) private var pal
    var body: some View {
        HStack(spacing: 10) {
            stat("\(s.done)", "আপলোড হয়েছে", .success)
            stat("\(s.pending)", "বাকি", pal.accent)
            stat("\(s.tooLarge + s.failed)", "বাদ পড়েছে", s.tooLarge + s.failed > 0 ? .warning : .secondary)
        }
    }
    private func stat(_ value: String, _ label: String, _ color: Color) -> some View {
        CardBox(radius: 18) {
            VStack(alignment: .leading, spacing: 2) {
                Text(value).font(.title3.bold()).foregroundStyle(color)
                Text(label).font(.caption).foregroundStyle(.secondary).lineLimit(1)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 12)
        }
    }
}

private struct FolderRow: View {
    let f: FolderStat
    let active: Bool
    let onToggle: (Bool) -> Void
    @Environment(\.palette) private var pal

    var body: some View {
        let target = f.done + f.pending + f.failed
        let p = target > 0 ? Double(f.done) / Double(target) : 1
        CardBox(highlighted: active) {
            HStack(spacing: 14) {
                ZStack {
                    RoundedRectangle(cornerRadius: 14).fill(Color(.tertiarySystemFill))
                    Image(systemName: "folder").foregroundStyle(.secondary)
                    if let key = f.coverKey { AssetThumb(key: key) }
                }
                .frame(width: 56, height: 56)
                .clipShape(RoundedRectangle(cornerRadius: 14))
                VStack(alignment: .leading, spacing: 4) {
                    Text(f.folder.name).font(.subheadline.weight(.semibold)).lineLimit(1)
                    Text(detail(target)).font(.caption).foregroundStyle(.secondary)
                    if f.folder.enabled && target > 0 {
                        Bar(value: p, color: p >= 1 ? .success : pal.accent, track: Color(.tertiarySystemFill)).padding(.top, 4)
                    }
                    if f.tooLarge > 0 && f.folder.enabled {
                        Text("\(f.tooLarge)টি ফাইল ২ GB-এর বড়, Telegram নেয় না").font(.caption2).foregroundStyle(Color.warning)
                    }
                }
                if active { Image(systemName: "icloud.and.arrow.up").foregroundStyle(pal.accent) }
                Toggle("", isOn: Binding(get: { f.folder.enabled }, set: onToggle)).labelsHidden()
            }
            .padding(12)
        }
    }

    private func detail(_ target: Int) -> String {
        if !f.folder.enabled { return "বন্ধ · \(f.total)টি ফাইল" }
        if target == 0 && f.ignored > 0 { return "নতুন ছবির অপেক্ষায়" }
        if f.pending == 0 && f.failed == 0 { return "\(f.done)টি · সব আপলোড হয়েছে" }
        return "\(f.done) / \(target) আপলোড হয়েছে"
    }
}

/// A small picture of a photo in the iPhone's library.
struct AssetThumb: View {
    let key: String
    @State private var image: UIImage?
    var body: some View {
        ZStack {
            if let image { Image(uiImage: image).resizable().scaledToFill() }
        }
        .task(id: key) {
            guard let asset = PHAsset.fetchAssets(withLocalIdentifiers: [key], options: nil).firstObject else { return }
            let o = PHImageRequestOptions()
            o.deliveryMode = .opportunistic
            o.isNetworkAccessAllowed = false
            o.resizeMode = .fast
            PHImageManager.default().requestImage(for: asset, targetSize: CGSize(width: 168, height: 168),
                                                  contentMode: .aspectFill, options: o) { img, _ in
                if let img { self.image = img }
            }
        }
    }
}
