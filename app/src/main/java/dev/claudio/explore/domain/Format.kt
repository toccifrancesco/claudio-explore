package dev.claudio.explore.domain

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

object Format {
    /** Decimal units, like Android's own storage screens: 1 KB = 1000 B. */
    fun size(bytes: Long): String {
        if (bytes < 1000) return "$bytes B"
        val units = listOf("KB", "MB", "GB", "TB")
        var v = bytes / 1000.0
        var u = 0
        while (v >= 1000 && u < units.size - 1) {
            v /= 1000
            u++
        }
        val digits = if (v < 10) 1 else 0
        return "%.${digits}f %s".format(Locale.US, v, units[u])
    }

    /** The number part of [size] alone, and its unit, for the dot-matrix displays. */
    fun sizeParts(bytes: Long): Pair<String, String> {
        val s = size(bytes)
        return s.substringBefore(' ') to s.substringAfter(' ')
    }

    private val sameYear = DateTimeFormatter.ofPattern("dd MMM HH:mm", Locale.ENGLISH)
    private val otherYear = DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH)

    /** "08 DEC 14:02" this year, "08 DEC 2025" otherwise. */
    fun date(ms: Long, zone: ZoneId = ZoneId.systemDefault(), today: LocalDate = LocalDate.now(zone)): String {
        val t = Instant.ofEpochMilli(ms).atZone(zone)
        val f = if (t.year == today.year) sameYear else otherYear
        return t.format(f).uppercase(Locale.ENGLISH)
    }

    fun count(n: Int, one: String, many: String = one + "s") = "$n ${if (n == 1) one else many}"
}
