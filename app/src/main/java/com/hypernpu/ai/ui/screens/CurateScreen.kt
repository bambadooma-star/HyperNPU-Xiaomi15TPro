package com.hypernpu.ai.ui.screens

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.hypernpu.ai.ui.components.DateFilterControls
import com.hypernpu.ai.ui.theme.CoralAlert
import com.hypernpu.ai.vision.CurationCandidate
import com.hypernpu.ai.vision.DateRangeSpec
import com.hypernpu.ai.vision.SmartCurationEngine
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun CurateScreen(
    curationEngine: SmartCurationEngine,
    hasPermission: Boolean,
    onRequestPermission: () -> Unit
) {
    val progress by curationEngine.progress.collectAsState()
    val scope = rememberCoroutineScope()
    var bottomPercent by remember { mutableFloatStateOf(20f) }
    var dateFilter by remember { mutableStateOf(DateRangeSpec()) }
    var scanLimit by remember { mutableIntStateOf(200) }
    var settingsExpanded by remember { mutableStateOf(true) }
    var candidates by remember { mutableStateOf<List<CurationCandidate>>(emptyList()) }
    var summaryLine by remember { mutableStateOf("Tap Scan Gallery to detect blurry, dark & burst duplicates.") }

    val trashLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val trashedIds = candidates.filter { it.selectedForTrash }.map { it.mediaId }.toSet()
            candidates = candidates.filterNot { it.mediaId in trashedIds }
            summaryLine = "Moved ${trashedIds.size} photos to Android Trash (30-day recovery)."
        } else {
            summaryLine = "Trash request cancelled."
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(12.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { settingsExpanded = !settingsExpanded },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Smart Curation",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            "Bottom ${bottomPercent.roundToInt()}% • ${dateFilter.summaryLabel()} • Max $scanLimit",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(onClick = { settingsExpanded = !settingsExpanded }) {
                        Icon(
                            imageVector = if (settingsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (settingsExpanded) "Minimize Settings" else "Expand Settings"
                        )
                    }
                }

                AnimatedVisibility(visible = settingsExpanded) {
                    Column {
                        Slider(
                            value = bottomPercent,
                            onValueChange = { bottomPercent = it },
                            valueRange = 5f..50f,
                            steps = 8
                        )
                        DateFilterControls(spec = dateFilter, onChange = { dateFilter = it })
                        Spacer(Modifier.height(6.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Max:", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            listOf(50, 200, 500, 1000).forEach { limit ->
                                FilterChip(
                                    selected = scanLimit == limit,
                                    onClick = { scanLimit = limit },
                                    label = { Text("$limit", style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false) }
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(6.dp))
                Text(
                    summaryLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !progress.isScanning,
                        onClick = {
                            if (!hasPermission) {
                                onRequestPermission()
                                return@Button
                            }
                            scope.launch {
                                val res = curationEngine.scanGallery(
                                    bottomPercent = bottomPercent.roundToInt(),
                                    maxPhotosToScan = scanLimit,
                                    dateFilter = dateFilter
                                )
                                res.fold(
                                    onSuccess = { r ->
                                        candidates = r.flagged
                                        if (r.flagged.isNotEmpty()) settingsExpanded = false
                                        val mb = r.reclaimableBytes / (1024.0 * 1024.0)
                                        summaryLine = if (progress.stageLabel == "Stopped by user") {
                                            "Scan stopped (${r.totalScanned} scanned)."
                                        } else {
                                            "Scanned ${r.totalScanned} • Flagged ${r.flagged.size} (${r.burstDuplicatesCount} bursts) • ~${"%.1f".format(mb)} MB"
                                        }
                                    },
                                    onFailure = { err ->
                                        summaryLine = "Scan paused: ${err.message}"
                                    }
                                )
                            }
                        }
                    ) {
                        Text(if (progress.isScanning) "Scanning..." else "Scan Gallery", maxLines = 1, softWrap = false)
                    }

                    if (progress.isScanning) {
                        Button(
                            colors = ButtonDefaults.buttonColors(containerColor = CoralAlert),
                            onClick = { curationEngine.cancelScan() }
                        ) {
                            Text("Stop", maxLines = 1, softWrap = false)
                        }
                    }

                    val selectedCount = candidates.count { it.selectedForTrash }
                    if (candidates.isNotEmpty()) {
                        OutlinedButton(onClick = {
                            val selectAll = selectedCount < candidates.size
                            candidates = candidates.map { it.copy(selectedForTrash = selectAll) }
                        }) {
                            Text(if (selectedCount < candidates.size) "All" else "None", maxLines = 1, softWrap = false)
                        }
                    }
                    if (selectedCount > 0) {
                        Button(
                            colors = ButtonDefaults.buttonColors(containerColor = CoralAlert),
                            onClick = {
                                val uris = candidates.filter { it.selectedForTrash }.map { it.uri }
                                val sender = curationEngine.buildTrashIntentSender(uris)
                                trashLauncher.launch(IntentSenderRequest.Builder(sender).build())
                            }
                        ) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = null)
                            Spacer(Modifier.padding(2.dp))
                            Text("Trash $selectedCount", maxLines = 1, softWrap = false)
                        }
                    }
                }

                if (progress.isScanning) {
                    Spacer(Modifier.height(8.dp))
                    val frac = if (progress.total > 0) progress.processed.toFloat() / progress.total else 0f
                    LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                    Text(
                        "${progress.stageLabel} (${progress.processed}/${progress.total})",
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            contentPadding = PaddingValues(bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            items(candidates, key = { it.mediaId }) { item ->
                Box(
                    modifier = Modifier
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .border(
                            width = if (item.selectedForTrash) 2.dp else 0.dp,
                            color = if (item.selectedForTrash) CoralAlert else MaterialTheme.colorScheme.surface,
                            shape = RoundedCornerShape(10.dp)
                        )
                        .clickable {
                            candidates = candidates.map {
                                if (it.mediaId == item.mediaId) it.copy(selectedForTrash = !it.selectedForTrash) else it
                            }
                        }
                ) {
                    AsyncImage(
                        model = item.uri,
                        contentDescription = item.displayName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.background.copy(alpha = 0.78f),
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(4.dp)
                    ) {
                        Text(
                            text = item.reasons.firstOrNull() ?: "LOW",
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                        )
                    }
                    if (item.selectedForTrash) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = "Selected",
                            tint = CoralAlert,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(4.dp)
                        )
                    }
                }
            }
        }
    }
}
