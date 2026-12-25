package io.github.satiety83.familienkalender

import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.slf4j.LoggerFactory
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant

class GraphException(val status: Int, message: String) : RuntimeException(message)

/**
 * Schlanker Client für Microsoft Graph mit App-Anmeldung (Client Credentials).
 * Nutzt den JDK-HttpClient, damit nextLink/deltaLink unverändert gesendet werden.
 */
class GraphClient(private val cfg: Config) {
    private val log = LoggerFactory.getLogger(GraphClient::class.java)
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build()
    private val json = Json { ignoreUnknownKeys = true }

    private val tokenMutex = Mutex()
    private var token: String? = null
    private var tokenExpiry: Instant = Instant.EPOCH

    private fun enc(s: String) = URLEncoder.encode(s, Charsets.UTF_8)

    private suspend fun accessToken(forceNew: Boolean = false): String = tokenMutex.withLock {
        val cached = token
        if (!forceNew && cached != null && Instant.now().isBefore(tokenExpiry)) return@withLock cached

        val form = listOf(
            "client_id" to cfg.clientId!!,
            "client_secret" to cfg.clientSecret!!,
            "scope" to "https://graph.microsoft.com/.default",
            "grant_type" to "client_credentials",
        ).joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }

        val req = HttpRequest.newBuilder(URI.create("${cfg.loginBaseUrl}/${enc(cfg.tenantId!!)}/oauth2/v2.0/token"))
            .timeout(Duration.ofSeconds(30))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(form))
            .build()
        val resp = http.sendAsync(req, HttpResponse.BodyHandlers.ofString()).await()
        if (resp.statusCode() !in 200..299) {
            throw GraphException(resp.statusCode(), "Anmeldung bei Microsoft fehlgeschlagen: ${errorText(resp.body())}")
        }
        val o = json.parseToJsonElement(resp.body()).jsonObject
        val newToken = o.str("access_token") ?: throw GraphException(500, "Antwort ohne access_token")
        val expiresIn = o["expires_in"]?.jsonPrimitive?.longOrNull ?: 3600
        token = newToken
        tokenExpiry = Instant.now().plusSeconds(expiresIn - 120)
        newToken
    }

    private suspend fun send(method: String, url: String, body: JsonObject? = null, prefer: String? = null): HttpResponse<String> {
        var attempt = 0
        var forceNewToken = false
        while (true) {
            val b = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(60))
                .header("Authorization", "Bearer ${accessToken(forceNewToken)}")
            if (prefer != null) b.header("Prefer", prefer)
            val publisher = if (body != null) {
                b.header("Content-Type", "application/json")
                HttpRequest.BodyPublishers.ofString(body.toString())
            } else {
                HttpRequest.BodyPublishers.noBody()
            }
            b.method(method, publisher)

            val resp = http.sendAsync(b.build(), HttpResponse.BodyHandlers.ofString()).await()
            val code = resp.statusCode()
            if (code in setOf(429, 503, 504) && attempt < 4) {
                attempt++
                val wait = resp.headers().firstValue("Retry-After").orElse(null)?.toLongOrNull() ?: (5L * attempt)
                log.info("Microsoft Graph drosselt ({}), warte {} s", code, wait)
                delay(wait.coerceIn(1, 60) * 1000)
                continue
            }
            if (code == 401 && !forceNewToken) {
                forceNewToken = true
                continue
            }
            return resp
        }
    }

    private fun HttpResponse<String>.ensureOk(what: String): JsonObject {
        if (statusCode() !in 200..299) throw GraphException(statusCode(), "$what: HTTP ${statusCode()} ${errorText(body())}")
        return if (body().isBlank()) JsonObject(emptyMap()) else json.parseToJsonElement(body()).jsonObject
    }

    private fun errorText(body: String): String = runCatching {
        val o = json.parseToJsonElement(body).jsonObject
        val err = o["error"]
        when {
            err is JsonObject -> listOfNotNull(err.str("code"), err.str("message")).joinToString(": ")
            else -> o.str("error_description") ?: o.str("error") ?: body.take(300)
        }
    }.getOrElse { body.take(300) }

    private fun userBase(user: String) = "${cfg.graphBaseUrl}/users/${enc(user)}"

    /** Legt einen Termin im Standardkalender an. Liefert (id, changeKey). */
    suspend fun createEvent(user: String, body: JsonObject): Pair<String, String?> {
        val o = send("POST", "${userBase(user)}/calendar/events", body).ensureOk("Termin anlegen")
        return (o.str("id") ?: throw GraphException(500, "Antwort ohne id")) to o.str("changeKey")
    }

    /** Ändert einen Termin. found = false, wenn er in Outlook nicht mehr existiert. */
    suspend fun updateEvent(user: String, id: String, body: JsonObject): UpdateOutcome {
        val resp = send("PATCH", "${userBase(user)}/events/${enc(id)}", body)
        if (resp.statusCode() == 404) return UpdateOutcome(found = false, changeKey = null)
        return UpdateOutcome(found = true, changeKey = resp.ensureOk("Termin ändern").str("changeKey"))
    }

    data class UpdateOutcome(val found: Boolean, val changeKey: String?)

    /** Liest einen einzelnen Termin (auch die Vorlage einer Serie). null, wenn es ihn nicht gibt. */
    suspend fun getEvent(user: String, id: String): JsonObject? {
        val resp = send("GET", "${userBase(user)}/events/${enc(id)}", prefer = "outlook.timezone=\"UTC\"")
        return if (resp.statusCode() == 404) null else resp.ensureOk("Termin lesen")
    }

    suspend fun deleteEvent(user: String, id: String) {
        val resp = send("DELETE", "${userBase(user)}/events/${enc(id)}")
        if (resp.statusCode() != 404) resp.ensureOk("Termin löschen")
    }

    /** Alle Termine einer Serie im Zeitfenster. */
    suspend fun instances(user: String, masterId: String, from: Instant, to: Instant): List<JsonObject> {
        var url: String? = "${userBase(user)}/events/${enc(masterId)}/instances" +
            "?startDateTime=${enc(from.toString())}&endDateTime=${enc(to.toString())}&%24top=250"
        val out = mutableListOf<JsonObject>()
        while (url != null) {
            val o = send("GET", url, prefer = "outlook.timezone=\"UTC\"").ensureOk("Serie lesen")
            o["value"]?.jsonArray?.forEach { out += it.jsonObject }
            url = o.str("@odata.nextLink")
        }
        return out
    }

    /** Startet eine neue Delta-Abfrage über ein Zeitfenster. Liefert den deltaLink für die nächste Runde. */
    suspend fun calendarViewDelta(user: String, from: Instant, to: Instant, onPage: suspend (List<JsonObject>) -> Unit): String {
        val url = "${userBase(user)}/calendarView/delta?startDateTime=${enc(from.toString())}&endDateTime=${enc(to.toString())}"
        return followDelta(url, onPage)
    }

    suspend fun followDelta(startUrl: String, onPage: suspend (List<JsonObject>) -> Unit): String {
        var url = startUrl
        while (true) {
            val o = send("GET", url, prefer = "outlook.timezone=\"UTC\", odata.maxpagesize=200").ensureOk("Kalender lesen")
            onPage(o["value"]?.jsonArray?.map { it.jsonObject } ?: emptyList())
            val next = o.str("@odata.nextLink")
            if (next != null) {
                url = next
                continue
            }
            return o.str("@odata.deltaLink") ?: throw GraphException(500, "Antwort ohne deltaLink")
        }
    }
}

internal fun JsonObject.str(key: String): String? =
    (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
