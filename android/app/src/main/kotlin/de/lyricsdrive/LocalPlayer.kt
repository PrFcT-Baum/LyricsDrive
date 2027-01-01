package de.lyricsdrive

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.view.KeyEvent

enum class MusicSource(val label: String, val packageName: String) {
    SPOTIFY("Spotify", "com.spotify.music"),
    APPLE_MUSIC("Apple Music", "com.apple.android.music"),
}

/** Leer: Android gibt Mediensitzungen anderer Apps nur an Apps mit Benachrichtigungszugriff heraus. */
class MediaAccessService : NotificationListenerService()

/**
 * Liest das laufende Lied aus der Mediensitzung der Musik-App auf diesem Handy, ohne Anmeldung.
 * Mitteilungen werden nicht gelesen.
 */
class LocalPlayer(private val context: Context) {
    private val component = ComponentName(context, MediaAccessService::class.java)

    val hasAccess: Boolean
        get() = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
            .split(":").any { ComponentName.unflattenFromString(it) == component }

    /** Manche Apps haben mehrere Sitzungen: die spielende zuerst, sonst eine mit Lied. */
    private fun controller(source: MusicSource): MediaController? {
        val own = context.getSystemService(MediaSessionManager::class.java).getActiveSessions(component)
            .filter { it.packageName == source.packageName }
        return own.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: own.firstOrNull { it.metadata != null } ?: own.firstOrNull()
    }

    fun currentlyPlaying(source: MusicSource): Playback? = controller(source)?.let(::read)

    fun control(source: MusicSource, key: Int): Boolean {
        val c = runCatching { controller(source) }.getOrNull() ?: return false
        val actions = c.playbackState?.actions ?: 0
        val direct = usesCommand(key, actions)
        Diagnose.log("Taste $key an ${source.label} als ${if (direct) "Befehl" else "Tastendruck"}, erlaubt=$actions")
        if (!direct) {
            // Die App meldet den Befehl nicht als verfügbar: wie eine Kopfhörertaste schicken, aber nur an sie
            return c.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_DOWN, key)) and
                c.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_UP, key))
        }
        val t = c.transportControls
        when (key) {
            KeyEvent.KEYCODE_MEDIA_PLAY -> t.play()
            KeyEvent.KEYCODE_MEDIA_PAUSE -> t.pause()
            KeyEvent.KEYCODE_MEDIA_NEXT -> t.skipToNext()
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> t.skipToPrevious()
        }
        return true
    }

    private fun read(c: MediaController) =
        playback(c.metadata, c.playbackState, SystemClock.elapsedRealtime())

    companion object {
        fun usesCommand(key: Int, actions: Long): Boolean {
            val needed = when (key) {
                KeyEvent.KEYCODE_MEDIA_PLAY -> PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PLAY_PAUSE
                KeyEvent.KEYCODE_MEDIA_PAUSE -> PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE
                KeyEvent.KEYCODE_MEDIA_NEXT -> PlaybackState.ACTION_SKIP_TO_NEXT
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> PlaybackState.ACTION_SKIP_TO_PREVIOUS
                else -> 0
            }
            return actions and needed != 0L
        }

        private const val COVER_SIZE = 320

        /** Eigene, kleine Kopie: Das Original gehört der Musik-App und ist für die Übergabe ans Auto oft unnötig groß. */
        fun shrink(b: Bitmap): Bitmap {
            val soft = b.copy(Bitmap.Config.ARGB_8888, false)
            val scale = COVER_SIZE.toFloat() / maxOf(soft.width, soft.height)
            if (scale >= 1) return soft
            return Bitmap.createScaledBitmap(soft, (soft.width * scale).toInt().coerceAtLeast(1),
                (soft.height * scale).toInt().coerceAtLeast(1), true)
        }

        fun playback(meta: MediaMetadata?, state: PlaybackState?, now: Long): Playback? {
            val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)?.ifEmpty { null } ?: return null
            if (meta.getString(MediaMetadata.METADATA_KEY_MEDIA_ID).orEmpty().startsWith("spotify:ad")) return null   // Werbung
            val artist = meta.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
            val duration = meta.getLong(MediaMetadata.METADATA_KEY_DURATION).coerceAtLeast(0) / 1000.0
            val playing = state?.state == PlaybackState.STATE_PLAYING
            // Die Position gilt für den Zeitpunkt ihrer letzten Meldung
            var position = state?.position ?: 0
            if (playing) position += ((now - state!!.lastPositionUpdateTime) * state.playbackSpeed).toLong()
            return Playback("$title|$artist|${duration.toInt()}", title, listOf(artist),
                meta.getString(MediaMetadata.METADATA_KEY_ALBUM), duration, position.coerceAtLeast(0) / 1000.0, playing,
                cover = meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: meta.getBitmap(MediaMetadata.METADATA_KEY_ART), isLocal = true)
        }
    }
}
