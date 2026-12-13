import AVFoundation
import Foundation
import ImageIO
import Photos
import UniformTypeIdentifiers

/// How one item will be sent.
enum Kind: Equatable {
    /// Re-encoded JPEG, at most 2560 px (what Telegram keeps for a photo anyway).
    case photo
    /// Telegram video with a preview picture.
    case video
    /// The original file, byte for byte.
    case document
    /// Live Photo: the original photo and its original video, both as files, in one album.
    case live
}

struct PreparedFile {
    let url: URL
    let size: Int64
}

/// An item exported from Photos into a temporary file, ready for TDLib.
struct PreparedItem {
    let item: MediaItem
    var kind: Kind
    /// Original file name, e.g. IMG_1234.HEIC
    let name: String
    let date: Date
    let original: PreparedFile
    var paired: PreparedFile?
    var pairedName: String?
    var jpeg: PreparedFile?
    var thumb: (url: URL, width: Int, height: Int)?
    var width = 0
    var height = 0
    var durationSec = 0

    var uploadBytes: Int64 {
        switch kind {
        case .photo: return jpeg?.size ?? original.size
        case .live: return original.size + (paired?.size ?? 0)
        default: return original.size
        }
    }

    /// Files TDLib will upload for this item.
    var uploadFiles: [PreparedFile] {
        switch kind {
        case .photo: return [jpeg ?? original]
        case .live: return [original] + (paired.map { [$0] } ?? [])
        default: return [original]
        }
    }

    var dir: URL { original.url.deletingLastPathComponent() }
    func discard() { try? FileManager.default.removeItem(at: dir) }
}

enum PrepareResult {
    case ready(PreparedItem)
    case missing
    case tooLarge
    case failed(String)
}

struct ExportMode {
    let original: Bool
    let keepLive: Bool
}

enum AssetExporter {
    static let root = FileManager.default.temporaryDirectory.appendingPathComponent("export", isDirectory: true)

    static func clean() { try? FileManager.default.removeItem(at: root) }

    /// Copies the asset out of Photos (downloading it from iCloud if needed) and readies it for sending.
    static func prepare(_ item: MediaItem, mode: ExportMode, maxSize: Int64) async -> PrepareResult {
        guard let asset = PHAsset.fetchAssets(withLocalIdentifiers: [item.key], options: nil).firstObject else { return .missing }
        let resources = PHAssetResource.assetResources(for: asset)
        func pick(_ types: [PHAssetResourceType]) -> PHAssetResource? {
            for t in types { if let r = resources.first(where: { $0.type == t }) { return r } }
            return nil
        }
        let isVideo = asset.mediaType == .video
        // The current version (with the user's edits), like the Photos app shows it.
        guard let main = isVideo ? pick([.fullSizeVideo, .video]) : pick([.fullSizePhoto, .photo]) else {
            return .failed("ফাইল পাওয়া যায়নি")
        }
        let originalName = (isVideo ? pick([.video]) : pick([.photo]))?.originalFilename ?? main.originalFilename
        let base = (originalName as NSString).deletingPathExtension
        let ext = (main.originalFilename as NSString).pathExtension
        let name = ext.isEmpty ? originalName : "\(base).\(ext)"
        let pairedRes = (!isVideo && mode.keepLive && asset.mediaSubtypes.contains(.photoLive))
            ? pick([.fullSizePairedVideo, .pairedVideo]) : nil

        // A folder per item keeps the real file names (Telegram shows them) without clashes.
        let dir = root.appendingPathComponent(UUID().uuidString, isDirectory: true)
        do {
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            let orig = try await write(main, to: dir.appendingPathComponent(name))
            if orig.size > maxSize {
                try? FileManager.default.removeItem(at: dir)
                return .tooLarge
            }
            var p = PreparedItem(item: item, kind: .document, name: name,
                                 date: asset.creationDate ?? Date(timeIntervalSince1970: Double(item.dateTaken) / 1000),
                                 original: orig)
            p.width = asset.pixelWidth
            p.height = asset.pixelHeight
            p.durationSec = Int(asset.duration.rounded())

            if let pairedRes {
                let pext = (pairedRes.originalFilename as NSString).pathExtension
                let pn = "\(base).\(pext.isEmpty ? "MOV" : pext)"
                p.paired = try await write(pairedRes, to: dir.appendingPathComponent(pn))
                p.pairedName = pn
                p.kind = .live
            } else if mode.original {
                p.kind = .document
            } else if isVideo {
                p.kind = .video
                p.thumb = await videoThumb(orig.url, to: dir.appendingPathComponent("thumb.jpg"))
            } else {
                let jpg = dir.appendingPathComponent("\(base)_tg.jpg")
                if let size = shrink(orig.url, to: jpg) {
                    p.jpeg = PreparedFile(url: jpg, size: fileSize(jpg))
                    p.kind = .photo
                    p.width = size.width
                    p.height = size.height
                } else {
                    p.kind = .document // e.g. a RAW file iOS can't decode: send it as it is
                }
            }
            Db.shared.setInfo(item.key, name: name, size: p.uploadBytes)
            return .ready(p)
        } catch {
            try? FileManager.default.removeItem(at: dir)
            return .failed(error.localizedDescription)
        }
    }

    private static func write(_ r: PHAssetResource, to url: URL) async throws -> PreparedFile {
        try? FileManager.default.removeItem(at: url)
        let opts = PHAssetResourceRequestOptions()
        opts.isNetworkAccessAllowed = true // "Optimize iPhone Storage": fetch the original from iCloud
        try await withCheckedThrowingContinuation { (c: CheckedContinuation<Void, Error>) in
            PHAssetResourceManager.default().writeData(for: r, toFile: url, options: opts) { err in
                if let err { c.resume(throwing: err) } else { c.resume() }
            }
        }
        return PreparedFile(url: url, size: fileSize(url))
    }

    /// Telegram stores a photo at most 2560 px wide and recompresses it, so uploading the full
    /// camera file only makes the upload several times slower. Shrink it first, as Telegram's apps do.
    static func shrink(_ src: URL, to dst: URL, maxPixel: Int = 2560) -> (width: Int, height: Int)? {
        guard let source = CGImageSourceCreateWithURL(src as CFURL, nil) else { return nil }
        let opts: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true, // apply the rotation
            kCGImageSourceThumbnailMaxPixelSize: maxPixel,
        ]
        guard let img = CGImageSourceCreateThumbnailAtIndex(source, 0, opts as CFDictionary),
              let out = CGImageDestinationCreateWithURL(dst as CFURL, UTType.jpeg.identifier as CFString, 1, nil) else { return nil }
        CGImageDestinationAddImage(out, img, [kCGImageDestinationLossyCompressionQuality: 0.9] as CFDictionary)
        guard CGImageDestinationFinalize(out) else { return nil }
        return (img.width, img.height)
    }

    /// A small JPEG preview so the video shows a picture in Telegram.
    static func videoThumb(_ video: URL, to dst: URL) async -> (url: URL, width: Int, height: Int)? {
        let gen = AVAssetImageGenerator(asset: AVURLAsset(url: video))
        gen.appliesPreferredTrackTransform = true
        gen.maximumSize = CGSize(width: 320, height: 320)
        guard let cg = try? await gen.image(at: .zero).image,
              let out = CGImageDestinationCreateWithURL(dst as CFURL, UTType.jpeg.identifier as CFString, 1, nil) else { return nil }
        CGImageDestinationAddImage(out, cg, [kCGImageDestinationLossyCompressionQuality: 0.85] as CFDictionary)
        guard CGImageDestinationFinalize(out) else { return nil }
        return (dst, cg.width, cg.height)
    }
}
