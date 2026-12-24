import CarPlay

/// CarPlay-Ansicht der App: nur ein Knopf, der die Live Activity neu startet. Songtexte zeigt sie bewusst nicht.
/// Erscheint im Auto erst, wenn Apple die CarPlay-Berechtigung erteilt hat (sonst nur im Simulator).
@MainActor
@objc(CarPlaySceneDelegate)
final class CarPlaySceneDelegate: UIResponder, CPTemplateApplicationSceneDelegate {
    private var interfaceController: CPInterfaceController?

    func templateApplicationScene(_ scene: CPTemplateApplicationScene,
                                  didConnect interfaceController: CPInterfaceController) {
        self.interfaceController = interfaceController
        LyricsEngine.shared.start()

        let item = CPListItem(text: "Lyrics neu starten", detailText: nil,
                              image: UIImage(systemName: "arrow.clockwise"))
        item.handler = { item, completion in
            Task { @MainActor in
                let ok = await LiveActivityController.shared.performRestart()
                (item as? CPListItem)?.setDetailText(ok ? "Neu gestartet ✓" : "Nicht möglich, bitte die App am iPhone öffnen")
                completion()
            }
        }
        let template = CPListTemplate(title: "LyricsDrive", sections: [CPListSection(items: [item])])
        interfaceController.setRootTemplate(template, animated: false, completion: nil)
    }

    func templateApplicationScene(_ scene: CPTemplateApplicationScene,
                                  didDisconnectInterfaceController interfaceController: CPInterfaceController) {
        self.interfaceController = nil
    }
}
