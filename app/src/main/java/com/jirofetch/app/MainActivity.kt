package com.jirofetch.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ListAlt
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import com.jirofetch.app.ui.AppTab
import com.jirofetch.app.ui.MainViewModel
import com.jirofetch.app.ui.screens.FetchScreen
import com.jirofetch.app.ui.screens.QueueScreen
import com.jirofetch.app.ui.screens.SrtLabScreen
import com.jirofetch.app.ui.theme.FetchColors
import com.jirofetch.app.ui.theme.JiroFetchTheme

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    private val requestNotifPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        maybeAskNotificationPermission()
        handleIncomingIntent(intent)

        setContent {
            JiroFetchTheme {
                val ui by viewModel.ui.collectAsState()
                val snapshot by viewModel.extractionSnapshot.collectAsState()
                val tasks by viewModel.tasks.collectAsState()
                val library by viewModel.library.collectAsState()
                val snackbarHostState = remember { SnackbarHostState() }

                LaunchedEffect(ui.bannerMessage) {
                    val msg = ui.bannerMessage
                    if (!msg.isNullOrBlank()) {
                        snackbarHostState.showSnackbar(msg)
                        viewModel.clearBanner()
                    }
                }

                Scaffold(
                    containerColor = FetchColors.Canvas,
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                    topBar = {
                        CenterAlignedTopAppBar(
                            title = {
                                Text(
                                    "JiroFetch",
                                    style = MaterialTheme.typography.titleLarge,
                                    color = FetchColors.TextPrimary
                                )
                            },
                            colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                                containerColor = FetchColors.Surface
                            )
                        )
                    },
                    bottomBar = {
                        NavigationBar(containerColor = FetchColors.Surface) {
                            NavigationBarItem(
                                selected = ui.activeTab == AppTab.FETCH,
                                onClick = { viewModel.selectTab(AppTab.FETCH) },
                                icon = { Icon(Icons.Rounded.Download, contentDescription = null) },
                                label = { Text("Fetch") }
                            )
                            NavigationBarItem(
                                selected = ui.activeTab == AppTab.SRT_LAB,
                                onClick = { viewModel.selectTab(AppTab.SRT_LAB) },
                                icon = { Icon(Icons.Rounded.Subtitles, contentDescription = null) },
                                label = { Text("SRT Lab") }
                            )
                            NavigationBarItem(
                                selected = ui.activeTab == AppTab.QUEUE,
                                onClick = { viewModel.selectTab(AppTab.QUEUE) },
                                icon = { Icon(Icons.Rounded.ListAlt, contentDescription = null) },
                                label = { Text("Queue") }
                            )
                        }
                    }
                ) { padding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding)
                    ) {
                        when (ui.activeTab) {
                            AppTab.FETCH -> FetchScreen(
                                ui = ui,
                                snapshot = snapshot,
                                activeTasks = tasks,
                                extractor = viewModel.extractor,
                                onUrlChange = viewModel::updateUrlInput,
                                onExtract = { viewModel.extractFromUrl() },
                                onToggleWebView = { viewModel.toggleWebView() },
                                onModeChange = viewModel::setDownloadMode,
                                onSelectVideoOption = viewModel::selectVideoOption,
                                onSelectCaption = viewModel::selectCaptionTrack,
                                onToggleCleanMerge = { enabled ->
                                    viewModel.setStripSoundTags(enabled)
                                    viewModel.setSmartMerge(enabled)
                                },
                                onProbeHd = viewModel::probeHdQualities,
                                onStartDownload = viewModel::startSelectedDownload,
                                onOpenQueue = { viewModel.selectTab(AppTab.QUEUE) },
                                onOpenSrtLab = { viewModel.selectTab(AppTab.SRT_LAB) }
                            )

                            AppTab.SRT_LAB -> SrtLabScreen(
                                ui = ui,
                                onRawInputChange = viewModel::updateSrtRawInput,
                                onTitleChange = viewModel::updateSrtTitle,
                                onToggleStripSoundTags = viewModel::setStripSoundTags,
                                onToggleSmartMerge = viewModel::setSmartMerge,
                                onLoadFileUri = viewModel::loadTranscriptFromUri,
                                onCopySrt = viewModel::copyCleanSrt,
                                onSaveSrt = { viewModel.saveCleanSrt(shareAfter = false) },
                                onShareSrt = { viewModel.saveCleanSrt(shareAfter = true) }
                            )

                            AppTab.QUEUE -> QueueScreen(
                                tasks = tasks,
                                library = library,
                                onCancelTask = viewModel::cancelTask,
                                onRemoveTask = viewModel::removeTask,
                                onDeleteLibraryFile = viewModel::deleteLibraryFile,
                                onShowMessage = viewModel::showMessage
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            if (sharedText.isNotBlank()) {
                viewModel.extractFromUrl(sharedText)
            }
        }
    }

    private fun maybeAskNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                requestNotifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}
