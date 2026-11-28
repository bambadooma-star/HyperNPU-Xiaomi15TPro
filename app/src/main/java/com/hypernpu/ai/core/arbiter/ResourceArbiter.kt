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
    LLM_ENGINE("LLM (NPU 890)")
}

data class ArbiterState(
    val activeWorkload: WorkloadKind = WorkloadKind.NONE,
    val isBusy: Boolean = false,
    val busyTaskLabel: String? = null,
    val availableRamMb: Long = 0L,
    val totalRamMb: Long = 0L,
    val lowMemory: Boolean = false,
    val thermalStatus: Int = PowerManager.THERMAL_STATUS_NONE,
    val thermalLabel: String = "Nominal",
    val recommendedBatchSize: Int = 16,
    val lastEvictionReason: String? = null
)

/**
 * Dynamic Resource, Thermal & Mutual-Exclusion Governance for Xiaomi 15T Pro.
 * - Prevents concurrent Vision + LLM execution (blocks misuse while an NPU task is in-flight).
 * - Automatically unloads the previous model when switching between Vision and LLM.
 * - Auto-unloads idle models after 60s to keep RAM free.
 */
class ResourceArbiter(private val context: Context) {

    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var idleUnloadJob: Job? = null

    private var onEvictVision: (suspend () -> Unit)? = null
    private var onEvictLlm: (suspend () -> Unit)? = null

    private val _state = MutableStateFlow(readSystemState(WorkloadKind.NONE, false, null, null))
    val state: StateFlow<ArbiterState> = _state.asStateFlow()

    fun registerEvictionHooks(
        evictVision: suspend () -> Unit,
        evictLlm: suspend () -> Unit
    ) {
        onEvictVision = evictVision
        onEvictLlm = evictLlm
    }

    /**
     * Runs [block] under strict exclusive NPU ownership.
     * Refuses concurrent workloads while another task is active, and automatically
     * unloads any conflicting model before starting.
     */
    suspend fun <T> withExclusiveWorkload(
        kind: WorkloadKind,
        taskLabel: String,
        block: suspend () -> T
    ): Result<T> {
        val lockResult = mutex.withLock {
            if (_state.value.isBusy) {
                val running = _state.value.busyTaskLabel ?: _state.value.activeWorkload.label
                HyperLog.w("Arbiter", "Blocked '$taskLabel' because '$running' is still running")
                return@withLock Result.failure<Unit>(
                    IllegalStateException("NPU 890 is busy with '$running'. Wait for it to finish or tap Stop first.")
                )
            }
            acquireInternal(kind, isBusy = true, busyTaskLabel = taskLabel).map { Unit }
        }
        if (lockResult.isFailure) {
            return Result.failure(lockResult.exceptionOrNull()!!)
        }

        return try {
            Result.success(block())
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            mutex.withLock {
                val active = _state.value.activeWorkload
                _state.value = readSystemState(active, isBusy = false, busyTaskLabel = null, _state.value.lastEvictionReason)
                scheduleIdleUnload(active)
            }
        }
    }

    suspend fun acquireWorkload(requested: WorkloadKind): Result<ArbiterState> = mutex.withLock {
        if (_state.value.isBusy) {
            val running = _state.value.busyTaskLabel ?: _state.value.activeWorkload.label
            return@withLock Result.failure(
                IllegalStateException("NPU 890 is busy with '$running'. Wait for it to finish or tap Stop first.")
            )
        }
        acquireInternal(requested, isBusy = false, busyTaskLabel = null)
    }

    private suspend fun acquireInternal(
        requested: WorkloadKind,
        isBusy: Boolean,
        busyTaskLabel: String?
    ): Result<ArbiterState> {
        val current = readSystemState(_state.value.activeWorkload, isBusy, busyTaskLabel, _state.value.lastEvictionReason)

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
                    evictionNote = "Auto-unloaded Vision NPU to free memory for LLM"
                }
                WorkloadKind.LLM_ENGINE -> {
                    onEvictLlm?.invoke()
                    evictionNote = "Auto-unloaded LLM to free memory for Vision NPU"
                }
                WorkloadKind.NONE -> Unit
            }
            HyperLog.i("Arbiter", evictionNote ?: "Switched workload")
        }

        idleUnloadJob?.cancel()
        val updated = readSystemState(requested, isBusy, busyTaskLabel, evictionNote ?: current.lastEvictionReason)
        _state.value = updated
        HyperLog.i("Arbiter", "Acquired ${requested.label} (task=${busyTaskLabel ?: "idle"}) | RAM=${updated.availableRamMb}MB")
        if (!isBusy) scheduleIdleUnload(requested)
        return Result.success(updated)
    }

    fun touchActivity() {
        val st = _state.value
        if (st.activeWorkload != WorkloadKind.NONE && !st.isBusy) {
            scheduleIdleUnload(st.activeWorkload)
        }
    }

    suspend fun releaseAll(reason: String? = "Idle timeout") = mutex.withLock {
        if (_state.value.isBusy) return@withLock
        idleUnloadJob?.cancel()
        onEvictVision?.invoke()
        onEvictLlm?.invoke()
        _state.value = readSystemState(WorkloadKind.NONE, false, null, reason)
        HyperLog.i("Arbiter", "Released all models ($reason)")
    }

    fun refreshMetrics(): ArbiterState {
        val st = _state.value
        val updated = readSystemState(st.activeWorkload, st.isBusy, st.busyTaskLabel, st.lastEvictionReason)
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

    private fun readSystemState(
        active: WorkloadKind,
        isBusy: Boolean,
        busyTaskLabel: String?,
        evictionReason: String?
    ): ArbiterState {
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
            isBusy = isBusy,
            busyTaskLabel = busyTaskLabel,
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
