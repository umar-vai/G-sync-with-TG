import Foundation

struct Album: Hashable {
    let name: String
    let topicId: Int64
}

struct GridEntry: Identifiable {
    let index: Int
    let item: CloudItem
    var id: Int64 { item.messageId }
}

struct DaySection: Identifiable {
    let id: Date
    let label: String
    let entries: [GridEntry]
}

/// State of the Gallery tab: the photos stored in Telegram.
final class GalleryModel: ObservableObject {
    /// Album = a phone folder (Telegram topic). nil = everything.
    @Published private(set) var albums: [Album] = []
    @Published private(set) var album: Album?
    @Published private(set) var items: [CloudItem] = []
    @Published private(set) var sections: [DaySection] = []
    @Published private(set) var loading = false
    @Published private(set) var reachedEnd = false
    @Published private(set) var error: String?
    /// Index of the item open in the full-screen viewer.
    @Published var viewing: Int?
    @Published var columns = 4

    private var next: Int64 = 0
    private var job: Task<Void, Never>?
    private var started = false
    private var generation = 0

    func start() {
        loadAlbums()
        if !started {
            started = true
            loadMore()
        }
    }

    private func loadAlbums() {
        albums = Db.shared.albums().map { Album(name: $0.name, topicId: $0.topicId) }
    }

    func select(_ a: Album?) {
        guard a != album else { return }
        album = a
        reload()
    }

    func reload() {
        job?.cancel()
        generation += 1
        items = []
        sections = []
        next = 0
        reachedEnd = false
        error = nil
        loading = false
        viewing = nil
        loadAlbums()
        loadMore()
    }

    func loadMore() {
        guard !loading, !reachedEnd else { return }
        let chatId = Prefs.shared.chatId
        guard chatId != 0 else { reachedEnd = true; return }
        loading = true
        error = nil
        let topic = album.map { Int($0.topicId) }
        let from = next
        let gen = generation
        job = Task { [weak self] in
            do {
                guard await Tg.shared.awaitReady() else { throw TgError(code: 401, message: "Telegram-এ লগইন নেই") }
                _ = try await Tg.shared.chatExists(chatId)
                let (page, nextFrom) = try await CloudGallery.page(chatId: chatId, topicId: topic, from: from)
                onMain {
                    guard let self, gen == self.generation else { return }
                    let known = Set(self.items.map(\.messageId))
                    self.items += page.filter { !known.contains($0.messageId) }
                    self.rebuildSections()
                    if let nextFrom { self.next = nextFrom } else { self.reachedEnd = true }
                    self.loading = false
                }
            } catch {
                if error is CancellationError { return }
                let msg = "Telegram থেকে আনা যায়নি: \(error.localizedDescription)"
                onMain {
                    guard let self, gen == self.generation else { return }
                    self.error = msg
                    self.loading = false
                }
            }
        }
    }

    private func rebuildSections() {
        let cal = Calendar.current
        var out: [DaySection] = []
        var cur: [GridEntry] = []
        var curDay: Date?
        for (i, item) in items.enumerated() {
            let day = cal.startOfDay(for: item.takenAt)
            if day != curDay, let d = curDay, !cur.isEmpty {
                out.append(DaySection(id: d, label: Self.dayLabel(d), entries: cur))
                cur = []
            }
            curDay = day
            cur.append(GridEntry(index: i, item: item))
        }
        if let d = curDay, !cur.isEmpty { out.append(DaySection(id: d, label: Self.dayLabel(d), entries: cur)) }
        // Two sections for the same day (items out of order): keep ids unique.
        var seen = Set<Date>()
        sections = out.map { s in
            var id = s.id
            while seen.contains(id) { id = id.addingTimeInterval(1) }
            seen.insert(id)
            return DaySection(id: id, label: s.label, entries: s.entries)
        }
    }

    private static func dayLabel(_ d: Date) -> String {
        let cal = Calendar.current
        if cal.isDateInToday(d) { return "আজ" }
        if cal.isDateInYesterday(d) { return "গতকাল" }
        let f = DateFormatter()
        f.locale = Dates.bangla
        f.dateFormat = cal.isDate(d, equalTo: Date(), toGranularity: .year) ? "EEEE, d MMMM" : "d MMMM yyyy"
        return f.string(from: d)
    }

    deinit {
        Task { await CloudGallery.trimCache() }
    }
}
