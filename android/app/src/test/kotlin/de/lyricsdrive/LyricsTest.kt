package de.lyricsdrive

import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.PlaybackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LyricsTest {
    @Test fun lrcMitMehrerenZeitenUndMetadaten() {
        val lines = Lrc.parse("[ar:Test]\n[00:10.50][01:00.00]Refrain\n[00:05.00] Anfang \nohne Zeit\n[00:20.00]")
        assertEquals(listOf(LyricLine(5.0, "Anfang"), LyricLine(10.5, "Refrain"),
            LyricLine(20.0, ""), LyricLine(60.0, "Refrain")), lines)
    }

    @Test fun aktuelleZeile() {
        val lines = Lrc.parse("[00:05.00]A\n[00:10.00]B")
        assertEquals(-1, Lrc.indexAt(lines, 4.9))
        assertEquals(0, Lrc.indexAt(lines, 5.0))
        assertEquals(1, Lrc.indexAt(lines, 99.0))
        assertEquals(-1, Lrc.indexAt(emptyList(), 1.0))
    }

    @Test fun spotifyAntwort() {
        val pb = SpotifyAuth.parsePlayback("""{"is_playing":true,"progress_ms":1500,"currently_playing_type":"track",
            "item":{"id":"x","name":"Lied","duration_ms":200000,"artists":[{"name":"A"},{"name":"B"}],"album":{"name":"C"}}}""")
        assertEquals(Playback("x", "Lied", listOf("A", "B"), "C", 200.0, 1.5, true), pb)
        assertNull(SpotifyAuth.parsePlayback("""{"is_playing":true,"currently_playing_type":"ad","item":null}"""))
    }

    @Test fun appleMusicPosition() {
        val meta = MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Lied")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "A").putString(MediaMetadata.METADATA_KEY_ALBUM, "C")
            .putLong(MediaMetadata.METADATA_KEY_DURATION, 200_000).build()
        fun state(s: Int) = PlaybackState.Builder().setState(s, 10_000, 1f, 5_000).build()
        assertEquals(Playback("Lied|A|200", "Lied", listOf("A"), "C", 200.0, 12.0, true, isLocal = true),
            LocalPlayer.playback(meta, state(PlaybackState.STATE_PLAYING), 7_000))
        assertEquals(10.0, LocalPlayer.playback(meta, state(PlaybackState.STATE_PAUSED), 7_000)!!.progress, 0.0)
        val art = Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888)
        val withArt = MediaMetadata.Builder(meta).putBitmap(MediaMetadata.METADATA_KEY_ART, art).build()
        assertEquals(300, LocalPlayer.playback(withArt, null, 0)!!.cover!!.width)
        val ad = MediaMetadata.Builder(meta).putString(MediaMetadata.METADATA_KEY_MEDIA_ID, "spotify:ad:1").build()
        assertNull(LocalPlayer.playback(ad, null, 0))
        assertNull(LocalPlayer.playback(null, null, 0))
    }

    @Test fun updateErkennung() {
        fun release(tag: String, repo: String = "PrFcT-Baum/LyricsDrive-Downloads") = """{"tag_name":"$tag","assets":[
            {"name":"LyricsDrive.ipa","browser_download_url":"https://github.com/$repo/i"},
            {"name":"LyricsDrive.apk","browser_download_url":"https://github.com/$repo/a"}]}"""
        assertEquals(Update(12, "https://github.com/PrFcT-Baum/LyricsDrive-Downloads/a"), Updater.parse(release("build-12"), 9))
        assertNull(Updater.parse(release("build-9"), 9))
        assertNull(Updater.parse(release("build-8"), 9))
        assertNull(Updater.parse("""{"tag_name":"build-12","assets":[]}""", 9))
        assertTrue(runCatching { Updater.parse(release("build-12", "fremd/repo"), 9) }.isFailure)
    }

    @Test fun autoZeilenAufteilen() {
        assertEquals(listOf("Kurze Zeile"), CarLines.split("Kurze Zeile", 24))
        assertEquals(listOf("Die Straße glänzt im", "Abendlicht vor mir"), CarLines.split("Die Straße glänzt im Abendlicht vor mir", 24))
        assertEquals(listOf("Donaudampfschifffahrt", "ahoi"), CarLines.split("Donaudampfschifffahrt ahoi", 12))
        assertEquals(1, CarLines.split("Eine wirklich sehr lange Zeile ohne Aufteilung", 0).size)
        val long = "Und wenn der ganze Himmel über uns zusammenfällt dann fahren wir einfach weiter"
        for (max in 12..60) {
            val parts = CarLines.split(long, max)
            assertEquals(long, parts.joinToString(" "))
            assertTrue(parts.all { it.length <= maxOf(max, "zusammenfällt".length) })
        }
    }

    @Test fun autoTeilNachZeit() {
        val parts = listOf("a".repeat(20), "b".repeat(20))
        assertEquals(0, CarLines.partAt(parts, -1.0, 4.0))
        assertEquals(0, CarLines.partAt(parts, 1.9, 4.0))
        assertEquals(1, CarLines.partAt(parts, 2.0, 4.0))
        assertEquals(1, CarLines.partAt(parts, 2.5, 60.0))      // lange Pause danach: nicht bis zur Hälfte warten
    }

    @Test fun befehlOderTastendruck() {
        val next = android.view.KeyEvent.KEYCODE_MEDIA_NEXT
        assertTrue(LocalPlayer.usesCommand(next, PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_PLAY))
        assertEquals(false, LocalPlayer.usesCommand(next, PlaybackState.ACTION_PLAY))
        assertEquals(false, LocalPlayer.usesCommand(next, 0))
    }

    @Test fun formularKodierung() {
        assertEquals("q=a+%26+b%C3%BC", Http.query(mapOf("q" to "a & bü")))
    }
}
