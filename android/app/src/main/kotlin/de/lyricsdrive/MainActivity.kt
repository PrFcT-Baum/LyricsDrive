package de.lyricsdrive

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/** Oberfläche am Handy: Login, Songtext, Offset und Schalter. */
class MainActivity : Activity() {
    private lateinit var engine: LyricsEngine
    private val listener: () -> Unit = { render() }
    private var message: String? = null
    private var visible = false

    private lateinit var player: LinearLayout
    private lateinit var loginButton: Button
    private lateinit var accessButton: Button
    private lateinit var accessHint: TextView
    private lateinit var logoutButton: Button
    private lateinit var updateButton: Button
    private lateinit var updateStatus: TextView
    private lateinit var song: TextView
    private lateinit var previous: TextView
    private lateinit var current: TextView
    private lateinit var next: TextView
    private lateinit var bar: ProgressBar
    private lateinit var offset: TextView
    private lateinit var carWidth: TextView
    private lateinit var keysButton: Button
    private lateinit var keysHint: TextView
    private lateinit var carWidthRow: View
    private lateinit var runButton: Button
    private lateinit var error: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        engine = LyricsEngine.get(this)
        buildUi()
        if (savedInstanceState == null) handleCallback(intent)
        Updater.schedule(this)
        Updater.check(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleCallback(intent)
    }

    override fun onStart() {
        super.onStart()
        visible = true
        engine.listeners += listener
        Updater.listeners += listener
        if (engine.isReady) startLyrics()
        render()
        bar.post(animateBar)
    }

    override fun onStop() {
        visible = false
        engine.listeners -= listener
        Updater.listeners -= listener
        super.onStop()
    }

    // MARK: Login

    private fun openAccessSettings() {
        message = null
        startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }

    private fun login() {
        message = null
        try {
            startActivity(Intent(Intent.ACTION_VIEW, engine.auth.loginUri()))
        } catch (_: ActivityNotFoundException) {
            message = "Kein Browser für die Anmeldung gefunden"
        }
        render()
    }

    private fun installUpdate() {
        if (!packageManager.canRequestPackageInstalls()) {
            message = "Bitte „Installation aus dieser Quelle zulassen“ einschalten und dann noch einmal tippen."
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            return render()
        }
        message = null
        Updater.install(this)
    }

    private fun handleCallback(intent: Intent) {
        val uri = intent.data?.takeIf { it.scheme == "lyricsdrive" } ?: return
        intent.data = null
        message = "Anmeldung läuft …"
        thread {
            val result = runCatching { engine.auth.finishLogin(uri) }
            runOnUiThread {
                message = result.exceptionOrNull()?.let { "Anmeldung fehlgeschlagen: ${it.message}" }
                if (result.isSuccess && visible) startLyrics()
                render()
            }
        }
    }

    private fun startLyrics() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        LyricsService.start(this)
    }

    // MARK: Anzeige

    private val animateBar = object : Runnable {
        override fun run() {
            if (!visible) return
            bar.progress = (engine.lineProgress * 1000).toInt()
            bar.postDelayed(this, 50)
        }
    }

    private fun render() {
        val loggedIn = engine.isReady
        val spotify = engine.source == MusicSource.SPOTIFY
        // Auch anbieten, wenn Spotify das angemeldete Konto ablehnt
        val offerAccess = !engine.hasLocalAccess && (!loggedIn || engine.isRejected)
        accessButton.visibility = if (offerAccess) View.VISIBLE else View.GONE
        accessHint.visibility = accessButton.visibility
        logoutButton.visibility = if (spotify && engine.auth.isLoggedIn) View.VISIBLE else View.GONE
        loginButton.visibility = if (spotify && !engine.auth.isLoggedIn && !engine.hasLocalAccess) View.VISIBLE else View.GONE
        player.visibility = if (loggedIn) View.VISIBLE else View.GONE
        updateButton.visibility = if (Updater.available == null) View.GONE else View.VISIBLE
        updateButton.isEnabled = !Updater.isBusy
        updateButton.text = "Update ${Updater.available?.version} laden und installieren"
        updateStatus.text = listOf("Version 1.0.${Updater.currentBuild(this)}", Updater.status)
            .filter { it.isNotEmpty() }.joinToString(" · ")
        song.text = engine.song
        previous.text = engine.previousLine
        current.text = if (engine.isRunning) engine.currentLine else "Angehalten"
        next.text = engine.nextLine
        bar.visibility = if (engine.karaoke) View.VISIBLE else View.INVISIBLE
        offset.text = String.format(Locale.GERMANY, "%+.1f Sekunden", engine.offset)
        keysButton.visibility = if (engine.hasLocalAccess) View.GONE else View.VISIBLE
        keysHint.visibility = keysButton.visibility
        carWidth.text = "${engine.carWidth} Zeichen"
        carWidthRow.visibility = if (engine.carWidth > 0) View.VISIBLE else View.GONE
        runButton.text = if (engine.isRunning) "Anzeige beenden" else "Anzeige starten"
        error.text = message ?: engine.lastError ?: ""
    }

    private fun setKeepScreenOn(on: Boolean) {
        val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        if (on) window.addFlags(flag) else window.clearFlags(flag)
    }

    private fun changeOffset(delta: Int) {
        engine.offset = ((engine.offset * 10).roundToInt() + delta).coerceIn(-50, 50) / 10.0
        render()
    }

    private fun changeCarWidth(delta: Int) {
        engine.carWidth = (engine.carWidth + delta).coerceIn(12, 60)
        render()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun label(parent: LinearLayout, size: Float, color: Int = WHITE, bold: Boolean = false, text: String = "") =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            gravity = Gravity.CENTER
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(6), 0, dp(6))
            parent.addView(this, LinearLayout.LayoutParams(-1, -2))
        }

    private fun button(parent: LinearLayout, text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        setOnClickListener { onClick() }
        parent.addView(this, LinearLayout.LayoutParams(-2, -2))
    }

    private fun toggle(parent: LinearLayout, text: String, on: Boolean, onChange: (Boolean) -> Unit) =
        Switch(this).apply {
            this.text = text
            textSize = 16f
            isChecked = on
            minHeight = dp(48)
            setOnCheckedChangeListener { _, value -> onChange(value) }
            parent.addView(this, LinearLayout.LayoutParams(-1, -2))
        }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        val scroll = ScrollView(this).apply { addView(root) }
        if (Build.VERSION.SDK_INT >= 30) scroll.setOnApplyWindowInsetsListener { v, insets ->
            val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            v.setPadding(i.left, i.top, i.right, i.bottom)
            WindowInsets.CONSUMED
        }

        label(root, 30f, bold = true, text = "LyricsDrive")
        updateButton = button(root, "", ::installUpdate)
        val sources = RadioGroup(this).apply { orientation = LinearLayout.HORIZONTAL }
        MusicSource.entries.forEach { s ->
            sources.addView(RadioButton(this).apply {
                id = s.ordinal + 1
                text = s.label
                textSize = 16f
                minHeight = dp(48)
                setPadding(dp(4), 0, dp(16), 0)
            })
        }
        sources.check(engine.source.ordinal + 1)
        sources.setOnCheckedChangeListener { _, id ->
            message = null
            engine.source = MusicSource.entries[id - 1]
            if (engine.isReady) startLyrics()
            render()
        }
        root.addView(sources, LinearLayout.LayoutParams(-2, -2))
        accessButton = button(root, "Direkt vom Handy lesen", ::openAccessSettings)
        accessHint = label(root, 14f, GRAY, text = "Ohne Anmeldung, die Musik muss auf diesem Handy laufen. Schalte in der Liste „LyricsDrive“ ein. Android nennt das Benachrichtigungszugriff; " +
            "LyricsDrive liest damit nur, welches Lied in Spotify oder Apple Music läuft.\n\n" +
            "Ist der Schalter gesperrt: Einstellungen → Apps → LyricsDrive → ⋮ → „Eingeschränkte Einstellungen zulassen“, dann noch einmal.")
        loginButton = button(root, "Mit Spotify-Konto anmelden", ::login)
        player = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        root.addView(player, LinearLayout.LayoutParams(-1, -2))

        song = label(player, 15f, GRAY)
        previous = label(player, 17f, GRAY).apply { minLines = 2; gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM }
        current = label(player, 28f, bold = true).apply { minLines = 2 }
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
        player.addView(bar, LinearLayout.LayoutParams(-1, dp(16)))
        next = label(player, 20f, GRAY).apply { minLines = 2 }

        runButton = button(player, "") {
            if (engine.isRunning) LyricsService.stop(this) else startLyrics()
        }

        toggle(player, "Karaoke-Modus (mitlaufender Balken)", engine.karaoke) { engine.karaoke = it }
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val keepOn = prefs.getBoolean("keepScreenOn", false)
        setKeepScreenOn(keepOn)
        toggle(player, "Display anlassen", keepOn) {
            prefs.edit().putBoolean("keepScreenOn", it).apply()
            setKeepScreenOn(it)
        }

        label(player, 18f, bold = true, text = "Offset (Timing)")
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER }
        player.addView(row, LinearLayout.LayoutParams(-1, -2))
        button(row, "−") { changeOffset(-1) }.contentDescription = "Text später anzeigen"
        offset = label(row, 18f).apply { layoutParams = LinearLayout.LayoutParams(dp(150), -2) }
        button(row, "+") { changeOffset(1) }.contentDescription = "Text früher anzeigen"
        label(player, 13f, GRAY, text = "Plus = Text erscheint früher, Minus = später")
        button(player, "Zurücksetzen (0,4 s)") { engine.offset = LyricsEngine.DEFAULT_OFFSET; render() }

        label(player, 18f, bold = true, text = "Android Auto")
        keysButton = button(player, "Lenkrad-Tasten aktivieren", ::openAccessSettings)
        keysHint = label(player, 13f, GRAY, text = "Damit Weiter und Zurück am Lenkrad sicher bei Spotify oder Apple Music ankommen: " +
            "„LyricsDrive“ in der Liste einschalten (Benachrichtigungszugriff). Ist der Schalter gesperrt: Einstellungen → Apps → " +
            "LyricsDrive → ⋮ → „Eingeschränkte Einstellungen zulassen“.")
        toggle(player, "Lange Zeilen aufteilen (Tacho)", engine.carWidth > 0) {
            engine.carWidth = if (it) LyricsEngine.DEFAULT_CAR_WIDTH else 0
            render()
        }
        val carRow = LinearLayout(this).apply { gravity = Gravity.CENTER }
        carWidthRow = carRow
        player.addView(carRow, LinearLayout.LayoutParams(-1, -2))
        button(carRow, "−") { changeCarWidth(-2) }.contentDescription = "Kürzere Zeilen"
        carWidth = label(carRow, 18f).apply { layoutParams = LinearLayout.LayoutParams(dp(150), -2) }
        button(carRow, "+") { changeCarWidth(2) }.contentDescription = "Längere Zeilen"
        label(player, 13f, GRAY, text = "Wird Text im Tacho abgeschnitten: weniger Zeichen einstellen. Ist noch Platz: mehr.")
        label(player, 13f, GRAY, text = "Einmalig am Handy: Einstellungen von Android Auto öffnen, 10-mal auf „Version“ tippen, " +
            "dann im Menü ⋮ → Entwicklereinstellungen „Unbekannte Quellen“ einschalten. " +
            "Danach erscheint LyricsDrive im Auto bei den Medien-Apps. Die Musik läuft weiter über Spotify oder Apple Music.")

        logoutButton = button(player, "Abmelden") {
            LyricsService.stop(this)
            engine.auth.logout()
            render()
        }
        button(root, "Nach Updates suchen") { Updater.check(this) }
        updateStatus = label(root, 13f, GRAY)
        button(root, "Fehlerbericht teilen") {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, "LyricsDrive Fehlerbericht")
                .putExtra(Intent.EXTRA_TEXT, Diagnose.report(this)), "Fehlerbericht teilen"))
        }
        error = label(root, 14f, 0xFFFF8A80.toInt())
        setContentView(scroll)
    }

    private companion object {
        const val WHITE = 0xFFFFFFFF.toInt()
        const val GRAY = 0xFFB3B3B3.toInt()
    }
}
