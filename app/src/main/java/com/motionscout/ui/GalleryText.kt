package com.motionscout.ui

import com.motionscout.gallery.CaptureItem
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** D-065: what the photos screen says about a capture. Times come from the file name (local time when it was taken). */
object GalleryText {
    private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.US)
    private val DAY = DateTimeFormatter.ofPattern("yyyyMMdd", Locale.US)
    private val LONG_DAY = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.US)
    private val LONG_TIME = DateTimeFormatter.ofPattern("d MMMM yyyy, HH:mm:ss", Locale.US)

    fun kind(i: CaptureItem): String = i.cls ?: "unknown"
    fun name(i: CaptureItem): String = "${kind(i)} #${i.trackId ?: "?"}"

    fun day(yyyyMMdd: String, today: LocalDate): String {
        val d = runCatching { LocalDate.parse(yyyyMMdd, DAY) }.getOrNull() ?: return yyyyMMdd
        return when (d) { today -> "Today"; today.minusDays(1) -> "Yesterday"; else -> d.format(LONG_DAY) }
    }

    fun time(i: CaptureItem): String = runCatching { LocalDateTime.parse(i.base.take(15), STAMP).format(LONG_TIME) }.getOrDefault(i.base.take(19))

    fun facts(i: CaptureItem): String = listOfNotNull(
        i.distance?.let { "$it away" }, i.zoom?.let { String.format(Locale.US, "zoom %.2f×", it) },
        when (i.region) { "GROUND" -> "on the ground"; "SKY" -> "in the sky"; "WATER" -> "on the water"; else -> null },
    ).joinToString(" · ").ifEmpty { "No details saved" }
}
