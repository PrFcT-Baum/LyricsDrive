# LyricsDrive

iOS-App, die Songtexte zu Spotify oder Apple Music als Live Activity zeigt (auch in CarPlay). Antworten und UI-Texte auf Deutsch.

- `Carplay_Lyrics/`: App. `LyricsWidget/`: Live Activity. `LyricsAttributes.swift` gehört zu beiden Targets.
- `LyricApp/`, `LyricAppExtension/` und `Carplay Lyrics.xcodeproj` sind alte Vorlagen und werden nicht gebaut.
- `android/`: eigenständige Android-App (Kotlin, ohne Bibliotheken) mit derselben Logik wie `LyricsEngine.swift`.
  Mitteilung statt Live Activity, Mediensitzung für Android Auto statt CarPlay. Baut auch unter Linux:
  `cd android && ./gradlew testReleaseUnitTest assembleRelease` (braucht das Android-SDK).
  `privat.keystore` nicht ersetzen, sonst lassen sich Updates nicht über die alte App installieren.
- In Cloud-Sitzungen (Linux) gibt es kein Xcode. Ob es baut, zeigt erst der GitHub-Workflow "App bauen".
- Jeder Push auf `main` baut eine unsignierte IPA und eine APK und legt beide unter Releases ab. Die IPA wird mit SideStore installiert.

- Musikquelle wählbar: Spotify (Web API) oder Apple Music. Apple Music auf iOS über `MPMusicPlayerController`, nicht MusicKit
  (bräuchte ein bezahltes Konto); auf Android über die Mediensitzung der App (Benachrichtigungszugriff).
- Spotify auf Android geht ebenso vom Handy (`LocalPlayer`), ohne Anmeldung. Nötig für andere Nutzer: Die Web API gibt 403 für
  Konten, die nicht im Spotify-Dashboard eingetragen sind. Auf iOS gibt es diesen Weg nicht.
- Android Auto: Schriftgröße und Layout bestimmt das Auto. Weil der Tacho (z. B. BMW iDrive 8.5) lange Titel abschneidet, teilt
  `CarLines` lange Zeilen nur für die Mediensitzung auf (`carWidth`, in der App einstellbar). Handy-Anzeige bleibt ungeteilt.
- Android Auto meldet "scheint momentan nicht zu funktionieren", wenn der Dienst abstürzt oder keinen Zustand liefert. Deshalb
  `startForeground` immer absichern und stets einen `PlaybackState` setzen. Diagnose: Knopf "Fehlerbericht teilen" (`Diagnose.kt`).
- Lenkradtasten kommen als `KeyEvent` in `onMediaButtonEvent` an, je nach Auto auch als Vorspulen/Zurückspulen. Weiter geht es
  direkt an die Sitzung von Spotify/Apple Music (`LocalPlayer.control`), nur ohne Benachrichtigungszugriff als Medientaste.
- Updates in der App: Beide Apps fragen das öffentliche Repo `PrFcT-Baum/LyricsDrive-Downloads` nach dem neuesten Release
  (`build-N`, N = Build-Nummer). `scripts/release.sh` füllt es, Secret `DOWNLOADS_TOKEN` (nur Schreibrecht dort).
  IPA und APK erscheinen unabhängig voneinander; fehlt die eigene Datei noch, melden die Apps kein Update.
  Dorthin kommen nur IPA und APK, kein Code und keine Commit-Texte: Dieses Repo hier ist privat.
- Build eines Branches ohne Release prüfen: Workflow "App bauen" von Hand auf dem Branch starten.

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
- Gegen Hängenbleiben: kurze Zeitlimits für alle Abrufe (`Net.session`), stille Wiedergabe alle 10 s prüfen, kleine
  Positionssprünge glätten (`setAnchor`). Kommt 60 s nach Zeilenende kein Update, zeigt die Live Activity über
  `staleDate` "Anzeige angehalten". Ob iOS drosselt, kann die App selbst nicht erkennen.
