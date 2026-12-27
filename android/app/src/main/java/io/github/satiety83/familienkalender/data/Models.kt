package io.github.satiety83.familienkalender.data

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.MonthDay
import java.time.ZoneId
import java.time.ZonedDateTime

@Serializable
data class Person(
    val id: String? = null,
    val name: String,
    val color: String,
    val email: String? = null,
    val sortOrder: Int = 0,
)

/** Wiederholung einer Terminserie. */
@Serializable
data class Recurrence(
    /** DAILY, WEEKLY, MONTHLY oder YEARLY */
    val freq: String,
    val interval: Int = 1,
    /** Nur wöchentlich: 1 = Montag … 7 = Sonntag */
    val weekdays: List<Int> = emptyList(),
    /** Letzter Tag (JJJJ-MM-TT), null = ohne Ende */
    val until: String? = null,
)

@Serializable
data class Event(
    val id: String? = null,
    val personId: String,
    val title: String,
    val start: String,
    val end: String,
    val allDay: Boolean = false,
    val location: String? = null,
    val notes: String? = null,
    val recurring: Boolean = false,
    val syncState: String? = null,
    /** Gemeinsame Kennung, wenn der Termin für mehrere Personen gilt. */
    val groupId: String? = null,
    /** Alle Personen des Termins (beim Speichern: für wen). Leer = nur [personId]. */
    val personIds: List<String> = emptyList(),
    /** Personen aus [personIds], die den Termin nur zur Info bekommen (in ihrem Outlook steht der Name davor). */
    val infoIds: List<String>? = null,
    /** Beim Anlegen/Ändern: macht aus dem Termin eine Serie. Gelesen nur bei der ganzen Serie. */
    val recurrence: Recurrence? = null,
    /** Wiederholung wurde in Outlook festgelegt und lässt sich hier nicht darstellen. */
    val recurrenceFixed: Boolean = false,
    /** Nur in der App: für welche Personen diese Karte steht (gleiche Kopien zusammengefasst). */
    @kotlinx.serialization.Transient val shownFor: List<String> = emptyList(),
    /** Nur in der App: steht für die ganze Serie, nicht für einen einzelnen Termin. */
    @kotlinx.serialization.Transient val wholeSeries: Boolean = false,
) {
    val members: List<String> get() = personIds.ifEmpty { listOf(personId) }
    val displayPersons: List<String> get() = shownFor.ifEmpty { listOf(personId) }
    fun startAt(zone: ZoneId = ZoneId.systemDefault()): ZonedDateTime = Instant.parse(start).atZone(zone)
    fun endAt(zone: ZoneId = ZoneId.systemDefault()): ZonedDateTime = Instant.parse(end).atZone(zone)
    val pending: Boolean get() = syncState?.startsWith("PENDING") == true
}

/** Ein Geburtstag (nur in der App, nicht in Outlook). */
@Serializable
data class Birthday(
    val id: String? = null,
    val name: String,
    val month: Int,
    val day: Int,
    val year: Int? = null,
) {
    /** Tag in diesem Jahr; der 29. Februar wird in Jahren ohne Schalttag am 28. gefeiert. */
    private fun inYear(y: Int): LocalDate = MonthDay.of(month, day).atYear(y)
    fun isOn(date: LocalDate): Boolean = inYear(date.year) == date && (year == null || date.year >= year)
    fun next(today: LocalDate): LocalDate = inYear(today.year).let { if (it.isBefore(today)) inYear(today.year + 1) else it }

    /** „Emma wird 8“, ohne bekanntes Alter „Geburtstag von Emma“. */
    fun label(inYear: Int): String {
        val age = year?.let { inYear - it } ?: 0
        return if (age > 0) "$name wird $age" else "Geburtstag von $name"
    }
}

/** Ein Treffer der Terminsuche; [more] = weitere kommende Termine derselben Serie. */
@Serializable
data class SearchHit(val event: Event, val more: Int = 0)

@Serializable
data class Revision(val revision: Long)

@Serializable
data class PersonSyncStatus(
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
data class Status(
    val version: String,
    val graphConfigured: Boolean,
    val revision: Long,
    val persons: List<PersonSyncStatus> = emptyList(),
    /** Abgleich angefordert oder läuft (ältere Server liefern das nicht). */
    val syncBusy: Boolean = false,
)

/** Ein Gerät, auf dem sich eine Person mit ihrem Microsoft-Konto angemeldet hat. */
@Serializable
data class Device(
    val id: String,
    val personId: String,
    val name: String,
    val createdAt: String,
    val lastSeen: String,
    /** Dieses Gerät. */
    val current: Boolean = false,
)

@Serializable
data class DeviceTokenRequest(val code: String, val verifier: String)

@Serializable
data class DeviceToken(val token: String, val device: Device)

@Serializable
data class ApiError(val error: String)
