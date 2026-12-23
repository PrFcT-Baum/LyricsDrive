import CarPlay
import Combine

/// Zeigt die Lyrics als CPListTemplate (CarPlay erlaubt keine eigenen Views – nur Apples Templates).
@MainActor
@objc(CarPlaySceneDelegate)
final class CarPlaySceneDelegate: UIResponder, CPTemplateApplicationSceneDelegate {
    override init() {
        super.init()
        print("🚗 CarPlaySceneDelegate wurde erzeugt")
    }

    private var interfaceController: CPInterfaceController?
    private var template: CPListTemplate?
    private var bag = Set<AnyCancellable>()

    func templateApplicationScene(_ scene: CPTemplateApplicationScene,
                                  didConnect interfaceController: CPInterfaceController) {
        print("🚗 CarPlay verbunden")
        self.interfaceController = interfaceController

        let t = CPListTemplate(title: "Lyrics", sections: [])
        template = t
        interfaceController.setRootTemplate(t, animated: false, completion: nil)

        let engine = LyricsEngine.shared
        engine.start()

        // objectWillChange feuert VOR der Änderung -> auf den nächsten Runloop-Tick warten
        engine.objectWillChange
            .debounce(for: .milliseconds(50), scheduler: RunLoop.main)
            .sink { [weak self] _ in self?.refresh() }
            .store(in: &bag)
        refresh()
    }

    func templateApplicationScene(_ scene: CPTemplateApplicationScene,
                                  didDisconnectInterfaceController interfaceController: CPInterfaceController) {
        bag.removeAll()
        template = nil
        self.interfaceController = nil
    }

    private func refresh() {
        let e = LyricsEngine.shared
        var items: [CPListItem] = []
        var header: String?

        switch e.status {
        case .loggedOut:
            items = [CPListItem(text: "Nicht verbunden", detailText: "Bitte die App am iPhone öffnen und bei Spotify anmelden")]
        case .idle:
            items = [CPListItem(text: "Es läuft gerade nichts", detailText: "Spiele einen Song in Spotify ab")]
        case .loading:
            header = headerText(e)
            items = [CPListItem(text: "Lade Songtext …", detailText: nil)]
        case .noLyrics:
            header = headerText(e)
            items = [CPListItem(text: "Kein synchronisierter Songtext gefunden", detailText: nil)]
        case .ok:
            header = headerText(e)
            let i = e.currentIndex ?? -1
            func text(_ idx: Int) -> String? {
                guard e.lines.indices.contains(idx) else { return nil }
                return e.lines[idx].text.isEmpty ? "♪" : e.lines[idx].text
            }
            if let prev = text(i - 1) { items.append(CPListItem(text: prev, detailText: nil)) }
            if let cur = text(i) {
                for (n, row) in wrap(cur).enumerated() {
                    items.append(CPListItem(text: n == 0 ? "▶ " + row : "   " + row, detailText: nil))
                }
            } else {
                items.append(CPListItem(text: "♪", detailText: nil))
            }
            for k in 1...3 { if let nxt = text(i + k) { items.append(CPListItem(text: nxt, detailText: nil)) } }
        }

        template?.updateSections([CPListSection(items: items, header: header, sectionIndexTitle: nil)])
    }

    private func headerText(_ e: LyricsEngine) -> String { "\(e.title) – \(e.artist)" }

    /// Lange Zeilen umbrechen, sonst schneidet CarPlay sie ab.
    private func wrap(_ s: String, width: Int = 34) -> [String] {
        var rows: [String] = []
        var cur = ""
        for w in s.split(separator: " ") {
            if cur.isEmpty { cur = String(w) }
            else if cur.count + 1 + w.count <= width { cur += " " + w }
            else { rows.append(cur); cur = String(w) }
        }
        if !cur.isEmpty { rows.append(cur) }
        return rows.isEmpty ? ["♪"] : rows
    }
}
