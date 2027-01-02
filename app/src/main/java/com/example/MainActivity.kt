package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CropFree
import androidx.compose.material.icons.filled.Preview
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.AiBrushViewModel
import com.example.ui.CalibrationScreen
import com.example.ui.PreviewScreen
import com.example.ui.ProviderSettingsSheet
import com.example.ui.StudioScreen
import com.example.ui.StudioTab
import com.example.ui.theme.AiBrushTheme

class MainActivity : ComponentActivity() {

    private val viewModel: AiBrushViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIntentIfFunnel(intent)
        setContent {
            AiBrushTheme {
                AiBrushApp(
                    viewModel = viewModel,
                    onAutoMinimize = { moveTaskToBack(true) },
                    onExitApp = {
                        viewModel.stopDrawing()
                        finish()
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntentIfFunnel(intent)
    }

    private fun handleIntentIfFunnel(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val data = intent.data ?: return
        if (data.scheme.equals("aibrush", ignoreCase = true) &&
            data.host.equals("funnel", ignoreCase = true)
        ) {
            viewModel.handleFunnelDeepLink(data.toString())
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiBrushApp(
    viewModel: AiBrushViewModel,
    onAutoMinimize: () -> Unit,
    onExitApp: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val executionStatus by viewModel.executionStatus.collectAsStateWithLifecycle()
    val accessibilityConnected by viewModel.accessibilityConnected.collectAsStateWithLifecycle()
    val floatingBrushEnabled by viewModel.floatingBrushEnabled.collectAsStateWithLifecycle()
    val mcpState by viewModel.mcpState.collectAsStateWithLifecycle()
    val funnelConfig by viewModel.funnelConfig.collectAsStateWithLifecycle()
    val embeddedTailscaleState by viewModel.embeddedTailscaleState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(uiState.feedbackMessage) {
        val msg = uiState.feedbackMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.dismissFeedback()
    }

    LaunchedEffect(uiState.shouldAutoMinimize) {
        if (uiState.shouldAutoMinimize) {
            viewModel.consumeAutoMinimize()
            onAutoMinimize()
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "AI Brush",
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                ),
                actions = {
                    IconButton(
                        onClick = { viewModel.openSettings(true) },
                        modifier = Modifier.testTag("top_settings_button")
                    ) {
                        Icon(Icons.Default.Tune, contentDescription = "Pengaturan Provider AI")
                    }
                    IconButton(
                        onClick = onExitApp,
                        modifier = Modifier.testTag("top_exit_button")
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Keluar")
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surface
            ) {
                NavigationBarItem(
                    selected = uiState.activeTab == StudioTab.STUDIO,
                    onClick = { viewModel.selectTab(StudioTab.STUDIO) },
                    icon = { Icon(Icons.Default.Brush, contentDescription = "Studio") },
                    label = { Text(StudioTab.STUDIO.label) },
                    modifier = Modifier.testTag("nav_studio")
                )
                NavigationBarItem(
                    selected = uiState.activeTab == StudioTab.CALIBRATION,
                    onClick = { viewModel.selectTab(StudioTab.CALIBRATION) },
                    icon = { Icon(Icons.Default.CropFree, contentDescription = "Kalibrasi") },
                    label = { Text(StudioTab.CALIBRATION.label) },
                    modifier = Modifier.testTag("nav_calibration")
                )
                NavigationBarItem(
                    selected = uiState.activeTab == StudioTab.PREVIEW,
                    onClick = { viewModel.selectTab(StudioTab.PREVIEW) },
                    icon = { Icon(Icons.Default.Preview, contentDescription = "Preview") },
                    label = { Text(StudioTab.PREVIEW.label) },
                    modifier = Modifier.testTag("nav_preview")
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (uiState.activeTab) {
                StudioTab.STUDIO -> StudioScreen(
                    uiState = uiState,
                    executionStatus = executionStatus,
                    accessibilityConnected = accessibilityConnected,
                    floatingBrushEnabled = floatingBrushEnabled,
                    mcpState = mcpState,
                    funnelConfig = funnelConfig,
                    embeddedTailscaleState = embeddedTailscaleState,
                    onPromptChange = viewModel::setThemePrompt,
                    onBudgetModeChange = viewModel::setBudgetMode,
                    onArtStyleChange = viewModel::setArtStyle,
                    onImportReference = viewModel::importReferenceAndTrace,
                    onTemplateUrlChange = viewModel::setTemplateUrl,
                    onDecodeTemplateUrl = viewModel::decodeTemplateFromUrl,
                    onUseSavedTemplate = viewModel::useSavedTemplate,
                    onWarpChange = viewModel::setWarpToFillCanvas,
                    onClearTemplateUrl = viewModel::clearTemplateUrl,
                    onRunAiPlan = viewModel::runAiVisionPlan,
                    onRunFallback = { viewModel.generateFallbackPreview(uiState.themePrompt, switchTab = true) },
                    onOpenCalibration = { viewModel.selectTab(StudioTab.CALIBRATION) },
                    onOpenSettings = { viewModel.openSettings(true) },
                    onToggleFloatingBrush = viewModel::toggleFloatingBrush,
                    onToggleMcp = viewModel::toggleMcpServer,
                    onToggleFunnel = viewModel::toggleFunnelMode,
                    onFunnelUrlChange = viewModel::updateFunnelUrl,
                    onFunnelHostnameChange = viewModel::updateFunnelHostname,
                    onAuthKeyInputChange = viewModel::updateTailscaleAuthKeyInput,
                    onStartEmbeddedFunnel = viewModel::startEmbeddedTailscaleFunnel,
                    onStopEmbeddedFunnel = viewModel::stopEmbeddedTailscaleFunnel,
                    onResetEmbeddedState = viewModel::resetEmbeddedTailscaleState,
                    onRotateMcpToken = viewModel::rotateMcpToken,
                    onAcceptPendingFunnelUrl = viewModel::acceptPendingFunnelUrl,
                    onDismissPendingFunnelUrl = viewModel::dismissPendingFunnelUrl,
                    onVerifyFunnel = viewModel::verifyFunnelConnection,
                    onPauseResume = viewModel::pauseOrResume,
                    onStop = viewModel::stopDrawing
                )
                StudioTab.CALIBRATION -> CalibrationScreen(
                    uiState = uiState,
                    onPickScreenshot = viewModel::loadAndAnalyzeScreenshot,
                    onUpdateCanvas = viewModel::updateCanvasRect,
                    onUpdateMarker = viewModel::updateMarker,
                    onUpdateSliderRect = viewModel::updateSliderRect,
                    onAddForbiddenZone = viewModel::addForbiddenZone,
                    onClearForbiddenZones = viewModel::clearForbiddenZones,
                    onApplyRobloxPreset = viewModel::applyRobloxSpeedDrawPreset,
                    onConfirmSave = viewModel::confirmAndSaveCalibration,
                    onReset = viewModel::resetCalibration,
                    onSelectDrawRegionPreset = viewModel::selectDrawRegionPreset,
                    onSetCustomDrawRegionScreen = viewModel::setCustomDrawRegionFromScreen
                )
                StudioTab.PREVIEW -> PreviewScreen(
                    uiState = uiState,
                    onDrawNow = viewModel::startDrawingOnScreen,
                    onRetry = {
                        when {
                            uiState.plan?.isAiGenerated == true -> viewModel.runAiVisionPlan()
                            uiState.importedField != null -> viewModel.retraceImportedReference()
                            else -> viewModel.generateFallbackPreview(uiState.themePrompt, switchTab = true)
                        }
                    },
                    onToggleScaffold = viewModel::toggleScaffoldOverlay,
                    onToggleTarget = viewModel::toggleTargetComparison,
                    onPreviewModeChange = viewModel::setPreviewDisplayMode
                )
            }
        }
    }

    if (uiState.showSettingsSheet) {
        ProviderSettingsSheet(
            provider = uiState.provider,
            visionStatus = uiState.visionStatus,
            onUpdateProvider = viewModel::updateProvider,
            onApply9Router = viewModel::apply9RouterPreset,
            onTestConnection = viewModel::testConnectionAndVision,
            onDismiss = { viewModel.openSettings(false) }
        )
    }
}
