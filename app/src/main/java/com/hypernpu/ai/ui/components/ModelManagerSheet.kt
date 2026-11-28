package com.hypernpu.ai.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hypernpu.ai.core.models.ModelRepository
import com.hypernpu.ai.core.models.ModelRole
import com.hypernpu.ai.ui.theme.EmeraldOk
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelManagerSheet(
    modelRepository: ModelRepository,
    onDismiss: () -> Unit
) {
    val statuses by modelRepository.statuses.collectAsState()
    val downloadProgress by modelRepository.downloadProgress.collectAsState()
    val selectedLlmId by modelRepository.selectedLlmId.collectAsState()
    val orphanedFiles by modelRepository.orphanedFiles.collectAsState()
    val scope = rememberCoroutineScope()
    var statusMessage by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Model Manager",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Android/data/com.hypernpu.ai/files/models",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                val hasMissing = statuses.any { !it.installed && it.entry.downloadUrl.isNotBlank() }
                if (hasMissing) {
                    Button(
                        enabled = downloadProgress?.isDownloading != true,
                        onClick = {
                            scope.launch {
                                statusMessage = "Downloading all missing models..."
                                val summary = modelRepository.downloadAllMissing()
                                statusMessage = summary.joinToString(" | ")
                            }
                        }
                    ) {
                        Text("Download All", maxLines = 1, softWrap = false)
                    }
                }
            }

            statusMessage?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
            }
            if (orphanedFiles.count > 0) {
                Spacer(Modifier.height(6.dp))
                androidx.compose.material3.OutlinedButton(
                    enabled = downloadProgress?.isDownloading != true,
                    onClick = {
                        scope.launch {
                            val removed = modelRepository.deleteOrphanedModels()
                            statusMessage = "Cleaned $removed old model file(s)"
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        "Clean Old Models (${orphanedFiles.count} • ${"%.0f".format(orphanedFiles.totalMb)} MB)",
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
            downloadProgress?.let { dp ->
                if (dp.isDownloading) {
                    Spacer(Modifier.height(8.dp))
                    val frac = if (dp.totalBytes > 0) dp.bytesRead.toFloat() / dp.totalBytes else 0f
                    val pctText = if (dp.totalBytes > 0) "${(frac * 100).toInt()}% • " else ""
                    val totalText = if (dp.totalBytes > 0) " / ${dp.totalBytes / (1024 * 1024)} MB" else ""
                    LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                    Text(
                        "Downloading ${dp.modelId}: $pctText${dp.bytesRead / (1024 * 1024)} MB$totalText",
                        style = MaterialTheme.typography.labelSmall
                    )
                } else if (dp.error != null) {
                    Spacer(Modifier.height(6.dp))
                    Text("Download failed: ${dp.error}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                }
            }
            Spacer(Modifier.height(12.dp))
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.height(400.dp)
            ) {
                items(statuses, key = { it.entry.id }) { item ->
                    val isActiveLlm = item.installed && item.entry.role == ModelRole.LLM_LITERTLM &&
                        (selectedLlmId == item.entry.id || (selectedLlmId == null && modelRepository.getBestInstalledLlmModel()?.entry?.id == item.entry.id))
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    item.entry.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = if (item.installed) {
                                        if (isActiveLlm) "ACTIVE" else "INSTALLED"
                                    } else "${item.entry.sizeMb} MB",
                                    color = if (item.installed) EmeraldOk else MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Text(
                                "${item.entry.format} • Target: ${item.entry.accelerator}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                item.entry.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (!item.installed && item.entry.downloadUrl.isNotBlank()) {
                                    Button(
                                        enabled = downloadProgress?.isDownloading != true,
                                        onClick = {
                                            scope.launch {
                                                val res = modelRepository.downloadModel(item.entry)
                                                statusMessage = res.fold(
                                                    onSuccess = { "Downloaded ${item.entry.filename}" },
                                                    onFailure = { "Download error: ${it.message}" }
                                                )
                                            }
                                        }
                                    ) {
                                        Text("Download", maxLines = 1, softWrap = false)
                                    }
                                }
                                if (item.installed && item.entry.role == ModelRole.LLM_LITERTLM && !isActiveLlm) {
                                    Button(onClick = { modelRepository.selectLlmModel(item.entry.id) }) {
                                        Text("Use", maxLines = 1, softWrap = false)
                                    }
                                }
                                if (item.installed) {
                                    TextButton(onClick = {
                                        scope.launch {
                                            modelRepository.deleteModel(item.entry)
                                            statusMessage = "Removed ${item.entry.filename}"
                                        }
                                    }) {
                                        Text("Remove", color = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
