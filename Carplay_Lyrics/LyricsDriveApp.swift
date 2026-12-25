import SwiftUI
import Combine
import CarPlay

/// Sagt iOS ausdrücklich, welche Klasse die CarPlay-Szene übernimmt.
final class AppDelegate: NSObject, UIApplicationDelegate {
    func application(_ application: UIApplication,
                     configurationForConnecting connectingSceneSession: UISceneSession,
                     options: UIScene.ConnectionOptions) -> UISceneConfiguration {
        print("🚗 Szene verbindet, Rolle:", connectingSceneSession.role.rawValue)

        let config = UISceneConfiguration(name: nil, sessionRole: connectingSceneSession.role)
        if connectingSceneSession.role == .carTemplateApplication {
            config.sceneClass = CPTemplateApplicationScene.self
            config.delegateClass = CarPlaySceneDelegate.self
        }
        return config
    }
}

@main
struct LyricsDriveApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate

    init() {
        RestartLyricsIntent.handler = { await LiveActivityController.shared.restartFromIntent() }
        LyricsEngine.shared.start()
        LiveActivityController.shared.start()
        BackgroundKeepAlive.shared.applySavedSetting()
        Updater.shared.start()
    }

    var body: some Scene { WindowGroup { ContentView() } }
}

/// iPhone-Oberfläche: Login, Vorschau, Offset, CarPlay-Anzeige und Hintergrund-Einstellungen mit Diagnose.
struct ContentView: View {
    @ObservedObject private var auth = SpotifyAuth.shared
    @ObservedObject private var music = MusicSelection.shared
    @ObservedObject private var appleMusic = AppleMusic.shared
    @ObservedObject private var updater = Updater.shared
    @ObservedObject private var engine = LyricsEngine.shared
    @ObservedObject private var keepAliveState = BackgroundKeepAlive.shared
    @ObservedObject private var liveState = LiveActivityController.shared
    @AppStorage("keepAlive") private var keepAlive = true
    @AppStorage("keepAliveLocation") private var keepAliveLocation = true
    @AppStorage("karaoke") private var karaoke = true
    @AppStorage("songNotice") private var songNotice = false
    @AppStorage("keepScreenOn") private var keepScreenOn = false
    @State private var error: String?

    private var currentLine: String {
        guard let i = engine.currentIndex, engine.lines.indices.contains(i) else { return "…" }
        return engine.lines[i].text
    }

    var body: some View {
        ScrollView {
            VStack(spacing: 20) {
                Text("LyricsDrive").font(.largeTitle.bold())

                if let update = updater.available {
                    GroupBox("Update \(update.version) verfügbar") {
                        VStack(spacing: 8) {
                            Button("Mit SideStore installieren") { Task { await updater.install() } }
                                .buttonStyle(.borderedProminent)
                            Button("Nur IPA herunterladen") { Task { await updater.download() } }
                                .font(.caption)
                        }
                        .frame(maxWidth: .infinity)
                    }
                }

                Picker("Musikquelle", selection: $music.source) {
                    ForEach(MusicSource.allCases) { Text($0.name).tag($0) }
                }
                .pickerStyle(.segmented)

                if music.isReady {
                    VStack(spacing: 4) {
                        Text(engine.title).font(.headline)
                        Text(engine.artist).foregroundStyle(.secondary)
                    }
                    Text(currentLine)
                        .font(.title2)
                        .multilineTextAlignment(.center)
                        .padding([.horizontal, .top])
                    if karaoke {
                        KaraokeBar(start: engine.lineTiming?.start, end: engine.lineTiming?.end,
                                   pausedAt: engine.lineTiming?.pausedAt)
                            .padding(.horizontal)
                    }
                    Toggle("Karaoke-Modus (mitlaufender Balken)", isOn: $karaoke)
                        .font(.callout)
                        .padding(.horizontal)
                        .onChange(of: karaoke) { _, _ in
                            LiveActivityController.shared.forceSync()
                        }

                    GroupBox("Offset (Timing)") {
                        VStack(spacing: 8) {
                            Text("\(engine.lyricsOffset, specifier: "%+.1f") Sekunden")
                                .font(.title3.monospacedDigit())
                            Stepper("Offset", value: $engine.lyricsOffset, in: -5...5, step: 0.1)
                                .labelsHidden()
                            Text("Plus = Text erscheint früher, Minus = später")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                            Button("Zurücksetzen (0,4 s)") { engine.lyricsOffset = 0.4 }
                                .font(.caption)
                        }
                        .frame(maxWidth: .infinity)
                    }

                    GroupBox("CarPlay-Anzeige (Live Activity)") {
                        VStack(alignment: .leading, spacing: 8) {
                            Text("Zeigt die aktuelle und die nächste Zeile. iOS drosselt Live Activities, wenn sie zu oft aktualisiert werden. Falls sie einmal hängt: ↻ in der Anzeige (Sperrbildschirm) oder den Button hier antippen.")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                            Text("Neustart im Auto: iPhone-Einstellungen → Allgemein → CarPlay → dein Auto → Widgets → „Lyrics neu starten“ hinzufügen.")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                            Button("Live Activity neu starten") {
                                LiveActivityController.shared.restart()
                            }
                            .font(.caption)
                            Toggle("Display anlassen (solange LyricsDrive offen ist, klappt der Neustart pro Lied von selbst)", isOn: $keepScreenOn)
                                .font(.caption)
                                .onChange(of: keepScreenOn) { _, new in
                                    UIApplication.shared.isIdleTimerDisabled = new
                                }
                        }
                    }

                    GroupBox("Neustart bei jedem Lied") {
                        VStack(alignment: .leading, spacing: 8) {
                            Text("Im Hintergrund darf LyricsDrive die Anzeige nicht selbst neu starten, eine Automation aber schon (ab iOS 27). LyricsDrive schickt dafür bei jedem neuen Lied eine lautlose Mitteilung.")
                            Toggle("Mitteilung bei neuem Lied", isOn: $songNotice)
                                .onChange(of: songNotice) { _, new in
                                    guard new else { return }
                                    Task {
                                        if await !LiveActivityController.shared.requestNoticePermission() { songNotice = false }
                                    }
                                }
                            Text("Einmal einrichten: Kurzbefehle → neue Automation → „Mitteilung“ → App LyricsDrive, Titel enthält „Neues Lied“ → Aktion „Lyrics neu starten“. Danach „Vor Ausführen bestätigen“ ausschalten und das Ausführen bei gesperrtem iPhone erlauben.")
                                .foregroundStyle(.secondary)
                            Button("Testen (Mitteilung in 8 Sekunden, App vorher verlassen)") {
                                LiveActivityController.shared.testNotice()
                            }
                            .disabled(!songNotice)
                            if !liveState.noticeStatus.isEmpty {
                                Text(liveState.noticeStatus).foregroundStyle(.red)
                            }
                            TimelineView(.periodic(from: .now, by: 1)) { _ in
                                Text("Mitteilungen: \(liveState.songNoticeCount) · Neustarts über Automation oder ↻: \(liveState.intentRestartCount)")
                                    .foregroundStyle(.secondary)
                            }
                        }
                        .font(.caption)
                    }

                    GroupBox("Hintergrund") {
                        VStack(alignment: .leading, spacing: 8) {
                            Toggle("Audio-Modus (stille Wiedergabe)", isOn: $keepAlive)
                                .onChange(of: keepAlive) { _, new in
                                    BackgroundKeepAlive.shared.setEnabled(new)
                                }
                            Toggle("Standort-Modus (zuverlässiger)", isOn: $keepAliveLocation)
                                .onChange(of: keepAliveLocation) { _, new in
                                    BackgroundKeepAlive.shared.setLocationEnabled(new)
                                }
                            Group {
                                Text("Info.plist: audio " + (keepAliveState.infoPlistHasAudioMode ? "✓" : "FEHLT ✗")
                                     + ", location " + (keepAliveState.infoPlistHasLocationMode ? "✓" : "FEHLT ✗"))
                                Text("Audio: " + keepAliveState.status)
                                Text("Standort: " + keepAliveState.locationStatus)
                                TimelineView(.periodic(from: .now, by: 1)) { context in
                                    let ok = engine.lastSuccess.map { Int(context.date.timeIntervalSince($0)) }
                                    Text("Abruf \(music.source.name): "
                                         + (ok.map { "OK vor \($0) s" } ?? "noch nie erfolgreich")
                                         + (engine.lastError.map { " – \($0)" } ?? ""))
                                }
                                TimelineView(.periodic(from: .now, by: 1)) { context in
                                    let secs = liveState.lastUpdate.map { Int(context.date.timeIntervalSince($0)) }
                                    Text("Live Activity: " + liveState.info
                                         + (secs.map { ", letztes Update vor \($0) s" } ?? "")
                                         + (liveState.lastLatency.map { String(format: ", Dauer %.1f s", $0) } ?? ""))
                                }
                                TimelineView(.periodic(from: .now, by: 1)) { context in
                                    let age = liveState.activityStartedAt.map { Int(context.date.timeIntervalSince($0) / 60) }
                                    Text("Live Activity seit " + (age.map { "\($0) min" } ?? "–")
                                         + ", Updates: \(liveState.updateCount)")
                                }
                                TimelineView(.periodic(from: .now, by: 1)) { _ in
                                    Text("App: " + (UIApplication.shared.applicationState == .active ? "Vordergrund" : "Hintergrund")
                                         + " · Neustarts abgelehnt \(liveState.restartFailed)")
                                    Text("Alte Anzeige beim letzten Neustart: " + liveState.cleanupInfo)
                                }
                            }
                            .font(.caption)
                            .foregroundStyle(.secondary)
                        }
                    }

                    if music.source == .spotify {
                        Button("Abmelden", role: .destructive) { auth.logout() }
                    }
                } else if music.source == .appleMusic {
                    if appleMusic.isDenied {
                        Text("Der Zugriff ist nicht erlaubt. Einstellungen → Apps → LyricsDrive → „Medien & Apple Music“ einschalten.")
                            .multilineTextAlignment(.center)
                        Button("Einstellungen öffnen") {
                            if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                        }
                        .buttonStyle(.borderedProminent)
                    } else {
                        Button("Mit Apple Music verbinden") { Task { await appleMusic.requestAccess() } }
                            .buttonStyle(.borderedProminent)
                    }
                } else {
                    Button("Mit Spotify verbinden") {
                        Task {
                            do { try await auth.login() }
                            catch { self.error = error.localizedDescription }
                        }
                    }
                    .buttonStyle(.borderedProminent)
                }

                VStack(spacing: 4) {
                    Button("Nach Updates suchen") { Task { await updater.check() } }
                    Text("Version 1.0.\(updater.currentBuild)" + (updater.status.isEmpty ? "" : " · " + updater.status))
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                }
                .font(.caption)

                if let error { Text(error).font(.footnote).foregroundStyle(.red) }
            }
            .padding()
        }
        .onAppear { UIApplication.shared.isIdleTimerDisabled = keepScreenOn }
    }
}
