import Combine
import Foundation
import UIKit
import UserNotifications

/// Sucht im öffentlichen Download-Repo nach einer neueren Version und übergibt sie an SideStore.
/// Selbst installieren darf eine App auf iOS nicht.
@MainActor
final class Updater: ObservableObject {
    static let shared = Updater()

    struct Update: Equatable {
        let build: Int
        let url: URL
        var version: String { "1.0.\(build)" }
    }

    @Published private(set) var available: Update?
    @Published private(set) var status = ""

    private static let repo = "PrFcT-Baum/LyricsDrive-Downloads"
    private let interval: TimeInterval = 6 * 3600
    private var task: Task<Void, Never>?

    private init() {}

    var currentBuild: Int { Int(Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "") ?? 0 }

    /// Beim App-Start und danach alle 6 Stunden, solange die App läuft (auch im Hintergrund).
    func start() {
        guard task == nil else { return }
        task = Task { [weak self] in
            while !Task.isCancelled {
                guard let self else { return }
                await self.check()
                if let update = self.available { self.notify(update) }
                try? await Task.sleep(for: .seconds(self.interval))
            }
        }
    }

    private struct Release: Decodable {
        let tag_name: String
        let assets: [Asset]
        struct Asset: Decodable { let name: String; let browser_download_url: String }
    }

    func check() async {
        status = "Suche nach Updates …"
        do {
            var req = URLRequest(url: URL(string: "https://api.github.com/repos/\(Self.repo)/releases/latest")!)
            req.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
            req.cachePolicy = .reloadIgnoringLocalCacheData
            req.timeoutInterval = 10
            let (data, resp) = try await URLSession.shared.data(for: req)
            guard (resp as? HTTPURLResponse)?.statusCode == 200 else { throw URLError(.badServerResponse) }
            let release = try JSONDecoder().decode(Release.self, from: data)
            guard release.tag_name.hasPrefix("build-"), let build = Int(release.tag_name.dropFirst(6))
            else { throw URLError(.cannotParseResponse) }
            // IPA und APK erscheinen getrennt: Fehlt die IPA noch, gibt es für das iPhone noch kein Update
            guard build > currentBuild, let asset = release.assets.first(where: { $0.name == "LyricsDrive.ipa" }) else {
                available = nil
                status = "LyricsDrive ist aktuell"
                return
            }
            guard asset.browser_download_url.hasPrefix("https://github.com/\(Self.repo)/"),
                  let url = URL(string: asset.browser_download_url)
            else { throw URLError(.cannotParseResponse) }
            available = Update(build: build, url: url)
            status = ""
        } catch {
            status = "Update-Suche nicht möglich: \(error.localizedDescription)"
        }
    }

    /// Öffnet SideStore mit der neuen IPA. Fehlt SideStore, lädt Safari die Datei herunter.
    func install() async {
        guard let update = available else { return }
        if let link = URL(string: "sidestore://install?url=\(update.url.absoluteString)"),
           await UIApplication.shared.open(link) { return }
        status = "SideStore wurde nicht gefunden, die IPA wird im Browser geladen."
        await download()
    }

    func download() async {
        guard let update = available else { return }
        _ = await UIApplication.shared.open(update.url)
    }

    /// Eine Mitteilung pro Version, nur wenn Mitteilungen schon erlaubt sind und die App nicht offen ist.
    /// Der Titel darf nicht "Neues Lied" enthalten, sonst löst er die Automation des Nutzers aus.
    private func notify(_ update: Update) {
        let defaults = UserDefaults.standard
        guard UIApplication.shared.applicationState != .active,
              defaults.integer(forKey: "notifiedBuild") < update.build else { return }
        let content = UNMutableNotificationContent()
        content.title = "Update verfügbar"
        content.body = "LyricsDrive \(update.version) kann in der App geladen werden."
        content.interruptionLevel = .passive
        let request = UNNotificationRequest(identifier: "update", content: content, trigger: nil)
        Task {
            if (try? await UNUserNotificationCenter.current().add(request)) != nil {
                defaults.set(update.build, forKey: "notifiedBuild")
            }
        }
    }
}
