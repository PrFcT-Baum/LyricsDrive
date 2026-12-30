import ActivityKit
import Combine
import Foundation
import UIKit
import UserNotifications

/// Gehört NUR zur App. Startet/aktualisiert die Live Activity passend zur LyricsEngine.
///
/// Wichtig:
/// - iOS startet Live Activities nur, solange die App im Vordergrund ist (Ausnahme: RestartLyricsIntent).
///   Aktualisieren/Beenden geht auch im Hintergrund.
/// - Neustart pro Lied im Hintergrund: Die App schickt eine stille Mitteilung, eine Kurzbefehle-Automation des
///   Nutzers (iOS 27, Auslöser "Mitteilung") führt daraufhin RestartLyricsIntent aus.
/// - iOS drosselt zu häufige Updates. Deshalb: Updates nacheinander, neuester Stand gewinnt, Mindestabstand,
///   und ein frischer Neustart, sobald die App im Vordergrund ist und die Live Activity "alt" oder "langsam" ist.
@MainActor
final class LiveActivityController: ObservableObject {
    static let shared = LiveActivityController()

    /// Zur Diagnose in der App sichtbar.
    @Published private(set) var info = "–"
    private(set) var lastUpdate: Date?
    private(set) var lastLatency: TimeInterval?
    private(set) var updateCount = 0
    private(set) var activityStartedAt: Date?
    private(set) var restartFailed = 0           // Neustarts, die iOS abgelehnt hat

    private(set) var songNoticeCount = 0         // Mitteilungen für die Automation
    private(set) var intentRestartCount = 0      // Neustarts über Automation oder ↻
    private(set) var cleanupInfo = "–"           // Ging die alte Live Activity beim letzten Neustart weg?
    @Published private(set) var noticeStatus = ""

    private var activity: Activity<LyricsAttributes>?
    private var cancellable: AnyCancellable?
    private var observer: NSObjectProtocol?
    private var lastState: LyricsAttributes.ContentState?
    private var pending: ActivityContent<LyricsAttributes.ContentState>?
    private var worker: Task<Void, Never>?
    private var lastSent = Date.distantPast
    private var lastRefreshAttempt = Date.distantPast
    /// Je neuer die Live Activity, desto höher: iOS soll die neueste vor einer noch sichtbaren alten zeigen.
    private var relevance: Double = 0
    private var lastCleanup = Date.distantPast
    private var lastKeepAliveCheck = Date.distantPast
    private var lastSongNotice = Date.distantPast
    private var lastTrackID = ""
    private var didColdStartReset = false
    private var isRestarting = false
    private var housekeeper: Task<Void, Never>?
    private var workerID = 0
    private var updateInFlightSince: Date?

    /// Mindestabstand zwischen zwei Updates (schont iOS' Budget).
    private let minInterval: TimeInterval = 2.0
    /// Eine Live Activity gilt nach dieser Zeit als "alt" und wird beim nächsten Vordergrund-Moment erneuert.
    private let maxAge: TimeInterval = 600
    /// Antwortet iOS so lange nicht auf ein Update, gilt es als verloren und blockiert die nächsten nicht mehr.
    private let updateTimeout: TimeInterval = 10
    /// So lange dauert es etwa, bis ein gesendetes Update zu sehen ist.
    private let renderDelay: TimeInterval = 0.3
    /// Übliche Verspätung einer Zeile insgesamt (Erkennen + Sammeln + Anzeigen).
    private let typicalDelay: TimeInterval = 0.6
    /// So lange nach dem Ende einer Zeile ohne neues Update zeigt die Live Activity, dass sie steht.
    private let staleAfter: TimeInterval = 60

    private init() {}

    func start() {
        guard cancellable == nil else { return }
        activity = Activity<LyricsAttributes>.activities.first(where: { $0.activityState == .active })
        cancellable = LyricsEngine.shared.objectWillChange
            .debounce(for: .milliseconds(150), scheduler: RunLoop.main)
            .sink { [weak self] _ in self?.sync() }

        observer = NotificationCenter.default.addObserver(
            forName: UIApplication.didBecomeActiveNotification, object: nil, queue: .main
        ) { [weak self] _ in
            Task { @MainActor in self?.activated() }
        }

        housekeeper = Task { [weak self] in
            while !Task.isCancelled {
                self?.housekeeping()
                try? await Task.sleep(for: .seconds(2))
            }
        }
    }

    /// Löst hängende Updates und räumt alte Live Activities weg, die iOS nicht gleich entfernt hat.
    private func housekeeping() {
        if Date().timeIntervalSince(lastKeepAliveCheck) > 10 {
            lastKeepAliveCheck = Date()
            BackgroundKeepAlive.shared.ensureRunning()
        }
        if !isRestarting, Date().timeIntervalSince(lastCleanup) > 10, !leftovers().isEmpty {
            endLeftovers()
        }
        if let since = updateInFlightSince, Date().timeIntervalSince(since) > updateTimeout {
            updateInFlightSince = nil
            workerID += 1                        // alter Worker beendet sich, falls er je zurückkommt
            worker = nil
            forceSync()
        }
    }

    /// Alle Live Activities außer der aktuellen. Nur, wenn wir die aktuelle selbst gestartet haben:
    /// Eine beim App-Start übernommene könnte gerade die alte, hängende sein.
    private func leftovers() -> [Activity<LyricsAttributes>] {
        guard let current = activity, activityStartedAt != nil else { return [] }
        return Activity<LyricsAttributes>.activities.filter { $0.id != current.id && $0.activityState != .dismissed }
    }

    /// Jede in einer eigenen Task, damit eine hängende die anderen nicht aufhält.
    private func endLeftovers() {
        lastCleanup = Date()
        for a in leftovers() {
            Task { await a.end(nil, dismissalPolicy: .immediate) }
        }
    }

    private func adopt(_ a: Activity<LyricsAttributes>) {
        activity = a
        activityStartedAt = Date()
        updateCount = 0
        lastLatency = nil
        info = describe(a)
    }

    /// App kommt in den Vordergrund: beim ersten Mal nach App-Start immer frisch starten, danach nur wenn nötig.
    private func activated() {
        if !didColdStartReset {
            didColdStartReset = true
            restart()
            return
        }
        let age = Date().timeIntervalSince(activityStartedAt ?? .distantPast)
        let slow = (lastLatency ?? 0) > 2
        if age > maxAge || slow || activity == nil {
            restart()
        } else {
            forceSync()
        }
    }

    /// Erzwingt eine Aktualisierung (auch wenn sich der Zustand nicht geändert hat).
    func forceSync() {
        lastState = nil
        sync()
    }

    /// Startet eine frische Live Activity (App im Vordergrund).
    func restart() {
        Task { await performRestart() }
    }

    /// Einstieg für RestartLyricsIntent (↻-Knopf, Kurzbefehl, Automation bei neuem Lied).
    func restartFromIntent() async -> Bool {
        BackgroundKeepAlive.shared.ensureRunning()
        let ok = await performRestart()
        if ok {
            intentRestartCount += 1
            UNUserNotificationCenter.current().removeAllDeliveredNotifications()
        }
        return ok
    }

    // MARK: Neustart pro Lied im Hintergrund (über Mitteilung + Automation)

    /// Schalter in der App (Standard: aus, weil dafür eine Automation eingerichtet sein muss).
    private static var songNoticeEnabled: Bool { UserDefaults.standard.bool(forKey: "songNotice") }

    /// Fragt nach der Erlaubnis für Mitteilungen. Ohne sie kann die Automation nicht auslösen.
    func requestNoticePermission() async -> Bool {
        let ok = (try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert])) ?? false
        noticeStatus = ok ? "" : "Mitteilungen sind nicht erlaubt (Einstellungen → Apps → LyricsDrive → Mitteilungen)"
        return ok
    }

    /// Neues Lied im Hintergrund: Automation anstoßen, außer die Live Activity ist noch frisch (schnelles Überspringen).
    private func announceSong(_ e: LyricsEngine) {
        guard Self.songNoticeEnabled,
              Date().timeIntervalSince(activityStartedAt ?? .distantPast) > 60,
              Date().timeIntervalSince(lastSongNotice) > 60 else { return }
        lastSongNotice = Date()
        postNotice(body: "\(e.title) – \(e.artist)", delay: nil)
    }

    /// Zum Ausprobieren: Die Mitteilung kommt verzögert, damit man vorher die App verlassen kann.
    func testNotice() {
        postNotice(body: "Test der Automation", delay: 8)
    }

    /// Ohne Ton und ohne das Display zu wecken. Der Titel ist der Filter der Automation, also nicht ändern.
    private func postNotice(body: String, delay: TimeInterval?) {
        let content = UNMutableNotificationContent()
        content.title = "Neues Lied"
        content.body = body
        content.interruptionLevel = .passive
        let trigger = delay.map { UNTimeIntervalNotificationTrigger(timeInterval: $0, repeats: false) }
        // Neue Kennung pro Mitteilung, sonst wäre es nur die Änderung einer alten.
        let request = UNNotificationRequest(identifier: UUID().uuidString, content: content, trigger: trigger)
        let center = UNUserNotificationCenter.current()
        center.removeAllDeliveredNotifications()
        Task {
            do {
                try await center.add(request)
                songNoticeCount += 1
                noticeStatus = ""
            } catch {
                noticeStatus = "Mitteilung fehlgeschlagen: \(error.localizedDescription)"
            }
        }
    }

    /// Erst die alten Live Activities beenden, dann die neue starten. Andersherum bleibt CarPlay auf der alten,
    /// hängenden stehen und man muss zur neuen wischen.
    /// Lehnt iOS den Start ab, gibt es bis zum nächsten Neustart (nächstes Lied, ↻, App öffnen) keine Anzeige.
    @discardableResult
    func performRestart() async -> Bool {
        guard !isRestarting else { return false }
        guard MusicSelection.shared.isReady else { end(); return false }
        guard ActivityAuthorizationInfo().areActivitiesEnabled else {
            info = "Live Activities sind in den iPhone-Einstellungen aus"
            return false
        }
        isRestarting = true
        defer { isRestarting = false }

        // Laufende Updates abbrechen, sie gehören noch zur alten Live Activity
        workerID += 1
        worker = nil
        updateInFlightSince = nil
        pending = nil
        activity = nil
        await endAllAndWait()

        let state = makeState()
        let score = Date().timeIntervalSinceReferenceDate
        do {
            let new = try Activity<LyricsAttributes>.request(attributes: LyricsAttributes(),
                                                             content: ActivityContent(state: state, staleDate: staleDate(),
                                                                                      relevanceScore: score),
                                                             pushType: nil)
            relevance = score
            adopt(new)
            lastState = state
            lastUpdate = Date()
        } catch {
            activityStartedAt = nil              // nächstes Lied darf die Automation sofort wieder anstoßen
            lastState = nil
            restartFailed += 1
            info = "Neustart abgelehnt: \(error.localizedDescription)"
            print("🚗 Live Activity Start-Fehler:", error)
            return false
        }
        sync()
        return true
    }

    /// Beendet alle Live Activities und wartet höchstens 3 s, bis iOS sie entfernt hat.
    /// Was dann noch da ist, räumt housekeeping() später weg.
    private func endAllAndWait() async {
        func remaining() -> [Activity<LyricsAttributes>] {
            Activity<LyricsAttributes>.activities.filter { $0.activityState != .dismissed }
        }
        let old = remaining()
        guard !old.isEmpty else { cleanupInfo = "keine vorhanden"; return }
        let t0 = Date()
        lastCleanup = t0
        for a in old {
            Task { await a.end(nil, dismissalPolicy: .immediate) }
        }
        while !remaining().isEmpty, Date().timeIntervalSince(t0) < 3 {
            try? await Task.sleep(for: .milliseconds(100))
        }
        let left = remaining().count
        cleanupInfo = left == 0
            ? String(format: "nach %.1f s entfernt", Date().timeIntervalSince(t0))
            : "\(left) nach 3 s noch da"
        // Der Anzeige (CarPlay) Zeit geben, die alte wirklich auszublenden
        try? await Task.sleep(for: .milliseconds(500))
    }

    private func describe(_ a: Activity<LyricsAttributes>) -> String {
        switch a.activityState {
        case .pending:   return "geplant"
        case .active:    return "aktiv"
        case .stale:     return "veraltet"
        case .ended:     return "beendet"
        case .dismissed: return "entfernt"
        @unknown default: return "?"
        }
    }

    /// Schalter "Karaoke-Modus" in der App (Standard: an).
    private static var karaokeEnabled: Bool {
        UserDefaults.standard.object(forKey: "karaoke") as? Bool ?? true
    }

    /// Aktuelle Zeile + Vorschau der nächsten Zeile (2 Zeilen im CarPlay).
    private func makeState() -> LyricsAttributes.ContentState {
        let e = LyricsEngine.shared

        func text(_ k: Int) -> String? {
            guard e.lines.indices.contains(k) else { return nil }
            let t = e.lines[k].text
            return t.isEmpty ? "♪" : t
        }

        switch e.status {
        case .ok:
            let i = e.currentIndex ?? -1
            let timing = Self.karaokeEnabled ? e.lineTiming : nil
            return .init(line: text(i) ?? "♪", more: text(i + 1) ?? "", title: e.title, artist: e.artist,
                         lineStart: timing?.start, lineEnd: timing?.end, pausedAt: timing?.pausedAt)
        case .loading:
            return .init(line: "Lade Songtext …", more: "", title: e.title, artist: e.artist)
        case .noLyrics:
            return .init(line: "Kein Songtext gefunden", more: "", title: e.title, artist: e.artist)
        case .idle, .loggedOut:
            return .init(line: "Warte auf Musik …", more: "", title: "", artist: "")
        }
    }

    /// Ab wann iOS die Anzeige als veraltet kennzeichnet, falls kein Update mehr ankommt (App beendet oder von iOS
    /// gedrosselt). Kostet kein eigenes Update. Bei Pause oder ohne Songtext darf die Anzeige beliebig lange stehen.
    private func staleDate() -> Date? {
        guard let timing = LyricsEngine.shared.lineTiming, timing.pausedAt == nil else { return nil }
        return max(timing.end, Date()).addingTimeInterval(staleAfter)
    }

    private func sync() {
        // Nur bei wirklicher Abmeldung beenden (nicht anhand des Engine-Status).
        guard MusicSelection.shared.isReady else { end(); return }

        if let a = activity, a.activityState != .active && a.activityState != .stale {
            activity = nil
            lastState = nil
        }

        guard ActivityAuthorizationInfo().areActivitiesEnabled else {
            info = "Live Activities sind in den iPhone-Einstellungen aus"
            return
        }

        // Neuer Song: im Vordergrund direkt neu starten, im Hintergrund über die Automation.
        let e = LyricsEngine.shared
        let trackID = e.title + "|" + e.artist
        if trackID != lastTrackID {
            lastTrackID = trackID
            if !e.title.isEmpty, UIApplication.shared.applicationState != .active { announceSong(e) }
            if activity != nil, !e.title.isEmpty, UIApplication.shared.applicationState == .active,
               Date().timeIntervalSince(lastRefreshAttempt) > 120 {
                lastRefreshAttempt = Date()
                restart()
                return
            }
        }

        let state = makeState()
        let content = ActivityContent(state: state, staleDate: staleDate(), relevanceScore: relevance)

        // Noch keine Live Activity: starten (geht nur im Vordergrund)
        guard activity != nil else {
            guard UIApplication.shared.applicationState == .active else {
                info = "wartet auf Vordergrund (App öffnen)"
                return
            }
            if !isRestarting, Date().timeIntervalSince(lastRefreshAttempt) > 5 {
                lastRefreshAttempt = Date()
                restart()
            }
            return
        }

        guard state != lastState else { return }     // nur bei echter Änderung aktualisieren
        lastState = state
        push(content)
    }

    /// Passt den Karaoke-Balken an die Verspätung der Anzeige an: Er beginnt bei 0, wenn die Zeile zu sehen ist,
    /// und ist voll, wenn die nächste Zeile zu sehen ist (die ja genauso verspätet ankommt).
    private func alignBar(_ content: ActivityContent<LyricsAttributes.ContentState>) -> ActivityContent<LyricsAttributes.ContentState> {
        var state = content.state
        guard state.pausedAt == nil, let start = state.lineStart, let end = state.lineEnd else { return content }
        let visible = Date().addingTimeInterval(renderDelay)
        // Weit über die übliche Verspätung hinaus: Einstieg mitten in der Zeile (Spulen, Weiter, Neustart)
        if visible.timeIntervalSince(start) < minInterval + typicalDelay { state.lineStart = max(start, visible) }
        // Frühestens nach minInterval kann die nächste Zeile kommen
        state.lineEnd = max(end.addingTimeInterval(typicalDelay), visible.addingTimeInterval(minInterval))
        return ActivityContent(state: state, staleDate: content.staleDate, relevanceScore: content.relevanceScore)
    }

    /// Sendet Updates nacheinander mit Mindestabstand. Kommen währenddessen neue Zustände, wird nur der
    /// neueste gesendet, damit die Anzeige zur aktuellen Stelle springt statt hinterherzulaufen.
    private func push(_ content: ActivityContent<LyricsAttributes.ContentState>) {
        pending = content
        guard worker == nil else { return }
        workerID += 1
        let id = workerID
        worker = Task { [weak self] in
            while let s = self, s.workerID == id, s.pending != nil {
                let wait = s.minInterval - Date().timeIntervalSince(s.lastSent)
                if wait > 0 { try? await Task.sleep(for: .seconds(wait)) }
                guard s.workerID == id else { return }
                guard let next = s.pending, let a = s.activity else { s.pending = nil; break }
                s.pending = nil
                let t0 = Date()
                s.lastSent = t0
                s.updateInFlightSince = t0
                await a.update(s.alignBar(next))
                guard s.workerID == id else { return }   // vom Wächter abgelöst
                s.updateInFlightSince = nil
                s.updateCount += 1
                s.lastUpdate = Date()
                s.lastLatency = Date().timeIntervalSince(t0)
                s.info = s.describe(a)
            }
            if let s = self, s.workerID == id { s.worker = nil }
        }
    }

    private func end() {
        lastState = nil
        pending = nil
        info = "beendet (abgemeldet)"
        activity = nil
        Task {
            for a in Activity<LyricsAttributes>.activities { await a.end(nil, dismissalPolicy: .immediate) }
        }
    }
}
