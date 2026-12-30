import Foundation
import Combine

// MARK: - Modelle

struct LyricLine: Equatable {
    let time: TimeInterval
    let text: String
}

/// Wann die aktuelle Zeile gesungen wird (für den Karaoke-Balken).
struct LineTiming: Equatable {
    let index: Int?
    let start: Date
    let end: Date
    let pausedAt: Double?      // 0...1, wenn die Wiedergabe pausiert ist
}

struct RateLimited: Error { let retryAfter: TimeInterval }

struct SpotifyPlayback: Decodable {
    let is_playing: Bool?
    let progress_ms: Int?
    let currently_playing_type: String?
    let item: Item?

    struct Item: Decodable {
        let id: String?
        let name: String
        let duration_ms: Int
        let artists: [Artist]?
        let album: Album?
        struct Artist: Decodable { let name: String }
        struct Album: Decodable { let name: String }
    }
}

// MARK: - LRC-Parser ("[01:23.45] Text")

enum LRC {
    static func parse(_ raw: String) -> [LyricLine] {
        var out: [LyricLine] = []
        for rawLine in raw.split(whereSeparator: \.isNewline) {
            var rest = Substring(rawLine)
            var times: [TimeInterval] = []
            while rest.first == "[", let close = rest.firstIndex(of: "]") {
                let tag = rest[rest.index(after: rest.startIndex)..<close]
                if let t = parseTime(tag) { times.append(t) }
                rest = rest[rest.index(after: close)...]
            }
            let text = rest.trimmingCharacters(in: .whitespaces)
            for t in times { out.append(.init(time: t, text: text)) }
        }
        return out.sorted { $0.time < $1.time }
    }

    private static func parseTime(_ s: Substring) -> TimeInterval? {
        let p = s.split(separator: ":")
        guard p.count == 2, let m = Double(p[0]), let sec = Double(p[1]) else { return nil }
        return m * 60 + sec
    }
}

// MARK: - Spotify Web API

enum SpotifyAPI {
    static func currentlyPlaying() async throws -> SpotifyPlayback? {
        let token = try await SpotifyAuth.shared.validAccessToken()
        var req = URLRequest(url: URL(string: "https://api.spotify.com/v1/me/player/currently-playing")!)
        req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        let (data, resp) = try await Net.session.data(for: req)
        guard let http = resp as? HTTPURLResponse else { return nil }
        switch http.statusCode {
        case 200: return try? JSONDecoder().decode(SpotifyPlayback.self, from: data)
        case 204: return nil
        case 401: await SpotifyAuth.shared.invalidateAccessToken(); throw URLError(.userAuthenticationRequired)
        case 429: throw RateLimited(retryAfter: Double(http.value(forHTTPHeaderField: "Retry-After") ?? "") ?? 10)
        default:  throw URLError(.badServerResponse)
        }
    }
}

// MARK: - LRCLIB (freie, synchronisierte Songtexte; Spotifys Lyrics sind NICHT über die öffentliche API verfügbar)

enum LRCLib {
    struct Result: Decodable {
        let syncedLyrics: String?
        let duration: Double?
    }

    /// Leeres Ergebnis = es gibt keinen Songtext. Wirft bei Netz-/Serverfehlern, damit neu versucht werden kann.
    static func fetch(title: String, artist: String, album: String?, duration: Int) async throws -> [LyricLine] {
        var c = URLComponents(string: "https://lrclib.net/api/get")!
        c.queryItems = [
            .init(name: "track_name", value: title),
            .init(name: "artist_name", value: artist),
            .init(name: "duration", value: String(duration))
        ]
        if let album { c.queryItems?.append(.init(name: "album_name", value: album)) }
        if let r: Result = try await get(c.url!), let s = r.syncedLyrics {
            let l = LRC.parse(s); if !l.isEmpty { return l }
        }

        // Fallback: Suche, bevorzugt Treffer mit passender Länge
        var sc = URLComponents(string: "https://lrclib.net/api/search")!
        sc.queryItems = [.init(name: "track_name", value: title), .init(name: "artist_name", value: artist)]
        if let list: [Result] = try await get(sc.url!) {
            let synced = list.filter { $0.syncedLyrics != nil }
            let best = synced.first { abs(($0.duration ?? 0) - Double(duration)) <= 5 } ?? synced.first
            if let s = best?.syncedLyrics { return LRC.parse(s) }
        }
        return []
    }

    private static func get<T: Decodable>(_ url: URL) async throws -> T? {
        var req = URLRequest(url: url)
        req.setValue("LyricsDrive/1.0 (privates CarPlay-Projekt)", forHTTPHeaderField: "User-Agent")
        req.timeoutInterval = 8
        let (d, r) = try await Net.session.data(for: req)
        switch (r as? HTTPURLResponse)?.statusCode ?? 0 {
        case 200: break
        case 404: return nil
        default:  throw URLError(.badServerResponse)
        }
        return try? JSONDecoder().decode(T.self, from: d)
    }
}

// MARK: - Engine: pollt Spotify, hält die Position lokal synchron, bestimmt die aktuelle Zeile

@MainActor
final class LyricsEngine: ObservableObject {
    static let shared = LyricsEngine()

    enum Status { case loggedOut, idle, loading, noLyrics, ok }

    @Published private(set) var status: Status = .idle
    @Published private(set) var title = ""
    @Published private(set) var artist = ""
    @Published private(set) var lines: [LyricLine] = []
    @Published private(set) var currentIndex: Int?
    @Published private(set) var lineTiming: LineTiming?

    /// Positive Werte zeigen Zeilen früher an, negative später. Wird dauerhaft gespeichert.
    @Published var lyricsOffset: Double {
        didSet { UserDefaults.standard.set(lyricsOffset, forKey: "lyricsOffset") }
    }

    private init() {
        lyricsOffset = UserDefaults.standard.object(forKey: "lyricsOffset") as? Double ?? 0.4
    }

    private var trackKey: String?
    /// Letzter Moment, in dem wirklich ein Song lief (für die Lücken-Toleranz, z. B. Spotify DJ).
    private var lastActive = Date()
    private let gracePeriod: TimeInterval = 45
    /// Zeitpunkt des letzten Spotify-Abrufs (zur Diagnose, ob die App im Hintergrund noch läuft).
    private(set) var lastPoll: Date?
    private(set) var lastSuccess: Date?     // letzter ERFOLGREICHER Spotify-Abruf
    private(set) var lastError: String?         // letzter Fehler (nil = alles gut)
    private var anchorProgress: TimeInterval = 0
    private var anchorDate = Date()
    private var isPlaying = false
    private var trackDuration: TimeInterval = 0
    private var pollTask: Task<Void, Never>?
    private var pollSleep: Task<Void, Never>?     // Pause zwischen zwei Abfragen, vorzeitig beendbar
    private var mayPollEarly = false              // nicht, wenn Spotify bremst oder nichts läuft
    private var lyricsTask: Task<Void, Never>?
    private var timer: Timer?

    func start() {
        guard pollTask == nil else { return }
        timer = Timer.scheduledTimer(withTimeInterval: 0.25, repeats: true) { [weak self] _ in
            Task { @MainActor in self?.tick() }
        }
        pollTask = Task { [weak self] in
            while !Task.isCancelled {
                guard let self else { return }
                let wait = await self.poll()
                let pause = Task<Void, Never> { try? await Task.sleep(for: .seconds(wait)) }
                self.pollSleep = pause
                await pause.value
            }
        }
    }

    /// Fragt Spotify sofort, ob noch dasselbe Lied läuft (bei jeder neuen Zeile und am Liedende).
    /// Mindestabstand, damit Spotify nicht wegen zu vieler Anfragen bremst.
    private func checkTrackNow() {
        guard mayPollEarly, Date().timeIntervalSince(lastPoll ?? .distantPast) > 3 else { return }
        mayPollEarly = false
        pollSleep?.cancel()
    }

    /// Andere Musikquelle gewählt oder Zugriff erlaubt: von vorn anfangen und gleich nachfragen.
    func sourceChanged() {
        lyricsTask?.cancel()
        trackKey = nil
        title = ""; artist = ""
        lines = []; currentIndex = nil; lineTiming = nil
        isPlaying = false
        lastError = nil; lastSuccess = nil
        lastActive = Date()
        status = MusicSelection.shared.isReady ? .idle : .loggedOut
        pollSleep?.cancel()
    }

    private func poll() async -> TimeInterval {
        mayPollEarly = false
        defer { lastPoll = Date() }
        let source = MusicSelection.shared.source
        guard MusicSelection.shared.isReady else { status = .loggedOut; return 3 }
        if status == .loggedOut { status = .idle }
        do {
            let playback = try await MusicSelection.shared.currentlyPlaying()
            guard source == MusicSelection.shared.source else { return 0 }   // währenddessen umgeschaltet
            lastSuccess = Date()
            lastError = nil

            let type = playback?.currently_playing_type
            guard let pb = playback, let item = pb.item, type != "ad", type != "unknown" else {
                // Lücke (DJ-Ansage, Werbung, Songwechsel) oder nichts läuft
                isPlaying = false
                let idleFor = Date().timeIntervalSince(lastActive)
                if idleFor > gracePeriod, status != .idle { status = .idle }
                if idleFor < gracePeriod { return 2 }          // kurze Lücke: schnell nachfragen
                return idleFor < 1800 ? 8 : 20                 // nichts läuft: seltener fragen (schont Spotifys Limit)
            }
            lastActive = Date()
            let key = item.id ?? item.name
            let nowPlaying = pb.is_playing ?? true
            setAnchor(Double(pb.progress_ms ?? 0) / 1000, smooth: key == trackKey && isPlaying && nowPlaying)
            isPlaying = nowPlaying
            trackDuration = Double(item.duration_ms) / 1000

            if key != trackKey {
                trackKey = key
                title = item.name
                artist = item.artists?.map(\.name).joined(separator: ", ") ?? ""
                lines = []; currentIndex = nil; status = .loading
                loadLyrics(item, key: key)
            } else if status == .idle || status == .loggedOut {
                status = lines.isEmpty ? .noLyrics : .ok     // gleicher Song läuft nach Pause weiter
            }
            mayPollEarly = true
            // Apple Music wird lokal gelesen und kennt kein Limit. Spotify: spätestens; bei neuer Zeile früher
            return source == .appleMusic ? 1 : 4
        } catch let e as RateLimited {
            lastError = "Spotify bremst (429), neuer Versuch in \(Int(e.retryAfter)) s"
            return min(max(e.retryAfter, 1), 300)
        } catch {
            lastError = "Fehler: \(error.localizedDescription)"
            return 5
        }
    }

    /// Übernimmt die gemeldete Position. Kleine Abweichungen kommen meist von schwankendem Mobilfunk und werden nur
    /// teilweise übernommen. Sonst springt die Zeile hin und her und verbraucht unnötig Live-Activity-Updates.
    private func setAnchor(_ reported: TimeInterval, smooth: Bool) {
        let now = Date()
        let expected = anchorProgress + now.timeIntervalSince(anchorDate)
        let drift = reported - expected
        anchorProgress = smooth && abs(drift) < 1.5 ? expected + drift * 0.3 : reported
        anchorDate = now
    }

    private func loadLyrics(_ item: SpotifyPlayback.Item, key: String) {
        lyricsTask?.cancel()
        let primaryArtist = item.artists?.first?.name ?? ""
        lyricsTask = Task { [weak self] in
            var result: [LyricLine]?
            for attempt in 1...6 {                 // z. B. Funkloch: später noch einmal versuchen
                result = try? await LRCLib.fetch(title: item.name, artist: primaryArtist,
                                                 album: item.album?.name, duration: item.duration_ms / 1000)
                if result != nil || Task.isCancelled { break }
                try? await Task.sleep(for: .seconds(3 * attempt))
            }
            guard let self, !Task.isCancelled, self.trackKey == key else { return }
            self.lines = result ?? []
            self.status = self.lines.isEmpty ? .noLyrics : .ok
        }
    }

    private func tick() {
        // Lied müsste zu Ende sein: gleich nach dem nächsten fragen
        if isPlaying, trackDuration > 0,
           anchorProgress + Date().timeIntervalSince(anchorDate) > trackDuration { checkTrackNow() }

        guard status == .ok, !lines.isEmpty else {
            if lineTiming != nil { lineTiming = nil }
            return
        }
        let pos = (isPlaying ? anchorProgress + Date().timeIntervalSince(anchorDate) : anchorProgress) + lyricsOffset
        var idx: Int?
        var lo = 0, hi = lines.count - 1
        while lo <= hi {                       // Binärsuche: letzte Zeile mit time <= pos
            let mid = (lo + hi) / 2
            if lines[mid].time <= pos { idx = mid; lo = mid + 1 } else { hi = mid - 1 }
        }
        if idx != currentIndex {
            currentIndex = idx
            checkTrackNow()
        }
        updateTiming(index: idx, position: pos)
    }

    /// Ändert `lineTiming` nur bei neuer Zeile, Pause/Weiter oder Spulen. Das kleine Zittern der Spotify-Abfragen
    /// wird ignoriert, sonst würde jede Abfrage ein zusätzliches Live-Activity-Update auslösen.
    private func updateTiming(index: Int?, position pos: TimeInterval) {
        let start = index.map { lines[$0].time } ?? 0
        let next = (index ?? -1) + 1
        // Der Balken läuft immer bis zur nächsten Zeile, bei der letzten bis zum Liedende.
        let end = next < lines.count ? lines[next].time : max(trackDuration, start + 5)
        let duration = max(end - start, 0.1)

        let begin = Date().addingTimeInterval(start - pos)
        let paused = isPlaying ? nil : min(max((pos - start) / duration, 0), 1)

        if let old = lineTiming, old.index == index {
            switch (old.pausedAt, paused) {
            case (nil, nil):
                if abs(old.start.timeIntervalSince(begin)) < 0.7,
                   abs(old.end.timeIntervalSince(old.start) - duration) < 0.1 { return }
            case let (a?, b?):
                if abs(a - b) < 0.1 { return }
            default: break
            }
        }
        lineTiming = LineTiming(index: index, start: begin, end: begin.addingTimeInterval(duration), pausedAt: paused)
    }
}
