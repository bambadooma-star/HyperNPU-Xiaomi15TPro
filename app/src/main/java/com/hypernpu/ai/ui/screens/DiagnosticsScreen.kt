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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hypernpu.ai.diagnostics.DiagnosticsEngine
import com.hypernpu.ai.ui.theme.AmberWarn
import com.hypernpu.ai.ui.theme.CoralAlert
import com.hypernpu.ai.ui.theme.EmeraldOk

@Composable
fun DiagnosticsScreen(diagnosticsEngine: DiagnosticsEngine) {
    var snapshot by remember { mutableStateOf(diagnosticsEngine.collectSnapshot()) }
    val advice = remember(snapshot) { diagnosticsEngine.analyzeDeterministic(snapshot) }

    val severityColor = when (advice.severity) {
        "CRITICAL" -> CoralAlert
        "WARNING" -> AmberWarn
        else -> EmeraldOk
    }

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
            Column {
                Text("Hardware Telemetry", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(
                    "${snapshot.manufacturer} ${snapshot.deviceModel} • SoC: ${snapshot.socModel}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Button(onClick = { snapshot = diagnosticsEngine.collectSnapshot() }) {
                Text("Refresh")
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
            lines = listOf(
                "Level: ${snapshot.batteryPercent}% (${if (snapshot.batteryCharging) "Charging" else "Discharging"})",
                "Temperature: ${snapshot.batteryTempC} °C • Health: ${snapshot.batteryHealth}",
                "Voltage: ${snapshot.batteryVoltageMv} mV • Current: ${snapshot.batteryCurrentMa} mA"
            )
        )

        MetricCard(
            title = "Memory & Thermal Governance",
            lines = listOf(
                "RAM Free: ${snapshot.ramAvailableMb} MB / ${snapshot.ramTotalMb} MB (${snapshot.ramUsedPercent}% used)",
                "Low Memory Flag: ${snapshot.lowMemory}",
                "Thermal Status: ${snapshot.thermalLabel} (Headroom: ${"%.2f".format(snapshot.thermalHeadroom)})"
            )
        )

        MetricCard(
            title = "Storage & Process Stability",
            lines = listOf(
                "Internal Free: ${"%.1f".format(snapshot.storageFreeGb)} GB / ${"%.1f".format(snapshot.storageTotalGb)} GB",
                "Recent Exit Reasons: ${if (snapshot.recentExitReasons.isEmpty()) "None" else snapshot.recentExitReasons.joinToString("; ")}"
            )
        )
    }
}

@Composable
private fun MetricCard(title: String, lines: List<String>) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
            lines.forEach { line ->
                Text(line, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
