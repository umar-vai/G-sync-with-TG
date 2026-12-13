import Foundation
import Photos
import UserNotifications

struct ScannedItem {
    let key: String
    let isVideo: Bool
    let isLive: Bool
    let bucketId: String
    let bucketName: String
    /// Unix seconds.
    let creationSec: Int64
    /// Unix milliseconds.
    let takenMs: Int64
}

enum Permissions {
    static var photoStatus: PHAuthorizationStatus { PHPhotoLibrary.authorizationStatus(for: .readWrite) }
    static var hasFull: Bool { photoStatus == .authorized }
    /// The user picked "Limited Access": only the chosen photos are visible.
    static var hasLimited: Bool { photoStatus == .limited }
    static var hasAny: Bool { hasFull || hasLimited }

    static func requestPhotos() async -> PHAuthorizationStatus {
        await PHPhotoLibrary.requestAuthorization(for: .readWrite)
    }

    static func notificationsAllowed() async -> Bool {
        let s = await UNUserNotificationCenter.current().notificationSettings()
        return s.authorizationStatus == .authorized || s.authorizationStatus == .provisional
    }

    static func requestNotifications() async -> Bool {
        (try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge])) ?? false
    }
}

/// Turns the photo library into "folders" like the Android app has.
/// iPhone has no folders, so: each album (yours, or one an app such as WhatsApp made) is a folder;
/// screenshots get their own; everything else is "Camera".
enum MediaScanner {
    static let cameraId = "smart:camera"
    static let screenshotsId = "smart:screenshots"

    static func scan(includeVideos: Bool) -> [ScannedItem] {
        guard Permissions.hasAny else { return [] }

        var albumOf: [String: (id: String, name: String)] = [:]
        let albums = PHAssetCollection.fetchAssetCollections(with: .album, subtype: .any, options: nil)
        albums.enumerateObjects { col, _, _ in
            let name = col.localizedTitle?.trimmingCharacters(in: .whitespaces) ?? ""
            let assets = PHAsset.fetchAssets(in: col, options: nil)
            assets.enumerateObjects { a, _, _ in
                if albumOf[a.localIdentifier] == nil {
                    albumOf[a.localIdentifier] = (col.localIdentifier, name.isEmpty ? "Album" : name)
                }
            }
        }

        let opts = PHFetchOptions()
        opts.sortDescriptors = [NSSortDescriptor(key: "creationDate", ascending: true)]
        opts.predicate = includeVideos
            ? NSPredicate(format: "mediaType == %d || mediaType == %d", PHAssetMediaType.image.rawValue, PHAssetMediaType.video.rawValue)
            : NSPredicate(format: "mediaType == %d", PHAssetMediaType.image.rawValue)
        let all = PHAsset.fetchAssets(with: opts)
        var out: [ScannedItem] = []
        out.reserveCapacity(all.count)
        all.enumerateObjects { a, _, _ in
            let id = a.localIdentifier
            let bucket: (id: String, name: String)
            if let b = albumOf[id] {
                bucket = b
            } else if a.mediaSubtypes.contains(.photoScreenshot) {
                bucket = (screenshotsId, "Screenshots")
            } else {
                bucket = (cameraId, "Camera")
            }
            let created = a.creationDate ?? a.modificationDate ?? Date()
            out.append(ScannedItem(
                key: id,
                isVideo: a.mediaType == .video,
                isLive: a.mediaSubtypes.contains(.photoLive),
                bucketId: bucket.id,
                bucketName: bucket.name,
                creationSec: Int64(created.timeIntervalSince1970),
                takenMs: Int64(created.timeIntervalSince1970 * 1000)
            ))
        }
        return out
    }

    /// Scans and stores the result. The first scan after setup decides what counts as "old".
    static func scanIntoDb() {
        let p = Prefs.shared
        guard p.setupDone, Permissions.hasAny else { return }
        let items = scan(includeVideos: p.includeVideos)
        Db.shared.applyScan(items, initial: !p.initialScanDone, backupExisting: p.backupExisting,
                            newFoldersEnabled: p.newFoldersEnabled)
        p.initialScanDone = true
    }
}
