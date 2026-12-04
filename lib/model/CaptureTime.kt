package com.pebblepile.android.model

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoField

internal fun captureInstant(text: String): Instant? = try {
    val time = DateTimeFormatter.ISO_DATE_TIME.parse(text.replace(' ', 'T'))
    if (time.isSupported(ChronoField.OFFSET_SECONDS)) OffsetDateTime.from(time).toInstant()
    else LocalDateTime.from(time).atZone(ZoneId.systemDefault()).toInstant()
} catch (_: DateTimeException) {
    null
}
