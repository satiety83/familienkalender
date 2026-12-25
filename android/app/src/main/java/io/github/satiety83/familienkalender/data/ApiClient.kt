package io.github.satiety83.familienkalender.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.net.UnknownHostException
import java.time.Instant
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

class ApiException(val code: Int, message: String) : IOException(message)

/** Spricht mit dem Familienkalender-Server auf der Synology. */
class ApiClient(baseUrl: String, private val token: String) {
    private val base = baseUrl.trim().trimEnd('/')

    companion object {
        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = false
        }
        private val http = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
    }

    private suspend fun request(method: String, path: String, body: String? = null): String = withContext(Dispatchers.IO) {
        val reqBody = body?.toRequestBody(JSON_TYPE)
            ?: if (method == "POST" || method == "PUT") "".toRequestBody(JSON_TYPE) else null
        val req = Request.Builder()
            .url(base + path)
            // URL-kodiert, damit auch Umlaute und Sonderzeichen im Familien-Code gehen.
            .apply { if (token.isNotEmpty()) header("Authorization", "Bearer ${enc(token)}") }
            .method(method, reqBody)
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val msg = runCatching { json.decodeFromString<ApiError>(text).error }.getOrNull()
                throw ApiException(resp.code, msg ?: "HTTP ${resp.code}")
            }
            text
        }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    suspend fun status(): Status = json.decodeFromString(request("GET", "/api/status"))
    suspend fun revision(): Long = json.decodeFromString<Revision>(request("GET", "/api/revision")).revision
    suspend fun sync() { request("POST", "/api/sync") }

    /** Schließt die Microsoft-Anmeldung ab (braucht noch keinen Zugang). */
    suspend fun deviceToken(code: String, verifier: String): DeviceToken =
        json.decodeFromString(request("POST", "/auth/token", json.encodeToString(DeviceTokenRequest(code, verifier))))
    suspend fun devices(): List<Device> = json.decodeFromString(request("GET", "/api/devices"))
    suspend fun deleteDevice(id: String) { request("DELETE", "/api/devices/$id") }

    suspend fun persons(): List<Person> = json.decodeFromString(request("GET", "/api/persons"))
    suspend fun createPerson(p: Person): Person = json.decodeFromString(request("POST", "/api/persons", json.encodeToString(p)))
    suspend fun updatePerson(p: Person): Person = json.decodeFromString(request("PUT", "/api/persons/${p.id}", json.encodeToString(p)))
    suspend fun deletePerson(id: String) { request("DELETE", "/api/persons/$id") }

    suspend fun events(from: Instant, to: Instant): List<Event> =
        json.decodeFromString(request("GET", "/api/events?from=${enc(from.toString())}&to=${enc(to.toString())}"))
    suspend fun createEvent(e: Event): Event = json.decodeFromString(request("POST", "/api/events", json.encodeToString(e)))
    suspend fun updateEvent(e: Event): Event = json.decodeFromString(request("PUT", "/api/events/${e.id}", json.encodeToString(e)))
    suspend fun deleteEvent(id: String) { request("DELETE", "/api/events/$id") }

    suspend fun searchEvents(q: String): List<SearchHit> = json.decodeFromString(request("GET", "/api/events/search?q=${enc(q)}"))

    /** Ältere Server kennen noch keine Geburtstage. */
    suspend fun birthdays(): List<Birthday> = try {
        json.decodeFromString(request("GET", "/api/birthdays"))
    } catch (e: ApiException) {
        if (e.code == 404) emptyList() else throw e
    }
    suspend fun createBirthday(b: Birthday) { request("POST", "/api/birthdays", json.encodeToString(b)) }
    suspend fun updateBirthday(b: Birthday) { request("PUT", "/api/birthdays/${b.id}", json.encodeToString(b)) }
    suspend fun deleteBirthday(id: String) { request("DELETE", "/api/birthdays/$id") }

    /** Die ganze Serie, zu der der Termin gehört. */
    suspend fun series(id: String): Event = json.decodeFromString<Event>(request("GET", "/api/events/$id/series")).copy(wholeSeries = true)
    suspend fun updateSeries(e: Event) { request("PUT", "/api/events/${e.id}/series", json.encodeToString(e)) }
    suspend fun deleteSeries(id: String) { request("DELETE", "/api/events/$id/series") }
}

/** Verständliche Fehlermeldung für die Anzeige. */
fun Throwable.userMessage(): String = when (this) {
    is ApiException -> when (code) {
        401 -> message ?: "Zugang abgelehnt"
        429 -> "Zu viele falsche Versuche. Bitte 15 Minuten warten."
        404 -> message ?: "Nicht gefunden"
        else -> message ?: "Serverfehler ($code)"
    }
    is UnknownHostException -> "Server nicht gefunden – Adresse prüfen"
    is ConnectException -> "Server nicht erreichbar"
    is SocketTimeoutException -> "Server antwortet nicht"
    is SSLException -> "HTTPS-Fehler: ${message ?: "Zertifikat prüfen"}"
    is IllegalArgumentException -> "Ungültige Server-Adresse"
    else -> message ?: this::class.java.simpleName
}
