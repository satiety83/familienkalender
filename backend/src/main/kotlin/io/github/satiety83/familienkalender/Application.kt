package io.github.satiety83.familienkalender

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.receive
import io.ktor.server.request.uri
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import org.slf4j.event.Level
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeParseException
import java.util.UUID

const val VERSION = "0.8.0"

private val log = LoggerFactory.getLogger("Familienkalender")

fun main() {
    val cfg = Config.fromEnv()
    val db = Db(cfg)
    runBlocking { db.migrate() }
    val repo = Repo(db)
    val graph = if (cfg.graphConfigured) GraphClient(cfg) else null
    val sync = SyncService(repo, graph, cfg)
    val series = SeriesService(repo, SeriesRepo(db, cfg.familyZone), graph, sync, cfg)
    val app = AppReleases(cfg.appDir, cfg.appReleaseRepo, Duration.ofMinutes(cfg.appReleaseCheckMinutes))

    log.info("Familienkalender {} startet auf Port {} (Microsoft 365: {})", VERSION, cfg.port, if (graph != null) "an" else "aus")
    embeddedServer(Netty, port = cfg.port, host = "0.0.0.0") {
        module(cfg, repo, sync, series, BirthdayRepo(db), app)
    }.start(wait = true)
}

fun Application.module(cfg: Config, repo: Repo, sync: SyncService, series: SeriesService, birthdays: BirthdayRepo, app: AppReleases) {
    install(ContentNegotiation) {
        json(Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = false
        })
    }
    install(CallLogging) {
        level = Level.INFO
        filter { (it.request.uri.startsWith("/api") && !it.request.uri.startsWith("/api/revision")) || it.request.uri.startsWith("/app/familienkalender.apk") }
    }
    install(StatusPages) {
        exception<BadRequest> { call, e -> call.respond(HttpStatusCode.BadRequest, ErrorDto(e.message ?: "Ungültige Anfrage")) }
        exception<NotFound> { call, e -> call.respond(HttpStatusCode.NotFound, ErrorDto(e.message ?: "Nicht gefunden")) }
        exception<io.ktor.server.plugins.BadRequestException> { call, e ->
            call.respond(HttpStatusCode.BadRequest, ErrorDto("Ungültige Anfrage: ${e.cause?.message ?: e.message}"))
        }
        exception<GraphException> { call, e ->
            log.warn("Outlook hat abgelehnt: {}", e.message)
            call.respond(HttpStatusCode.BadGateway, ErrorDto("Outlook hat das nicht angenommen: ${e.message}"))
        }
        exception<Throwable> { call, e ->
            log.error("Fehler bei {}", call.request.uri, e)
            call.respond(HttpStatusCode.InternalServerError, ErrorDto("Interner Fehler: ${e.message}"))
        }
    }
    val guard = LoginGuard()
    install(Authentication) { register(FamilyAuth(cfg, repo, guard)) }
    // Gesperrte Adressen bekommen 429, bevor der Code überhaupt geprüft wird.
    intercept(ApplicationCallPipeline.Plugins) {
        if (!call.request.uri.startsWith("/api/") || call.request.uri.startsWith("/api/health")) return@intercept
        val wait = guard.blockedSeconds(guard.clientOf(call))
        if (wait > 0) {
            call.response.header(HttpHeaders.RetryAfter, wait.toString())
            call.respond(HttpStatusCode.TooManyRequests, ErrorDto("Zu viele falsche Familien-Codes. Bitte ${(wait + 59) / 60} Minuten warten."))
            finish()
        }
    }

    sync.start(this)
    series.start(this)
    app.start(this)

    routing {
        get("/api/health") { call.respond(mapOf("ok" to "true")) }
        appRoutes(app)
        authRoutes(MicrosoftLogin(cfg, repo))

        authenticate("family") {
            route("/api") {
                get("/status") {
                    val persons = repo.syncStatus().map { it.copy(syncing = sync.isSyncing(it.personId) || (sync.busy && sync.requested && it.email != null)) }
                    call.respond(StatusDto(VERSION, cfg.graphConfigured, repo.revision(), persons, syncBusy = sync.busy))
                }
                get("/revision") { call.respond(RevisionDto(repo.revision())) }
                post("/sync") {
                    sync.requestSync()
                    call.respond(HttpStatusCode.Accepted, mapOf("ok" to "true"))
                }

                // ----- Angemeldete Geräte -----
                get("/devices") {
                    val own = call.principal<Caller>()?.device?.id
                    call.respond(repo.listDevices().map { it.toDto(current = it.id == own) })
                }
                delete("/devices/{id}") {
                    repo.deleteDevice(call.uuidParam())
                    call.respond(HttpStatusCode.NoContent)
                }

                // ----- Personen -----
                get("/persons") { call.respond(repo.listPersons().map { it.toDto() }) }
                post("/persons") {
                    val p = call.receive<PersonDto>().validated()
                    val created = repo.createPerson(p)
                    sync.requestSync()
                    call.respond(HttpStatusCode.Created, created.toDto())
                }
                put("/persons/{id}") {
                    val p = call.receive<PersonDto>().validated()
                    val updated = repo.updatePerson(call.uuidParam(), p)
                    sync.requestSync()
                    call.respond(updated.toDto())
                }
                delete("/persons/{id}") {
                    repo.deletePerson(call.uuidParam())
                    call.respond(HttpStatusCode.NoContent)
                }

                // ----- Geburtstage -----
                get("/birthdays") { call.respond(birthdays.list()) }
                post("/birthdays") {
                    val b = call.receive<BirthdayDto>().validated(LocalDate.now(cfg.familyZone))
                    call.respond(HttpStatusCode.Created, birthdays.create(b))
                }
                put("/birthdays/{id}") {
                    val b = call.receive<BirthdayDto>().validated(LocalDate.now(cfg.familyZone))
                    call.respond(birthdays.update(call.uuidParam(), b))
                }
                delete("/birthdays/{id}") {
                    birthdays.delete(call.uuidParam())
                    call.respond(HttpStatusCode.NoContent)
                }

                // ----- Termine -----
                get("/events") {
                    val from = call.request.queryParameters["from"]?.toInstantParam("from")
                        ?: Instant.now().minus(Duration.ofDays(7))
                    val to = call.request.queryParameters["to"]?.toInstantParam("to")
                        ?: from.plus(Duration.ofDays(42))
                    if (Duration.between(from, to) > Duration.ofDays(400)) throw BadRequest("Zeitraum zu groß (max. 400 Tage)")
                    call.respond(repo.listEvents(from, to).map { it.toDto() })
                }
                get("/events/search") {
                    val words = call.request.queryParameters["q"].orEmpty().trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                    if (words.isEmpty() || words.sumOf { it.length } > 100) throw BadRequest("Suchbegriff fehlt oder ist zu lang")
                    call.respond(repo.searchEvents(words, Instant.now()))
                }
                post("/events") {
                    val dto = call.receive<EventDto>()
                    val persons = dto.persons(repo)
                    val info = dto.infoSet().orEmpty()
                    if (dto.recurrence != null) {
                        series.create(persons, info, dto.toSeries(cfg))
                        call.respond(HttpStatusCode.Created, dto)
                    } else {
                        val created = repo.createEvent(persons, info, dto.toInput(cfg))
                        sync.requestSync()
                        call.respond(HttpStatusCode.Created, created.toDto())
                    }
                }
                put("/events/{id}") {
                    val dto = call.receive<EventDto>()
                    val id = call.uuidParam()
                    val persons = dto.persons(repo)
                    if (dto.recurrence != null) {
                        // Aus dem einzelnen Termin wird eine Serie.
                        val old = repo.getEvent(id) ?: throw NotFound("Termin nicht gefunden")
                        if (old.recurring) throw BadRequest("Der Termin gehört schon zu einer Serie")
                        series.create(persons, dto.infoSet() ?: repo.infoPersons(id), dto.toSeries(cfg))
                        repo.deleteEvent(id)
                        sync.requestSync()
                        call.respond(dto)
                    } else {
                        val updated = repo.updateEvent(id, persons, dto.infoSet(), dto.toInput(cfg))
                        sync.requestSync()
                        call.respond(updated.toDto())
                    }
                }
                // Ganze Serie, erreichbar über jeden ihrer Termine
                get("/events/{id}/series") { call.respond(series.load(call.uuidParam())) }
                put("/events/{id}/series") {
                    val dto = call.receive<EventDto>()
                    series.update(call.uuidParam(), dto.persons(repo), dto.infoSet(), dto.toSeries(cfg))
                    call.respond(HttpStatusCode.NoContent)
                }
                delete("/events/{id}/series") {
                    series.delete(call.uuidParam())
                    call.respond(HttpStatusCode.NoContent)
                }
                delete("/events/{id}") {
                    repo.deleteEvent(call.uuidParam())
                    sync.requestSync()
                    call.respond(HttpStatusCode.NoContent)
                }
            }
        }
    }
}

// ---------- Prüfungen ----------

private val colorRegex = Regex("^#[0-9A-Fa-f]{6}$")

private fun PersonDto.validated(): PersonDto {
    val n = name.trim()
    if (n.isEmpty() || n.length > 60) throw BadRequest("Name fehlt oder ist zu lang")
    if (!colorRegex.matches(color)) throw BadRequest("Farbe muss im Format #RRGGBB sein")
    val mail = email?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
    if (mail != null && !Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$").matches(mail)) throw BadRequest("E-Mail-Adresse ist ungültig")
    return copy(name = n, color = color.uppercase(), email = mail)
}

private fun EventDto.toInput(cfg: Config): EventInput {
    val t = title.trim()
    if (t.isEmpty()) throw BadRequest("Titel fehlt")
    if (t.length > 255) throw BadRequest("Titel ist zu lang")
    var s = start.toInstantParam("start")
    var e = end.toInstantParam("end")
    if (e.isBefore(s)) throw BadRequest("Ende liegt vor dem Beginn")
    if (allDay) {
        val zone = cfg.familyZone
        val startDate = s.atZone(zone).toLocalDate()
        val endZ = e.atZone(zone)
        var endDate = if (endZ.toLocalTime() == LocalTime.MIDNIGHT) endZ.toLocalDate() else endZ.toLocalDate().plusDays(1)
        if (!endDate.isAfter(startDate)) endDate = startDate.plusDays(1)
        s = startDate.atStartOfDay(zone).toInstant()
        e = endDate.atStartOfDay(zone).toInstant()
    }
    return EventInput(
        title = t,
        location = location?.trim()?.takeIf { it.isNotEmpty() },
        notes = notes?.trim()?.takeIf { it.isNotEmpty() },
        start = s,
        end = e,
        allDay = allDay,
    )
}

private fun EventDto.toSeries(cfg: Config): SeriesContent {
    val i = toInput(cfg)
    val start = i.start.atZone(cfg.familyZone).toLocalDateTime()
    return SeriesContent(
        i.title, i.location, i.notes, start, i.end.atZone(cfg.familyZone).toLocalDateTime(), i.allDay,
        recurrence?.toRule(start.toLocalDate()),
    )
}

private fun String.toUuid(): UUID = runCatching { UUID.fromString(this) }.getOrElse { throw BadRequest("Ungültige ID") }

private fun ApplicationCall.uuidParam(): UUID = (parameters["id"] ?: throw BadRequest("ID fehlt")).toUuid()

private fun String.toInstantParam(name: String): Instant = try {
    Instant.parse(this)
} catch (_: DateTimeParseException) {
    throw BadRequest("$name ist kein gültiger Zeitpunkt (ISO-8601 erwartet)")
}

/**
 * Vergleicht den gesendeten Code mit FAMILY_TOKEN. Die App sendet ihn URL-kodiert (damit Umlaute und
 * Sonderzeichen im HTTP-Header gehen); ältere App-Versionen senden ihn unverändert.
 */
internal fun familyCodeMatches(given: String, expected: String): Boolean {
    val exp = expected.toByteArray(Charsets.UTF_8)
    if (MessageDigest.isEqual(given.trim().toByteArray(Charsets.UTF_8), exp)) return true
    val decoded = runCatching { java.net.URLDecoder.decode(given.trim(), Charsets.UTF_8) }.getOrNull() ?: return false
    return MessageDigest.isEqual(decoded.toByteArray(Charsets.UTF_8), exp)
}

/** Wer den Termin nur zur Info bekommt; null = nicht angegeben (ältere App), dann bleibt es wie bisher. */
private fun EventDto.infoSet(): Set<UUID>? = infoIds?.map { it.toUuid() }?.toSet()

/** Alle Personen des Termins (personIds, sonst personId), geprüft und ohne Doppelte. */
private suspend fun EventDto.persons(repo: Repo): List<PersonRow> {
    val ids = personIds.ifEmpty { listOf(personId) }.map { it.toUuid() }.distinct()
    if (ids.isEmpty()) throw BadRequest("Für wen ist der Termin?")
    return ids.map { repo.getPerson(it) ?: throw BadRequest("Person nicht gefunden") }
}
