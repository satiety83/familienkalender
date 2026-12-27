package io.github.satiety83.familienkalender

import io.github.satiety83.familienkalender.SyncStates.LOCAL
import io.github.satiety83.familienkalender.SyncStates.SYNCED
import java.sql.Connection
import java.sql.ResultSet
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID

class SeriesRepo(private val db: Db, private val zone: ZoneId) {

    private fun ResultSet.toSeries() = SeriesRow(
        id = getObject("id", UUID::class.java),
        personId = getObject("person_id", UUID::class.java),
        groupId = getObject("group_id", UUID::class.java),
        graphId = getString("graph_id"),
        content = SeriesContent(
            title = getString("title"),
            location = getString("location"),
            notes = getString("notes"),
            start = getObject("start_local", LocalDateTime::class.java),
            end = getObject("end_local", LocalDateTime::class.java),
            allDay = getBoolean("all_day"),
            rule = getString("freq")?.let { f ->
                Rule(
                    Freq.valueOf(f), getInt("every"),
                    getString("weekdays").split(',').filter { it.isNotEmpty() }.map { DayOfWeek.of(it.toInt()) }.toSet(),
                    getObject("until", LocalDate::class.java),
                )
            },
        ),
        expandedUntil = getObject("expanded_until", LocalDate::class.java),
        infoFrom = getString("info_from"),
    )

    suspend fun byId(id: UUID): SeriesRow? = db.tx { c -> c.query("SELECT * FROM series WHERE id = ?", id) { it.toSeries() }.firstOrNull() }

    suspend fun byGraphId(personId: UUID, graphId: String): SeriesRow? = db.tx { c ->
        c.query("SELECT * FROM series WHERE person_id = ? AND graph_id = ?", personId, graphId) { it.toSeries() }.firstOrNull()
    }

    /** Alle Kopien einer gemeinsamen Serie. */
    suspend fun group(groupId: UUID): List<SeriesRow> = db.tx { c ->
        c.query("SELECT * FROM series WHERE group_id = ?", groupId) { it.toSeries() }
    }

    /** Serien, die der Server selbst ausrechnet. */
    suspend fun local(personId: UUID? = null): List<SeriesRow> = db.tx { c ->
        c.query("SELECT * FROM series WHERE graph_id IS NULL") { it.toSeries() }.filter { personId == null || it.personId == personId }
    }

    suspend fun insert(personId: UUID, groupId: UUID, graphId: String?, s: SeriesContent, infoFrom: String?): SeriesRow = db.tx { c ->
        val id = UUID.randomUUID()
        c.exec("INSERT INTO series (id, person_id, group_id, graph_id, title, start_local, end_local, all_day) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            id, personId, groupId, graphId, s.title, s.start, s.end, s.allDay)
        c.store(id, s, infoFrom)
        SeriesRow(id, personId, groupId, graphId, s, null, infoFrom)
    }

    private fun Connection.store(id: UUID, s: SeriesContent, infoFrom: String?) = exec(
        """UPDATE series SET title = ?, location = ?, notes = ?, start_local = ?, end_local = ?, all_day = ?,
           freq = ?, every = ?, weekdays = ?, until = ?, info_from = ? WHERE id = ?""",
        s.title, s.location, s.notes, s.start, s.end, s.allDay,
        s.rule?.freq?.name, s.rule?.interval ?: 1, s.rule?.weekdays.orEmpty().sorted().joinToString(",") { it.value.toString() }, s.rule?.until, infoFrom, id,
    )

    suspend fun storeContent(id: UUID, s: SeriesContent, infoFrom: String?) = db.tx { c -> c.store(id, s, infoFrom) }

    /** Rechnet die fehlenden Termine bis [to] aus. Schon ausgerechnete Tage bleiben, wie sie sind (auch gelöschte). */
    suspend fun expand(id: UUID, from: LocalDate, to: LocalDate): Int = db.tx { c ->
        val s = c.query("SELECT * FROM series WHERE id = ? AND graph_id IS NULL FOR UPDATE", id) { it.toSeries() }.firstOrNull() ?: return@tx 0
        c.expand(s, from, to)
    }

    private fun Connection.expand(s: SeriesRow, from: LocalDate, to: LocalDate): Int {
        val rule = s.content.rule ?: return 0
        val done = s.expandedUntil
        if (done != null && done >= to) return 0
        val first = s.content.start.toLocalDate()
        var n = 0
        for (day in rule.dates(first, to)) {
            if (day < from || (done != null && day <= done)) continue
            val shift = java.time.Period.ofDays(java.time.temporal.ChronoUnit.DAYS.between(first, day).toInt())
            exec(
                """INSERT INTO events (id, person_id, title, location, notes, start_at, end_at, all_day, is_recurring, sync_state, series_id, group_id, info_from, rev)
                   VALUES (?, ?, ?, ?, ?, ?, ?, ?, TRUE, ?, ?, ?, ?, ?)""",
                UUID.randomUUID(), s.personId, s.content.title, s.content.location, s.content.notes,
                s.content.start.plus(shift).atZone(zone).toInstant(), s.content.end.plus(shift).atZone(zone).toInstant(),
                s.content.allDay, LOCAL, s.id, occurrenceGroup(s.groupId, day), s.infoFrom, nextRev(),
            )
            n++
        }
        exec("UPDATE series SET expanded_until = ? WHERE id = ?", to, s.id)
        return n
    }

    /** Ändert eine selbst ausgerechnete Serie. Einzeln geänderte Termine bleiben, solange Zeit und Wiederholung gleich sind. */
    suspend fun updateLocal(id: UUID, new: SeriesContent, infoFrom: String?, from: LocalDate, to: LocalDate) = db.tx { c ->
        val old = c.query("SELECT * FROM series WHERE id = ? FOR UPDATE", id) { it.toSeries() }.firstOrNull() ?: throw NotFound("Serie nicht gefunden")
        c.store(id, new, infoFrom)
        if (old.content.sameSchedule(new, ignoreUntil = true)) {
            c.exec(
                """UPDATE events SET
                   title = CASE WHEN title = ?::text THEN ?::text ELSE title END,
                   location = CASE WHEN location IS NOT DISTINCT FROM ?::text THEN ?::text ELSE location END,
                   notes = CASE WHEN notes IS NOT DISTINCT FROM ?::text THEN ?::text ELSE notes END,
                   info_from = ?, rev = ? WHERE series_id = ?""",
                old.content.title, new.title, old.content.location, new.location, old.content.notes, new.notes, infoFrom, c.nextRev(), id,
            )
            val until = new.rule?.until
            if (until != null) {
                c.exec("DELETE FROM events WHERE series_id = ? AND start_at >= ?", id, until.plusDays(1).atStartOfDay(zone).toInstant())
            }
            // Hinter dem alten Ende neu rechnen, falls die Serie verlängert wurde.
            val oldUntil = old.content.rule?.until
            if (oldUntil != null && old.expandedUntil != null && oldUntil < old.expandedUntil) {
                c.exec("UPDATE series SET expanded_until = ? WHERE id = ?", oldUntil, id)
            }
        } else {
            c.exec("DELETE FROM events WHERE series_id = ?", id)
            c.exec("UPDATE series SET expanded_until = NULL WHERE id = ?", id)
        }
        c.expand(c.query("SELECT * FROM series WHERE id = ?", id) { it.toSeries() }.first(), from, to)
        c.nextRev()
    }

    /** Vergisst die Serie samt ihrer selbst ausgerechneten Termine. */
    suspend fun delete(id: UUID) = db.tx { c ->
        c.exec("DELETE FROM series WHERE id = ?", id)
        c.nextRev()
    }

    /** Aus der selbst ausgerechneten Serie wird eine Outlook-Serie; deren Termine kommen von dort. */
    suspend fun moveToOutlook(id: UUID, graphId: String) = db.tx { c ->
        c.exec("DELETE FROM events WHERE series_id = ?", id)
        c.exec("UPDATE series SET graph_id = ?, expanded_until = NULL WHERE id = ?", graphId, id)
        c.nextRev()
    }

    suspend fun deleteOccurrences(personId: UUID, masterId: String) = db.tx { c ->
        c.exec("DELETE FROM events WHERE person_id = ? AND master_id = ?", personId, masterId)
        c.nextRev()
    }

    /** Abgeglichene Termine der Outlook-Serie, die es dort nicht mehr gibt, entfernen. */
    suspend fun keepOnly(personId: UUID, masterId: String, graphIds: Set<String>) = db.tx { c ->
        val gone = c.query("SELECT graph_id FROM events WHERE person_id = ? AND master_id = ? AND sync_state = ?", personId, masterId, SYNCED) { it.getString(1) } - graphIds
        gone.forEach { c.exec("DELETE FROM events WHERE person_id = ? AND graph_id = ?", personId, it) }
        c.nextRev()
    }
}
