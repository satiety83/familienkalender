package io.github.satiety83.familienkalender

import java.nio.file.Path
import java.time.ZoneId

data class Config(
    val port: Int,
    val dbUrl: String,
    val dbUser: String,
    val dbPassword: String,
    val familyToken: String,
    val tenantId: String?,
    val clientId: String?,
    val clientSecret: String?,
    /** Zeitzone der Familie, z. B. Europe/Berlin. */
    val familyZone: ZoneId,
    /** Zeitzonen-Name, den Microsoft Graph für ganztägige Termine bekommt (Windows-Name). */
    val graphTimeZone: String,
    val syncIntervalSeconds: Long,
    val pastDays: Long,
    val futureDays: Long,
    /** Ordner für die gespiegelte App (APK + version.json). */
    val appDir: Path,
    /** GitHub-Repository mit den App-Releases, z. B. satiety83/familienkalender. Leer = aus. */
    val appReleaseRepo: String?,
    val appReleaseCheckMinutes: Long,
    /** Adressen von Microsoft; nur für Tests gegen einen nachgebauten Server änderbar. */
    val graphBaseUrl: String = "https://graph.microsoft.com/v1.0",
    val loginBaseUrl: String = "https://login.microsoftonline.com",
) {
    val graphConfigured: Boolean
        get() = !tenantId.isNullOrBlank() && !clientId.isNullOrBlank() && !clientSecret.isNullOrBlank()

    companion object {
        fun fromEnv(env: Map<String, String> = System.getenv()): Config {
            fun get(key: String) = env[key]?.trim()?.takeIf { it.isNotEmpty() }

            val token = get("FAMILY_TOKEN") ?: error("Umgebungsvariable FAMILY_TOKEN fehlt")
            // Kurze Codes sind erlaubt; vor Durchprobieren schützt LoginGuard.

            return Config(
                port = get("PORT")?.toInt() ?: 8080,
                dbUrl = get("DB_URL") ?: "jdbc:postgresql://db:5432/familienkalender",
                dbUser = get("DB_USER") ?: "familienkalender",
                dbPassword = get("DB_PASSWORD") ?: error("Umgebungsvariable DB_PASSWORD fehlt"),
                familyToken = token,
                tenantId = get("MS_TENANT_ID"),
                clientId = get("MS_CLIENT_ID"),
                clientSecret = get("MS_CLIENT_SECRET"),
                familyZone = ZoneId.of(get("FAMILY_TIMEZONE") ?: "Europe/Berlin"),
                graphTimeZone = get("GRAPH_TIMEZONE") ?: "W. Europe Standard Time",
                syncIntervalSeconds = (get("SYNC_INTERVAL_SECONDS")?.toLong() ?: 60).coerceAtLeast(15),
                pastDays = get("SYNC_PAST_DAYS")?.toLong() ?: 60,
                futureDays = get("SYNC_FUTURE_DAYS")?.toLong() ?: 400,
                appDir = Path.of(get("APP_DIR") ?: "/data/app"),
                appReleaseRepo = if (env.containsKey("APP_RELEASE_REPO")) get("APP_RELEASE_REPO") else "satiety83/familienkalender",
                appReleaseCheckMinutes = (get("APP_RELEASE_CHECK_MINUTES")?.toLong() ?: 5).coerceAtLeast(1),
                graphBaseUrl = get("GRAPH_BASE_URL") ?: "https://graph.microsoft.com/v1.0",
                loginBaseUrl = get("MS_LOGIN_BASE_URL") ?: "https://login.microsoftonline.com",
            )
        }
    }
}
