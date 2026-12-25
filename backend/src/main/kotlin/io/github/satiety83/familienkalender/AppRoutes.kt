package io.github.satiety83.familienkalender

import io.ktor.http.ContentDisposition
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondFile
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

/**
 * Öffentliche Seiten für die App (ohne Zugangsschlüssel, die APK enthält keine Geheimnisse):
 * - `/app/`              Download-Seite für die Erstinstallation im Browser
 * - `/app/version.json`  aktuelle Version, fragt die App für Updates ab
 * - `/app/familienkalender.apk`
 */
fun Route.appRoutes(app: AppReleases) {
    get("/app") { call.respondRedirect("/app/") }

    get("/app/") {
        app.checkNowBounded()
        val v = app.current
        val body = if (v == null) {
            "<p>Noch keine App-Version verfügbar. Der Server holt sie automatisch, sobald eine veröffentlicht ist.</p>"
        } else {
            val mb = "%.1f".format(v.size / 1024.0 / 1024.0)
            val notes = v.notes?.takeIf { it.isNotBlank() }?.let { "<h2>Neu</h2><pre>${it.escapeHtml()}</pre>" } ?: ""
            """
            <p>Version <b>${v.versionName.escapeHtml()}</b> ($mb MB)</p>
            <p><a class="btn" href="${AppReleases.APK_PATH}">App herunterladen</a></p>
            <ol>
              <li>Auf „App herunterladen“ tippen.</li>
              <li>Die Datei öffnen und „Installieren“ wählen. Beim ersten Mal fragt Android, ob der Browser
                  Apps installieren darf: erlauben.</li>
              <li>In der App Server-Adresse und Zugangsschlüssel eingeben.</li>
            </ol>
            <p>Spätere Updates meldet die App selbst.</p>
            $notes
            """.trimIndent()
        }
        call.respondText(
            """
            <!DOCTYPE html>
            <html lang="de"><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <meta name="robots" content="noindex">
            <title>Familienkalender – App</title>
            <style>
              body{font-family:system-ui,sans-serif;max-width:36rem;margin:2rem auto;padding:0 1rem;line-height:1.5;color:#1b1b1f}
              .btn{display:inline-block;background:#3355a5;color:#fff;padding:.8rem 1.4rem;border-radius:2rem;text-decoration:none;font-weight:600}
              pre{white-space:pre-wrap;background:#f1f0f4;padding:.8rem;border-radius:.5rem}
            </style></head>
            <body><h1>Familienkalender</h1>
            $body
            </body></html>
            """.trimIndent(),
            ContentType.Text.Html,
        )
    }

    get("/app/version.json") {
        call.response.header(HttpHeaders.CacheControl, "no-cache")
        app.checkNowBounded()
        val v = app.current ?: return@get call.respond(HttpStatusCode.NotFound, ErrorDto("Noch keine App-Version verfügbar"))
        call.respond(v)
    }

    get(AppReleases.APK_PATH) {
        val file = app.apkFile.toFile()
        if (app.current == null || !file.isFile) return@get call.respond(HttpStatusCode.NotFound, ErrorDto("Noch keine App-Version verfügbar"))
        // no-transform: Reverse-Proxys/WAFs dürfen die APK nicht unterwegs komprimieren oder umschreiben.
        // Sonst kommt sie ohne Längenangabe an, und abgebrochene oder veränderte Downloads fallen erst bei der Prüfsumme auf.
        call.response.header(HttpHeaders.CacheControl, "no-cache, no-transform")
        call.response.header(
            HttpHeaders.ContentDisposition,
            ContentDisposition.Attachment.withParameter(ContentDisposition.Parameters.FileName, "familienkalender-${app.current!!.versionName}.apk").toString(),
        )
        call.respondFile(file)
    }
}

internal fun String.escapeHtml() = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
