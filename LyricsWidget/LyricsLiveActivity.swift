import ActivityKit
import WidgetKit
import SwiftUI
import AppIntents

/// Gehört NUR zur Widget-Extension.
struct LyricsLiveActivity: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: LyricsAttributes.self) { context in
            LyricsActivityView(state: context.shown)
                .padding()
        } dynamicIsland: { context in
            DynamicIsland {
                DynamicIslandExpandedRegion(.center) {
                    VStack(spacing: 2) {
                        Text(context.shown.line)
                            .font(.headline)
                            .multilineTextAlignment(.center)
                        KaraokeBar(start: context.shown.lineStart, end: context.shown.lineEnd, pausedAt: context.shown.pausedAt)
                        if !context.shown.more.isEmpty {
                            Text(context.shown.more)
                                .font(.caption)
                                .foregroundStyle(.secondary)
                                .multilineTextAlignment(.center)
                        }
                    }
                }
                DynamicIslandExpandedRegion(.bottom) {
                    HStack {
                        if !context.shown.title.isEmpty {
                            Text("\(context.shown.title) – \(context.shown.artist)")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                        RestartButton()
                    }
                }
            } compactLeading: {
                Image(systemName: "music.note")
            } compactTrailing: {
                Text(context.shown.line).lineLimit(1).frame(maxWidth: 60)
            } minimal: {
                Image(systemName: "music.note")
            }
        }
        .supplementalActivityFamilies([.small])   // macht die Live Activity für CarPlay verfügbar
    }
}

private extension ActivityViewContext<LyricsAttributes> {
    /// Kommt lange kein Update, steht hier ein Hinweis statt einer alten Zeile, die wie aktuell aussieht.
    var shown: LyricsAttributes.ContentState {
        guard isStale else { return state }
        return .init(line: "Anzeige angehalten", more: "Bitte Lyrics neu starten", title: state.title, artist: state.artist)
    }
}

struct LyricsActivityView: View {
    @Environment(\.activityFamily) private var family
    let state: LyricsAttributes.ContentState

    var body: some View {
        switch family {
        case .small:   // so sieht es in CarPlay aus
            VStack(alignment: .leading, spacing: 2) {
                Text(state.line)
                    .font(.headline)
                    .lineLimit(2)
                    .minimumScaleFactor(0.6)
                KaraokeBar(start: state.lineStart, end: state.lineEnd, pausedAt: state.pausedAt)
                if !state.more.isEmpty {
                    Text(state.more)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(3)
                        .minimumScaleFactor(0.7)
                }
            }
        default:       // Sperrbildschirm
            HStack {
                VStack(alignment: .leading, spacing: 4) {
                    Text(state.line).font(.title3.bold())
                    KaraokeBar(start: state.lineStart, end: state.lineEnd, pausedAt: state.pausedAt)
                    if !state.more.isEmpty {
                        Text(state.more).font(.callout).foregroundStyle(.secondary)
                    }
                    if !state.title.isEmpty {
                        Text("\(state.title) – \(state.artist)")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                }
                Spacer(minLength: 8)
                RestartButton()
            }
        }
    }
}

/// Startet die Anzeige neu, ohne die App zu öffnen. In CarPlay sind Live Activities nicht antippbar.
struct RestartButton: View {
    var body: some View {
        Button(intent: RestartLyricsIntent()) {
            Image(systemName: "arrow.clockwise")
        }
        .accessibilityLabel("Lyrics neu starten")
    }
}
