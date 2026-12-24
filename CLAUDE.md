# LyricsDrive

iOS-App, die Spotify-Songtexte als Live Activity zeigt (auch in CarPlay). Antworten und UI-Texte auf Deutsch.

- `Carplay_Lyrics/`: App. `LyricsWidget/`: Live Activity. `LyricsAttributes.swift` gehört zu beiden Targets.
- `LyricApp/`, `LyricAppExtension/` und `Carplay Lyrics.xcodeproj` sind alte Vorlagen und werden nicht gebaut.
- In Cloud-Sitzungen (Linux) gibt es kein Xcode. Ob es baut, zeigt erst der GitHub-Workflow "App bauen".
- Jeder Push auf `main` baut eine unsignierte IPA und legt sie unter Releases ab. Installiert wird sie mit SideStore.

Regeln, die durch Tests entstanden sind:
- iOS lässt Live Activities im Hintergrund nur über `RestartLyricsIntent` neu starten. Updates sind dort erlaubt.
- Neustart pro Lied im Hintergrund läuft deshalb über eine stille Mitteilung ("Neues Lied"), auf die eine
  Kurzbefehle-Automation des Nutzers (iOS 27) mit `RestartLyricsIntent` reagiert. Titel nicht ändern: Er ist der Filter.
- Beim Neustart erst die alte Live Activity beenden, dann die neue starten. Andersherum bleibt CarPlay auf der alten
  stehen und der Nutzer muss wischen.
- Sparsam mit Live-Activity-Updates umgehen (etwa eins pro Zeile), sonst drosselt iOS. Der Karaoke-Balken läuft
  deshalb über `ProgressView(timerInterval:)` von selbst.
- Keine vorgeplanten Neustarts alle 12 Minuten: Das wollte der Nutzer ausdrücklich nicht.
- CarPlay-Apps brauchen eine Freigabe von Apple. Die Berechtigung ist nur für Simulator-Builds eingetragen.
  Die CarPlay-Ansicht soll nur neu starten, keine Lyrics zeigen. Der Nutzer hat kein bezahltes
  Entwicklerkonto, deshalb gibt es fürs Auto `RestartWidget` (CarPlay-Widget, braucht keine Freigabe).
