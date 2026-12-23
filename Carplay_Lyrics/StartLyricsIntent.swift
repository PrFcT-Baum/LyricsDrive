import AppIntents

/// Erscheint in der Kurzbefehle-App als Aktion "Lyrics starten".
/// Eine Automation (z. B. "Wenn CarPlay verbindet") öffnet damit die App und startet eine frische Live Activity.
struct StartLyricsIntent: AppIntent {
    static let title: LocalizedStringResource = "Lyrics starten"
    static let description = IntentDescription("Öffnet LyricsDrive und startet die Anzeige der Songtexte neu.")
    static let openAppWhenRun: Bool = true

    @MainActor
    func perform() async throws -> some IntentResult {
        LyricsEngine.shared.start()
        BackgroundKeepAlive.shared.applySavedSetting()
        LiveActivityController.shared.restart()
        return .result()
    }
}

struct LyricsShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(
            intent: StartLyricsIntent(),
            phrases: ["Lyrics starten mit \(.applicationName)"],
            shortTitle: "Lyrics starten",
            systemImageName: "music.note"
        )
        AppShortcut(
            intent: RestartLyricsIntent(),
            phrases: ["Lyrics neu starten mit \(.applicationName)"],
            shortTitle: "Lyrics neu starten",
            systemImageName: "arrow.clockwise"
        )
    }
}
