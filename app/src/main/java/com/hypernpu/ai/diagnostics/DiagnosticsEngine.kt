package com.hypernpu.ai.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class HardwareSnapshot(
    val deviceModel: String,
    val manufacturer: String,
    val socModel: String,
    val isDimensity9400Plus: Boolean,
    val batteryPercent: Int,
    val batteryTempC: Float,
    val batteryVoltageMv: Int,
    val batteryCurrentMa: Int,
    val batteryCharging: Boolean,
    val batteryHealth: String,
    val ramAvailableMb: Long,
    val ramTotalMb: Long,
    val ramUsedPercent: Int,
    val lowMemory: Boolean,
    val thermalStatus: Int,
    val thermalLabel: String,
    val thermalHeadroom: Float,
    val storageFreeGb: Double,
    val storageTotalGb: Double,
    val recentExitReasons: List<String>
)

data class DiagnosticsAdvice(
    val severity: String, // "NOMINAL", "WARNING", "CRITICAL"
    val summary: String,
    val recommendations: List<String>
)

/**
 * Module C: Zero-Root Device Diagnostics & Telemetry Collector.
 * Aggregates BatteryManager, ActivityManager, PowerManager, StatFs, and ApplicationExitInfo.
 */
class DiagnosticsEngine(private val context: Context) {

    private val json = Json { prettyPrint = false }

    fun collectSnapshot(): HardwareSnapshot {
        val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Build.SOC_MODEL
        } else {
            Build.HARDWARE
        }
        val isD9400 = soc.contains("6991", ignoreCase = true) ||
            soc.contains("9400", ignoreCase = true) ||
            Build.HARDWARE.contains("mt6991", ignoreCase = true)

        val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager

        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val batteryPct = if (level >= 0 && scale > 0) (level * 100) / scale else bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

        val tempTenths = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 300) ?: 300
        val tempC = tempTenths / 10f
        val voltageMv = batteryIntent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
        val currentUa = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        val currentMa = if (currentUa != Int.MIN_VALUE) currentUa / 1000 else 0
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL

        val healthCode = batteryIntent?.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN)
            ?: BatteryManager.BATTERY_HEALTH_UNKNOWN
        val healthLabel = when (healthCode) {
            BatteryManager.BATTERY_HEALTH_GOOD -> "Good"
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> "Overheat"
            BatteryManager.BATTERY_HEALTH_DEAD -> "Dead"
            BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "Over Voltage"
            BatteryManager.BATTERY_HEALTH_COLD -> "Cold"
            else -> "Unknown"
        }

        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        val mb = 1024L * 1024L
        val availMb = memInfo.availMem / mb
        val totalMb = memInfo.totalMem / mb
        val usedPct = if (totalMb > 0) (((totalMb - availMb) * 100) / totalMb).toInt() else 0

        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val thermalStatus = pm.currentThermalStatus
        val thermalLabel = when (thermalStatus) {
            PowerManager.THERMAL_STATUS_NONE -> "Nominal"
            PowerManager.THERMAL_STATUS_LIGHT -> "Light"
            PowerManager.THERMAL_STATUS_MODERATE -> "Moderate"
            PowerManager.THERMAL_STATUS_SEVERE -> "Severe"
            PowerManager.THERMAL_STATUS_CRITICAL -> "Critical"
            PowerManager.THERMAL_STATUS_EMERGENCY -> "Emergency"
            else -> "Unknown"
        }
        val headroom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { pm.getThermalHeadroom(10) }.getOrDefault(1.0f)
        } else 1.0f

        val stat = StatFs(Environment.getDataDirectory().path)
        val totalBytes = stat.totalBytes
        val availBytes = stat.availableBytes
        val gb = 1024.0 * 1024.0 * 1024.0

        val exitReasons = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                am.getHistoricalProcessExitReasons(context.packageName, 0, 5)
                    .map { "${reasonName(it.reason)}: ${it.description ?: "n/a"}" }
            }.getOrDefault(emptyList())
        } else emptyList()

        return HardwareSnapshot(
            deviceModel = Build.MODEL,
            manufacturer = Build.MANUFACTURER,
            socModel = soc,
            isDimensity9400Plus = isD9400,
            batteryPercent = batteryPct,
            batteryTempC = tempC,
            batteryVoltageMv = voltageMv,
            batteryCurrentMa = currentMa,
            batteryCharging = isCharging,
            batteryHealth = healthLabel,
            ramAvailableMb = availMb,
            ramTotalMb = totalMb,
            ramUsedPercent = usedPct,
            lowMemory = memInfo.lowMemory,
            thermalStatus = thermalStatus,
            thermalLabel = thermalLabel,
            thermalHeadroom = headroom,
            storageFreeGb = availBytes / gb,
            storageTotalGb = totalBytes / gb,
            recentExitReasons = exitReasons
        )
    }

    fun toCompactJson(snapshot: HardwareSnapshot): String = json.encodeToString(snapshot)

    fun analyzeDeterministic(s: HardwareSnapshot): DiagnosticsAdvice {
        val recs = mutableListOf<String>()
        var severity = "NOMINAL"

        if (s.batteryTempC >= 42f || s.thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) {
            severity = "CRITICAL"
            recs += "High thermal load (${s.batteryTempC}°C / ${s.thermalLabel}). Pause LLM inference & remove case while charging."
        } else if (s.batteryTempC >= 38f || s.thermalStatus >= PowerManager.THERMAL_STATUS_MODERATE) {
            severity = "WARNING"
            recs += "Warm battery (${s.batteryTempC}°C). NPU batch size automatically throttled."
        }

        if (s.lowMemory || s.ramAvailableMb < 2200L) {
            if (severity == "NOMINAL") severity = "WARNING"
            recs += "Low free RAM (${s.ramAvailableMb} MB). Close background apps before loading 3B LLM."
        }

        if (s.storageFreeGb < 5.0) {
            if (severity == "NOMINAL") severity = "WARNING"
            recs += "Low storage (${"%.1f".format(s.storageFreeGb)} GB free). Run Smart Curation to reclaim space."
        }

        if (!s.batteryCharging && s.batteryCurrentMa < -900) {
            recs += "Elevated discharge current (${s.batteryCurrentMa} mA). Check screen brightness or background sync."
        }

        if (s.recentExitReasons.any { it.contains("LOW_MEMORY") || it.contains("CRASH") || it.contains("ANR") }) {
            recs += "Recent abnormal process exit detected: ${s.recentExitReasons.first()}."
        }

        val summary = if (recs.isEmpty()) {
            "All subsystems nominal (${s.batteryTempC}°C, ${s.ramAvailableMb} MB free RAM, ${"%.1f".format(s.storageFreeGb)} GB free)."
        } else {
            recs.first()
        }
        if (recs.isEmpty()) {
            recs += "Dimensity NPU & memory headroom are optimal for full-speed inference."
        }

        return DiagnosticsAdvice(severity = severity, summary = summary, recommendations = recs)
    }

    private fun reasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "NATIVE_CRASH"
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_STOP"
        else -> "EXIT_$reason"
    }
}
