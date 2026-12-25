package de.lyricsdrive

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.concurrent.thread

data class Update(val build: Int, val url: String) {
    val version get() = "1.0.$build"
}

/** Sucht im öffentlichen Download-Repo nach einer neueren Version, lädt sie und startet die Installation. */
object Updater {
    private const val REPO = "PrFcT-Baum/LyricsDrive-Downloads"
    private const val JOB = 1
    private val main = Handler(Looper.getMainLooper())

    val listeners = CopyOnWriteArraySet<() -> Unit>()
    var available: Update? = null; private set
    var status = ""; private set
    var isBusy = false; private set

    private fun set(status: String, busy: Boolean) = main.post {
        this.status = status
        isBusy = busy
        listeners.forEach { it() }
    }

    @Suppress("DEPRECATION")
    fun currentBuild(context: Context) = context.packageManager.getPackageInfo(context.packageName, 0).versionCode

    fun parse(body: String, currentBuild: Int): Update? {
        val o = JSONObject(body)
        val build = o.getString("tag_name").removePrefix("build-").toIntOrNull() ?: throw IOException("Unbekannte Version")
        val assets = o.getJSONArray("assets")
        val url = (0 until assets.length()).map(assets::getJSONObject)
            .firstOrNull { it.getString("name") == "LyricsDrive.apk" }?.getString("browser_download_url")
            ?: return null           // IPA und APK erscheinen getrennt, die APK fehlt noch
        if (!url.startsWith("https://github.com/$REPO/")) throw IOException("Unerwartete Download-Adresse")
        return if (build > currentBuild) Update(build, url) else null
    }

    /** Nicht auf dem Haupt-Thread aufrufen. */
    fun fetch(context: Context): Update? {
        val r = Http.request("https://api.github.com/repos/$REPO/releases/latest",
            mapOf("Accept" to "application/vnd.github+json", "User-Agent" to "LyricsDrive-Android"))
        if (r.code != 200) throw IOException("GitHub antwortet mit ${r.code}")
        return parse(r.body, currentBuild(context))
    }

    fun check(context: Context) {
        if (isBusy) return
        isBusy = true
        set("Suche nach Updates …", true)
        val app = context.applicationContext
        thread {
            val result = runCatching { fetch(app) }
            main.post { if (result.isSuccess) available = result.getOrNull() }
            set(result.fold({ if (it == null) "LyricsDrive ist aktuell" else "" },
                { "Update-Suche nicht möglich: ${it.message}" }), false)
        }
    }

    /** Lädt die APK direkt in eine Installations-Sitzung. Android fragt danach selbst nach. */
    fun install(context: Context) {
        val update = available ?: return
        if (isBusy) return
        isBusy = true
        set("Lade Update …", true)
        val app = context.applicationContext
        thread {
            val installer = app.packageManager.packageInstaller
            var id = -1
            try {
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                params.setAppPackageName(app.packageName)
                id = installer.createSession(params)
                installer.openSession(id).use { session ->
                    download(update.url, session)
                    val intent = Intent(app, InstallReceiver::class.java)
                    val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                    session.commit(PendingIntent.getBroadcast(app, id, intent,
                        PendingIntent.FLAG_UPDATE_CURRENT or mutable).intentSender)
                }
                set("Bitte die Installation bestätigen", false)
            } catch (e: Exception) {
                if (id >= 0) runCatching { installer.abandonSession(id) }
                set("Download fehlgeschlagen: ${e.message}", false)
            }
        }
    }

    private fun download(url: String, session: PackageInstaller.Session) {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000
            c.readTimeout = 15_000
            if (c.responseCode != 200) throw IOException("GitHub antwortet mit ${c.responseCode}")
            val total = c.contentLengthLong
            session.openWrite("LyricsDrive.apk", 0, total).use { out ->
                c.inputStream.use { input ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    var shown = -1L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        done += n
                        val percent = if (total > 0) done * 100 / total else -1
                        if (percent != shown) { shown = percent; set("Lade Update … $percent %", true) }
                    }
                    if (total > 0 && done != total) throw IOException("Verbindung abgebrochen")
                }
                session.fsync(out)
            }
        } finally {
            c.disconnect()
        }
    }

    fun installResult(message: String) { set(message, false) }

    /** Sucht zweimal am Tag, auch wenn die App nicht offen ist. */
    fun schedule(context: Context) {
        val jobs = context.getSystemService(JobScheduler::class.java)
        if (jobs.getPendingJob(JOB) != null) return
        jobs.schedule(JobInfo.Builder(JOB, ComponentName(context, UpdateJob::class.java))
            .setPeriodic(12 * 3600_000L)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true)
            .build())
    }

    /** Eine Mitteilung pro Version. */
    fun notify(context: Context, update: Update) {
        val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (prefs.getInt("notifiedBuild", 0) >= update.build) return
        prefs.edit().putInt("notifiedBuild", update.build).apply()
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("updates", "Updates", NotificationManager.IMPORTANCE_LOW))
        manager.notify(2, Notification.Builder(context, "updates")
            .setSmallIcon(R.drawable.ic_note)
            .setContentTitle("Update verfügbar")
            .setContentText("LyricsDrive ${update.version} kann in der App geladen werden.")
            .setContentIntent(PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true)
            .build())
    }
}

class UpdateJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        thread {
            runCatching { Updater.fetch(this) }.getOrNull()?.let { Updater.notify(this, it) }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters) = false
}

/** Nicht exportiert: Nur Android selbst meldet hier über den PendingIntent den Stand der Installation. */
class InstallReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION ->
                intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                    ?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            PackageInstaller.STATUS_SUCCESS -> Updater.installResult("Update installiert")
            PackageInstaller.STATUS_FAILURE_ABORTED -> Updater.installResult("Installation abgebrochen")
            else -> Updater.installResult("Installation fehlgeschlagen: " +
                intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
        }
    }
}
