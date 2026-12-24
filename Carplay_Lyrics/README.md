# LyricsDrive – Live-Songtext von Spotify auf CarPlay

## So funktioniert's
1. **Spotify Web API** (`/me/player/currently-playing`) liefert Titel, Künstler und Wiedergabeposition.
2. **LRCLIB** (lrclib.net, frei nutzbar) liefert zeitsynchronisierte Songtexte. Spotifys eigene Lyrics sind über die öffentliche API nicht zugänglich.
3. Die App pollt Spotify alle ~4 s und rechnet die Position dazwischen lokal weiter (Timer alle 0,25 s), daher bleibt die Anzeige flüssig und Spulen/Pause wird erkannt.
4. Die aktuelle Zeile erscheint als Live Activity, auch in CarPlay. Die CarPlay-App selbst (nur mit Freigabe von Apple) hat nur einen Knopf zum Neustarten.

## Einrichtung
1. **Spotify**: https://developer.spotify.com/dashboard → App erstellen
   - Redirect URI: `lyricsdrive://callback`
   - API: *Web API*
   - Unter *User Management* deinen Spotify-Account eintragen (Development Mode)
   - Client ID in `SpotifyAuth.swift` (`SpotifyConfig.clientID`) eintragen
2. **Xcode**: neues iOS-App-Projekt (SwiftUI, iOS 16+), die `.swift`-Dateien hinzufügen.
3. `Info-additions.plist` in die Info.plist übernehmen, `LyricsDrive.entitlements` als Entitlements-Datei setzen.
4. **CarPlay-Entitlement**:
   - Simulator: *I/O → External Displays → CarPlay* – funktioniert mit dem Entitlement in der Datei.
   - Echtes Auto: Entitlement bei Apple beantragen (https://developer.apple.com/contact/carplay), Kategorie *Audio*, danach in den Provisioning-Profile aktivieren.
5. Auf dem iPhone starten → "Mit Spotify verbinden" → in CarPlay erscheint die App.

## Wichtige Einschränkungen
- **Kein freies Layout**: CarPlay erlaubt nur Apples Templates, deshalb eine Liste statt großer Karaoke-Schrift. CarPlay-Widgets (iOS 26) können nicht sekundengenau aktualisieren, daher ist die Template-Lösung die einzig sinnvolle.
- **Entitlement**: Apple vergibt Audio-Entitlements an echte Audio-Apps. Für den privaten Einsatz kann es klappen, für den App Store ist eine Freigabe unwahrscheinlich.
- **Abdeckung**: nicht jeder Song hat synchronisierte Lyrics bei LRCLIB.
- **Latenz**: `lyricsOffset` in `LyricsEngine.swift` (Standard 0,4 s) nach Gefühl anpassen.
- Lyrics werden nur zur Laufzeit geladen und angezeigt, nicht gespeichert oder mitgeliefert.
