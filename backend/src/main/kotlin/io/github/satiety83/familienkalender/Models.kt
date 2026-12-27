package io.github.satiety83.familienkalender

import kotlinx.serialization.Serializable
import java.time.Instant
import java.util.UUID

// ---------- API (JSON) ----------

@Serializable
data class PersonDto(
    val id: String? = null,
    val name: String,
    val color: String,
    /** Microsoft-365-Adresse. Leer = Termine dieser Person bleiben nur in der App. */
    val email: String? = null,
    val sortOrder: Int = 0,
)

@Serializable
data class EventDto(
    val id: String? = null,
    val personId: String,
    val title: String,
    /** ISO-8601-Zeitpunkt, z. B. 2026-12-19T09:00:00Z */
    val start: String,
    /** ISO-8601-Zeitpunkt (exklusiv). Bei ganztägigen Terminen Mitternacht des Folgetags. */
    val end: String,
    val allDay: Boolean = false,
    val location: String? = null,
    val notes: String? = null,
    val recurring: Boolean = false,
    val syncState: String? = null,
    /** Gemeinsame Kennung, wenn der Termin für mehrere Personen gilt (je Person eine Kopie). */
    val groupId: String? = null,
    /** Beim Anlegen/Ändern: alle Personen des Termins. Leer = nur [personId]. */
    val personIds: List<String> = emptyList(),
    /**
     * Personen aus [personIds], die den Termin nur zur Info bekommen: In ihrem Outlook steht vor dem Titel, wessen
     * Termin es ist. Beim Ändern heißt null: bleibt wie bisher (ältere App). In der Terminliste nur für [personId].
     */
    val infoIds: List<String>? = null,
    /** Wiederholung: beim Anlegen/Ändern macht sie aus dem Termin eine Serie; gelesen nur unter /series. */
    val recurrence: RecurrenceDto? = null,
    /** Die Wiederholung wurde in Outlook festgelegt und lässt sich in der App nicht darstellen. */
    val recurrenceFixed: Boolean = false,
)

/** Ein Treffer der Terminsuche. Von einer Serie steht hier nur der nächste (sonst der letzte) Termin. */
@Serializable
data class SearchHitDto(
    val event: EventDto,
    /** So viele weitere kommende Termine der Serie passen auch. */
    val more: Int = 0,
)

@Serializable
data class RecurrenceDto(
    /** DAILY, WEEKLY, MONTHLY oder YEARLY */
    val freq: String,
    /** Alle wie viele Tage/Wochen/Monate/Jahre */
    val interval: Int = 1,
    /** Nur wöchentlich: 1 = Montag … 7 = Sonntag. Leer = Wochentag des Beginns. */
    val weekdays: List<Int> = emptyList(),
    /** Letzter Tag (JJJJ-MM-TT, einschließlich). null = ohne Ende. */
    val until: String? = null,
)

@Serializable
data class RevisionDto(val revision: Long)

@Serializable
data class PersonSyncStatusDto(
    val personId: String,
    val name: String,
    val email: String? = null,
    val lastSync: String? = null,
    val lastError: String? = null,
    val pending: Int = 0,
    /** Wird gerade abgeglichen (oder kommt im laufenden Durchgang noch dran). */
    val syncing: Boolean = false,
)

@Serializable
data class StatusDto(
    val version: String,
    val graphConfigured: Boolean,
    val revision: Long,
    val persons: List<PersonSyncStatusDto>,
    /** Abgleich angefordert oder läuft. */
    val syncBusy: Boolean = false,
)

@Serializable
data class DeviceTokenRequest(val code: String, val verifier: String)

@Serializable
data class DeviceTokenDto(val token: String, val device: DeviceDto)

/** Ein Gerät, auf dem sich eine Person mit ihrem Microsoft-Konto angemeldet hat. */
@Serializable
data class DeviceDto(
    val id: String,
    val personId: String,
    val name: String,
    val createdAt: String,
    val lastSeen: String,
    /** Das Gerät, das gerade fragt. */
    val current: Boolean = false,
)

@Serializable
data class ErrorDto(val error: String)

// ---------- intern ----------

object SyncStates {
    const val LOCAL = "LOCAL"
    const val SYNCED = "SYNCED"
    const val PENDING_CREATE = "PENDING_CREATE"
    const val PENDING_UPDATE = "PENDING_UPDATE"
    const val PENDING_DELETE = "PENDING_DELETE"
}

data class PersonRow(
    val id: UUID,
    val name: String,
    val color: String,
    val email: String?,
    val sortOrder: Int,
) {
    fun toDto() = PersonDto(id.toString(), name, color, email, sortOrder)
}

data class DeviceRow(val id: UUID, val personId: UUID, val name: String, val createdAt: Instant, val lastSeen: Instant) {
    fun toDto(current: Boolean = false) =
        DeviceDto(id.toString(), personId.toString(), name, createdAt.toString(), lastSeen.toString(), current)
}

data class EventRow(
    val id: UUID,
    val personId: UUID,
    val title: String,
    val location: String?,
    val notes: String?,
    val start: Instant,
    val end: Instant,
    val allDay: Boolean,
    val graphId: String?,
    val changeKey: String?,
    val recurring: Boolean,
    val syncState: String,
    val bodyDirty: Boolean,
    val rev: Long,
    val groupId: UUID? = null,
    /** Serie, die der Server selbst ausrechnet. */
    val seriesId: UUID? = null,
    /** Outlook-Kennung der Serie, zu der der Termin gehört. */
    val masterId: String? = null,
    /** Kopie nur zur Info: wessen Termin es ist. Steht in Outlook vor dem Titel, [title] ist ohne. */
    val infoFrom: String? = null,
) {
    fun toDto() = EventDto(
        id = id.toString(),
        personId = personId.toString(),
        title = title,
        start = start.toString(),
        end = end.toString(),
        allDay = allDay,
        location = location,
        notes = notes,
        recurring = recurring,
        syncState = syncState,
        groupId = groupId?.toString(),
        infoIds = if (infoFrom != null) listOf(personId.toString()) else null,
    )
}

/** Wer den Termin nur zur Info bekommt, mit den Namen derer, die dabei sind. Ist niemand dabei, gilt er für alle. */
fun infoLabels(persons: List<PersonRow>, info: Set<UUID>): Map<UUID, String> {
    val names = persons.filter { it.id !in info }.map { it.name }
    if (names.isEmpty()) return emptyMap()
    val label = if (names.size == 1) names[0] else names.dropLast(1).joinToString(", ") + " & " + names.last()
    return persons.filter { it.id in info }.associate { it.id to label }
}

/** Titel für Outlook, bei Kopien zur Info mit dem Namen davor („Frank: Squash“). */
fun outlookTitle(title: String, infoFrom: String?): String = if (infoFrom == null) title else "$infoFrom: $title".take(255)

/** Titel aus Outlook wieder ohne den Namen davor. */
fun appTitle(subject: String, infoFrom: String?): String =
    if (infoFrom == null) subject else subject.removePrefix("$infoFrom: ").ifBlank { subject }

/** Geprüfte Eingabe für einen Termin. */
data class EventInput(
    val title: String,
    val location: String?,
    val notes: String?,
    val start: Instant,
    val end: Instant,
    val allDay: Boolean,
)

/** Ein Termin, wie er aus Microsoft Graph kommt. */
data class GraphEvent(
    val id: String,
    val changeKey: String?,
    val title: String,
    val location: String?,
    val notes: String?,
    val start: Instant,
    val end: Instant,
    val allDay: Boolean,
    val recurring: Boolean,
    val masterId: String? = null,
    /** Ursprünglicher Tag in der Serie (auch wenn der Termin verschoben wurde). */
    val seriesDay: java.time.LocalDate? = null,
)

data class SyncStateRow(
    val deltaLink: String?,
    val fullSyncAt: Instant?,
)

class BadRequest(message: String) : RuntimeException(message)
class NotFound(message: String) : RuntimeException(message)
