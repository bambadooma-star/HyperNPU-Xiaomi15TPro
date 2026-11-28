package com.hypernpu.ai.ui.screens

import android.app.Activity
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.hypernpu.ai.rag.GalleryIndexWorker
import com.hypernpu.ai.rag.ScoredPhoto
import com.hypernpu.ai.rag.VisualRagEngine
import com.hypernpu.ai.ui.theme.CoralAlert
import com.hypernpu.ai.vision.DateRangeFilter
import kotlinx.coroutines.launch

@Composable
fun SearchScreen(
    visualRagEngine: VisualRagEngine,
    hasPermission: Boolean,
    onRequestPermission: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var dateFilter by remember { mutableStateOf(DateRangeFilter.ALL) }
    var indexedCount by remember { mutableIntStateOf(visualRagEngine.getIndexedCount()) }
    var results by remember { mutableStateOf<List<ScoredPhoto>>(emptyList()) }
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var showTrashWarning by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("Index photos on-device for sub-20ms semantic & metadata search.") }
    var isIndexing by remember { mutableStateOf(false) }

    val trashLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val trashed = selectedIds
            visualRagEngine.removeFromIndex(trashed)
            results = results.filterNot { it.photo.mediaId in trashed }
            indexedCount = visualRagEngine.getIndexedCount()
            selectedIds = emptySet()
            statusText = "Moved ${trashed.size} photo(s) to Android Trash (30-day recovery)."
        } else {
            statusText = "Trash request cancelled."
        }
    }

    fun runSearch() {
        scope.launch {
            val res = visualRagEngine.search(query)
            results = res.results
            selectedIds = emptySet()
            statusText = "${res.results.size} hits in ${res.latencyMs}ms (${res.modeLabel})"
        }
    }

    if (showTrashWarning && selectedIds.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { showTrashWarning = false },
            title = { Text("Move ${selectedIds.size} photo(s) to Trash?", fontWeight = FontWeight.Bold) },
            text = {
                Text("Warning: You selected ${selectedIds.size} item(s) from Search results. They will be moved to Android Trash (recoverable for 30 days).")
            },
            dismissButton = {
                TextButton(onClick = { showTrashWarning = false }) {
                    Text("Cancel")
                }
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = CoralAlert),
                    onClick = {
                        showTrashWarning = false
                        val uris = results
                            .filter { it.photo.mediaId in selectedIds }
                            .map { Uri.parse(it.photo.uri) }
                        if (uris.isNotEmpty()) {
                            val sender = visualRagEngine.buildTrashIntentSender(uris)
                            trashLauncher.launch(IntentSenderRequest.Builder(sender).build())
                        }
                    }
                ) {
                    Text("Move ${selectedIds.size} to Trash")
                }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Visual RAG Search", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("$indexedCount indexed", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("e.g. screenshot, blurry, september, צילום מסך") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { runSearch() }),
                    trailingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DateRangeFilter.entries.forEach { f ->
                        FilterChip(
                            selected = dateFilter == f,
                            onClick = { dateFilter = f },
                            label = { Text(f.label, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { runSearch() }) {
                        Text("Search", maxLines = 1, softWrap = false)
                    }
                    OutlinedButton(
                        enabled = !isIndexing,
                        onClick = {
                            if (!hasPermission) {
                                onRequestPermission()
                                return@OutlinedButton
                            }
                            isIndexing = true
                            statusText = "Indexing (${dateFilter.label}) on NPU..."
                            scope.launch {
                                val res = visualRagEngine.indexNewPhotos(maxNew = 300, dateFilter = dateFilter)
                                indexedCount = visualRagEngine.getIndexedCount()
                                statusText = res.fold(
                                    onSuccess = { added -> "Indexed $added new photos (Total: $indexedCount)." },
                                    onFailure = { err -> "Indexing paused: ${err.message}" }
                                )
                                isIndexing = false
                            }
                        }
                    ) {
                        Text(if (isIndexing) "Indexing..." else "Index", maxLines = 1, softWrap = false)
                    }
                    OutlinedButton(onClick = {
                        GalleryIndexWorker.scheduleOvernight(context)
                        statusText = "Overnight WorkManager job scheduled (Charging + Idle)."
                    }) {
                        Text("Overnight", maxLines = 1, softWrap = false)
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(statusText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

                if (results.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Selected: ${selectedIds.size} / ${results.size}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = if (selectedIds.isNotEmpty()) CoralAlert else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = {
                                selectedIds = if (selectedIds.size < results.size) {
                                    results.map { it.photo.mediaId }.toSet()
                                } else {
                                    emptySet()
                                }
                            }) {
                                Text(if (selectedIds.size < results.size) "Select All" else "Clear", maxLines = 1, softWrap = false)
                            }
                            if (selectedIds.isNotEmpty()) {
                                Button(
                                    colors = ButtonDefaults.buttonColors(containerColor = CoralAlert),
                                    onClick = { showTrashWarning = true }
                                ) {
                                    Icon(Icons.Default.DeleteOutline, contentDescription = null)
                                    Spacer(Modifier.padding(2.dp))
                                    Text("Trash ${selectedIds.size}", maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            contentPadding = PaddingValues(bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            items(results, key = { it.photo.mediaId }) { scored ->
                val isSelected = scored.photo.mediaId in selectedIds
                Box(
                    modifier = Modifier
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .border(
                            width = if (isSelected) 2.dp else 0.dp,
                            color = if (isSelected) CoralAlert else MaterialTheme.colorScheme.surface,
                            shape = RoundedCornerShape(10.dp)
                        )
                        .clickable {
                            selectedIds = if (isSelected) {
                                selectedIds - scored.photo.mediaId
                            } else {
                                selectedIds + scored.photo.mediaId
                            }
                        }
                ) {
                    AsyncImage(
                        model = scored.photo.uri,
                        contentDescription = scored.photo.displayName,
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
                            text = "${(scored.similarity * 100).toInt()}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                        )
                    }
                    if (isSelected) {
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
