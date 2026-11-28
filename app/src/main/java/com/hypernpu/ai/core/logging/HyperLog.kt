package com.hypernpu.ai.core.logging

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class LogLevel { DEBUG, INFO, WARN, ERROR }

data class LogEntry(
    val timestamp: String,
    val level: LogLevel,
    val tag: String,
    val message: String
) {
    fun formatLine(): String = "$timestamp [${level.name.first()}] [$tag] $message"
}

/**
 * Persistent + in-memory structured logger for HyperNPU.
 * Writes to logcat (tag "HyperNPU") AND Android/data/com.hypernpu.ai/files/logs/hypernpu.log.
 */
object HyperLog {

    private const val LOGCAT_TAG = "HyperNPU"
    private const val MAX_MEMORY_ENTRIES = 500
    private const val MAX_FILE_BYTES = 2L * 1024L * 1024L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private var logFile: File? = null
    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries: StateFlow<List<LogEntry>> = _entries.asStateFlow()

    fun init(context: Context) {
        val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "logs").apply { mkdirs() }
        val file = File(dir, "hypernpu.log")
        if (file.exists() && file.length() > MAX_FILE_BYTES) {
            file.writeText("--- Log rotated at ${Date()} ---\n")
        }
        logFile = file
        i("Core", "HyperLog initialized -> ${file.absolutePath}")
    }

    fun getLogFilePath(): String = logFile?.absolutePath ?: "not initialized"

    fun d(tag: String, msg: String) = record(LogLevel.DEBUG, tag, msg, null)
    fun i(tag: String, msg: String) = record(LogLevel.INFO, tag, msg, null)
    fun w(tag: String, msg: String, tr: Throwable? = null) = record(LogLevel.WARN, tag, msg, tr)
    fun e(tag: String, msg: String, tr: Throwable? = null) = record(LogLevel.ERROR, tag, msg, tr)

    fun clear() {
        _entries.value = emptyList()
        scope.launch {
            runCatching { logFile?.writeText("") }
        }
    }

    fun exportText(): String = _entries.value.joinToString("\n") { it.formatLine() }

    private fun record(level: LogLevel, tag: String, msg: String, tr: Throwable?) {
        val fullMsg = if (tr != null) "$msg | ${tr.javaClass.simpleName}: ${tr.message}" else msg
        when (level) {
            LogLevel.DEBUG -> Log.d(LOGCAT_TAG, "[$tag] $fullMsg")
            LogLevel.INFO -> Log.i(LOGCAT_TAG, "[$tag] $fullMsg")
            LogLevel.WARN -> Log.w(LOGCAT_TAG, "[$tag] $fullMsg", tr)
            LogLevel.ERROR -> Log.e(LOGCAT_TAG, "[$tag] $fullMsg", tr)
        }

        val entry = LogEntry(
            timestamp = synchronized(timeFormat) { timeFormat.format(Date()) },
            level = level,
            tag = tag,
            message = fullMsg
        )

        synchronized(this) {
            val updated = (_entries.value + entry).takeLast(MAX_MEMORY_ENTRIES)
            _entries.value = updated
        }

        val line = entry.formatLine() + "\n"
        scope.launch {
            runCatching { logFile?.appendText(line) }
        }
    }
}
