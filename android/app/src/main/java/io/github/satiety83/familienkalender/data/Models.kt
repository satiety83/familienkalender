package io.github.satiety83.familienkalender.data

import kotlinx.serialization.Serializable
import java.time.Instant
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
) {
    fun startAt(zone: ZoneId = ZoneId.systemDefault()): ZonedDateTime = Instant.parse(start).atZone(zone)
    fun endAt(zone: ZoneId = ZoneId.systemDefault()): ZonedDateTime = Instant.parse(end).atZone(zone)
    val pending: Boolean get() = syncState?.startsWith("PENDING") == true
}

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

@Serializable
data class ApiError(val error: String)
