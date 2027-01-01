package de.lyricsdrive

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Looper
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLStreamHandler

/** Spielt den ganzen Ablauf mit nachgestellten Antworten von Spotify und LRCLIB durch. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before fun setUp() {
        requests.clear()
        progress = 11_000
        playing = true
        rejected = false
        Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", "")
        LyricsEngine::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
    }

    @After fun tearDown() = LyricsEngine.get(context).stop()

    private fun login() {
        val auth = LyricsEngine.get(context).auth
        val state = auth.loginUri().getQueryParameter("state")
        auth.finishLogin(Uri.parse("lyricsdrive://callback?code=abc&state=$state"))
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000
        while (!condition()) {
            if (System.nanoTime() > end) throw AssertionError("Zeit abgelaufen: $what")
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(10))     // Uhr läuft mit
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun shot(view: View, name: String) {
        val dir = System.getProperty("shots") ?: return
        val b = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(b))
        File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun loginMitFalschemStateWirdAbgelehnt() {
        val auth = LyricsEngine.get(context).auth
        auth.loginUri()
        val r = runCatching { auth.finishLogin(Uri.parse("lyricsdrive://callback?code=abc&state=falsch")) }
        assertTrue(r.exceptionOrNull() is IOException)
        assertFalse(auth.isLoggedIn)
    }

    @Test fun mitteilungMediensitzungUndBeenden() {
        login()
        val engine = LyricsEngine.get(context)
        val controller = Robolectric.buildService(LyricsService::class.java, Intent()).create().startCommand(0, 1)
        val service = controller.get()
        waitFor("Songtext") { engine.status == LyricsEngine.Status.OK && engine.index == 1 }

        val n = shadowOf(context.getSystemService(NotificationManager::class.java)).getNotification(1)
        assertEquals("Zweite Zeile", n.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("Dritte Zeile, viel zu lang für den Tacho", n.extras.getString(Notification.EXTRA_TEXT))
        assertEquals("Testlied – A, B", n.extras.getString(Notification.EXTRA_SUB_TEXT))
        assertTrue(n.flags and Notification.FLAG_ONGOING_EVENT != 0)

        assertTrue(engine.isPlaying)

        waitFor("Cover") { engine.cover != null }
        val meta = service.buildMetadata()
        assertEquals("Zweite Zeile", meta.getString(MediaMetadata.METADATA_KEY_TITLE))
        assertEquals("Dritte Zeile, viel zu", meta.getString(MediaMetadata.METADATA_KEY_ARTIST))
        assertEquals(300, meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART).width)

        // Lange Zeile: im Auto in Teilen, am Handy ganz
        progress = 30_000
        engine.pollIn(0)
        waitFor("Lange Zeile") { engine.index == 2 }
        fun car() = service.buildMetadata().let {
            it.getString(MediaMetadata.METADATA_KEY_TITLE) to it.getString(MediaMetadata.METADATA_KEY_ARTIST)
        }
        assertEquals("Dritte Zeile, viel zu" to "lang für den Tacho", car())
        progress = 34_000
        engine.pollIn(0)
        waitFor("Zweiter Teil") { car().first == "lang für den Tacho" }
        assertEquals("Dritte Zeile, viel zu lang für den Tacho", engine.currentLine)

        playing = false
        engine.pollIn(0)
        waitFor("Pause") { !engine.isPlaying }

        service.onStartCommand(Intent().setAction("stop"), 0, 2)
        assertFalse(engine.isRunning)
        assertEquals(null, engine.cover)
        assertTrue(shadowOf(service).isStoppedBySelf)
        controller.destroy()
    }

    @Test fun oberflaeche() {
        val a = Robolectric.buildActivity(MainActivity::class.java).setup()
        shot(a.get().window.decorView, "login")
        a.pause().stop().destroy()

        login()
        val b = Robolectric.buildActivity(MainActivity::class.java).setup()
        val engine = LyricsEngine.get(context)
        assertEquals(LyricsService::class.java.name, shadowOf(b.get()).nextStartedService.component!!.className)
        engine.start()
        waitFor("Songtext") { engine.status == LyricsEngine.Status.OK && engine.index == 1 }
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(60))
        val texts = ArrayList<View>()
        b.get().window.decorView.findViewsWithText(texts, "Zweite Zeile", View.FIND_VIEWS_WITH_TEXT)
        assertEquals(1, texts.filterIsInstance<TextView>().size)
        shot(b.get().window.decorView, "lyrics")
        b.pause().stop().destroy()
    }

    /** Konto nicht im Dashboard: Login klappt, die Web API antwortet mit 403. */
    @Test fun abgelehntesKontoLiestVomHandy() {
        rejected = true
        login()
        val a = Robolectric.buildActivity(MainActivity::class.java).setup()
        val engine = LyricsEngine.get(context)
        engine.start()
        waitFor("403") { engine.isRejected }
        val access = ArrayList<View>().also {
            a.get().window.decorView.findViewsWithText(it, "Direkt vom Handy lesen", View.FIND_VIEWS_WITH_TEXT)
        }.first { it is android.widget.Button }
        assertEquals(View.VISIBLE, access.visibility)
        shot(a.get().window.decorView, "rejected")

        Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners",
            "de.lyricsdrive/de.lyricsdrive.MediaAccessService")
        val session = android.media.session.MediaController(context, android.media.session.MediaSession(context, "t").sessionToken)
        shadowOf(session).setPackageName("com.spotify.music")
        shadowOf(session).setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, "Vom Handy").putString(MediaMetadata.METADATA_KEY_ARTIST, "A, B")
            .putLong(MediaMetadata.METADATA_KEY_DURATION, 200_000).build())
        shadowOf(session).setPlaybackState(android.media.session.PlaybackState.Builder()
            .setState(android.media.session.PlaybackState.STATE_PLAYING, 11_000, 1f).build())
        shadowOf(context.getSystemService(android.media.session.MediaSessionManager::class.java)).addController(session)
        waitFor("Lied vom Handy") { engine.title == "Vom Handy" && engine.status == LyricsEngine.Status.OK }
        assertEquals(null, engine.lastError)
        assertEquals(View.GONE, access.visibility)
        a.pause().stop().destroy()
    }

    /** Android startet den Dienst im Hintergrund neu und verbietet den Vordergrunddienst: darf nicht abstürzen. */
    @Test fun verbotenerVordergrunddienst() {
        login()
        val c = Robolectric.buildService(LyricsService::class.java).create()
        shadowOf(c.get()).setThrowInStartForeground(android.app.ForegroundServiceStartNotAllowedException("Test"))
        c.startCommand(0, 1)
        assertFalse(LyricsEngine.get(context).isRunning)
        assertTrue(Diagnose.report(context).contains("Vordergrunddienst abgelehnt"))
        c.destroy()
    }

    @Test fun androidAutoBekommtImmerEinenZustand() {
        val c = Robolectric.buildService(LyricsService::class.java).create()
        assertEquals(PlaybackState.STATE_ERROR, c.get().buildState().state)       // nicht verbunden: klare Meldung
        login()
        assertEquals(PlaybackState.STATE_PAUSED, c.get().buildState().state)
        c.get().onGetRoot("com.google.android.projection.gearhead", 1, null)
        waitFor("Start aus dem Auto") { c.get().buildState().state == PlaybackState.STATE_PLAYING }
        c.destroy()
    }

    @Test fun lenkradTasten() {
        login()
        val c = Robolectric.buildService(LyricsService::class.java).create()
        val callback = c.get().SessionCallback()
        val audio = shadowOf(context.getSystemService(android.media.AudioManager::class.java))
        fun press(key: Int) = callback.handleButton(KeyEvent(KeyEvent.ACTION_DOWN, key)) &&
            callback.handleButton(KeyEvent(KeyEvent.ACTION_UP, key))
        fun sent() = audio.dispatchedMediaKeyEvents.map { it.keyCode to it.action }

        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        assertTrue(press(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD))       // manche Autos meinen damit "nächstes Lied"
        val next = KeyEvent.KEYCODE_MEDIA_NEXT
        assertEquals(listOf(next to KeyEvent.ACTION_DOWN, next to KeyEvent.ACTION_UP), sent())
        press(next)                                                  // eigene Taste kommt zurück: keine Schleife
        assertEquals(2, sent().size)
        assertFalse(press(KeyEvent.KEYCODE_VOLUME_UP))
        assertEquals(KeyEvent.KEYCODE_MEDIA_PAUSE, LyricsService.commandFor(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, true))
        assertEquals(KeyEvent.KEYCODE_MEDIA_PLAY, LyricsService.commandFor(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, false))
        c.destroy()
    }

    @Test fun coverWirdVerkleinert() {
        val small = LocalPlayer.shrink(Bitmap.createBitmap(1000, 500, Bitmap.Config.ARGB_8888))
        assertEquals(320 to 160, small.width to small.height)
    }

    @Test fun appleMusicBrauchtZugriff() {
        val a = Robolectric.buildActivity(MainActivity::class.java).setup()
        val engine = LyricsEngine.get(context)
        a.get().findViewById<View>(2).performClick()
        assertEquals(MusicSource.APPLE_MUSIC, engine.source)
        assertFalse(engine.isReady)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(a.get().findViewById<android.widget.RadioButton>(2).isChecked)
        assertFalse(a.get().findViewById<android.widget.RadioButton>(1).isChecked)
        a.get().window.decorView.jumpDrawablesToCurrentState()       // Animation überspringen
        shot(a.get().window.decorView, "apple")
        Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners",
            "x/.Y:de.lyricsdrive/de.lyricsdrive.MediaAccessService")
        assertTrue(engine.isReady)
        a.pause().stop().destroy()
    }

    @Test fun updateWirdAngebotenUndGemeldet() {
        val a = Robolectric.buildActivity(MainActivity::class.java).setup()
        waitFor("Update") { Updater.available?.build == 99 && !Updater.isBusy }
        val texts = ArrayList<View>()
        a.get().window.decorView.findViewsWithText(texts, "Update 1.0.99 laden", View.FIND_VIEWS_WITH_TEXT)
        assertEquals(View.VISIBLE, texts.single().visibility)
        shot(a.get().window.decorView, "update")

        // Ohne Erlaubnis zuerst in die Einstellungen, nicht herunterladen
        texts.single().performClick()
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, shadowOf(a.get()).nextStartedActivity.action)
        assertFalse(Updater.isBusy)

        val manager = shadowOf(context.getSystemService(NotificationManager::class.java))
        Updater.notify(context, Updater.available!!)
        assertEquals("Update verfügbar", manager.getNotification(2).extras.getString(Notification.EXTRA_TITLE))
        a.pause().stop().destroy()
    }

    companion object {
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        @Volatile var progress = 0
        @Volatile var playing = true
        @Volatile var rejected = false

        private fun answer(url: String) = when {
            "api/token" in url -> """{"access_token":"t","expires_in":3600,"refresh_token":"r"}"""
            "currently-playing" in url -> """{"is_playing":$playing,"progress_ms":$progress,"currently_playing_type":"track",
                "item":{"id":"1","name":"Testlied","duration_ms":200000,"artists":[{"name":"A"},{"name":"B"}],"album":{"name":"C","images":[
                {"url":"https://i.scdn.co/640","width":640},{"url":"https://i.scdn.co/300","width":300},{"url":"https://i.scdn.co/64","width":64}]}}}"""
            "lrclib" in url -> """{"syncedLyrics":"[00:05.00]Erste Zeile\n[00:10.00]Zweite Zeile\n[00:30.00]Dritte Zeile, viel zu lang für den Tacho"}"""
            "api.github.com" in url -> """{"tag_name":"build-99","assets":[{"name":"LyricsDrive.apk",
                "browser_download_url":"https://github.com/PrFcT-Baum/LyricsDrive-Downloads/releases/download/build-99/LyricsDrive.apk"}]}"""
            "i.scdn.co" in url -> ""
            else -> null
        }

        private fun png(size: Int) = java.io.ByteArrayOutputStream().also {
            Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()

        init {
            URL.setURLStreamHandlerFactory { protocol ->
                if (protocol != "https") null else object : URLStreamHandler() {
                    override fun openConnection(u: URL) = object : HttpURLConnection(u) {
                        private val body = answer(u.toString())
                        override fun connect() {}
                        override fun disconnect() {}
                        override fun usingProxy() = false
                        override fun getResponseCode() =
                            if (rejected && u.host == "api.spotify.com") 403 else if (body == null) 404 else 200
                        override fun getInputStream(): InputStream { 
                            requests += u.toString()
                            if (u.host == "i.scdn.co") return png(u.path.drop(1).toInt()).inputStream()
                            return body!!.byteInputStream()
                        }
                        override fun getErrorStream(): InputStream? = null
                        override fun getOutputStream() = java.io.ByteArrayOutputStream()
                    }
                }
            }
        }
    }
}
