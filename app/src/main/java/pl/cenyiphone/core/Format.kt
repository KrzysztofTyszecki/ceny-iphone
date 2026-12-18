package pl.cenyiphone.core

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.roundToLong

/** Formatowanie po polsku: „6 650 zł", „1 299,00 GBP", „18.12.2026 15:40". */
object Format {
    /** Twarda spacja – kwota nigdy nie złamie się między wierszami. */
    const val NBSP = '\u00A0'

    private fun groupDigits(n: Long): String {
        val s = abs(n).toString()
        val sb = StringBuilder()
        for ((i, ch) in s.withIndex()) {
            if (i > 0 && (s.length - i) % 3 == 0) sb.append(NBSP)
            sb.append(ch)
        }
        return (if (n < 0) "-" else "") + sb
    }

    /** „6 650 zł" – zaokrąglone do pełnych złotych (widżet). */
    fun plnWhole(v: Double): String = groupDigits(v.roundToLong()) + NBSP + "zł"

    /** „6 650,12" – z groszami. */
    fun amount2(v: Double): String {
        val totalCents = (v * 100.0).roundToLong()
        val whole = totalCents / 100
        val cents = abs(totalCents % 100)
        val sign = if (totalCents < 0 && whole == 0L) "-" else ""
        return sign + groupDigits(whole) + "," + cents.toString().padStart(2, '0')
    }

    fun pln2(v: Double): String = amount2(v) + NBSP + "zł"

    fun money(v: Double, currency: String): String = amount2(v) + NBSP + currency

    fun rate(v: Double): String = String.format(java.util.Locale.ROOT, "%.4f", v).replace('.', ',')

    fun signedPln(delta: Double): String = (if (delta > 0) "+" else if (delta < 0) "−" else "±") + plnWhole(abs(delta))

    private val dateTime = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")
    private val dayMonthTime = DateTimeFormatter.ofPattern("dd.MM HH:mm")
    private val timeOnly = DateTimeFormatter.ofPattern("HH:mm")
    private val isoDate = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    private val plDate = DateTimeFormatter.ofPattern("dd.MM.yyyy")

    fun dateTime(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        dateTime.format(Instant.ofEpochMilli(epochMs).atZone(zone))

    fun dayMonthTime(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        dayMonthTime.format(Instant.ofEpochMilli(epochMs).atZone(zone))

    fun time(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        timeOnly.format(Instant.ofEpochMilli(epochMs).atZone(zone))

    /** "2026-12-17" → "17.12.2026" (bez zmian, gdy format nieznany). */
    fun isoDateToPl(iso: String): String =
        runCatching { plDate.format(isoDate.parse(iso)) }.getOrDefault(iso)

    /** „5 min temu", „3 h temu", „2 dni temu". */
    fun ago(epochMs: Long, now: Long): String {
        val minutes = (now - epochMs) / 60_000L
        return when {
            minutes < 1 -> "przed chwilą"
            minutes < 60 -> "$minutes min temu"
            minutes < 48 * 60 -> "${minutes / 60} h temu"
            else -> "${minutes / (24 * 60)} dni temu"
        }
    }
}
