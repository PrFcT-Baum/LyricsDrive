import Combine
import Foundation
import MediaPlayer

/// Woher LyricsDrive weiß, welches Lied läuft.
enum MusicSource: String, CaseIterable, Identifiable {
    case spotify, appleMusic
    var id: String { rawValue }
    var name: String { self == .spotify ? "Spotify" : "Apple Music" }
}

@MainActor
final class MusicSelection: ObservableObject {
    static let shared = MusicSelection()

    @Published var source: MusicSource {
        didSet {
            guard source != oldValue else { return }
            UserDefaults.standard.set(source.rawValue, forKey: "musicSource")
            LyricsEngine.shared.sourceChanged()
        }
    }

    private init() {
        source = UserDefaults.standard.string(forKey: "musicSource").flatMap(MusicSource.init) ?? .spotify
    }

    /// Angemeldet (Spotify) bzw. Zugriff erlaubt (Apple Music)?
    var isReady: Bool {
        switch source {
        case .spotify:    return SpotifyAuth.shared.isLoggedIn
        case .appleMusic: return AppleMusic.shared.isAuthorized
        }
    }

    func currentlyPlaying() async throws -> SpotifyPlayback? {
        switch source {
        case .spotify:    return try await SpotifyAPI.currentlyPlaying()
        case .appleMusic: return AppleMusic.shared.currentlyPlaying()
        }
    }
}

/// Liest das laufende Lied direkt aus der Musik-App. Bewusst ohne MusicKit: Das bräuchte ein bezahltes
/// Entwicklerkonto, das MediaPlayer-Framework nur die Erlaubnis des Nutzers.
@MainActor
final class AppleMusic: ObservableObject {
    static let shared = AppleMusic()

    @Published private(set) var status = MPMediaLibrary.authorizationStatus()
    private lazy var player: MPMusicPlayerController = {
        let p = MPMusicPlayerController.systemMusicPlayer
        p.beginGeneratingPlaybackNotifications()     // hält Lied und Zustand aktuell
        return p
    }()

    private init() {}

    var isAuthorized: Bool { status == .authorized }
    var isDenied: Bool { status == .denied || status == .restricted }

    func requestAccess() async {
        status = await MPMediaLibrary.requestAuthorization()
        LyricsEngine.shared.sourceChanged()
    }

    /// Gleiches Format wie Spotifys Antwort, damit die Engine nur eins kennen muss.
    func currentlyPlaying() -> SpotifyPlayback? {
        guard let item = player.nowPlayingItem, let title = item.title, !title.isEmpty else { return nil }
        let artist = item.artist ?? ""
        let time = player.currentPlaybackTime
        let duration = item.playbackDuration
        return SpotifyPlayback(
            is_playing: player.playbackState == .playing,
            progress_ms: time.isFinite ? Int(max(time, 0) * 1000) : 0,
            currently_playing_type: "track",
            item: .init(id: "\(title)|\(artist)|\(Int(duration))", name: title,
                        duration_ms: Int(duration * 1000),
                        artists: [.init(name: artist)],
                        album: item.albumTitle.map { .init(name: $0) }))
    }
}
