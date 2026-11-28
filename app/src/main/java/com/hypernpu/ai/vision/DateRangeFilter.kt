package com.hypernpu.ai.vision

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class DateFilterMode(val label: String) {
    ALL("All"),
    LAST_X_DAYS("Last X Days"),
    CUSTOM_RANGE("Date Range")
}

data class DateRangeSpec(
    val mode: DateFilterMode = DateFilterMode.ALL,
    val lastDays: Int = 30,
    val startMillis: Long? = null,
    val endMillis: Long? = null
) {
    fun minTimestampMillis(): Long? = when (mode) {
        DateFilterMode.ALL -> null
        DateFilterMode.LAST_X_DAYS -> System.currentTimeMillis() - lastDays.coerceAtLeast(1).toLong() * 86_400_000L
        DateFilterMode.CUSTOM_RANGE -> startMillis
    }

    fun maxTimestampMillis(): Long? = when (mode) {
        DateFilterMode.CUSTOM_RANGE -> endMillis?.let { it + 86_399_999L }
        else -> null
    }

    fun summaryLabel(): String = when (mode) {
        DateFilterMode.ALL -> "All Dates"
        DateFilterMode.LAST_X_DAYS -> "Last ${lastDays.coerceAtLeast(1)}d"
        DateFilterMode.CUSTOM_RANGE -> {
            val fmt = SimpleDateFormat("dd/MM", Locale.getDefault())
            val s = startMillis?.let { fmt.format(Date(it)) } ?: "Start"
            val e = endMillis?.let { fmt.format(Date(it)) } ?: "Now"
            "$s–$e"
        }
    }
}
