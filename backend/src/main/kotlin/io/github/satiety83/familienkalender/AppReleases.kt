package io.github.satiety83.familienkalender

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Duration

/** Beschreibung einer App-Version, so wie sie die Android-App abruft. */
@Serializable
data class AppVersionDto(
    val versionCode: Long,
    val versionName: String,
    val sha256: String,
    val size: Long = 0,
    val notes: String? = null,
    val publishedAt: String? = null,
    /** Pfad zur APK auf diesem Server. */
    val apk: String = AppReleases.APK_PATH,
)

/**
 * Spiegelt die neueste App-Version aus den GitHub-Releases (Tags `app-v…`) in einen lokalen Ordner.
 * Die App lädt Updates dann nur von diesem Server. Android installiert ein Update ausschließlich,
 * wenn es mit demselben Schlüssel signiert ist wie die installierte App.
 */
class AppReleases(private val dir: Path, private val repo: String?, private val checkInterval: Duration) {
    companion object {
        const val APK_NAME = "familienkalender.apk"
        const val APK_PATH = "/app/$APK_NAME"
        private const val VERSION_NAME = "version.json"
        private const val MAX_APK_BYTES = 200L * 1024 * 1024
    }

    private val log = LoggerFactory.getLogger(AppReleases::class.java)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
    private val http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(15))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()

    @Volatile
    var current: AppVersionDto? = null
        private set

    val apkFile: Path get() = dir.resolve(APK_NAME)

    fun start(scope: CoroutineScope) {
        runCatching { Files.createDirectories(dir) }
            .onFailure { log.warn("App-Ordner {} nicht beschreibbar: {}", dir, it.message) }
        current = loadLocal()
        current?.let { log.info("App-Version {} ({}) liegt bereit", it.versionName, it.versionCode) }
        if (repo.isNullOrBlank()) {
            log.info("APP_RELEASE_REPO ist leer: App-Updates werden nicht von GitHub geholt.")
            return
        }
        scope.launch {
            delay(5000)
            while (isActive) {
                try {
                    refresh()
                } catch (e: Exception) {
                    log.warn("App-Update von GitHub fehlgeschlagen: {}", e.message)
                }
                delay(checkInterval.toMillis())
            }
        }
    }

    private fun loadLocal(): AppVersionDto? = runCatching {
        val v = dir.resolve(VERSION_NAME)
        if (!Files.exists(v) || !Files.exists(apkFile)) return null
        json.decodeFromString(AppVersionDto.serializer(), Files.readString(v))
    }.getOrNull()

    private suspend fun get(url: String, accept: String): HttpResponse<ByteArray> {
        val req = HttpRequest.newBuilder(URI(url))
            .timeout(Duration.ofMinutes(5))
            .header("Accept", accept)
            .header("User-Agent", "familienkalender-server")
            .GET().build()
        val res = http.sendAsync(req, HttpResponse.BodyHandlers.ofByteArray()).await()
        if (res.statusCode() != 200) throw IllegalStateException("HTTP ${res.statusCode()} für $url")
        return res
    }

    /** Sucht das neueste veröffentlichte Release mit Tag `app-v…` und lädt es, falls es neuer ist. */
    suspend fun refresh() {
        val list = json.parseToJsonElement(
            String(get("https://api.github.com/repos/$repo/releases?per_page=30", "application/vnd.github+json").body())
        ).jsonArray.map { it.jsonObject }

        val release = list.firstOrNull { r ->
            r.str("tag_name")?.startsWith("app-v") == true &&
                r["draft"]?.jsonPrimitive?.booleanOrNull != true &&
                r["prerelease"]?.jsonPrimitive?.booleanOrNull != true
        } ?: return

        val assets = release["assets"]?.jsonArray?.map { it.jsonObject }.orEmpty()
        fun assetUrl(name: String) = assets.firstOrNull { it.str("name") == name }?.str("browser_download_url")
        val versionUrl = assetUrl(VERSION_NAME) ?: return
        val apkUrl = assetUrl(APK_NAME) ?: return

        val remote = json.decodeFromString(AppVersionDto.serializer(), String(get(versionUrl, "application/octet-stream").body()))
        if (remote.versionCode <= (current?.versionCode ?: 0)) return

        log.info("Neue App-Version {} ({}) gefunden, lade herunter", remote.versionName, remote.versionCode)
        val apk = get(apkUrl, "application/octet-stream").body()
        if (apk.size > MAX_APK_BYTES) throw IllegalStateException("APK ist zu groß")
        val hash = MessageDigest.getInstance("SHA-256").digest(apk).joinToString("") { "%02x".format(it) }
        if (!hash.equals(remote.sha256, ignoreCase = true)) {
            throw IllegalStateException("Prüfsumme der APK stimmt nicht (erwartet ${remote.sha256}, erhalten $hash)")
        }

        val published = remote.copy(size = apk.size.toLong(), sha256 = hash, apk = APK_PATH)
        withContext(Dispatchers.IO) {
            Files.createDirectories(dir)
            val tmpApk = dir.resolve("$APK_NAME.tmp")
            val tmpVersion = dir.resolve("$VERSION_NAME.tmp")
            Files.write(tmpApk, apk)
            Files.writeString(tmpVersion, json.encodeToString(AppVersionDto.serializer(), published))
            Files.move(tmpApk, apkFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            Files.move(tmpVersion, dir.resolve(VERSION_NAME), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
        current = published
        log.info("App-Version {} ({}) liegt bereit", published.versionName, published.versionCode)
    }

    private fun JsonObject.str(key: String): String? = this[key]?.jsonPrimitive?.takeIf { it.isString }?.content
}
