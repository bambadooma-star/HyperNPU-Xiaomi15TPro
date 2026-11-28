package com.hypernpu.ai.core.arbiter

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import com.hypernpu.ai.core.logging.HyperLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class WorkloadKind(val label: String) {
    NONE("Idle"),
    VISION_NPU("Vision (NPU 890)"),
    LLM_ENGINE("LLM (GPU/NPU)")
}

data class ArbiterState(
    val activeWorkload: WorkloadKind = WorkloadKind.NONE,
    val availableRamMb: Long = 0L,
    val totalRamMb: Long = 0L,
    val lowMemory: Boolean = false,
    val thermalStatus: Int = PowerManager.THERMAL_STATUS_NONE,
    val thermalLabel: String = "Nominal",
    val recommendedBatchSize: Int = 16,
    val lastEvictionReason: String? = null
)

/**
 * Dynamic Resource & Thermal Governance for Xiaomi 15T Pro (12GB LPDDR5X).
 * Enforces strict mutual exclusion between heavy Vision NPU pipelines and 2B-4B LLMs
 * to prevent Android lmkd OOM kills, and throttles batch sizes under thermal pressure.
 */
class ResourceArbiter(private val context: Context) {

    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var idleUnloadJob: Job? = null

    private var onEvictVision: (suspend () -> Unit)? = null
    private var onEvictLlm: (suspend () -> Unit)? = null

    private val _state = MutableStateFlow(readSystemState(WorkloadKind.NONE, null))
    val state: StateFlow<ArbiterState> = _state.asStateFlow()

    fun registerEvictionHooks(
        evictVision: suspend () -> Unit,
        evictLlm: suspend () -> Unit
    ) {
        onEvictVision = evictVision
        onEvictLlm = evictLlm
    }

    suspend fun acquireWorkload(requested: WorkloadKind): Result<ArbiterState> = mutex.withLock {
        val current = readSystemState(_state.value.activeWorkload, _state.value.lastEvictionReason)

        if (current.thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) {
            return Result.failure(
                IllegalStateException("Thermal throttling active (${current.thermalLabel}). Pausing heavy AI workload.")
            )
        }

        if (requested == WorkloadKind.LLM_ENGINE && (current.lowMemory || current.availableRamMb < MIN_RAM_FOR_LLM_MB)) {
            return Result.failure(
                IllegalStateException("Insufficient free RAM (${current.availableRamMb} MB) for LLM. Need >= $MIN_RAM_FOR_LLM_MB MB.")
            )
        }

        var evictionNote: String? = null
        if (current.activeWorkload != requested && current.activeWorkload != WorkloadKind.NONE) {
            when (current.activeWorkload) {
                WorkloadKind.VISION_NPU -> {
                    onEvictVision?.invoke()
                    evictionNote = "Unloaded Vision NPU to free memory for LLM"
                }
                WorkloadKind.LLM_ENGINE -> {
                    onEvictLlm?.invoke()
                    evictionNote = "Unloaded LLM to free memory for Vision NPU"
                }
                WorkloadKind.NONE -> Unit
            }
        }

        val updated = readSystemState(requested, evictionNote ?: current.lastEvictionReason)
        _state.value = updated
        HyperLog.i("Arbiter", "Acquired ${requested.label} | RAM=${updated.availableRamMb}MB | Thermal=${updated.thermalLabel}")
        scheduleIdleUnload(requested)
        Result.success(updated)
    }

    fun touchActivity() {
        val active = _state.value.activeWorkload
        if (active != WorkloadKind.NONE) {
            scheduleIdleUnload(active)
        }
    }

    suspend fun releaseAll(reason: String? = "Idle timeout") = mutex.withLock {
        idleUnloadJob?.cancel()
        onEvictVision?.invoke()
        onEvictLlm?.invoke()
        _state.value = readSystemState(WorkloadKind.NONE, reason)
    }

    fun refreshMetrics(): ArbiterState {
        val updated = readSystemState(_state.value.activeWorkload, _state.value.lastEvictionReason)
        _state.value = updated
        return updated
    }

    private fun scheduleIdleUnload(kind: WorkloadKind) {
        idleUnloadJob?.cancel()
        if (kind == WorkloadKind.NONE) return
        idleUnloadJob = scope.launch {
            delay(IDLE_TIMEOUT_MS)
            releaseAll("Auto-unloaded ${kind.label} after 60s idle")
        }
    }

    private fun readSystemState(active: WorkloadKind, evictionReason: String?): ArbiterState {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)

        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            pm.currentThermalStatus
        } else {
            PowerManager.THERMAL_STATUS_NONE
        }

        val (thermalLabel, batchSize) = when (thermal) {
            PowerManager.THERMAL_STATUS_NONE, PowerManager.THERMAL_STATUS_LIGHT -> "Nominal" to 16
            PowerManager.THERMAL_STATUS_MODERATE -> "Warm (Throttled)" to 8
            PowerManager.THERMAL_STATUS_SEVERE -> "Hot (Severe)" to 2
            PowerManager.THERMAL_STATUS_CRITICAL,
            PowerManager.THERMAL_STATUS_EMERGENCY,
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "Critical" to 0
            else -> "Nominal" to 16
        }

        val mbDivisor = 1024L * 1024L
        return ArbiterState(
            activeWorkload = active,
            availableRamMb = memInfo.availMem / mbDivisor,
            totalRamMb = memInfo.totalMem / mbDivisor,
            lowMemory = memInfo.lowMemory,
            thermalStatus = thermal,
            thermalLabel = thermalLabel,
            recommendedBatchSize = batchSize,
            lastEvictionReason = evictionReason
        )
    }

    companion object {
        private const val MIN_RAM_FOR_LLM_MB = 2200L
        private const val IDLE_TIMEOUT_MS = 60_000L
    }
}
