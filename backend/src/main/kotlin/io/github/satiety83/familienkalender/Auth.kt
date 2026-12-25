package io.github.satiety83.familienkalender

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.future.await
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.slf4j.LoggerFactory
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Beginn jedes Geräteschlüssels; so sind sie vom Familien-Code zu unterscheiden. */
const val DEVICE_TOKEN_PREFIX = "fkd_"

private val random = SecureRandom()
private val b64: Base64.Encoder = Base64.getUrlEncoder().withoutPadding()

private fun randomText(bytes: Int = 32): String = b64.encodeToString(ByteArray(bytes).also(random::nextBytes))
private fun sha256(s: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
private fun challengeOf(verifier: String): String = b64.encodeToString(sha256(verifier))

/** In der Datenbank steht nur der Hash des Geräteschlüssels. */
fun hashToken(token: String): String = sha256(token).joinToString("") { "%02x".format(it) }

/**
 * Anmeldung einer Person mit ihrem Microsoft-Konto:
 * 1. App öffnet `/auth/start` im Browser (mit dem Hash eines Geheimnisses, das nur sie kennt).
 * 2. Microsoft fragt nach dem Konto und schickt den Browser zu `/auth/callback`.
 * 3. Der Server sucht die Person mit dieser Adresse und gibt der App einen Einmal-Code.
 * 4. Die App tauscht Einmal-Code + Geheimnis bei `/auth/token` gegen ihren Geräteschlüssel.
 *
 * Das Kennwort sieht nur Microsoft, weder App noch Server.
 */
class MicrosoftLogin(private val cfg: Config, private val repo: Repo) {
    private val log = LoggerFactory.getLogger(MicrosoftLogin::class.java)
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build()
    private val json = Json { ignoreUnknownKeys = true }

    private class Pending(val challenge: String, val device: String, val redirectUri: String, val nonce: String, val verifier: String, val until: Long)
    private class Ticket(val challenge: String, val device: String, val personId: UUID, val until: Long)

    private val pending = ConcurrentHashMap<String, Pending>()
    private val tickets = ConcurrentHashMap<String, Ticket>()

    private fun enc(s: String) = URLEncoder.encode(s, Charsets.UTF_8)
    private fun form(vararg p: Pair<String, String>) = p.joinToString("&") { (k, v) -> "$k=${enc(v)}" }

    class LoginError(message: String) : RuntimeException(message)

    /** Adresse der Microsoft-Anmeldeseite. [server]: Adresse, unter der die App diesen Server erreicht. */
    fun start(server: String, challenge: String, device: String): String {
        if (!cfg.graphConfigured) throw LoginError("Microsoft 365 ist auf dem Server nicht eingerichtet.")
        // Ob die Adresse stimmt, prüft Microsoft: nur in Entra eingetragene Umleitungs-URIs sind erlaubt.
        if (!Regex("^https?://[A-Za-z0-9.\\-:]+$").matches(server) || !Regex("^[A-Za-z0-9_-]{43}$").matches(challenge)) {
            throw LoginError("Ungültiger Aufruf. Bitte die Anmeldung in der App neu starten.")
        }
        val now = System.currentTimeMillis()
        pending.values.removeIf { it.until < now }
        tickets.values.removeIf { it.until < now }
        if (pending.size > 1000) throw LoginError("Gerade laufen zu viele Anmeldungen. Bitte später nochmal versuchen.")

        val state = randomText()
        val p = Pending(challenge, device.trim().take(60).ifEmpty { "Gerät" }, "$server/auth/callback", randomText(), randomText(), now + 10 * 60_000)
        pending[state] = p
        return "${cfg.loginBaseUrl}/${enc(cfg.tenantId!!)}/oauth2/v2.0/authorize?" + form(
            "client_id" to cfg.clientId!!,
            "response_type" to "code",
            "response_mode" to "query",
            "redirect_uri" to p.redirectUri,
            "scope" to "openid profile email",
            "state" to state,
            "nonce" to p.nonce,
            "code_challenge" to challengeOf(p.verifier),
            "code_challenge_method" to "S256",
            // Immer das Konto wählen lassen, sonst meldet sich auf geteilten Geräten der Falsche an.
            "prompt" to "select_account",
        )
    }

    /** Verarbeitet die Rückkehr von Microsoft. Liefert den Einmal-Code für die App. */
    suspend fun callback(state: String?, code: String?, error: String?): String {
        val p = state?.let { pending.remove(it) }?.takeIf { it.until > System.currentTimeMillis() }
            ?: throw LoginError("Die Anmeldung ist abgelaufen. Bitte in der App neu starten.")
        if (code == null) {
            if (error == "access_denied") throw LoginError("Die Anmeldung wurde abgebrochen.")
            log.warn("Microsoft lehnt die Anmeldung ab: {}", error)
            throw LoginError("Microsoft hat die Anmeldung abgelehnt.")
        }
        val claims = redeem(p, code)
        val mails = listOfNotNull(claims.str("preferred_username"), claims.str("email"), claims.str("upn")).map { it.trim().lowercase() }.distinct()
        val person = repo.listPersons().firstOrNull { it.email?.lowercase() in mails }
            ?: throw LoginError(
                "Das Konto ${mails.firstOrNull() ?: ""} gehört zu keiner Person im Kalender. " +
                    "Bitte die Adresse in der App unter Einstellungen → Personen eintragen."
            )
        val ticket = randomText()
        tickets[ticket] = Ticket(p.challenge, p.device, person.id, System.currentTimeMillis() + 5 * 60_000)
        return ticket
    }

    private suspend fun redeem(p: Pending, code: String): JsonObject {
        val body = form(
            "client_id" to cfg.clientId!!,
            "client_secret" to cfg.clientSecret!!,
            "grant_type" to "authorization_code",
            "code" to code,
            "redirect_uri" to p.redirectUri,
            "code_verifier" to p.verifier,
            "scope" to "openid profile email",
        )
        val req = HttpRequest.newBuilder(URI.create("${cfg.loginBaseUrl}/${enc(cfg.tenantId!!)}/oauth2/v2.0/token"))
            .timeout(Duration.ofSeconds(30))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build()
        val resp = http.sendAsync(req, HttpResponse.BodyHandlers.ofString()).await()
        val o = runCatching { json.parseToJsonElement(resp.body()).jsonObject }.getOrNull()
        val idToken = o?.str("id_token")
        if (resp.statusCode() !in 200..299 || idToken == null) {
            log.warn("Anmeldung bei Microsoft fehlgeschlagen: HTTP {} {}", resp.statusCode(), o?.str("error_description") ?: o?.str("error"))
            throw LoginError("Microsoft hat die Anmeldung nicht bestätigt. Bitte nochmal versuchen.")
        }
        // Das Token kommt direkt von Microsoft über HTTPS; geprüft wird, dass es für uns und diese Anmeldung ist.
        val claims = json.parseToJsonElement(String(Base64.getUrlDecoder().decode(idToken.split('.')[1]), Charsets.UTF_8)).jsonObject
        if (claims.str("aud") != cfg.clientId || claims.str("nonce") != p.nonce || !claims.str("tid").equals(cfg.tenantId, ignoreCase = true)) {
            log.warn("ID-Token passt nicht zur Anmeldung")
            throw LoginError("Die Antwort von Microsoft passt nicht zu dieser Anmeldung. Bitte neu starten.")
        }
        return claims
    }

    /** Tauscht den Einmal-Code gegen einen neuen Geräteschlüssel. */
    suspend fun token(req: DeviceTokenRequest): DeviceTokenDto {
        val t = tickets.remove(req.code)?.takeIf { it.until > System.currentTimeMillis() }
        if (t == null || !MessageDigest.isEqual(challengeOf(req.verifier).toByteArray(), t.challenge.toByteArray())) {
            throw BadRequest("Die Anmeldung ist abgelaufen. Bitte nochmal anmelden.")
        }
        val person = repo.getPerson(t.personId) ?: throw BadRequest("Person nicht gefunden")
        val token = DEVICE_TOKEN_PREFIX + randomText()
        val device = repo.createDevice(person.id, t.device, hashToken(token))
        log.info("{} hat sich auf einem Gerät angemeldet", person.name)
        return DeviceTokenDto(token, device.toDto())
    }
}

fun Route.authRoutes(login: MicrosoftLogin) {
    get("/auth/start") {
        val q = call.request.queryParameters
        page(call) {
            call.respondRedirect(login.start(q["server"].orEmpty(), q["challenge"].orEmpty(), q["device"].orEmpty()))
        }
    }
    get("/auth/callback") {
        val q = call.request.queryParameters
        page(call) {
            val target = "familienkalender://angemeldet?code=" + login.callback(q["state"], q["code"], q["error"])
            // Der Browser öffnet die App selbst; wenn er das nicht darf, hilft der Knopf.
            call.respondPage(
                "Angemeldet",
                "<p>Du bist angemeldet. Die App öffnet sich gleich.</p><p><a class=\"btn\" href=\"$target\">Zurück zur App</a></p>" +
                    "<script>location.href=\"$target\"</script>",
            )
        }
    }
    post("/auth/token") { call.respond(login.token(call.receive<DeviceTokenRequest>())) }
}

private suspend fun page(call: ApplicationCall, block: suspend () -> Unit) {
    call.response.header(HttpHeaders.CacheControl, "no-store")
    call.response.header("Referrer-Policy", "no-referrer")
    try {
        block()
    } catch (e: MicrosoftLogin.LoginError) {
        call.respondPage("Anmeldung nicht möglich", "<p>${e.message.orEmpty().escapeHtml()}</p>", HttpStatusCode.BadRequest)
    }
}

private suspend fun ApplicationCall.respondPage(title: String, body: String, status: HttpStatusCode = HttpStatusCode.OK) = respondText(
    """
    <!DOCTYPE html>
    <html lang="de"><head><meta charset="utf-8">
    <meta name="viewport" content="width=device-width, initial-scale=1">
    <meta name="robots" content="noindex">
    <title>Familienkalender – $title</title>
    <style>
      body{font-family:system-ui,sans-serif;max-width:36rem;margin:2rem auto;padding:0 1rem;line-height:1.5;color:#1b1b1f}
      .btn{display:inline-block;background:#3355a5;color:#fff;padding:.8rem 1.4rem;border-radius:2rem;text-decoration:none;font-weight:600}
    </style></head>
    <body><h1>$title</h1>$body</body></html>
    """.trimIndent(),
    ContentType.Text.Html,
    status,
)
