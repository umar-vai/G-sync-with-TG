import AVKit
import PhotosUI
import SwiftUI

/// Full-screen viewer: swipe between items, pinch to zoom, play videos and Live Photos, save to the phone.
struct ViewerView: View {
    @ObservedObject var model: GalleryModel
    @State var index: Int
    @State private var chrome = true
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            TabView(selection: $index) {
                ForEach(Array(model.items.enumerated()), id: \.element.messageId) { i, item in
                    page(item, active: i == index).tag(i)
                }
            }
            .tabViewStyle(.page(indexDisplayMode: .never))
            .ignoresSafeArea()
            if chrome, model.items.indices.contains(index) {
                ViewerChrome(item: model.items[index]) { dismiss() }
                    .transition(.opacity)
            }
        }
        .statusBarHidden(!chrome)
        .onChange(of: index) { _, i in
            if i >= model.items.count - 5 { model.loadMore() }
        }
    }

    @ViewBuilder
    private func page(_ item: CloudItem, active: Bool) -> some View {
        let toggle = { withAnimation { chrome.toggle() } }
        if item.isVideo {
            VideoPage(item: item, active: active)
        } else if item.isLive {
            LivePage(item: item, onTap: toggle)
        } else {
            PhotoPage(item: item, onTap: toggle)
        }
    }
}

private struct ViewerChrome: View {
    let item: CloudItem
    let onBack: () -> Void
    @State private var saving: Double?
    @State private var toast: String?

    var body: some View {
        VStack {
            HStack(spacing: 12) {
                Button(action: onBack) {
                    Image(systemName: "chevron.left").font(.body.weight(.semibold)).foregroundStyle(.white)
                        .frame(width: 44, height: 44)
                        .liquidGlass(Circle(), interactive: true, clear: true)
                }
                .buttonStyle(.plain)
                VStack(alignment: .leading, spacing: 2) {
                    Text(Dates.long(item.takenAt)).font(.subheadline.weight(.semibold)).foregroundStyle(.white)
                    Text(badge).font(.caption).foregroundStyle(.white.opacity(0.8))
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 6)
                .liquidGlass(Capsule(), clear: true)
                Spacer()
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 6)
            Spacer()
            if let toast {
                Text(toast).font(.subheadline).foregroundStyle(.white).padding(.horizontal, 16).padding(.vertical, 12)
                    .liquidGlass(Capsule()).padding(.bottom, 8)
            }
            Button(action: save) {
                Label(saving.map { "নামানো হচ্ছে \(Int($0 * 100))%" } ?? "ফোনে সেভ করুন", systemImage: "square.and.arrow.down")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 22).padding(.vertical, 14)
                    .liquidGlass(Capsule(), interactive: true, clear: true)
            }
            .buttonStyle(.plain)
            .disabled(saving != nil)
            .padding(.bottom, 24)
        }
    }

    private var badge: String {
        if item.isLive { return "Live Photo · আসল ফাইল" }
        return item.isOriginal ? "আসল ফাইল" : "Telegram-এ আছে"
    }

    private func save() {
        saving = 0
        Task {
            do {
                guard let path = await CloudGallery.fetch(item.full, progress: { p in Task { @MainActor in saving = p * (item.isLive ? 0.6 : 1) } }) else {
                    throw TgError(code: 0, message: "নামানো যায়নি")
                }
                var paired: String?
                if let v = item.pairedVideo {
                    paired = await CloudGallery.fetch(v, progress: { p in Task { @MainActor in saving = 0.6 + p * 0.4 } })
                }
                try await CloudGallery.saveToPhone(item, path: path, pairedPath: paired)
                await show("ফোনের Photos-এ রাখা হলো: \(item.fileName)")
            } catch {
                await show("সেভ করা যায়নি: \(error.localizedDescription)")
            }
        }
    }

    @MainActor
    private func show(_ text: String) async {
        saving = nil
        toast = text
        try? await Task.sleep(nanoseconds: 2_500_000_000)
        if toast == text { toast = nil }
    }
}

// MARK: pages

private struct PhotoPage: View {
    let item: CloudItem
    let onTap: () -> Void
    @State private var image: UIImage?
    @State private var progress: Double?

    var body: some View {
        ZStack {
            if let image {
                ZoomableImage(image: image, onTap: onTap)
            } else {
                CloudThumb(item: item, fit: true).onTapGesture(perform: onTap)
                if let progress { ProgressView(value: progress).tint(.white).frame(width: 140) }
            }
        }
        .task(id: item.messageId) {
            for await d in CloudGallery.download(item.full) {
                if let p = d.path {
                    image = await ImageLoader.load(p, maxPixel: 4096, useCache: false)
                    progress = nil
                } else {
                    progress = d.progress
                }
            }
        }
    }
}

private struct LivePage: View {
    let item: CloudItem
    let onTap: () -> Void
    @State private var live: PHLivePhoto?
    @State private var progress: Double?

    var body: some View {
        ZStack {
            if let live {
                LivePhotoView(live: live).onTapGesture(perform: onTap)
            } else {
                CloudThumb(item: item, fit: true).onTapGesture(perform: onTap)
                if let progress { ProgressView(value: progress).tint(.white).frame(width: 140) }
            }
            VStack {
                HStack {
                    Label("LIVE", systemImage: "livephoto").font(.caption.weight(.bold)).foregroundStyle(.white)
                        .padding(.horizontal, 10).padding(.vertical, 5)
                        .liquidGlass(Capsule(), clear: true)
                    Spacer()
                }
                Spacer()
            }
            .padding(.top, 70)
            .padding(.leading, 16)
        }
        .task(id: item.messageId) {
            guard let video = item.pairedVideo else { return }
            progress = 0
            guard let photoPath = await CloudGallery.fetch(item.full, progress: { p in Task { @MainActor in progress = p * 0.5 } }),
                  let videoPath = await CloudGallery.fetch(video, progress: { p in Task { @MainActor in progress = 0.5 + p * 0.5 } })
            else { return }
            live = await Self.makeLive(photo: photoPath, video: videoPath)
            progress = nil
        }
    }

    static func makeLive(photo: String, video: String) async -> PHLivePhoto? {
        await withCheckedContinuation { (c: CheckedContinuation<PHLivePhoto?, Never>) in
            let done = Locked(false)
            PHLivePhoto.request(withResourceFileURLs: [URL(fileURLWithPath: photo), URL(fileURLWithPath: video)],
                                placeholderImage: nil, targetSize: .zero, contentMode: .aspectFit) { live, info in
                let degraded = (info[PHLivePhotoInfoIsDegradedKey] as? Bool) ?? false
                if degraded && live != nil && info[PHLivePhotoInfoErrorKey] == nil { return } // the final one follows
                let first = done.mutate { d -> Bool in defer { d = true }; return !d }
                if first { c.resume(returning: live) }
            }
        }
    }
}

private struct LivePhotoView: UIViewRepresentable {
    let live: PHLivePhoto
    func makeUIView(context: Context) -> PHLivePhotoView {
        let v = PHLivePhotoView()
        v.contentMode = .scaleAspectFit
        v.livePhoto = live
        v.startPlayback(with: .hint) // a short wiggle shows it's alive; press and hold to play
        return v
    }
    func updateUIView(_ v: PHLivePhotoView, context: Context) {
        if v.livePhoto !== live { v.livePhoto = live }
    }
}

private struct VideoPage: View {
    let item: CloudItem
    let active: Bool
    @State private var player: AVPlayer?
    @State private var progress: Double?

    var body: some View {
        ZStack {
            if let player {
                VideoPlayer(player: player)
            } else {
                CloudThumb(item: item, fit: true)
                if let progress {
                    VStack(spacing: 10) {
                        ProgressView(value: progress).tint(.white).frame(width: 160)
                        Text("ভিডিও নামানো হচ্ছে \(Int(progress * 100))%").foregroundStyle(.white).font(.subheadline)
                    }
                } else {
                    Button(action: start) {
                        Image(systemName: "play.fill").font(.system(size: 34)).foregroundStyle(.white)
                            .frame(width: 80, height: 80).liquidGlass(Circle(), interactive: true, clear: true)
                    }
                    .buttonStyle(.plain)
                }
            }
        }
        .onChange(of: active) { _, a in if !a { player?.pause() } }
    }

    private func start() {
        progress = 0
        Task {
            guard let path = await CloudGallery.fetch(item.full, progress: { p in Task { @MainActor in progress = p } }) else {
                progress = nil
                return
            }
            let p = AVPlayer(url: URL(fileURLWithPath: path))
            player = p
            progress = nil
            p.play()
        }
    }
}

/// Pinch and double-tap zoom.
private struct ZoomableImage: UIViewRepresentable {
    let image: UIImage
    let onTap: () -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onTap: onTap) }

    func makeUIView(context: Context) -> UIScrollView {
        let sv = UIScrollView()
        sv.minimumZoomScale = 1
        sv.maximumZoomScale = 5
        sv.bouncesZoom = true
        sv.showsVerticalScrollIndicator = false
        sv.showsHorizontalScrollIndicator = false
        sv.delegate = context.coordinator
        sv.backgroundColor = .clear
        let iv = UIImageView(image: image)
        iv.contentMode = .scaleAspectFit
        iv.translatesAutoresizingMaskIntoConstraints = false
        sv.addSubview(iv)
        NSLayoutConstraint.activate([
            iv.widthAnchor.constraint(equalTo: sv.frameLayoutGuide.widthAnchor),
            iv.heightAnchor.constraint(equalTo: sv.frameLayoutGuide.heightAnchor),
            iv.leadingAnchor.constraint(equalTo: sv.contentLayoutGuide.leadingAnchor),
            iv.trailingAnchor.constraint(equalTo: sv.contentLayoutGuide.trailingAnchor),
            iv.topAnchor.constraint(equalTo: sv.contentLayoutGuide.topAnchor),
            iv.bottomAnchor.constraint(equalTo: sv.contentLayoutGuide.bottomAnchor),
        ])
        context.coordinator.imageView = iv
        let double = UITapGestureRecognizer(target: context.coordinator, action: #selector(Coordinator.doubleTap(_:)))
        double.numberOfTapsRequired = 2
        sv.addGestureRecognizer(double)
        let single = UITapGestureRecognizer(target: context.coordinator, action: #selector(Coordinator.singleTap))
        single.require(toFail: double)
        sv.addGestureRecognizer(single)
        return sv
    }

    func updateUIView(_ sv: UIScrollView, context: Context) {
        context.coordinator.imageView?.image = image
    }

    final class Coordinator: NSObject, UIScrollViewDelegate {
        weak var imageView: UIImageView?
        let onTap: () -> Void
        init(onTap: @escaping () -> Void) { self.onTap = onTap }

        func viewForZooming(in scrollView: UIScrollView) -> UIView? { imageView }

        @objc func singleTap() { onTap() }

        @objc func doubleTap(_ g: UITapGestureRecognizer) {
            guard let sv = g.view as? UIScrollView else { return }
            if sv.zoomScale > 1 {
                sv.setZoomScale(1, animated: true)
            } else {
                let p = g.location(in: imageView)
                sv.zoom(to: CGRect(x: p.x - 60, y: p.y - 60, width: 120, height: 120), animated: true)
            }
        }
    }
}
