import AVFoundation
import CoreLocation
import Combine
import UIKit

// MARK: - Standort-Modus (zweite Methode, hält die App sehr zuverlässig am Leben)

/// Läuft mit minimaler Genauigkeit. Der Standort wird nicht ausgewertet oder gespeichert,
/// iOS lässt die App damit nur im Hintergrund weiterlaufen (blauer Balken / blaue Pille).
@MainActor
final class LocationKeepAlive: NSObject, CLLocationManagerDelegate {
    private let manager = CLLocationManager()
    private var wanted = false
    var onStatus: ((String) -> Void)?

    func start() {
        wanted = true
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyThreeKilometers
        manager.pausesLocationUpdatesAutomatically = false
        manager.allowsBackgroundLocationUpdates = true   // braucht UIBackgroundModes = location
        manager.showsBackgroundLocationIndicator = true
        evaluate()
    }

    func stop() {
        wanted = false
        manager.stopUpdatingLocation()
        onStatus?("Aus")
    }

    private func evaluate() {
        guard wanted else { return }
        switch manager.authorizationStatus {
        case .notDetermined:
            onStatus?("Warte auf Erlaubnis …")
            manager.requestWhenInUseAuthorization()
        case .authorizedWhenInUse, .authorizedAlways:
            manager.startUpdatingLocation()
            onStatus?("Läuft ✓")
        default:
            onStatus?("Nicht erlaubt (Einstellungen → Datenschutz → Ortungsdienste)")
        }
    }

    nonisolated func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        Task { @MainActor in self.evaluate() }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        let msg = error.localizedDescription
        Task { @MainActor in self.onStatus?("Fehler: \(msg)") }
    }
}

// MARK: - Audio-Modus + Steuerung

/// Hält die App im Hintergrund am Leben: (1) lautlose Audiowiedergabe, (2) minimale Standortnutzung.
/// Voraussetzung in der Info.plist: UIBackgroundModes enthält "audio" und "location".
@MainActor
final class BackgroundKeepAlive: ObservableObject {
    static let shared = BackgroundKeepAlive()

    @Published private(set) var status = "Aus"            // Audio
    @Published private(set) var locationStatus = "Aus"    // Standort

    private var backgroundModes: [String] {
        Bundle.main.object(forInfoDictionaryKey: "UIBackgroundModes") as? [String] ?? []
    }
    var infoPlistHasAudioMode: Bool { backgroundModes.contains("audio") }
    var infoPlistHasLocationMode: Bool { backgroundModes.contains("location") }

    private var player: AVAudioPlayer?
    private var enabled = false
    private var observers: [NSObjectProtocol] = []
    private var retryTask: Task<Void, Never>?
    private let location = LocationKeepAlive()

    private init() {
        location.onStatus = { [weak self] text in self?.locationStatus = text }
    }

    func applySavedSetting() {
        let d = UserDefaults.standard
        setEnabled(d.object(forKey: "keepAlive") as? Bool ?? true)
        setLocationEnabled(d.object(forKey: "keepAliveLocation") as? Bool ?? true)
    }

    // MARK: Standort

    func setLocationEnabled(_ on: Bool) {
        if on {
            guard infoPlistHasLocationMode else {
                locationStatus = "location FEHLT in Info.plist ✗"
                return
            }
            location.start()
        } else {
            location.stop()
            locationStatus = "Aus"
        }
    }

    // MARK: Audio

    func setEnabled(_ on: Bool) {
        enabled = on
        if on {
            installObservers()
            start()
        } else {
            stop()
        }
    }

    private func start() {
        guard enabled else { return }
        if let p = player, p.isPlaying { status = "Läuft ✓"; return }
        retryTask?.cancel()

        do {
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.playback, mode: .default, options: [.mixWithOthers])
            try session.setActive(true)

            let p = try AVAudioPlayer(data: Self.silentWAV())
            p.numberOfLoops = -1
            p.prepareToPlay()
            guard p.play() else {
                throw NSError(domain: "KeepAlive", code: 1,
                              userInfo: [NSLocalizedDescriptionKey: "Player startet nicht"])
            }
            player = p
            status = "Läuft ✓"
        } catch {
            player = nil
            status = "Fehler: \(error.localizedDescription) (neuer Versuch …)"
            retryTask = Task { [weak self] in
                try? await Task.sleep(for: .seconds(3))
                guard !Task.isCancelled else { return }
                self?.start()
            }
        }
    }

    private func stop() {
        retryTask?.cancel()
        player?.stop()
        player = nil
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        status = "Aus"
    }

    /// Startet die stille Wiedergabe neu, falls iOS sie beendet hat (Anruf, Verbindung zum Auto gewechselt, ...).
    func ensureRunning() {
        guard enabled else { return }
        if let p = player, p.isPlaying { return }
        player = nil
        start()
    }

    private func installObservers() {
        guard observers.isEmpty else { return }
        let names: [Notification.Name] = [
            AVAudioSession.interruptionNotification,
            AVAudioSession.routeChangeNotification,      // z. B. CarPlay/Bluetooth getrennt: iOS hält den Player an
            AVAudioSession.mediaServicesWereResetNotification,
            UIApplication.didBecomeActiveNotification,
            UIApplication.didEnterBackgroundNotification
        ]
        for name in names {
            let token = NotificationCenter.default.addObserver(forName: name, object: nil, queue: .main) { [weak self] _ in
                Task { @MainActor in
                    // Nach einem Reset des Audiosystems ist der alte Player unbrauchbar
                    if name == AVAudioSession.mediaServicesWereResetNotification { self?.player = nil }
                    self?.ensureRunning()
                }
            }
            observers.append(token)
        }
    }

    /// 1 Sekunde Stille als WAV, direkt im Speicher erzeugt.
    private static func silentWAV(sampleRate: Int = 8000) -> Data {
        let dataSize = sampleRate * 2
        var d = Data()
        func u32(_ v: UInt32) { var x = v.littleEndian; d.append(Data(bytes: &x, count: 4)) }
        func u16(_ v: UInt16) { var x = v.littleEndian; d.append(Data(bytes: &x, count: 2)) }
        d.append("RIFF".data(using: .ascii)!); u32(UInt32(36 + dataSize))
        d.append("WAVE".data(using: .ascii)!)
        d.append("fmt ".data(using: .ascii)!); u32(16); u16(1); u16(1)
        u32(UInt32(sampleRate)); u32(UInt32(sampleRate * 2)); u16(2); u16(16)
        d.append("data".data(using: .ascii)!); u32(UInt32(dataSize))
        d.append(Data(count: dataSize))
        return d
    }
}
