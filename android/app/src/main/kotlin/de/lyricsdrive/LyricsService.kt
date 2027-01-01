package de.lyricsdrive

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.media.MediaDescription
import android.media.MediaMetadata
import android.media.browse.MediaBrowser.MediaItem
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.service.media.MediaBrowserService
import android.view.KeyEvent

/**
 * Gegenstück zur Live Activity: laufende Mitteilung (Sperrbildschirm) und Mediensitzung für Android Auto.
 * Die Musik spielt weiter Spotify oder Apple Music; hier wird kein Ton abgespielt und kein Audio-Fokus angefordert.
 */
class LyricsService : MediaBrowserService() {
    private lateinit var engine: LyricsEngine
    private lateinit var session: MediaSession
    private val main = Handler(Looper.getMainLooper())
    private val notifications get() = getSystemService(NotificationManager::class.java)
    private val listener: () -> Unit = { update() }
    private var lastNotification: List<Any>? = null
    private var lastMetadata: List<Any?>? = null
    private var lastKeySent = 0L
    private var connectingUntil = 0L             // nach "Abspielen": Android Auto sofort eine Reaktion zeigen
    private var barTaskScheduled = false

    override fun onCreate() {
        super.onCreate()
        engine = LyricsEngine.get(this)
        // DEFAULT ohne Ton: LOW blenden manche Handys auf dem Sperrbildschirm aus
        val channel = NotificationChannel(CHANNEL, "Songtext", NotificationManager.IMPORTANCE_DEFAULT)
        channel.setSound(null, null)
        channel.enableVibration(false)
        channel.setShowBadge(false)
        channel.lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        notifications.createNotificationChannel(channel)

        session = MediaSession(this, "LyricsDrive")
        session.setCallback(SessionCallback())
        session.setSessionActivity(openApp())
        sessionToken = session.sessionToken
        engine.listeners += listener
        updateSession()                    // Android Auto braucht von Anfang an einen Zustand
        Diagnose.log("Dienst gestartet, bereit=${engine.isReady}")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Muss nach startForegroundService immer kommen. Aus dem Hintergrund (z. B. wenn Android den Dienst
        // von selbst neu startet) kann Android es verbieten, das darf die App nicht abstürzen lassen.
        val foreground = try {
            startForeground(NOTIFICATION, buildNotification())
            true
        } catch (e: RuntimeException) {
            Diagnose.log("Vordergrunddienst abgelehnt: $e")
            false
        }
        if (intent?.action == ACTION_STOP || !engine.isReady) {
            end(startId)
            return START_NOT_STICKY
        }
        if (!foreground && !engine.isRunning) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        begin()
        return START_STICKY
    }

    override fun onDestroy() {
        engine.listeners -= listener
        main.removeCallbacksAndMessages(null)
        engine.stop()
        session.release()
        notifications.cancel(NOTIFICATION)
        super.onDestroy()
    }

    private fun begin() {
        engine.start()
        session.isActive = true
        update()
    }

    private fun end(startId: Int) {
        engine.stop()
        session.isActive = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        notifications.cancel(NOTIFICATION)
        updateSession()
        stopSelf(startId)                  // nur, wenn nicht gerade schon ein neuer Start wartet
    }

    /** Start aus Android Auto. Verbietet Android den Vordergrunddienst, hält die Verbindung zum Auto den Dienst am Leben. */
    private fun beginFromCar() {
        if (engine.isRunning || !engine.isReady) return
        begin()
        start(this)
    }

    // MARK: Anzeige

    private fun update() {
        updateSession()
        if (!engine.isRunning) return
        updateNotification()
        scheduleBar()
    }

    /** Der Balken in der Mitteilung braucht eigene Updates: eins pro Sekunde, nur bei eingeschaltetem Display. */
    private fun scheduleBar() {
        if (barTaskScheduled || !barVisible() || !engine.isPlaying) return
        barTaskScheduled = true
        main.postDelayed({
            barTaskScheduled = false
            if (engine.isRunning) {
                if (getSystemService(PowerManager::class.java).isInteractive) updateNotification()
                scheduleBar()
            }
        }, 1000)
    }

    private fun barVisible() = engine.karaoke && engine.status == LyricsEngine.Status.OK

    private fun updateNotification() {
        val progress = if (barVisible()) (engine.lineProgress * 100).toInt() else -1
        val state = listOf<Any>(engine.currentLine, engine.nextLine, engine.song, progress)
        if (state == lastNotification) return
        lastNotification = state
        notifications.notify(NOTIFICATION, buildNotification())
    }

    private fun buildNotification(): Notification {
        val stop = PendingIntent.getService(this, 1, Intent(this, LyricsService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_note)
            .setColor(0xFF1ED760.toInt())
            .setContentTitle(engine.currentLine)
            .setContentText(engine.nextLine)
            .setStyle(Notification.BigTextStyle().bigText(engine.nextLine))
            .setContentIntent(openApp())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_note), "Beenden", stop).build())
            // Android 16: "Live-Update", steht oben auf dem Sperrbildschirm und in der Statusleiste
            .addExtras(Bundle().apply { putBoolean("android.requestPromotedOngoing", true) })
        if (engine.song.isNotEmpty()) b.setSubText(engine.song)
        if (barVisible()) b.setProgress(100, (engine.lineProgress * 100).toInt(), false)
        if (android.os.Build.VERSION.SDK_INT >= 31)
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        return b.build()
    }

    /** Android Auto zeigt Titel und Interpret groß an: Dort stehen die aktuelle und die nächste (Teil-)Zeile. */
    private fun updateSession() {
        val meta = listOf(engine.carLines, engine.song, engine.duration, engine.cover)
        if (meta != lastMetadata) {
            lastMetadata = meta
            session.setMetadata(buildMetadata())
        }
        session.setPlaybackState(buildState())
    }

    internal fun buildState(): PlaybackState {
        val b = PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                PlaybackState.ACTION_PLAY_FROM_MEDIA_ID or PlaybackState.ACTION_PLAY_FROM_SEARCH)
        val state = when {
            !engine.isReady -> PlaybackState.STATE_ERROR
            engine.isPlaying -> PlaybackState.STATE_PLAYING
            SystemClock.elapsedRealtime() < connectingUntil -> PlaybackState.STATE_BUFFERING
            else -> PlaybackState.STATE_PAUSED
        }
        if (state == PlaybackState.STATE_ERROR) b.setErrorMessage("Bitte LyricsDrive am Handy öffnen und verbinden")
        return b.setState(state, (engine.position * 1000).toLong(), if (engine.isPlaying) 1f else 0f).build()
    }

    internal fun buildMetadata(): MediaMetadata {
        val (line, next) = engine.carLines
        val b = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, line)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, next.ifEmpty { engine.song })
            .putString(MediaMetadata.METADATA_KEY_ALBUM, engine.song)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, (engine.duration * 1000).toLong())
        engine.cover?.let { b.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) }
        return b.build()
    }

    private fun openApp() = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE)

    // MARK: Bedienung aus dem Auto

    /** Reicht Tasten an die App weiter, die gerade wirklich Musik spielt. */
    internal inner class SessionCallback : MediaSession.Callback() {
        override fun onPlay() {
            Diagnose.log("Abspielen, bereit=${engine.isReady}, läuft=${engine.isPlaying}")
            beginFromCar()
            if (!engine.isPlaying) {
                connectingUntil = SystemClock.elapsedRealtime() + 5000
                main.postDelayed({ updateSession() }, 5100)
                send(KeyEvent.KEYCODE_MEDIA_PLAY)
            }
            updateSession()
        }
        override fun onPlayFromMediaId(mediaId: String?, extras: Bundle?) = onPlay()
        override fun onPlayFromSearch(query: String?, extras: Bundle?) = onPlay()
        override fun onPause() = send(KeyEvent.KEYCODE_MEDIA_PAUSE)
        override fun onSkipToNext() = send(KeyEvent.KEYCODE_MEDIA_NEXT)
        override fun onSkipToPrevious() = send(KeyEvent.KEYCODE_MEDIA_PREVIOUS)

        /** Tasten am Lenkrad kommen als Tastendruck, nicht als Befehl. */
        override fun onMediaButtonEvent(intent: Intent): Boolean {
            @Suppress("DEPRECATION")
            val event = intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return false
            return handleButton(event)
        }

        fun handleButton(event: KeyEvent): Boolean {
            val command = commandFor(event.keyCode, engine.isPlaying) ?: return false
            if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) return true
            Diagnose.log("Taste ${event.keyCode}")
            if (command == KeyEvent.KEYCODE_MEDIA_PLAY) onPlay() else send(command)
            return true
        }

        private fun send(key: Int) {
            // Mit Zugriff aufs Handy direkt an Spotify bzw. Apple Music, sonst als Medientaste
            if (engine.control(key)) return engine.pollIn(500)
            // Landet die eigene Taste wieder hier (keine andere Medien-App aktiv), nicht endlos weiterreichen
            val now = SystemClock.elapsedRealtime()
            if (now - lastKeySent < 300) {
                Diagnose.log("Taste $key kam zurück, keine Musik-App hat sie angenommen")
                return
            }
            lastKeySent = now
            Diagnose.log("Taste $key als Medientaste weitergereicht")
            val audio = getSystemService(AudioManager::class.java)
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
            engine.pollIn(800)
        }
    }

    // MARK: MediaBrowserService

    override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?): BrowserRoot {
        Diagnose.log("Verbindung von $clientPackageName")
        // Nur im Auto von selbst starten. Auch Bluetooth verbindet sich kurz mit jeder Medien-App.
        if (clientPackageName == ANDROID_AUTO) main.post { beginFromCar() }
        return BrowserRoot("root", null)
    }

    override fun onLoadChildren(parentId: String, result: Result<MutableList<MediaItem>>) {
        val item = MediaDescription.Builder().setMediaId("lyrics").setTitle("Songtext anzeigen")
            .setSubtitle(if (engine.isReady) "Läuft zur Musik von ${engine.source.label}" else "Bitte zuerst am Handy verbinden")
            .build()
        result.sendResult(mutableListOf(MediaItem(item, MediaItem.FLAG_PLAYABLE)))
    }

    companion object {
        /** Autos schicken für "nächstes Lied" verschiedene Tasten, manche auch Vorspulen. null = nicht für uns. */
        fun commandFor(key: Int, playing: Boolean): Int? = when (key) {
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD, KeyEvent.KEYCODE_MEDIA_STEP_FORWARD -> KeyEvent.KEYCODE_MEDIA_NEXT
            KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_REWIND,
            KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD, KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            KeyEvent.KEYCODE_MEDIA_PLAY -> KeyEvent.KEYCODE_MEDIA_PLAY
            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> KeyEvent.KEYCODE_MEDIA_PAUSE
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK ->
                if (playing) KeyEvent.KEYCODE_MEDIA_PAUSE else KeyEvent.KEYCODE_MEDIA_PLAY
            else -> null
        }

        private const val CHANNEL = "lyrics"
        private const val NOTIFICATION = 1
        private const val ACTION_STOP = "stop"
        private const val ANDROID_AUTO = "com.google.android.projection.gearhead"

        fun start(context: Context) {
            // Ab Android 12 aus dem Hintergrund teils verboten. Dann hält die Verbindung zum Auto den Dienst am Leben.
            try {
                context.startForegroundService(Intent(context, LyricsService::class.java))
            } catch (e: IllegalStateException) {
                Diagnose.log("Start abgelehnt: $e")
            }
        }

        fun stop(context: Context) {
            context.startService(Intent(context, LyricsService::class.java).setAction(ACTION_STOP))
        }
    }
}
