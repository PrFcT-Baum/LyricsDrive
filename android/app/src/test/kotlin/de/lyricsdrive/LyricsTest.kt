package de.lyricsdrive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    @Test fun formularKodierung() {
        assertEquals("q=a+%26+b%C3%BC", Http.query(mapOf("q" to "a & bü")))
    }
}
