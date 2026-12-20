package io.github.satiety83.familienkalender.data

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Eine App-Version, wie sie der Server unter /app/version.json meldet. */
@Serializable
data class AppVersion(
    val versionCode: Long,
    val versionName: String,
    val sha256: String,
    val size: Long = 0,
    val notes: String? = null,
    val apk: String = "/app/familienkalender.apk",
)

/**
 * Updates ohne Play Store: fragt den Familienkalender-Server nach der neuesten Version,
 * lädt die APK, prüft die Prüfsumme und übergibt sie dem Android-Paketinstaller.
 * Android installiert das Update nur, wenn es mit demselben Schlüssel signiert ist.
 */
class Updater(context: Context) {
    private val app = context.applicationContext

    companion object {
        private val http = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()

        /** Ergebnis der letzten Installation (vom [UpdateReceiver] gesetzt). */
        private val _installResult = MutableStateFlow<String?>(null)
        val installResult: StateFlow<String?> = _installResult
        internal fun reportInstallResult(message: String?) {
            _installResult.value = message
        }
        fun clearInstallResult() {
            _installResult.value = null
        }
    }

    val installedVersionCode: Long =
        PackageInfoCompat.getLongVersionCode(app.packageManager.getPackageInfo(app.packageName, 0))

    val installedVersionName: String =
        app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: "?"

    /** Liefert die neuere Version auf dem Server oder null. */
    suspend fun check(baseUrl: String): AppVersion? = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(baseUrl.trimEnd('/') + "/app/version.json").build()
        http.newCall(req).execute().use { resp ->
            if (resp.code == 404) return@withContext null
            if (!resp.isSuccessful) throw ApiException(resp.code, "Update-Prüfung fehlgeschlagen (HTTP ${resp.code})")
            val v = ApiClient.json.decodeFromString<AppVersion>(resp.body?.string().orEmpty())
            v.takeIf { it.versionCode > installedVersionCode }
        }
    }

    /** Darf diese App Pakete installieren? (Android fragt das einmal pro App ab.) */
    fun canInstall(): Boolean = app.packageManager.canRequestPackageInstalls()

    fun openInstallPermissionSettings() {
        app.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /**
     * Lädt die APK herunter und prüft Größe und SHA-256-Prüfsumme.
     * Geht dabei etwas schief (z. B. Verbindung bricht unterwegs ab), wird bis zu dreimal neu geladen.
     */
    suspend fun download(baseUrl: String, v: AppVersion, onProgress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        var last: IOException? = null
        repeat(3) { attempt ->
            try {
                return@withContext downloadOnce(baseUrl, v, onProgress)
            } catch (e: IOException) {
                last = e
                onProgress(0f)
                if (attempt < 2) Thread.sleep(1500L * (attempt + 1))
            }
        }
        throw last ?: IOException("Download fehlgeschlagen")
    }

    private fun downloadOnce(baseUrl: String, v: AppVersion, onProgress: (Float) -> Unit): File {
        val dir = File(app.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, "familienkalender-${v.versionCode}.apk")
        val url = if (v.apk.startsWith("http")) v.apk else baseUrl.trimEnd('/') + v.apk
        val digest = MessageDigest.getInstance("SHA-256")
        var done = 0L
        val req = Request.Builder().url(url)
            // Unkomprimiert laden: Proxys/WAFs komprimieren sonst unterwegs und liefern ohne Längenangabe.
            .header("Accept-Encoding", "identity")
            .header("Cache-Control", "no-cache")
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw ApiException(resp.code, "Download fehlgeschlagen (HTTP ${resp.code})")
            val body = resp.body ?: throw IOException("Leere Antwort")
            val total = body.contentLength().takeIf { it > 0 } ?: v.size
            body.byteStream().use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        done += n
                        if (total > 0) onProgress((done.toFloat() / total).coerceIn(0f, 1f))
                    }
                }
            }
        }
        if (v.size > 0 && done != v.size) {
            file.delete()
            throw IOException("Download unvollständig (${done / 1024} von ${v.size / 1024} KB). Bitte nochmal versuchen.")
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        if (!hash.equals(v.sha256, ignoreCase = true)) {
            file.delete()
            throw IOException("Die heruntergeladene Datei ist beschädigt (Prüfsumme stimmt nicht, ${done / 1024} KB geladen)")
        }
        return file
    }

    /** Übergibt die APK an den Paketinstaller. Android zeigt danach die Bestätigung an. */
    suspend fun install(apk: File) = withContext(Dispatchers.IO) {
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(apk.length())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            apk.inputStream().use { input ->
                session.openWrite("familienkalender.apk", 0, apk.length()).use { out ->
                    input.copyTo(out)
                    session.fsync(out)
                }
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
            val intent = PendingIntent.getBroadcast(
                app, sessionId, Intent(app, UpdateReceiver::class.java).setPackage(app.packageName), flags,
            )
            session.commit(intent.intentSender)
        }
    }
}

/** Empfängt den Status des Paketinstallers und zeigt bei Bedarf die Bestätigung an. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let(context::startActivity)
            }
            PackageInstaller.STATUS_SUCCESS -> Updater.reportInstallResult(null)
            PackageInstaller.STATUS_FAILURE_ABORTED -> Updater.reportInstallResult("Update abgebrochen")
            PackageInstaller.STATUS_FAILURE_CONFLICT,
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                Updater.reportInstallResult("Update passt nicht zur installierten App (andere Signatur). App einmal deinstallieren und neu installieren.")
            else -> Updater.reportInstallResult(
                "Update fehlgeschlagen ($status): ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "unbekannt"}"
            )
        }
    }
}
