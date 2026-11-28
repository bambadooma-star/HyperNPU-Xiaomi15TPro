package com.hypernpu.ai.ui.screens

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
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.hypernpu.ai.rag.GalleryIndexWorker
import com.hypernpu.ai.rag.ScoredPhoto
import com.hypernpu.ai.rag.VisualRagEngine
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
    var indexedCount by remember { mutableIntStateOf(visualRagEngine.getIndexedCount()) }
    var results by remember { mutableStateOf<List<ScoredPhoto>>(emptyList()) }
    var statusText by remember { mutableStateOf("Index photos on-device for sub-20ms semantic & metadata search.") }
    var isIndexing by remember { mutableStateOf(false) }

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
                    trailingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        scope.launch {
                            val res = visualRagEngine.search(query)
                            results = res.results
                            statusText = "${res.results.size} hits in ${res.latencyMs}ms (${res.modeLabel})"
                        }
                    }) {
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
                            statusText = "Indexing gallery on NPU..."
                            scope.launch {
                                val res = visualRagEngine.indexNewPhotos(maxNew = 300)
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
                Box(
                    modifier = Modifier
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(10.dp))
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
                }
            }
        }
    }
}
