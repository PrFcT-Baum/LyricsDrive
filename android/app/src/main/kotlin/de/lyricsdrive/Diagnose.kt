package de.lyricsdrive

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Merkt sich Abstürze und die letzten Schritte mit dem Auto. Bleibt auf dem Handy, bis der Nutzer den Bericht teilt. */
object Diagnose {
    private const val MAX = 60_000L
    private var file: File? = null

    fun init(context: Context) {
        file = File(context.filesDir, "diagnose.txt")
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            log("ABSTURZ in ${thread.name}\n${e.stackTraceToString().take(6000)}")
            previous?.uncaughtException(thread, e)
        }
    }

    /** Keine Lieder und keine Zugangsdaten hineinschreiben, der Bericht wird verschickt. */
    @Synchronized
    fun log(text: String) {
        val f = file ?: return
        runCatching {
            if (f.length() > MAX) f.writeText(f.readText().takeLast((MAX / 2).toInt()))
            f.appendText("${time(System.currentTimeMillis())} $text\n")
        }
    }

    @Synchronized
    fun report(context: Context): String = buildString {
        appendLine("LyricsDrive 1.0.${Updater.currentBuild(context)}, Android ${Build.VERSION.RELEASE}, ${Build.MANUFACTURER} ${Build.MODEL}")
        // Android merkt sich selbst, warum die App zuletzt beendet wurde (auch vor diesem Update)
        if (Build.VERSION.SDK_INT >= 30) runCatching {
            appendLine("\nLetzte Beendigungen:")
            context.getSystemService(ActivityManager::class.java)
                .getHistoricalProcessExitReasons(context.packageName, 0, 8)
                .forEach { appendLine("${time(it.timestamp)} Grund ${it.reason}, Status ${it.status}: ${it.description}") }
        }
        appendLine("\nProtokoll:")
        append(runCatching { file?.readText() }.getOrNull()?.takeLast(20_000) ?: "leer")
    }

    private fun time(ms: Long) = SimpleDateFormat("dd.MM. HH:mm:ss", Locale.GERMANY).format(Date(ms))
}

class LyricsApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Diagnose.init(this)
    }
}
