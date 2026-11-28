package com.hypernpu.ai.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.hypernpu.ai.AppContainer
import com.hypernpu.ai.R
import com.hypernpu.ai.ui.components.LogViewerSheet
import com.hypernpu.ai.ui.components.ModelManagerSheet
import com.hypernpu.ai.ui.screens.ChatScreen
import com.hypernpu.ai.ui.screens.CurateScreen
import com.hypernpu.ai.ui.screens.DiagnosticsScreen
import com.hypernpu.ai.ui.screens.SearchScreen
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HyperNpuRoot(container: AppContainer) {
    val context = LocalContext.current
    val arbiterState by container.arbiter.state.collectAsState()
    var selectedTab by remember { mutableIntStateOf(0) }
    var showModelSheet by remember { mutableStateOf(false) }
    var showLogsSheet by remember { mutableStateOf(false) }

    val mediaPermissions = remember {
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
            )
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES
            )
            else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    var hasMediaPermission by remember {
        mutableStateOf(hasGalleryAccess(context))
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasMediaPermission = hasGalleryAccess(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        hasMediaPermission = hasGalleryAccess(context)
    }

    LaunchedEffect(Unit) {
        while (true) {
            container.arbiter.refreshMetrics()
            delay(5000L)
        }
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Image(
                                painter = painterResource(id = R.drawable.ic_hypernpu_logo),
                                contentDescription = "HyperNPU Logo",
                                modifier = Modifier.size(28.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text("HyperNPU", fontWeight = FontWeight.Bold)
                                val subtitle = if (arbiterState.isBusy) {
                                    "BUSY: ${arbiterState.busyTaskLabel} • ${arbiterState.availableRamMb}MB RAM"
                                } else {
                                    "${arbiterState.activeWorkload.label} • ${arbiterState.availableRamMb}MB RAM • ${arbiterState.thermalLabel}"
                                }
                                Text(
                                    subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = { showLogsSheet = true }) {
                            Icon(Icons.Default.Terminal, contentDescription = "Logs")
                        }
                        IconButton(onClick = { showModelSheet = true }) {
                            Icon(Icons.Default.Storage, contentDescription = "Model Manager")
                        }
                    }
                )
            },
            bottomBar = {
                NavigationBar {
                    NavigationBarItem(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        icon = { Icon(Icons.Default.AutoFixHigh, contentDescription = "Curate") },
                        label = { Text("Curate") }
                    )
                    NavigationBarItem(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        icon = { Icon(Icons.Default.Search, contentDescription = "Search") },
                        label = { Text("Search") }
                    )
                    NavigationBarItem(
                        selected = selectedTab == 2,
                        onClick = { selectedTab = 2 },
                        icon = { Icon(Icons.Default.Memory, contentDescription = "Diagnostics") },
                        label = { Text("Device") }
                    )
                    NavigationBarItem(
                        selected = selectedTab == 3,
                        onClick = { selectedTab = 3 },
                        icon = { Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = "Assistant") },
                        label = { Text("Chat") }
                    )
                }
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
            ) {
                if (selectedTab in listOf(0, 1)) {
                    if (!hasMediaPermission) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondary.copy(alpha = 0.2f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    "Gallery permission needed for Smart Curation & Search.",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f)
                                )
                                androidx.compose.material3.TextButton(
                                    onClick = { permissionLauncher.launch(mediaPermissions) }
                                ) {
                                    Text("Grant")
                                }
                            }
                        }
                    } else if (hasPartialGalleryOnly(context)) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondary.copy(alpha = 0.14f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "Partial gallery access (selected photos only).",
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.weight(1f)
                                )
                                androidx.compose.material3.TextButton(
                                    onClick = {
                                        val intent = Intent(
                                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            Uri.fromParts("package", context.packageName, null)
                                        )
                                        context.startActivity(intent)
                                    }
                                ) {
                                    Text("Full Access", maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                }

                when (selectedTab) {
                    0 -> CurateScreen(
                        curationEngine = container.smartCurationEngine,
                        hasPermission = hasMediaPermission,
                        onRequestPermission = { permissionLauncher.launch(mediaPermissions) }
                    )
                    1 -> SearchScreen(
                        visualRagEngine = container.visualRagEngine,
                        hasPermission = hasMediaPermission,
                        onRequestPermission = { permissionLauncher.launch(mediaPermissions) }
                    )
                    2 -> DiagnosticsScreen(
                        diagnosticsEngine = container.diagnosticsEngine,
                        toolRegistry = container.toolRegistry
                    )
                    3 -> ChatScreen(
                        toolRegistry = container.toolRegistry,
                        modelRepository = container.modelRepository,
                        llmEngine = container.llmEngine,
                        chatHistoryStore = container.chatHistoryStore,
                        appScope = container.appScope,
                        onOpenModelManager = { showModelSheet = true },
                        onNavigateTab = { tab ->
                            selectedTab = when (tab) {
                                "curate" -> 0
                                "search" -> 1
                                "diagnostics" -> 2
                                else -> 3
                            }
                        }
                    )
                }
            }
        }

        if (showModelSheet) {
            ModelManagerSheet(
                modelRepository = container.modelRepository,
                onDismiss = { showModelSheet = false }
            )
        }

        if (showLogsSheet) {
            LogViewerSheet(onDismiss = { showLogsSheet = false })
        }
    }
}

private fun hasGalleryAccess(context: android.content.Context): Boolean {
    val full = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
    } else {
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }
    val partial = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED
    } else false
    return full || partial
}

private fun hasPartialGalleryOnly(context: android.content.Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return false
    val full = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
    val partial = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED
    return !full && partial
}
