package com.hypernpu.ai.vision

enum class DateRangeFilter(val label: String, val daysBack: Int?) {
    LAST_7_DAYS("7d", 7),
    LAST_30_DAYS("30d", 30),
    LAST_90_DAYS("90d", 90),
    ALL("All", null);

    fun minTimestampMillis(): Long? = daysBack?.let {
        System.currentTimeMillis() - it.toLong() * 86_400_000L
    }
}
