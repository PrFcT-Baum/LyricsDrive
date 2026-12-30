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

    private fun controller(source: MusicSource) =
        context.getSystemService(MediaSessionManager::class.java).getActiveSessions(component)
            .firstOrNull { it.packageName == source.packageName }

    fun currentlyPlaying(source: MusicSource): Playback? = controller(source)?.let(::read)

    fun control(source: MusicSource, key: Int): Boolean {
        val c = runCatching { controller(source) }.getOrNull()?.transportControls ?: return false
        when (key) {
            KeyEvent.KEYCODE_MEDIA_PLAY -> c.play()
            KeyEvent.KEYCODE_MEDIA_PAUSE -> c.pause()
            KeyEvent.KEYCODE_MEDIA_NEXT -> c.skipToNext()
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> c.skipToPrevious()
            else -> return false
        }
        return true
    }

    private fun read(c: MediaController) =
        playback(c.metadata, c.playbackState, SystemClock.elapsedRealtime())

    companion object {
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
