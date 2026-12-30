package de.lyricsdrive

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.util.Base64
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom

/** Spotify lässt im Entwicklermodus nur Konten zu, die im Dashboard eingetragen sind. Der Login klappt trotzdem. */
class NotRegistered : IOException("Dieses Spotify-Konto ist für LyricsDrive nicht freigeschaltet (403). " +
    "Tippe oben auf „Direkt vom Handy lesen“, das geht ohne Anmeldung.")

class RateLimited(val retryAfter: Double) : IOException("Spotify bremst (429)")

data class Playback(
    val key: String, val title: String, val artists: List<String>, val album: String?,
    val duration: Double, val progress: Double, val isPlaying: Boolean,
    val coverUrl: String? = null, val cover: Bitmap? = null,     // Web API liefert eine Adresse, die App auf dem Handy das Bild
    val isLocal: Boolean = false,                                // vom Handy gelesen, nicht über die Web API
)

/** OAuth (Authorization Code + PKCE). Das Token liegt im privaten Speicher der App (ohne Backup). */
class SpotifyAuth(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("spotify", Context.MODE_PRIVATE)
    private var accessToken: String? = null
    private var expiry = 0L

    val isLoggedIn: Boolean get() = prefs.contains("refresh_token")

    /** Verifier und State werden gespeichert, falls Android die App während des Logins beendet. */
    fun loginUri(): Uri {
        val verifier = randomString()
        val state = randomString()
        prefs.edit().putString("verifier", verifier).putString("state", state).apply()
        return Uri.parse("https://accounts.spotify.com/authorize?" + Http.query(mapOf(
            "client_id" to CLIENT_ID,
            "response_type" to "code",
            "redirect_uri" to REDIRECT_URI,
            "scope" to "user-read-currently-playing user-read-playback-state",
            "state" to state,
            "code_challenge_method" to "S256",
            "code_challenge" to base64Url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray())),
        )))
    }

    /** Nicht auf dem Haupt-Thread aufrufen. */
    fun finishLogin(callback: Uri) {
        val state = prefs.getString("state", null)
        val verifier = prefs.getString("verifier", null)
        if (state == null || verifier == null || callback.getQueryParameter("state") != state)
            throw IOException("Login abgelaufen, bitte noch einmal versuchen")
        val code = callback.getQueryParameter("code")
            ?: throw IOException("Spotify hat den Login abgelehnt (${callback.getQueryParameter("error")})")
        prefs.edit().remove("state").remove("verifier").apply()
        tokenRequest(mapOf("grant_type" to "authorization_code", "code" to code,
            "redirect_uri" to REDIRECT_URI, "code_verifier" to verifier))
    }

    @Synchronized
    fun logout() {
        prefs.edit().clear().apply()
        accessToken = null
    }

    @Synchronized
    private fun validAccessToken(): String {
        accessToken?.let { if (expiry > SystemClock.elapsedRealtime() + 30_000) return it }
        val refresh = prefs.getString("refresh_token", null) ?: throw IOException("Nicht angemeldet")
        return tokenRequest(mapOf("grant_type" to "refresh_token", "refresh_token" to refresh))
    }

    @Synchronized
    private fun tokenRequest(params: Map<String, String>): String {
        val r = Http.request("https://accounts.spotify.com/api/token", form = params + ("client_id" to CLIENT_ID))
        if (r.code != 200) {
            if (r.code == 400) logout()          // Refresh-Token ungültig
            throw IOException("Spotify-Anmeldung fehlgeschlagen (${r.code})")
        }
        val o = JSONObject(r.body)
        val token = o.getString("access_token")
        accessToken = token
        expiry = SystemClock.elapsedRealtime() + o.getLong("expires_in") * 1000
        if (o.has("refresh_token")) prefs.edit().putString("refresh_token", o.getString("refresh_token")).apply()
        return token
    }

    /** null = nichts läuft, Werbung oder DJ-Ansage */
    fun currentlyPlaying(): Playback? {
        val r = Http.request("https://api.spotify.com/v1/me/player/currently-playing",
            mapOf("Authorization" to "Bearer ${validAccessToken()}"))
        return when (r.code) {
            200 -> parsePlayback(r.body)
            204 -> null
            401 -> { synchronized(this) { accessToken = null }; throw IOException("Spotify-Token abgelaufen") }
            403 -> throw NotRegistered()
            429 -> throw RateLimited(r.retryAfter ?: 10.0)
            else -> throw IOException("Spotify antwortet mit ${r.code}")
        }
    }

    companion object {
        private const val CLIENT_ID = "9b9e2e04d85c487296f6d8a469866c4d"   // wie in der iOS-App
        private const val REDIRECT_URI = "lyricsdrive://callback"          // exakt so im Dashboard eingetragen

        fun parsePlayback(body: String): Playback? {
            val o = JSONObject(body)
            val item = o.optJSONObject("item") ?: return null
            if (o.optString("currently_playing_type") in listOf("ad", "unknown")) return null
            val artists = item.optJSONArray("artists")
            val name = item.getString("name")
            return Playback(
                key = if (item.isNull("id")) name else item.getString("id"),
                title = name,
                artists = (0 until (artists?.length() ?: 0)).map { artists!!.getJSONObject(it).getString("name") },
                album = item.optJSONObject("album")?.getString("name"),
                duration = item.getLong("duration_ms") / 1000.0,
                progress = o.optLong("progress_ms", 0) / 1000.0,
                isPlaying = o.optBoolean("is_playing", true),
                coverUrl = coverUrl(item.optJSONObject("album")),
            )
        }

        /** Das kleinste Bild ab 300 Pixeln, sonst das größte. */
        private fun coverUrl(album: JSONObject?): String? {
            val a = album?.optJSONArray("images") ?: return null
            val images = (0 until a.length()).map(a::getJSONObject).sortedBy { it.optInt("width") }
            return (images.firstOrNull { it.optInt("width") >= 300 } ?: images.lastOrNull())?.getString("url")
        }

        private fun randomString() = base64Url(ByteArray(48).also(SecureRandom()::nextBytes))

        private fun base64Url(b: ByteArray) =
            Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }
}
