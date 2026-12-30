package hu.gergoimre.selfaccounting.app.platform.common

import java.time.Instant
import java.time.LocalDate
import java.time.Month
import java.time.OffsetDateTime
import java.time.Year
import java.time.ZoneOffset

/** jOOQ maps `timestamptz` to [OffsetDateTime]; the app's own types use [Instant] (foundation §04). */
fun Instant.utc(): OffsetDateTime = atOffset(ZoneOffset.UTC)

/**
 * A `timestamptz` read through jOOQ, in UTC. jOOQ keeps the session's offset; the app's
 * `OffsetDateTime` values (and the JSON they become) have always been UTC.
 */
fun OffsetDateTime.inUtc(): OffsetDateTime = toInstant().utc()

/** 1 January of [year]: the first day of a tax year, which is the calendar year (Szja tv. 3. § 30.). */
fun firstDayOf(year: Int): LocalDate = Year.of(year).atDay(1)

/** 31 December of [year]: the last day of a tax year. */
fun lastDayOf(year: Int): LocalDate = Year.of(year).atMonth(Month.DECEMBER).atEndOfMonth()
