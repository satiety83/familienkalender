package io.github.satiety83.familienkalender.data

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Base64
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Anmeldung mit dem Microsoft-Konto im Browser. Das Kennwort sieht nur Microsoft. Danach kommt der Browser
 * mit `familienkalender://angemeldet?code=…` zurück; der Einmal-Code gilt nur zusammen mit dem Geheimnis,
 * das diese App beim Start erzeugt hat.
 */
object MicrosoftLogin {
    private const val FLAGS = Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP

    fun open(context: Context, store: SettingsStore, server: String) {
        val verifier = Base64.encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) }, FLAGS)
        val challenge = Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()), FLAGS)
        store.loginVerifier = verifier
        store.loginServer = server
        val uri = Uri.parse("$server/auth/start").buildUpon()
            .appendQueryParameter("server", server)
            .appendQueryParameter("challenge", challenge)
            .appendQueryParameter("device", Build.MODEL)
            .build()
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            throw IOException("Auf diesem Gerät ist kein Browser installiert")
        }
    }

    /** Einmal-Code, wenn der Aufruf von der Anmeldung kommt; sonst null. */
    fun codeFrom(uri: Uri?): String? =
        uri?.takeIf { it.scheme == "familienkalender" && it.host == "angemeldet" }?.getQueryParameter("code")
}
