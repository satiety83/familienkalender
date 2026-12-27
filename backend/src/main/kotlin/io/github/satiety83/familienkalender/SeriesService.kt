package io.github.satiety83.familienkalender

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.time.LocalDate
import java.util.UUID

/**
 * Terminserien. Bei Personen mit Outlook legt der Server eine echte Outlook-Serie an und zeigt deren Termine;
 * bei Personen ohne Konto rechnet er die Termine selbst aus. Gilt eine Serie für mehrere Personen, hat jede ihre
 * eigene Kopie; ändern und löschen wirkt auf alle.
 */
class SeriesService(
    private val repo: Repo,
    private val series: SeriesRepo,
    private val graph: GraphClient?,
    private val sync: SyncService,
    private val cfg: Config,
) {
    private val log = LoggerFactory.getLogger(SeriesService::class.java)

    /** Serie einer Person: gespeichert ([row]) und/oder nur aus Outlook bekannt ([masterId]). */
    private class Member(val person: PersonRow, val row: SeriesRow?, val masterId: String?)

    init {
        sync.beforePush = ::uploadLocal
    }

    private fun today() = LocalDate.now(cfg.familyZone)
    private fun horizon() = today().plusDays(cfg.futureDays)
    private fun earliest() = today().minusDays(400)

    /** Hält die selbst ausgerechneten Serien immer gut ein Jahr im Voraus gefüllt. */
    fun start(scope: CoroutineScope) {
        scope.launch {
            while (isActive) {
                try {
                    val n = series.local().sumOf { series.expand(it.id, earliest(), horizon()) }
                    if (n > 0) log.info("{} Serientermine ergänzt", n)
                } catch (e: Exception) {
                    log.error("Serien konnten nicht fortgeschrieben werden", e)
                }
                delay(6 * 60 * 60 * 1000L)
            }
        }
    }

    // ---------- Aktionen ----------

    suspend fun create(persons: List<PersonRow>, info: Set<UUID>, input: SeriesContent) {
        val s = input.normalized()
        val group = UUID.randomUUID()
        val labels = infoLabels(persons, info)
        val done = mutableListOf<Member>()
        try {
            // Outlook zuerst: Lehnt es ab, ist noch nichts gespeichert.
            for (p in persons.sortedBy { it.email == null }) done += add(p, group, s, labels[p.id])
        } catch (e: Exception) {
            done.forEach { m -> runCatching { remove(m) }.onFailure { log.warn("Angefangene Serie nicht entfernt: {}", it.message) } }
            throw e
        }
        sync.requestSync()
    }

    /** Die Serie, zu der der Termin gehört, mit dem ersten Termin als Beginn. */
    suspend fun load(eventId: UUID): EventDto {
        val (ev, members) = resolve(eventId)
        val c = current(members.first { it.person.id == ev.personId })
        return EventDto(
            id = ev.id.toString(),
            personId = ev.personId.toString(),
            personIds = members.map { it.person.id.toString() },
            infoIds = members.filter { it.row?.infoFrom != null }.map { it.person.id.toString() },
            title = c.title,
            start = c.start.atZone(cfg.familyZone).toInstant().toString(),
            end = c.end.atZone(cfg.familyZone).toInstant().toString(),
            allDay = c.allDay,
            location = c.location,
            notes = c.notes,
            recurring = true,
            recurrence = c.rule?.toDto(),
            recurrenceFixed = c.rule == null,
        )
    }

    /** [info] = null: wer nur informiert wird, bleibt gleich. */
    suspend fun update(eventId: UUID, persons: List<PersonRow>, info: Set<UUID>?, input: SeriesContent) {
        val (ev, members) = resolve(eventId)
        val old = current(members.first { it.person.id == ev.personId })
        if (input.rule == null) {
            if (old.rule != null) throw BadRequest("Wiederholung fehlt")
            if (input.start.toLocalDate() != old.start.toLocalDate() || persons.any { p -> members.none { it.person.id == p.id } }) {
                throw BadRequest("Diese Wiederholung kennt nur Outlook. Tag und Personen bitte dort ändern.")
            }
        }
        val s = input.normalized()
        val group = members.firstNotNullOfOrNull { it.row?.groupId } ?: UUID.randomUUID()
        val target = persons.map { it.id }.toSet()
        val labels = infoLabels(persons, info ?: members.filter { it.row?.infoFrom != null }.map { it.person.id }.toSet())
        for (m in members.filter { it.person.id in target }) {
            // Eine Serie aus Outlook gehört ab jetzt zu einer gemeinsamen Serie.
            val row = m.row ?: if (persons.size > 1) series.insert(m.person.id, group, m.masterId, s, labels[m.person.id]) else null
            change(Member(m.person, row, m.masterId), group, s, labels[m.person.id])
        }
        for (p in persons.filter { p -> members.none { it.person.id == p.id } }) add(p, group, s, labels[p.id])
        for (m in members.filter { it.person.id !in target }) remove(m)
        sync.requestSync()
    }

    suspend fun delete(eventId: UUID) {
        resolve(eventId).second.forEach { remove(it) }
        sync.requestSync()
    }

    // ---------- je Person ----------

    private suspend fun resolve(eventId: UUID): Pair<EventRow, List<Member>> {
        val ev = repo.getEvent(eventId) ?: throw NotFound("Termin nicht gefunden")
        val row = when {
            ev.seriesId != null -> series.byId(ev.seriesId)
            ev.masterId != null -> series.byGraphId(ev.personId, ev.masterId)
            ev.recurring -> throw BadRequest("Die Serie wird gerade noch aus Outlook gelesen. Bitte in ein paar Minuten nochmal versuchen.")
            else -> throw BadRequest("Der Termin gehört zu keiner Serie")
        }
        val people = repo.listPersons()
        val members = if (row != null) {
            series.group(row.groupId)
                .mapNotNull { r -> people.firstOrNull { it.id == r.personId }?.let { Member(it, r, r.graphId) } }
                // Hat jemand seine Kopie in Outlook gelöscht, gehört diese Person nicht mehr dazu.
                .filter { m -> (m.masterId == null || fromOutlook(m) != null).also { if (!it) series.delete(m.row!!.id) } }
        } else {
            listOf(Member(people.first { it.id == ev.personId }, null, ev.masterId))
        }
        if (members.none { it.person.id == ev.personId }) throw NotFound("Serie nicht gefunden")
        return ev to members.sortedBy { m -> people.indexOfFirst { it.id == m.person.id } }
    }

    private suspend fun current(m: Member): SeriesContent =
        if (m.masterId == null) m.row!!.content
        else fromOutlook(m)?.let { it.copy(title = appTitle(it.title, m.row?.infoFrom)) } ?: throw NotFound("Die Serie gibt es in Outlook nicht mehr")

    /** Die Serie, wie sie in Outlook steht (bei Kopien zur Info mit dem Namen im Titel). */
    private suspend fun fromOutlook(m: Member): SeriesContent? {
        val master = outlook().getEvent(m.person.email ?: return null, m.masterId!!) ?: return null
        return sync.parseGraphEvent(master)?.toSeriesContent(master, cfg.familyZone)
    }

    private fun outlook() = graph ?: throw BadRequest("Microsoft 365 ist auf dem Server nicht eingerichtet")

    private suspend fun add(p: PersonRow, group: UUID, s: SeriesContent, infoFrom: String?): Member {
        val user = p.email
        if (user == null || graph == null) {
            val row = series.insert(p.id, group, null, s, infoFrom)
            series.expand(row.id, earliest(), horizon())
            return Member(p, row, null)
        }
        val (id, _) = graph.createEvent(user, s.forOutlook(infoFrom).toGraph(cfg.graphTimeZone))
        val row = series.insert(p.id, group, id, s, infoFrom)
        showNow(p, id)
        return Member(p, row, id)
    }

    private suspend fun change(m: Member, group: UUID, s: SeriesContent, infoFrom: String?) {
        if (m.masterId == null) {
            series.updateLocal(m.row!!.id, s, infoFrom, earliest(), horizon())
            return
        }
        val old = fromOutlook(m)
        if (old == null) {
            // In Outlook inzwischen gelöscht, die Person soll die Serie aber haben.
            if (s.rule == null) throw NotFound("Die Serie gibt es in Outlook nicht mehr")
            remove(m)
            add(m.person, group, s, infoFrom)
            return
        }
        val body = s.forOutlook(infoFrom).toGraph(cfg.graphTimeZone, old)
        if (body.isNotEmpty() && !outlook().updateEvent(m.person.email!!, m.masterId, body).found) {
            throw NotFound("Die Serie gibt es in Outlook nicht mehr")
        }
        m.row?.let { series.storeContent(it.id, s, infoFrom) }
        showNow(m.person, m.masterId)
    }

    private suspend fun remove(m: Member) {
        if (m.masterId != null) {
            outlook().deleteEvent(m.person.email!!, m.masterId)
            series.deleteOccurrences(m.person.id, m.masterId)
        }
        m.row?.let { series.delete(it.id) }
    }

    /** Holt die Termine der Outlook-Serie sofort, damit niemand auf den nächsten Abgleich warten muss. */
    private suspend fun showNow(p: PersonRow, masterId: String) {
        try {
            val ids = sync.readSeries(p, masterId)
            series.keepOnly(p.id, masterId, ids)
        } catch (e: Exception) {
            log.warn("Serie von {} erscheint erst nach dem nächsten Abgleich: {}", p.name, e.message)
        }
    }

    /** Person hat jetzt ein Microsoft-Konto: ihre bisher nur hier geführten Serien nach Outlook übernehmen. */
    private suspend fun uploadLocal(p: PersonRow) {
        val g = graph ?: return
        val user = p.email ?: return
        for (row in series.local(p.id)) {
            val (id, _) = g.createEvent(user, row.content.forOutlook(row.infoFrom).toGraph(cfg.graphTimeZone))
            series.moveToOutlook(row.id, id)
            showNow(p, id)
        }
    }
}
