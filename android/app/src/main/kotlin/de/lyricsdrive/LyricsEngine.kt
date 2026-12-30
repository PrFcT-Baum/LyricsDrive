package de.lyricsdrive

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * Fragt Spotify ab, rechnet die Position dazwischen lokal weiter und bestimmt die aktuelle Zeile.
 * Gleiche Logik wie LyricsEngine.swift. Alles außer den Netzabfragen läuft auf dem Haupt-Thread.
 */
class LyricsEngine private constructor(context: Context) {
    enum class Status { LOGGED_OUT, IDLE, LOADING, NO_LYRICS, OK }

    val auth = SpotifyAuth(context)
    private val local = LocalPlayer(context)
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private val pollExecutor = Executors.newSingleThreadExecutor()
    private val lyricsExecutor = Executors.newCachedThreadPool()

    /** Wird bei jeder sichtbaren Änderung (Zeile, Lied, Pause, Status) aufgerufen. */
    val listeners = CopyOnWriteArraySet<() -> Unit>()

    var status = Status.IDLE; private set
    var title = ""; private set
    var artist = ""; private set
    var index = -1; private set
    var isPlaying = false; private set
    var isRunning = false; private set
    var duration = 0.0; private set
    var lastError: String? = null; private set
    /** Albumcover, null solange keins da ist. */
    var cover: Bitmap? = null; private set
    private var trackSince = 0.0
    private var lines = emptyList<LyricLine>()

    /** Positive Werte zeigen Zeilen früher an, negative später. */
    var offset: Double = prefs.getFloat("offset", DEFAULT_OFFSET.toFloat()).toDouble()
        set(value) { field = value; prefs.edit().putFloat("offset", value.toFloat()).apply(); tick() }
    var karaoke: Boolean = prefs.getBoolean("karaoke", true)
        set(value) { field = value; prefs.edit().putBoolean("karaoke", value).apply(); changed() }

    var source: MusicSource = MusicSource.entries.find { it.name == prefs.getString("source", null) } ?: MusicSource.SPOTIFY
        set(value) {
            if (field == value) return
            field = value
            prefs.edit().putString("source", value.name).apply()
            lastError = null
            if (isRunning) { stop(); start() } else changed()
        }

    /** Darf LyricsDrive das Lied direkt vom Handy lesen? */
    val hasLocalAccess: Boolean get() = local.hasAccess

    /** Steuert die Musik-App direkt. false, wenn das nicht geht. */
    fun control(key: Int) = hasLocalAccess && local.control(source, key)

    /** Zugriff aufs Handy erlaubt oder (nur Spotify) angemeldet? */
    val isReady: Boolean get() = hasLocalAccess || (source == MusicSource.SPOTIFY && auth.isLoggedIn)

    /** Spotify hat das angemeldete Konto abgelehnt (nicht im Dashboard eingetragen). */
    var isRejected = false; private set

    /** So viele Zeichen passen im Auto in eine Zeile. 0 = nicht aufteilen. */
    var carWidth: Int = prefs.getInt("carWidth", DEFAULT_CAR_WIDTH)
        set(value) { field = value; prefs.edit().putInt("carWidth", value).apply(); tick(); changed() }
    private var carPart = 0

    private var trackKey: String? = null
    private var anchorProgress = 0.0
    private var anchorTime = 0.0
    private var lastActive = 0.0
    private var lastPoll = 0.0
    private var mayPollEarly = false             // nicht, wenn Spotify bremst oder nichts läuft
    private var generation = 0                   // verwirft Antworten von vor einem Stopp

    private val pollTask = Runnable { poll() }
    private val tickTask = object : Runnable {
        override fun run() { tick(); main.postDelayed(this, 250) }
    }

    private fun now() = SystemClock.elapsedRealtime() / 1000.0

    val position: Double
        get() = anchorProgress + if (isPlaying) now() - anchorTime else 0.0

    /** Fortschritt der aktuellen Zeile, 0...1. Bei der letzten Zeile bis zum Liedende. */
    val lineProgress: Double
        get() {
            if (status != Status.OK) return 0.0
            val start = lines.getOrNull(index)?.time ?: 0.0
            val end = lines.getOrNull(index + 1)?.time ?: max(duration, start + 5)
            return ((position + offset - start) / max(end - start, 0.1)).coerceIn(0.0, 1.0)
        }

    val currentLine: String
        get() = when (status) {
            Status.OK -> text(index) ?: "♪"
            Status.LOADING -> "Lade Songtext …"
            Status.NO_LYRICS -> "Kein Songtext gefunden"
            Status.IDLE -> "Warte auf Musik …"
            Status.LOGGED_OUT -> "Nicht verbunden"
        }
    val nextLine: String get() = if (status == Status.OK) text(index + 1) ?: "" else ""
    val previousLine: String get() = if (status == Status.OK) text(index - 1) ?: "" else ""
    /** Fürs Auto: aktueller Teil der Zeile und was danach kommt (Rest der Zeile oder nächste Zeile). */
    val carLines: Pair<String, String>
        get() {
            val parts = CarLines.split(currentLine, carWidth)
            val part = carPart.coerceAtMost(parts.size - 1)
            return parts[part] to (parts.getOrNull(part + 1) ?: CarLines.split(nextLine, carWidth).first())
        }

    private fun currentCarPart(): Int {
        val line = lines.getOrNull(index) ?: return 0
        val end = lines.getOrNull(index + 1)?.time ?: max(duration, line.time + 5)
        return CarLines.partAt(CarLines.split(line.text, carWidth), position + offset - line.time, end - line.time)
    }

    val song: String get() = if (title.isEmpty() || status == Status.IDLE) "" else "$title – $artist"

    private fun text(i: Int) = lines.getOrNull(i)?.text?.ifEmpty { "♪" }

    fun start() {
        if (isRunning) return
        isRunning = true
        lastActive = now()
        main.post(pollTask)
        main.post(tickTask)
        changed()
    }

    fun stop() {
        if (!isRunning) return
        isRunning = false
        generation++
        isPlaying = false
        trackKey = null
        title = ""; artist = ""
        cover = null
        lines = emptyList(); index = -1
        status = Status.IDLE
        main.removeCallbacks(pollTask)
        main.removeCallbacks(tickTask)
        changed()
    }

    /** Fragt Spotify gleich noch einmal, z. B. nach Pause oder Weiter. */
    fun pollIn(ms: Long) {
        if (!isRunning) return
        main.removeCallbacks(pollTask)
        main.postDelayed(pollTask, ms)
    }

    private fun changed() = listeners.forEach { it() }

    /** Bei jeder neuen Zeile und am Liedende: Läuft noch dasselbe Lied? Mindestabstand schont Spotifys Limit. */
    private fun checkTrackNow() {
        if (!mayPollEarly || now() - lastPoll < 2) return
        mayPollEarly = false
        pollIn(0)
    }

    private fun poll() {
        mayPollEarly = false
        if (!isReady) {
            status = Status.LOGGED_OUT
            changed()
            return pollIn(3000)
        }
        val gen = generation
        val from = source
        pollExecutor.execute {
            val result = runCatching {
                // Zuerst vom Handy. Läuft Spotify auf einem anderen Gerät, hilft nur die Anmeldung.
                val here = if (local.hasAccess) local.currentlyPlaying(from) else null
                here ?: if (from == MusicSource.SPOTIFY && auth.isLoggedIn) auth.currentlyPlaying() else null
            }
            main.post {
                if (gen != generation) return@post
                lastPoll = now()
                val wait = result.fold(::handle, ::handleError)
                changed()
                pollIn((wait * 1000).toLong())
            }
        }
    }

    private fun handleError(e: Throwable): Double {
        isRejected = e is NotRegistered
        if (isRejected && hasLocalAccess) return handle(null)      // ohne Anmeldung geht es ja schon
        if (e is RateLimited) {
            lastError = "Spotify bremst, neuer Versuch in ${e.retryAfter.toInt()} s"
            return e.retryAfter.coerceIn(1.0, 300.0)
        }
        lastError = e.message ?: e.javaClass.simpleName
        return 5.0
    }

    private fun handle(pb: Playback?): Double {
        lastError = null
        if (pb?.isLocal == false) isRejected = false
        if (status == Status.LOGGED_OUT) status = Status.IDLE
        if (pb == null) {                        // Lücke (DJ-Ansage, Werbung, Songwechsel) oder nichts läuft
            anchorProgress = position
            anchorTime = now()
            isPlaying = false
            val idleFor = now() - lastActive
            if (idleFor < 45) return 2.0
            status = Status.IDLE
            return if (idleFor < 1800) 8.0 else 20.0
        }
        lastActive = now()
        anchorProgress = pb.progress
        anchorTime = now()
        isPlaying = pb.isPlaying
        duration = pb.duration
        if (pb.key != trackKey) {
            trackKey = pb.key
            title = pb.title
            artist = pb.artists.joinToString(", ")
            lines = emptyList(); index = -1
            status = Status.LOADING
            cover = null
            trackSince = now()
            loadLyrics(pb)
            pb.coverUrl?.let { loadCover(it, pb.key) }
        } else if (status == Status.IDLE) {
            status = if (lines.isEmpty()) Status.NO_LYRICS else Status.OK
        }
        pb.cover?.let(::takeCover)
        mayPollEarly = true
        // Vom Handy lesen kennt kein Limit. Web API: spätestens; bei neuer Zeile früher
        return if (pb.isLocal) 1.0 else 4.0
    }

    /** Apple Music reicht das Bild oft erst kurz nach dem Titel nach, bis dahin steht dort evtl. noch das alte. */
    private fun takeCover(b: Bitmap) {
        val old = cover
        if (old != null && now() - trackSince >= 10) return
        val small = runCatching { LocalPlayer.shrink(b) }.getOrNull() ?: return
        if (old == null || !old.sameAs(small)) cover = small
    }

    private fun loadCover(url: String, key: String, attempt: Int = 1) {
        val gen = generation
        lyricsExecutor.execute {
            val image = runCatching { Http.bytes(url).let { BitmapFactory.decodeByteArray(it, 0, it.size) } }.getOrNull()
            main.post {
                if (gen != generation || trackKey != key) return@post
                if (image != null) {
                    cover = image
                    changed()
                } else if (attempt < 4) {
                    main.postDelayed({
                        if (gen == generation && trackKey == key) loadCover(url, key, attempt + 1)
                    }, 3000L * attempt)
                }
            }
        }
    }

    private fun loadLyrics(pb: Playback, attempt: Int = 1) {
        val gen = generation
        lyricsExecutor.execute {
            val result = runCatching {
                LrcLib.fetchAnyArtist(pb.title, pb.artists.firstOrNull() ?: "", pb.album, pb.duration.toInt())
            }
            main.post {
                if (gen != generation || trackKey != pb.key) return@post
                if (result.isFailure && attempt < 6) {      // z. B. Funkloch
                    main.postDelayed({
                        if (gen == generation && trackKey == pb.key) loadLyrics(pb, attempt + 1)
                    }, 3000L * attempt)
                    return@post
                }
                lines = result.getOrDefault(emptyList())
                status = if (lines.isEmpty()) Status.NO_LYRICS else Status.OK
                tick()
                changed()
            }
        }
    }

    private fun tick() {
        if (isPlaying && duration > 0 && position > duration) checkTrackNow()
        if (status != Status.OK) return
        val i = Lrc.indexAt(lines, position + offset)
        val newLine = i != index
        index = i
        val part = currentCarPart()
        if (newLine || part != carPart) {
            carPart = part
            changed()
        }
        if (newLine) checkTrackNow()
    }

    companion object {
        const val DEFAULT_OFFSET = 0.4
        const val DEFAULT_CAR_WIDTH = 24
        private var instance: LyricsEngine? = null
        fun get(context: Context) =
            instance ?: LyricsEngine(context.applicationContext).also { instance = it }
    }
}
