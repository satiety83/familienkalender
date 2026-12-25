package io.github.satiety83.familienkalender

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.AuthenticationContext
import io.ktor.server.auth.AuthenticationFailedCause
import io.ktor.server.auth.AuthenticationProvider
import io.ktor.server.response.respond

/** Wer fragt: ein angemeldetes Gerät (mit Person) oder ein Gerät mit dem Familien-Code (ohne). */
data class Caller(val device: DeviceRow?)

/**
 * Prüft den Zugang zur API: Geräteschlüssel aus der Microsoft-Anmeldung oder Familien-Code.
 * Eigene Prüfung statt bearer(): Ktors Parser lehnt Codes mit Leerzeichen, Komma usw. ab.
 */
class FamilyAuth(private val cfg: io.github.satiety83.familienkalender.Config, private val repo: Repo, private val guard: LoginGuard) :
    AuthenticationProvider(object : Config(NAME) {}) {

    companion object {
        const val NAME = "family"
    }

    override suspend fun onAuthenticate(context: AuthenticationContext) {
        val call = context.call
        val given = call.request.headers[HttpHeaders.Authorization]
            ?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }?.substring(7)
        if (given != null && given.startsWith(DEVICE_TOKEN_PREFIX)) {
            // Zählt nicht als Fehlversuch: ein abgemeldetes Gerät soll nicht das ganze Haus aussperren.
            val device = repo.deviceByToken(hashToken(given))
            if (device != null) context.principal(Caller(device)) else context.deny("Dieses Gerät ist nicht mehr angemeldet")
            return
        }
        val client = guard.clientOf(call)
        if (given != null && familyCodeMatches(given, cfg.familyToken)) {
            guard.success(client)
            context.principal(Caller(null))
        } else {
            if (given != null) guard.failure(client)
            context.deny("Familien-Code fehlt oder ist falsch")
        }
    }

    private fun AuthenticationContext.deny(message: String) =
        challenge(NAME, AuthenticationFailedCause.InvalidCredentials) { challenge, c ->
            c.respond(HttpStatusCode.Unauthorized, ErrorDto(message))
            challenge.complete()
        }
}
