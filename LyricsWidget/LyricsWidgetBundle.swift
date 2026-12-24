import WidgetKit
import SwiftUI

/// Ersetzt den kompletten Inhalt der Bundle-Datei, die Xcode in der Extension angelegt hat.
@main
struct LyricsWidgetBundle: WidgetBundle {
    var body: some Widget {
        LyricsLiveActivity()
        RestartWidget()
    }
}
