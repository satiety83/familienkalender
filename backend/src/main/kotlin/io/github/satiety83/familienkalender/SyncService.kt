package io.github.satiety83.familienkalender

import io.github.satiety83.familienkalender.SyncStates.PENDING_CREATE
import io.github.satiety83.familienkalender.SyncStates.PENDING_DELETE
import io.github.satiety83.familienkalender.SyncStates.PENDING_UPDATE
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Gleicht die Termine jeder Person mit ihrem Outlook-Standardkalender ab:
 * 1. lokale Änderungen hochladen, 2. Änderungen aus Outlook per Delta-Abfrage holen.
 */
class SyncService(
    private val repo: Repo,
    private val graph: GraphClient?,
    private val cfg: Config,
) {
    private val log = LoggerFactory.getLogger(SyncService::class.java)
    private val trigger = Channel<Unit>(Channel.CONFLATED)
    private val mutex = Mutex()

    /** Wie oft ein vollständiger Abgleich das Zeitfenster neu aufbaut. */
    private val fullSyncEvery = Duration.ofHours(12)

    /** Abgleich angefordert, aber noch nicht begonnen. */
    @Volatile
    var requested = false
        private set

    /** Personen, die im laufenden Durchgang noch abgeglichen werden (inkl. der aktuellen). */
    private val queue = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun isSyncing(personId: String) = personId in queue

    /** Läuft gerade ein Abgleich oder ist einer angefordert? */
    val busy: Boolean get() = graph != null && (requested || queue.isNotEmpty())

    fun requestSync() {
        requested = true
        trigger.trySend(Unit)
    }

    fun start(scope: CoroutineScope) {
        if (graph == null) {
            log.info("Microsoft 365 ist nicht eingerichtet: Termine bleiben nur in der App.")
            return
        }
        scope.launch {
            delay(3000)
            while (isActive) {
                try {
                    syncAll()
                } catch (e: Exception) {
                    log.error("Abgleich fehlgeschlagen", e)
                }
                withTimeoutOrNull(cfg.syncIntervalSeconds * 1000) { trigger.receive() }
                // Kurz warten, damit mehrere schnelle Änderungen in einem Durchgang landen.
                delay(1500)
            }
        }
    }

    suspend fun syncAll() {
        val g = graph ?: return
        mutex.withLock {
            requested = false
            val persons = repo.listPersons().filter { it.email != null }
            queue.addAll(persons.map { it.id.toString() })
            for (p in persons) {
                val user = p.email ?: continue
                try {
                    push(g, p, user)
                    pull(g, p, user)
                    repo.setSyncResult(p.id, null)
                } catch (e: Exception) {
                    log.warn("Abgleich für {} fehlgeschlagen: {}", p.name, e.message)
                    repo.setSyncResult(p.id, e.message ?: e::class.simpleName)
                } finally {
                    queue.remove(p.id.toString())
                }
            }
        }
    }

    // ---------- hochladen ----------

    private suspend fun push(g: GraphClient, p: PersonRow, user: String) {
        for (e in repo.pendingEvents(p.id)) {
            when (e.syncState) {
                PENDING_CREATE -> {
                    val (id, changeKey) = g.createEvent(user, toGraph(e, includeBody = true))
                    repo.markSynced(e.id, id, changeKey, e.rev)
                }
                PENDING_UPDATE -> {
                    val gid = e.graphId
                    if (gid == null) {
                        val (id, changeKey) = g.createEvent(user, toGraph(e, includeBody = true))
                        repo.markSynced(e.id, id, changeKey, e.rev)
                    } else {
                        val res = g.updateEvent(user, gid, toGraph(e, includeBody = e.bodyDirty))
                        if (res.found) repo.markSynced(e.id, gid, res.changeKey, e.rev)
                        else repo.hardDelete(e.id) // in Outlook inzwischen gelöscht
                    }
                }
                PENDING_DELETE -> {
                    e.graphId?.let { g.deleteEvent(user, it) }
                    repo.hardDelete(e.id)
                }
            }
        }
    }

    private val localFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")

    private fun toGraph(e: EventRow, includeBody: Boolean): JsonObject = buildJsonObject {
        put("subject", e.title)
        putJsonObject("location") { put("displayName", e.location ?: "") }
        put("isAllDay", e.allDay)
        if (includeBody) {
            putJsonObject("body") {
                put("contentType", "text")
                put("content", e.notes ?: "")
            }
        }
        if (e.allDay) {
            // Ganztägig: Mitternacht in der Familien-Zeitzone
            putJsonObject("start") {
                put("dateTime", e.start.atZone(cfg.familyZone).toLocalDate().atStartOfDay().format(localFmt))
                put("timeZone", cfg.graphTimeZone)
            }
            putJsonObject("end") {
                put("dateTime", e.end.atZone(cfg.familyZone).toLocalDate().atStartOfDay().format(localFmt))
                put("timeZone", cfg.graphTimeZone)
            }
        } else {
            putJsonObject("start") {
                put("dateTime", LocalDateTime.ofInstant(e.start, ZoneOffset.UTC).format(localFmt))
                put("timeZone", "UTC")
            }
            putJsonObject("end") {
                put("dateTime", LocalDateTime.ofInstant(e.end, ZoneOffset.UTC).format(localFmt))
                put("timeZone", "UTC")
            }
        }
    }

    // ---------- herunterladen ----------

    private suspend fun pull(g: GraphClient, p: PersonRow, user: String) {
        val state = repo.getSyncState(p.id)
        val now = Instant.now()
        val deltaLink = state?.deltaLink
        val fullSyncAt = state?.fullSyncAt
        val needFull = deltaLink == null || fullSyncAt == null ||
            Duration.between(fullSyncAt, now) > fullSyncEvery

        if (!needFull && deltaLink != null) {
            try {
                val next = g.followDelta(deltaLink) { items -> items.forEach { apply(p, it, null) } }
                repo.saveDelta(p.id, next, fullSyncAt)
                return
            } catch (e: GraphException) {
                // 410: Delta-Token abgelaufen, dann neu aufbauen
                if (e.status != 410 && e.status != 400) throw e
                log.info("Delta-Token für {} ungültig, baue neu auf", p.name)
            }
        }

        val today = LocalDate.now(cfg.familyZone)
        val from = today.minusDays(cfg.pastDays).atStartOfDay(cfg.familyZone).toInstant()
        val to = today.plusDays(cfg.futureDays).atStartOfDay(cfg.familyZone).toInstant()
        val seen = mutableSetOf<String>()
        val next = g.calendarViewDelta(user, from, to) { items -> items.forEach { apply(p, it, seen) } }
        // Was lokal als abgeglichen gilt, aber nicht mehr in Outlook steht, wurde dort gelöscht.
        val missing = repo.syncedGraphIds(p.id) - seen
        repo.deleteSyncedByGraphIds(p.id, missing)
        repo.saveDelta(p.id, next, now)
        log.info("Vollständiger Abgleich für {}: {} Termine", p.name, seen.size)
    }

    private suspend fun apply(p: PersonRow, item: JsonObject, seen: MutableSet<String>?) {
        val id = item.str("id") ?: return
        val removed = item.containsKey("@removed")
        val cancelled = item["isCancelled"]?.jsonPrimitive?.booleanOrNull == true
        if (removed || cancelled) {
            repo.deleteSyncedByGraphIds(p.id, listOf(id))
            return
        }
        val ev = parseGraphEvent(item) ?: return
        seen?.add(id)
        repo.upsertFromGraph(p.id, ev)
    }

    internal fun parseGraphEvent(o: JsonObject): GraphEvent? {
        val id = o.str("id") ?: return null
        val startObj = o["start"] as? JsonObject ?: return null
        val endObj = o["end"] as? JsonObject ?: return null
        val allDay = o["isAllDay"]?.jsonPrimitive?.booleanOrNull ?: false
        var start = parseDateTime(startObj) ?: return null
        var end = parseDateTime(endObj) ?: start
        if (allDay) {
            start = roundToDay(start)
            end = roundToDay(end)
        }
        if (end.isBefore(start)) end = start
        val type = o.str("type")
        return GraphEvent(
            id = id,
            changeKey = o.str("changeKey"),
            title = o.str("subject")?.takeIf { it.isNotBlank() } ?: "(ohne Titel)",
            location = (o["location"] as? JsonObject)?.str("displayName")?.takeIf { it.isNotBlank() },
            notes = notesFrom(o),
            start = start,
            end = end,
            allDay = allDay,
            recurring = type == "occurrence" || type == "exception",
        )
    }

    private fun parseDateTime(o: JsonObject): Instant? {
        val dt = o.str("dateTime") ?: return null
        val tz = o.str("timeZone")
        val zone: ZoneId = when {
            tz == null || tz.equals("UTC", true) || tz.contains("Utc", true) -> ZoneOffset.UTC
            else -> runCatching { ZoneId.of(tz) }.getOrElse { cfg.familyZone }
        }
        return runCatching { LocalDateTime.parse(dt).atZone(zone).toInstant() }.getOrNull()
    }

    /** Ganztägige Termine auf Mitternacht in der Familien-Zeitzone runden. */
    private fun roundToDay(i: Instant): Instant =
        i.atZone(cfg.familyZone).plusHours(12).toLocalDate().atStartOfDay(cfg.familyZone).toInstant()

    private fun notesFrom(o: JsonObject): String? {
        val body = o["body"] as? JsonObject
        val text = when (body?.str("contentType")?.lowercase()) {
            "text" -> body.str("content")
            "html" -> body.str("content")?.let(::htmlToText)
            else -> o.str("bodyPreview")
        }
        return text?.trim()?.take(4000)?.takeIf { it.isNotEmpty() }
    }

    private fun htmlToText(html: String): String = html
        .replace(Regex("(?is)<(head|style|script)[^>]*>.*?</\\1>"), "")
        .replace(Regex("(?i)<br\\s*/?>"), "\n")
        .replace(Regex("(?i)</(p|div|li|tr|h[1-6])>"), "\n")
        .replace(Regex("<[^>]+>"), "")
        .replace("&nbsp;", " ")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&amp;", "&")
        .replace(Regex("[ \\t]+\\n"), "\n")
        .replace(Regex("\\n{3,}"), "\n\n")
        .trim()
}
