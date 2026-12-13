import ImageIO
import SwiftUI

/// Loads pictures from disk, shrunk to the size they are shown at.
enum ImageLoader {
    private static let cache = NSCache<NSString, UIImage>()

    static func load(_ path: String, maxPixel: Int, useCache: Bool = true) async -> UIImage? {
        let key = "\(path)#\(maxPixel)" as NSString
        if useCache, let hit = cache.object(forKey: key) { return hit }
        let img: UIImage? = await Task.detached(priority: .userInitiated) { () -> UIImage? in
            guard let src = CGImageSourceCreateWithURL(URL(fileURLWithPath: path) as CFURL, nil) else { return nil }
            let opts: [CFString: Any] = [
                kCGImageSourceCreateThumbnailFromImageAlways: true,
                kCGImageSourceCreateThumbnailWithTransform: true,
                kCGImageSourceThumbnailMaxPixelSize: maxPixel,
            ]
            guard let cg = CGImageSourceCreateThumbnailAtIndex(src, 0, opts as CFDictionary) else { return nil }
            return UIImage(cgImage: cg)
        }.value
        if useCache, let img { cache.setObject(img, forKey: key) }
        return img
    }
}

struct GalleryView: View {
    @ObservedObject var model: GalleryModel
    @Environment(\.palette) private var pal

    var body: some View {
        let columns = Array(repeating: GridItem(.flexible(), spacing: 2), count: model.columns)
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 0, pinnedViews: []) {
                header
                ForEach(model.sections) { section in
                    Text(section.label)
                        .font(.subheadline.weight(.semibold))
                        .padding(.horizontal, 16)
                        .padding(.top, 16)
                        .padding(.bottom, 6)
                    LazyVGrid(columns: columns, spacing: 2) {
                        ForEach(section.entries) { e in
                            Tile(item: e.item)
                                .onTapGesture { model.viewing = e.index }
                                .onAppear { if e.index >= model.items.count - 24 { model.loadMore() } }
                        }
                    }
                }
                footer
            }
        }
        .background(pal.background.ignoresSafeArea())
        .refreshable { model.reload() }
        .onAppear { model.start() }
        .fullScreenCover(isPresented: Binding(get: { model.viewing != nil }, set: { if !$0 { model.viewing = nil } })) {
            ViewerView(model: model, index: model.viewing ?? 0)
        }
    }

    private var header: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("গ্যালারি").font(.title2.bold())
                    Text("Telegram-এ রাখা ছবি ও ভিডিও").font(.subheadline).foregroundStyle(.secondary)
                }
                Spacer()
                Menu {
                    ForEach([3, 4, 5, 6], id: \.self) { n in
                        Button { model.columns = n } label: {
                            if model.columns == n { Label("\(n) কলাম", systemImage: "checkmark") } else { Text("\(n) কলাম") }
                        }
                    }
                } label: {
                    Image(systemName: "square.grid.3x3").font(.body.weight(.medium))
                        .frame(width: 40, height: 40)
                        .liquidGlass(Circle(), interactive: true)
                }
            }
            .padding(.horizontal, 16)
            ScrollView(.horizontal, showsIndicators: false) {
                GlassGroup(spacing: 8) {
                    HStack(spacing: 8) {
                        chip("সব", selected: model.album == nil) { model.select(nil) }
                        ForEach(model.albums, id: \.self) { a in
                            chip(a.name, selected: model.album == a) { model.select(a) }
                        }
                    }
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 4)
            }
        }
        .padding(.top, 8)
    }

    private func chip(_ text: String, selected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(text)
                .font(.subheadline.weight(.medium))
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
                .foregroundStyle(selected ? pal.onAccent : .primary)
                .liquidGlass(Capsule(), tint: selected ? pal.accent : nil, interactive: true)
        }
        .buttonStyle(.plain)
    }

    @ViewBuilder
    private var footer: some View {
        Group {
            if model.loading {
                ProgressView().frame(maxWidth: .infinity).padding(24)
            } else if let e = model.error {
                VStack(spacing: 8) {
                    Text(e).font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
                    Button("আবার চেষ্টা") { model.loadMore() }
                }
                .frame(maxWidth: .infinity)
                .padding(24)
            } else if model.reachedEnd && model.items.isEmpty {
                VStack(spacing: 10) {
                    Image(systemName: "photo.stack").font(.largeTitle).foregroundStyle(.secondary)
                    Text("এখনো কোনো ছবি Telegram-এ যায়নি").foregroundStyle(.secondary)
                }
                .frame(maxWidth: .infinity)
                .padding(40)
            }
        }
    }
}

private struct Tile: View {
    let item: CloudItem
    var body: some View {
        Color.clear
            .aspectRatio(1, contentMode: .fit)
            .overlay(CloudThumb(item: item))
            .overlay(alignment: .bottomLeading) {
                if item.isVideo {
                    Text(duration(item.durationSec))
                        .font(.caption2.weight(.semibold)).foregroundStyle(.white)
                        .padding(.horizontal, 5).padding(.vertical, 2)
                        .liquidGlass(Capsule(), clear: true)
                        .padding(4)
                }
            }
            .overlay(alignment: .topTrailing) {
                if item.isLive {
                    Image(systemName: "livephoto").font(.caption.weight(.semibold)).foregroundStyle(.white)
                        .shadow(radius: 2).padding(5)
                }
            }
            .clipped()
            .contentShape(Rectangle())
    }

    private func duration(_ s: Int) -> String {
        s >= 3600 ? String(format: "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String(format: "%d:%02d", s / 60, s % 60)
    }
}

/// A preview: the tiny blurred picture first, then the real thumbnail.
struct CloudThumb: View {
    let item: CloudItem
    var fit = false
    @State private var image: UIImage?

    var body: some View {
        ZStack {
            if let image {
                Image(uiImage: image).resizable().aspectRatio(contentMode: fit ? .fit : .fill)
            } else if let data = item.mini, let m = UIImage(data: data) {
                Image(uiImage: m).resizable().aspectRatio(contentMode: fit ? .fit : .fill).blur(radius: 6)
            } else {
                Color(.tertiarySystemFill)
            }
        }
        .task(id: item.messageId) {
            // Documents without a preview: use the file itself if it is small.
            let file = item.thumb ?? ((!item.isVideo && item.full.size < 15_000_000) ? item.full : nil)
            guard let file, let path = await CloudGallery.thumbnail(file) else { return }
            image = await ImageLoader.load(path, maxPixel: fit ? 1200 : 400)
        }
    }
}
