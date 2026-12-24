import WidgetKit
import SwiftUI
import AppIntents

/// Kleines Widget, das als Ganzes ein Neustart-Knopf ist. Gedacht für CarPlay (ab iOS 26, nur Touchscreens):
/// Widgets erscheinen dort ohne Apples CarPlay-Freigabe, das App-Symbol nicht.
struct RestartWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "RestartWidget", provider: RestartProvider()) { _ in
            RestartWidgetView()
        }
        .configurationDisplayName("Lyrics neu starten")
        .description("Startet die Songtext-Anzeige neu, auch in CarPlay.")
        .supportedFamilies([.systemSmall])
    }
}

struct RestartEntry: TimelineEntry {
    let date: Date
}

/// Der Inhalt ändert sich nie, deshalb genügt ein einziger Eintrag.
struct RestartProvider: TimelineProvider {
    func placeholder(in context: Context) -> RestartEntry { RestartEntry(date: .now) }

    func getSnapshot(in context: Context, completion: @escaping (RestartEntry) -> Void) {
        completion(RestartEntry(date: .now))
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<RestartEntry>) -> Void) {
        completion(Timeline(entries: [RestartEntry(date: .now)], policy: .never))
    }
}

struct RestartWidgetView: View {
    var body: some View {
        Button(intent: RestartLyricsIntent()) {
            VStack(spacing: 8) {
                Image(systemName: "arrow.clockwise")
                    .font(.system(size: 40, weight: .bold))
                    .foregroundStyle(.green)
                Text("Lyrics neu starten")
                    .font(.headline)
                    .multilineTextAlignment(.center)
                    .minimumScaleFactor(0.7)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .contentShape(Rectangle())      // die ganze Fläche ist antippbar
        }
        .buttonStyle(.plain)
        .containerBackground(.background, for: .widget)
    }
}
