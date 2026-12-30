package de.lyricsdrive

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.abs

data class LyricLine(val time: Double, val text: String)

/** LRC-Parser ("[01:23.45] Text") */
object Lrc {
    fun parse(raw: String): List<LyricLine> {
        val out = mutableListOf<LyricLine>()
        for (rawLine in raw.lineSequence()) {
            var rest = rawLine
            val times = mutableListOf<Double>()
            while (rest.startsWith("[")) {
                val close = rest.indexOf(']')
                if (close < 0) break
                parseTime(rest.substring(1, close))?.let { times += it }
                rest = rest.substring(close + 1)
            }
            times.mapTo(out) { LyricLine(it, rest.trim()) }
        }
        return out.sortedBy { it.time }
    }

    private fun parseTime(s: String): Double? {
        val p = s.split(":")
        if (p.size != 2) return null
        val m = p[0].toDoubleOrNull() ?: return null
        val sec = p[1].toDoubleOrNull() ?: return null
        return m * 60 + sec
    }

    /** Letzte Zeile mit time <= pos, oder -1 vor der ersten Zeile. */
    fun indexAt(lines: List<LyricLine>, pos: Double): Int {
        var lo = 0
        var hi = lines.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            if (lines[mid].time <= pos) lo = mid + 1 else hi = mid - 1
        }
        return hi
    }
}

/**
 * Zeilen fürs Auto. Schmale Anzeigen wie der Tacho schneiden lange Zeilen ab, und die Schriftgröße bestimmt das Auto.
 * Deshalb werden lange Zeilen in etwa gleich lange Teile zerlegt, die nacheinander erscheinen.
 */
object CarLines {
    /** Teilt nur zwischen Wörtern. Ein einzelnes zu langes Wort bleibt ganz. */
    fun split(text: String, max: Int): List<String> {
        if (max <= 0 || text.length <= max) return listOf(text)
        val words = text.split(" ").filter { it.isNotEmpty() }
        val count = wrap(words, max).size
        // Schmalste Breite mit gleich vielen Teilen: vermeidet ein einzelnes Wort am Ende
        return (1..max).firstNotNullOf { w -> wrap(words, w).takeIf { it.size == count } }
    }

    private fun wrap(words: List<String>, width: Int): List<String> {
        val out = mutableListOf<String>()
        for (word in words) {
            val last = out.lastOrNull()
            if (last != null && last.length + 1 + word.length <= width) out[out.size - 1] = "$last $word" else out += word
        }
        return out
    }

    /** Welcher Teil gerade gesungen wird, geschätzt nach Textlänge. */
    fun partAt(parts: List<String>, elapsed: Double, available: Double): Int {
        val total = parts.sumOf { it.length }
        if (parts.size < 2 || total == 0) return 0
        // Nach der Zeile kommt oft eine Pause ohne Gesang, sonst erschiene der Rest viel zu spät
        val singing = minOf(available, total * SECONDS_PER_CHAR)
        var before = 0
        var part = 0
        for (i in parts.indices) {
            if (elapsed >= singing * before / total) part = i
            before += parts[i].length
        }
        return part
    }

    private const val SECONDS_PER_CHAR = 0.12
}

class HttpResult(val code: Int, val body: String, val retryAfter: Double?)

object Http {
    fun request(url: String, headers: Map<String, String> = emptyMap(), form: Map<String, String>? = null): HttpResult {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8000
            c.readTimeout = 8000
            headers.forEach(c::setRequestProperty)
            if (form != null) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                c.outputStream.use { it.write(query(form).toByteArray()) }
            }
            val code = c.responseCode
            val stream = if (code < 400) c.inputStream else c.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
            return HttpResult(code, body, c.getHeaderField("Retry-After")?.toDoubleOrNull())
        } finally {
            c.disconnect()
        }
    }

    fun bytes(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8000
            c.readTimeout = 8000
            if (c.responseCode != 200) throw IOException("Bild nicht ladbar (${c.responseCode})")
            return c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }

    fun query(params: Map<String, String>) =
        params.entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }
}

/** LRCLIB: freie, synchronisierte Songtexte. Spotifys eigene sind nicht über die öffentliche API verfügbar. */
object LrcLib {
    /** Vom Handy gelesen stehen mehrere Interpreten in einem Text ("A, B"). Dann hilft oft der erste allein. */
    fun fetchAnyArtist(title: String, artist: String, album: String?, duration: Int): List<LyricLine> {
        val lines = fetch(title, artist, album, duration)
        val first = artist.split(", ", " & ").first()
        return if (lines.isNotEmpty() || first == artist) lines else fetch(title, first, album, duration)
    }

    /** Leeres Ergebnis = es gibt keinen Songtext. Wirft bei Netz-/Serverfehlern, damit neu versucht werden kann. */
    fun fetch(title: String, artist: String, album: String?, duration: Int): List<LyricLine> {
        val base = mapOf("track_name" to title, "artist_name" to artist)
        val exact = base + ("duration" to "$duration") + (album?.let { mapOf("album_name" to it) } ?: emptyMap())
        get("get", exact)?.let { body ->
            val lines = synced(JSONObject(body))?.let(Lrc::parse).orEmpty()
            if (lines.isNotEmpty()) return lines
        }
        // Fallback: Suche, bevorzugt Treffer mit passender Länge
        val list = JSONArray(get("search", base) ?: return emptyList())
        val hits = (0 until list.length()).map(list::getJSONObject).filter { synced(it) != null }
        val best = hits.firstOrNull { abs(it.optDouble("duration", 0.0) - duration) <= 5 } ?: hits.firstOrNull()
        return best?.let { synced(it) }?.let(Lrc::parse).orEmpty()
    }

    private fun synced(o: JSONObject): String? =
        if (o.isNull("syncedLyrics")) null else o.getString("syncedLyrics").ifEmpty { null }

    private fun get(path: String, params: Map<String, String>): String? {
        val r = Http.request("https://lrclib.net/api/$path?${Http.query(params)}",
            mapOf("User-Agent" to "LyricsDrive-Android/1.0"))
        return when (r.code) {
            200 -> r.body
            404 -> null
            else -> throw IOException("LRCLIB antwortet mit ${r.code}")
        }
    }
}
