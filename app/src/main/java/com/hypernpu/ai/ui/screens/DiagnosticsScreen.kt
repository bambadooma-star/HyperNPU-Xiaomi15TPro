package com.hypernpu.ai.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hypernpu.ai.diagnostics.DiagnosticsEngine
import com.hypernpu.ai.llm.LocalToolRegistry
import com.hypernpu.ai.ui.theme.AmberWarn
import com.hypernpu.ai.ui.theme.CoralAlert
import com.hypernpu.ai.ui.theme.EmeraldOk
import kotlinx.coroutines.launch

@Composable
fun DiagnosticsScreen(
    diagnosticsEngine: DiagnosticsEngine,
    toolRegistry: LocalToolRegistry
) {
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf(diagnosticsEngine.collectSnapshot()) }
    val advice = remember(snapshot) { diagnosticsEngine.analyzeDeterministic(snapshot) }
    var aiAnalysis by remember { mutableStateOf<String?>(null) }
    var isAnalyzing by remember { mutableStateOf(false) }

    val severityColor = when (advice.severity) {
        "CRITICAL" -> CoralAlert
        "WARNING" -> AmberWarn
        else -> EmeraldOk
    }

    val storageUsedFrac = if (snapshot.storageTotalGb > 0) {
        ((snapshot.storageTotalGb - snapshot.storageFreeGb) / snapshot.storageTotalGb).toFloat().coerceIn(0f, 1f)
    } else 0f

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Hardware Telemetry", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(
                    "${snapshot.manufacturer} ${snapshot.deviceModel} • SoC: ${snapshot.socModel}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Button(onClick = { snapshot = diagnosticsEngine.collectSnapshot() }) {
                Text("Refresh", maxLines = 1, softWrap = false)
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(14.dp)) {
                Text(
                    "Health Status: ${advice.severity}",
                    color = severityColor,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(4.dp))
                Text(advice.summary, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(6.dp))
                advice.recommendations.forEach { rec ->
                    Text("• $rec", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    enabled = !isAnalyzing,
                    onClick = {
                        isAnalyzing = true
                        scope.launch {
                            val res = toolRegistry.handleUserPrompt(
                                userMessage = "Analyze my phone battery, RAM, thermal status, and storage briefly.",
                                webEnabled = false,
                                npuOnly = true
                            )
                            aiAnalysis = res.replyText
                            isAnalyzing = false
                        }
                    }
                ) {
                    Text(if (isAnalyzing) "Analyzing on NPU..." else "Analyze with NPU AI")
                }
                aiAnalysis?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
            }
        }

        MetricCard(
            title = "Silicon & NPU",
            lines = listOf(
                "SoC: ${snapshot.socModel}",
                "Dimensity 9400+ / NPU 890 Profile: ${if (snapshot.isDimensity9400Plus) "Active (MT6991)" else "Generic ARM64 Fallback"}"
            )
        )

        MetricCard(
            title = "Battery & Power",
            progress = (snapshot.batteryPercent / 100f).coerceIn(0f, 1f),
            lines = listOf(
                "Level: ${snapshot.batteryPercent}% (${if (snapshot.batteryCharging) "Charging" else "Discharging"})",
                "Temperature: ${snapshot.batteryTempC} °C • Health: ${snapshot.batteryHealth}",
                "Voltage: ${snapshot.batteryVoltageMv} mV • Current: ${snapshot.batteryCurrentMa} mA"
            )
        )

        MetricCard(
            title = "Memory & Thermal Governance",
            progress = (snapshot.ramUsedPercent / 100f).coerceIn(0f, 1f),
            lines = listOf(
                "RAM Free: ${snapshot.ramAvailableMb} MB / ${snapshot.ramTotalMb} MB (${snapshot.ramUsedPercent}% used)",
                "Thermal Status: ${snapshot.thermalLabel} (Headroom: ${"%.2f".format(snapshot.thermalHeadroom)})"
            )
        )

        MetricCard(
            title = "Storage & Process Stability",
            progress = storageUsedFrac,
            lines = listOf(
                "Internal Free: ${"%.1f".format(snapshot.storageFreeGb)} GB / ${"%.1f".format(snapshot.storageTotalGb)} GB",
                "Recent Exit Reasons: ${if (snapshot.recentExitReasons.isEmpty()) "None" else snapshot.recentExitReasons.joinToString("; ")}"
            )
        )
    }
}

@Composable
private fun MetricCard(title: String, progress: Float? = null, lines: List<String>) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
            progress?.let {
                Spacer(Modifier.height(2.dp))
                LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(2.dp))
            }
            lines.forEach { line ->
                Text(line, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
