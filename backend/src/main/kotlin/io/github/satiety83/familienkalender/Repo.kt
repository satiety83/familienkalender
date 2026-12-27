package io.github.satiety83.familienkalender

import io.github.satiety83.familienkalender.SyncStates.LOCAL
import io.github.satiety83.familienkalender.SyncStates.PENDING_CREATE
import io.github.satiety83.familienkalender.SyncStates.PENDING_DELETE
import io.github.satiety83.familienkalender.SyncStates.PENDING_UPDATE
import io.github.satiety83.familienkalender.SyncStates.SYNCED
import java.sql.Connection
import java.time.Instant
import java.util.UUID

class Repo(private val db: Db) {

    // ---------- Revision ----------

    suspend fun revision(): Long = db.tx { c ->
        c.query("SELECT last_value, is_called FROM rev_seq") { if (it.getBoolean(2)) it.getLong(1) else 0L }.first()
    }

    // ---------- Personen ----------

    suspend fun listPersons(): List<PersonRow> = db.tx { c ->
        c.query("SELECT * FROM persons ORDER BY sort_order, name") { it.toPerson() }
    }

    suspend fun getPerson(id: UUID): PersonRow? = db.tx { c ->
        c.query("SELECT * FROM persons WHERE id = ?", id) { it.toPerson() }.firstOrNull()
    }

    suspend fun createPerson(p: PersonDto): PersonRow = db.tx { c ->
        val id = UUID.randomUUID()
        c.exec(
            "INSERT INTO persons (id, name, color, email, sort_order, rev) VALUES (?, ?, ?, ?, ?, ?)",
            id, p.name, p.color, p.email, p.sortOrder, c.nextRev(),
        )
        PersonRow(id, p.name, p.color, p.email, p.sortOrder)
    }

    /** Ändert eine Person. Ändert sich die Microsoft-Adresse, wird die Kalender-Verknüpfung neu aufgebaut. */
    suspend fun updatePerson(id: UUID, p: PersonDto): PersonRow = db.tx { c ->
        val old = c.query("SELECT * FROM persons WHERE id = ? FOR UPDATE", id) { it.toPerson() }.firstOrNull()
            ?: throw NotFound("Person nicht gefunden")
        c.exec(
            "UPDATE persons SET name = ?, color = ?, email = ?, sort_order = ?, rev = ? WHERE id = ?",
            p.name, p.color, p.email, p.sortOrder, c.nextRev(), id,
        )
        if (!old.email.equals(p.email, ignoreCase = true)) {
            // Kopien aus dem alten Outlook-Kalender entfernen, eigene Termine in den neuen Kalender übernehmen.
            c.exec(
                "DELETE FROM events WHERE person_id = ? AND (sync_state IN (?, ?) OR (deleted AND graph_id IS NOT NULL))",
                id, SYNCED, PENDING_DELETE,
            )
            c.exec(
                "UPDATE events SET graph_id = NULL, change_key = NULL, master_id = NULL, is_recurring = FALSE, body_dirty = FALSE, sync_state = ?, rev = ? WHERE person_id = ? AND series_id IS NULL",
                if (p.email != null) PENDING_CREATE else LOCAL, c.nextRev(), id,
            )
            // Outlook-Serien gehören zum alten Konto; selbst ausgerechnete wandern beim nächsten Abgleich nach Outlook.
            c.exec("DELETE FROM series WHERE person_id = ? AND graph_id IS NOT NULL", id)
            c.exec("DELETE FROM sync_state WHERE person_id = ?", id)
            // Andere Adresse = anderes Konto: angemeldete Geräte müssen sich neu anmelden.
            c.exec("DELETE FROM devices WHERE person_id = ?", id)
        }
        PersonRow(id, p.name, p.color, p.email, p.sortOrder)
    }

    /** Löscht die Person und ihre Termine in der App. Termine in Outlook bleiben unberührt. */
    suspend fun deletePerson(id: UUID) = db.tx { c ->
        if (c.exec("DELETE FROM persons WHERE id = ?", id) == 0) throw NotFound("Person nicht gefunden")
        c.nextRev()
    }

    // ---------- Angemeldete Geräte ----------

    suspend fun createDevice(personId: UUID, name: String, tokenHash: String): DeviceRow = db.tx { c ->
        val id = UUID.randomUUID()
        c.exec("INSERT INTO devices (id, person_id, name, token_hash) VALUES (?, ?, ?, ?)", id, personId, name, tokenHash)
        c.query("SELECT * FROM devices WHERE id = ?", id) { it.toDevice() }.first()
    }

    /** Gerät zum Schlüssel; merkt sich (höchstens alle 5 Minuten), wann es zuletzt da war. */
    suspend fun deviceByToken(tokenHash: String): DeviceRow? = db.tx { c ->
        c.query("SELECT * FROM devices WHERE token_hash = ?", tokenHash) { it.toDevice() }.firstOrNull()?.also {
            if (it.lastSeen.isBefore(Instant.now().minusSeconds(300))) c.exec("UPDATE devices SET last_seen = now() WHERE id = ?", it.id)
        }
    }

    suspend fun listDevices(): List<DeviceRow> = db.tx { c ->
        c.query("SELECT * FROM devices ORDER BY created_at") { it.toDevice() }
    }

    suspend fun deleteDevice(id: UUID) = db.tx { c ->
        if (c.exec("DELETE FROM devices WHERE id = ?", id) == 0) throw NotFound("Gerät nicht gefunden")
    }

    // ---------- Termine ----------

    suspend fun listEvents(from: Instant, to: Instant): List<EventRow> = db.tx { c ->
        c.query(
            "SELECT * FROM events WHERE NOT deleted AND start_at < ? AND end_at >= ? ORDER BY all_day DESC, start_at, title",
            to, from,
        ) { it.toEvent() }
    }

    /**
     * Sucht in Titel, Ort und Notizen; alle Wörter müssen vorkommen. Kommende Termine zuerst (der nächste oben),
     * dann vergangene (der jüngste oben).
     */
    suspend fun searchEvents(words: List<String>, now: Instant): List<SearchHitDto> = db.tx { c ->
        val match = words.joinToString("") { " AND strpos(lower(concat_ws(' ', title, location, notes)), lower(?)) > 0" }
        c.query(
            """WITH hit AS (
                   SELECT *, end_at > ? AS coming,
                          person_id || '/' || COALESCE(series_id::text, master_id, id::text) AS chain
                   FROM events WHERE NOT deleted$match
               ), ranked AS (
                   SELECT *, count(*) FILTER (WHERE coming) OVER (PARTITION BY chain) AS coming_count,
                          row_number() OVER (PARTITION BY chain ORDER BY coming DESC,
                              CASE WHEN coming THEN start_at END, start_at DESC) AS nr
                   FROM hit
               )
               SELECT *, (SELECT string_agg(DISTINCT g.person_id::text, ',') FROM events g
                          WHERE g.group_id = ranked.group_id AND NOT g.deleted) AS members,
                         (SELECT string_agg(DISTINCT g.person_id::text, ',') FROM events g
                          WHERE g.group_id = ranked.group_id AND NOT g.deleted AND g.info_from IS NOT NULL) AS informed
               FROM ranked WHERE nr = 1
               ORDER BY coming DESC, CASE WHEN coming THEN start_at END, start_at DESC, title LIMIT 200""",
            now, *words.toTypedArray(),
        ) {
            // Alle Personen der Gruppe mitgeben: Eine in Outlook umbenannte Kopie wäre sonst kein Treffer
            // und ginge beim Bearbeiten verloren.
            val members = it.getString("members")?.split(",").orEmpty()
            SearchHitDto(it.toEvent().toDto().copy(personIds = members, infoIds = it.getString("informed")?.split(",")), (it.getInt("coming_count") - 1).coerceAtLeast(0))
        }
    }

    suspend fun getEvent(id: UUID): EventRow? = db.tx { c -> c.event(id) }

    private fun Connection.event(id: UUID): EventRow? =
        query("SELECT * FROM events WHERE id = ? AND NOT deleted", id) { it.toEvent() }.firstOrNull()

    private fun Connection.insertEvent(personId: UUID, e: EventInput, state: String, group: UUID?, infoFrom: String?): EventRow {
        val id = UUID.randomUUID()
        exec(
            """INSERT INTO events (id, person_id, title, location, notes, start_at, end_at, all_day, sync_state, group_id, info_from, rev)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            id, personId, e.title, e.location, e.notes, e.start, e.end, e.allDay, state, group, infoFrom, nextRev(),
        )
        return event(id)!!
    }

    private fun stateFor(p: PersonRow) = if (p.email != null) PENDING_CREATE else LOCAL

    /** Legt den Termin an; bei mehreren Personen je Person eine Kopie mit gemeinsamer group_id. */
    suspend fun createEvent(persons: List<PersonRow>, info: Set<UUID>, e: EventInput): EventRow = db.tx { c ->
        val group = if (persons.size > 1) UUID.randomUUID() else null
        val labels = infoLabels(persons, info)
        persons.map { p -> c.insertEvent(p.id, e, stateFor(p), group, labels[p.id]) }.first()
    }

    /** Wer den Termin bisher nur zur Info hat. */
    suspend fun infoPersons(id: UUID): Set<UUID> = db.tx { c ->
        c.query(
            """SELECT g.person_id FROM events e JOIN events g ON g.group_id = e.group_id
               WHERE e.id = ? AND NOT g.deleted AND g.info_from IS NOT NULL""", id,
        ) { it.getObject(1, UUID::class.java) }.toSet()
    }

    /**
     * Ändert den Termin und alle Kopien seiner Gruppe. Kopien von Personen, die nicht mehr dabei sind,
     * werden gelöscht; neu hinzugekommene Personen bekommen eine Kopie. [info] = null: wer nur informiert wird, bleibt gleich.
     */
    suspend fun updateEvent(id: UUID, persons: List<PersonRow>, info: Set<UUID>?, e: EventInput): EventRow = db.tx { c ->
        val old = c.query("SELECT * FROM events WHERE id = ? AND NOT deleted FOR UPDATE", id) { it.toEvent() }.firstOrNull()
            ?: throw NotFound("Termin nicht gefunden")
        val rows = old.groupId?.let { g ->
            c.query("SELECT * FROM events WHERE group_id = ? AND NOT deleted FOR UPDATE", g) { it.toEvent() }
        } ?: listOf(old)
        val target = persons.map { it.id }.toSet()
        val labels = infoLabels(persons, info ?: rows.filter { it.infoFrom != null }.map { it.personId }.toSet())
        val group = old.groupId ?: if (persons.size > 1) UUID.randomUUID() else null

        var result: EventRow? = null
        for (r in rows) {
            if (r.personId in target) {
                val updated = c.updateRow(r, e, group, labels[r.personId])
                if (r.id == id || result == null) result = updated
            } else {
                c.markDeleted(r)
            }
        }
        val existing = rows.map { it.personId }.toSet()
        for (p in persons) {
            if (p.id !in existing) {
                val created = c.insertEvent(p.id, e, stateFor(p), group, labels[p.id])
                if (result == null) result = created
            }
        }
        result!!
    }

    private fun Connection.updateRow(old: EventRow, e: EventInput, group: UUID?, infoFrom: String?): EventRow {
        val newState = when (old.syncState) {
            SYNCED, PENDING_UPDATE -> PENDING_UPDATE
            else -> old.syncState
        }
        val bodyDirty = old.bodyDirty || (old.notes ?: "") != (e.notes ?: "")
        exec(
            """UPDATE events SET title = ?, location = ?, notes = ?, start_at = ?, end_at = ?, all_day = ?,
               sync_state = ?, body_dirty = ?, group_id = ?, info_from = ?, rev = ? WHERE id = ?""",
            e.title, e.location, e.notes, e.start, e.end, e.allDay, newState, bodyDirty, group, infoFrom, nextRev(), old.id,
        )
        return event(old.id)!!
    }

    /** Löscht den Termin samt aller Kopien seiner Gruppe. */
    suspend fun deleteEvent(id: UUID) = db.tx { c ->
        val old = c.query("SELECT * FROM events WHERE id = ? AND NOT deleted FOR UPDATE", id) { it.toEvent() }.firstOrNull()
            ?: throw NotFound("Termin nicht gefunden")
        val rows = old.groupId?.let { g ->
            c.query("SELECT * FROM events WHERE group_id = ? AND NOT deleted FOR UPDATE", g) { it.toEvent() }
        } ?: listOf(old)
        rows.forEach { c.markDeleted(it) }
    }

    private fun Connection.markDeleted(e: EventRow) {
        if (e.graphId != null) {
            exec("UPDATE events SET deleted = TRUE, sync_state = ?, rev = ? WHERE id = ?", PENDING_DELETE, nextRev(), e.id)
        } else {
            exec("DELETE FROM events WHERE id = ?", e.id)
            nextRev()
        }
    }

    // ---------- Abgleich ----------

    suspend fun pendingEvents(personId: UUID): List<EventRow> = db.tx { c ->
        c.query(
            "SELECT * FROM events WHERE person_id = ? AND sync_state IN (?, ?, ?) ORDER BY rev",
            personId, PENDING_CREATE, PENDING_UPDATE, PENDING_DELETE,
        ) { it.toEvent() }
    }

    /**
     * Markiert einen Termin als abgeglichen. Wurde er inzwischen wieder geändert (andere rev),
     * bleibt er ausstehend, merkt sich aber die Outlook-ID.
     */
    suspend fun markSynced(id: UUID, graphId: String, changeKey: String?, expectedRev: Long) = db.tx { c ->
        val n = c.exec(
            "UPDATE events SET graph_id = ?, change_key = ?, sync_state = ?, body_dirty = FALSE, rev = ? WHERE id = ? AND rev = ? AND NOT deleted",
            graphId, changeKey, SYNCED, c.nextRev(), id, expectedRev,
        )
        if (n == 0) {
            c.exec(
                """UPDATE events SET graph_id = ?, change_key = ?,
                   sync_state = CASE WHEN sync_state = ? THEN ? ELSE sync_state END WHERE id = ?""",
                graphId, changeKey, PENDING_CREATE, PENDING_UPDATE, id,
            )
        }
    }

    suspend fun hardDelete(id: UUID) = db.tx { c ->
        if (c.exec("DELETE FROM events WHERE id = ?", id) > 0) c.nextRev()
    }

    /** [regroup]: Verbindung zu den Kopien anderer Personen auch bei schon bekannten Terminen neu setzen. */
    suspend fun upsertFromGraph(personId: UUID, fromGraph: GraphEvent, regroup: Boolean = false) = db.tx { c ->
        val existing = c.query("SELECT * FROM events WHERE person_id = ? AND graph_id = ?", personId, fromGraph.id) { it.toEvent() }
            .firstOrNull()
        val series = if ((existing == null || regroup) && fromGraph.masterId != null && fromGraph.seriesDay != null) {
            c.query("SELECT group_id, info_from FROM series WHERE person_id = ? AND graph_id = ?", personId, fromGraph.masterId) {
                it.getObject(1, UUID::class.java) to it.getString(2)
            }.firstOrNull()
        } else null
        val group = series?.let { occurrenceGroup(it.first, fromGraph.seriesDay!!) }
        val infoFrom = if (series != null) series.second else existing?.infoFrom
        val g = fromGraph.copy(title = appTitle(fromGraph.title, infoFrom))
        if (existing != null && series != null && (group != existing.groupId || infoFrom != existing.infoFrom)) {
            c.exec("UPDATE events SET group_id = ?, info_from = ?, rev = ? WHERE id = ?", group, infoFrom, c.nextRev(), existing.id)
        }
        when {
            existing == null -> c.exec(
                """INSERT INTO events (id, person_id, title, location, notes, start_at, end_at, all_day, graph_id,
                   change_key, is_recurring, sync_state, master_id, group_id, info_from, rev)
                   VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING""",
                UUID.randomUUID(), personId, g.title, g.location, g.notes, g.start, g.end, g.allDay, g.id,
                g.changeKey, g.recurring, SYNCED, g.masterId, group, infoFrom, c.nextRev(),
            )
            // Lokale Änderungen haben Vorrang, bis sie hochgeladen sind.
            existing.syncState != SYNCED -> Unit
            existing.changeKey == null || existing.changeKey != g.changeKey || existing.differsFrom(g) -> c.exec(
                """UPDATE events SET title = ?, location = ?, notes = ?, start_at = ?, end_at = ?, all_day = ?,
                   change_key = ?, is_recurring = ?, master_id = ?, rev = ? WHERE id = ?""",
                g.title, g.location, g.notes, g.start, g.end, g.allDay, g.changeKey, g.recurring, g.masterId, c.nextRev(), existing.id,
            )
        }
    }

    private fun EventRow.differsFrom(g: GraphEvent) =
        title != g.title || location != g.location || notes != g.notes || start != g.start || end != g.end || allDay != g.allDay || masterId != g.masterId

    suspend fun deleteSyncedByGraphIds(personId: UUID, graphIds: Collection<String>) {
        if (graphIds.isEmpty()) return
        db.tx { c ->
            var n = 0
            for (gid in graphIds) {
                n += c.exec("DELETE FROM events WHERE person_id = ? AND graph_id = ? AND sync_state = ?", personId, gid, SYNCED)
            }
            if (n > 0) c.nextRev()
        }
    }

    suspend fun syncedGraphIds(personId: UUID): Set<String> = db.tx { c ->
        c.query("SELECT graph_id FROM events WHERE person_id = ? AND sync_state = ? AND graph_id IS NOT NULL", personId, SYNCED) {
            it.getString(1)
        }.toSet()
    }

    suspend fun getSyncState(personId: UUID): SyncStateRow? = db.tx { c ->
        c.query("SELECT * FROM sync_state WHERE person_id = ?", personId) { it.toSyncState() }.firstOrNull()
    }

    suspend fun saveDelta(personId: UUID, deltaLink: String?, fullSyncAt: Instant?) = db.tx { c ->
        c.exec(
            """INSERT INTO sync_state (person_id, delta_link, full_sync_at) VALUES (?, ?, ?)
               ON CONFLICT (person_id) DO UPDATE SET delta_link = EXCLUDED.delta_link, full_sync_at = EXCLUDED.full_sync_at""",
            personId, deltaLink, fullSyncAt,
        )
    }

    suspend fun setSyncResult(personId: UUID, error: String?) = db.tx { c ->
        c.exec(
            """INSERT INTO sync_state (person_id, last_sync, last_error) VALUES (?, now(), ?)
               ON CONFLICT (person_id) DO UPDATE SET last_sync = now(), last_error = EXCLUDED.last_error""",
            personId, error,
        )
    }

    suspend fun syncStatus(): List<PersonSyncStatusDto> = db.tx { c ->
        c.query(
            """SELECT p.id, p.name, p.email, s.last_sync, s.last_error,
                      (SELECT count(*) FROM events e WHERE e.person_id = p.id AND e.sync_state IN (?, ?, ?)) AS pending
               FROM persons p LEFT JOIN sync_state s ON s.person_id = p.id
               ORDER BY p.sort_order, p.name""",
            PENDING_CREATE, PENDING_UPDATE, PENDING_DELETE,
        ) {
            PersonSyncStatusDto(
                personId = it.getString("id"),
                name = it.getString("name"),
                email = it.getString("email"),
                lastSync = it.getObject("last_sync", java.time.OffsetDateTime::class.java)?.toInstant()?.toString(),
                lastError = it.getString("last_error"),
                pending = it.getInt("pending"),
            )
        }
    }
}
