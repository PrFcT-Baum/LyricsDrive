import ActivityKit
import AppIntents
import SwiftUI

/// Gemeinsame Datei: gehört zur App UND zur Widget-Extension (Target Membership beide anhaken!).
struct LyricsAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        var line: String      // aktuelle Zeile (bzw. erste Zeile der Seite)
        var more: String      // weitere Zeilen (Vorschau), durch Zeilenumbruch getrennt
        var title: String
        var artist: String
        // Karaoke-Balken: Zeitraum der aktuellen Zeile, bzw. feste Position bei Pause
        var lineStart: Date?
        var lineEnd: Date?
        var pausedAt: Double?
    }
}

/// Balken, der im Tempo der Zeile mitläuft. iOS bewegt ihn selbst anhand der Zeiten, ganz ohne weitere Updates.
struct KaraokeBar: View {
    let start: Date?
    let end: Date?
    let pausedAt: Double?

    var body: some View {
        Group {
            if let pausedAt {
                ProgressView(value: pausedAt)
            } else if let start, let end, start < end {
                ProgressView(timerInterval: start...end, countsDown: false,
                             label: { EmptyView() }, currentValueLabel: { EmptyView() })
                    .id(start)      // neue Zeile: von vorn beginnen statt zurückzugleiten
            }
        }
        .progressViewStyle(.linear)
        .tint(.green)
        .accessibilityHidden(true)
    }
}

/// Startet die Live Activity neu, OHNE die App zu öffnen (Button in der Live Activity, Siri, Kurzbefehle, Aktionstaste).
/// Nur über einen LiveActivityIntent erlaubt iOS den Start im Hintergrund. perform() läuft im Prozess der App.
struct RestartLyricsIntent: LiveActivityIntent {
    static let title: LocalizedStringResource = "Lyrics neu starten"
    static let description = IntentDescription("Erneuert die Songtext-Anzeige im Hintergrund, ohne die App zu öffnen.")

    /// Wird beim Start der App gesetzt (die Widget-Extension kennt den Controller nicht).
    @MainActor static var handler: (() async -> Bool)?

    struct Failed: Error, CustomLocalizedStringResourceConvertible {
        var localizedStringResource: LocalizedStringResource { "Neustart nicht möglich. Bitte LyricsDrive öffnen." }
    }

    @MainActor
    func perform() async throws -> some IntentResult {
        guard let handler = Self.handler, await handler() else { throw Failed() }
        return .result()
    }
}
