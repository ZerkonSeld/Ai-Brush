package com.example.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.composition.ContinuousScribbleTracer
import com.example.composition.DarknessGrid
import com.example.composition.HighResField
import com.example.composition.ScribbleEngine
import com.example.composition.ScribbleRasterizer
import com.example.composition.StrokeSimulator
import com.example.data.LocalPreferences
import com.example.domain.CalibrationMap
import com.example.domain.DecisionLogEntry
import com.example.domain.DrawBudgetMode
import com.example.domain.DrawPhase
import com.example.domain.ExecutionPlan
import com.example.domain.NormalizedPoint
import com.example.domain.NormalizedRect
import com.example.domain.ProviderConfig
import com.example.domain.RegionBox
import com.example.domain.SceneIR
import com.example.domain.VisionCheckResult
import com.example.execution.ExecutionBus
import com.example.network.OpenAiCompatibleProvider
import com.example.perception.PerceptionAnalyzer
import com.example.validation.StrokeValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

enum class StudioTab(val label: String) {
    STUDIO("Studio"),
    CALIBRATION("Kalibrasi"),
    PREVIEW("Preview")
}

data class AiBrushUiState(
    val activeTab: StudioTab = StudioTab.STUDIO,
    val themePrompt: String = "Profil samping pria berjanggut gaya scribble art",
    val budgetMode: DrawBudgetMode = DrawBudgetMode.KLEKI_ULTRA,
    val provider: ProviderConfig = ProviderConfig(),
    val visionStatus: VisionCheckResult = VisionCheckResult.Unknown,
    val showSettingsSheet: Boolean = false,
    val calibration: CalibrationMap = CalibrationMap(),
    val screenshotBitmap: Bitmap? = null,
    val isAnalyzingScreenshot: Boolean = false,
    val isGeneratingPlan: Boolean = false,
    val showInternalScaffoldInPreview: Boolean = false,
    val showTargetInPreview: Boolean = false,
    val plan: ExecutionPlan? = null,
    val previewBitmap: Bitmap? = null,
    val targetPreviewBitmap: Bitmap? = null,
    val importedField: HighResField? = null,
    val templateGuideName: String? = null,
    val templateCollection: List<String> = emptyList(),
    val templateUrl: String = "",
    val warpToFillCanvas: Boolean = false,
    val feedbackMessage: String? = null,
    val shouldAutoMinimize: Boolean = false,
    val pendingFunnelUrl: String? = null,
    val funnelVerifyState: com.example.mcp.McpFunnelVerifyState = com.example.mcp.McpFunnelVerifyState.Idle,
    val tailscaleAuthKeyInput: String = "",
    val artStyle: com.example.domain.DrawArtStyle = com.example.domain.DrawArtStyle.INK_REALISM,
    val previewDisplayMode: com.example.domain.PreviewDisplayMode = com.example.domain.PreviewDisplayMode.FINAL
)

class AiBrushViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = LocalPreferences(application)
    private val providerClient = OpenAiCompatibleProvider()
    private val embeddedTailscale = com.example.mcp.EmbeddedTailscaleManager(application)

    private val _uiState = MutableStateFlow(
        AiBrushUiState(
            provider = prefs.loadProvider(),
            calibration = prefs.loadCalibration() ?: CalibrationMap()
        )
    )
    val uiState: StateFlow<AiBrushUiState> = _uiState.asStateFlow()

    val executionStatus = ExecutionBus.status
    val accessibilityConnected = ExecutionBus.serviceConnected
    val floatingBrushEnabled = ExecutionBus.floatingBrushEnabled
    val mcpState = ExecutionBus.mcpState
    val funnelConfig = ExecutionBus.funnelConfig
    val embeddedTailscaleState = embeddedTailscale.state

    init {
        ExecutionBus.initChatPersistence(application)
        ExecutionBus.templateGuide.value?.let { guide ->
            _uiState.update { it.copy(templateGuideName = guide.name) }
        }
        _uiState.update { it.copy(templateCollection = ExecutionBus.listSavedTemplates()) }
        val savedFunnel = prefs.loadMcpFunnelConfig()
        ExecutionBus.syncCalibration(_uiState.value.calibration)
        ExecutionBus.syncFunnelConfig(savedFunnel)
        // Bila Funnel aktif & state node sudah tersimpan di HP, hubungkan ulang otomatis saat startup
        val emb = embeddedTailscale.state.value
        if (savedFunnel.enabled && emb.hasDaemonBinary && emb.hasSavedState) {
            viewModelScope.launch {
                ExecutionBus.startMcpServer()
                val res = embeddedTailscale.startNodeAndFunnel(
                    hostname = savedFunnel.normalizedHostname,
                    authKey = "",
                    mcpPort = com.example.mcp.McpServerState.DEFAULT_PORT
                )
                if (res.isSuccess) {
                    val origin = res.getOrThrow()
                    val updated = ExecutionBus.funnelConfig.value.copy(publicBaseUrl = origin)
                    prefs.saveMcpFunnelConfig(updated)
                    ExecutionBus.syncFunnelConfig(updated)
                    ExecutionBus.restartMcpServerIfRunning()
                }
            }
        }
        ExecutionBus.onPlanFromMcp = { plan ->
            renderPlanToBitmapAsync(plan, includeScaffold = false)
            _uiState.update {
                it.copy(
                    plan = plan,
                    showTargetInPreview = false,
                    showInternalScaffoldInPreview = false,
                    feedbackMessage = "Rencana diperbarui dari MCP (${plan.executableStrokes.size} stroke)."
                )
            }
        }
        ExecutionBus.onCalibrationScanned = { scanned ->
            _uiState.update {
                it.copy(
                    calibration = scanned,
                    feedbackMessage = if (scanned.isReadyForExecution) {
                        "Scan selesai, canvas sama dengan yang terkonfirmasi — siap Gambar."
                    } else {
                        "Scan layar selesai dari Floating Brush — tekan Simpan di pill atau Konfirmasi & Simpan."
                    }
                )
            }
        }
        ExecutionBus.onCalibrationConfirmed = { confirmed ->
            prefs.saveConfirmedCalibration(confirmed)
            _uiState.update {
                it.copy(
                    calibration = confirmed,
                    feedbackMessage = "Kalibrasi dikonfirmasi dari Floating Brush & disimpan."
                )
            }
        }
        ExecutionBus.onCalibrationChanged = { updated ->
            _uiState.update { it.copy(calibration = updated) }
        }
        ExecutionBus.onStartFunnelRequested = {
            val emb = embeddedTailscale.state.value
            if (!ExecutionBus.funnelConfig.value.enabled) {
                toggleFunnelMode(true)
            } else if (emb.hasDaemonBinary && !emb.funnelActive) {
                startEmbeddedTailscaleFunnel()
            } else {
                ExecutionBus.startMcpServer()
            }
        }
        // Bangun satu preview awal prosedural (dilabeli BUKAN AI) di background agar user
        // langsung bisa menilai kualitas scribble render tanpa freeze UI.
        generateFallbackPreview(_uiState.value.themePrompt, switchTab = false)
    }

    override fun onCleared() {
        ExecutionBus.onPlanFromMcp = null
        ExecutionBus.onCalibrationScanned = null
        ExecutionBus.onCalibrationConfirmed = null
        ExecutionBus.onCalibrationChanged = null
        ExecutionBus.onStartFunnelRequested = null
        viewModelScope.launch { embeddedTailscale.stopNodeAndFunnel() }
        super.onCleared()
    }

    fun selectTab(tab: StudioTab) {
        _uiState.update { it.copy(activeTab = tab, feedbackMessage = null) }
    }

    fun setThemePrompt(text: String) {
        _uiState.update { it.copy(themePrompt = text) }
    }

    fun setBudgetMode(mode: DrawBudgetMode) {
        _uiState.update { it.copy(budgetMode = mode) }
    }

    fun setArtStyle(style: com.example.domain.DrawArtStyle) {
        _uiState.update { it.copy(artStyle = style) }
    }

    fun setPreviewDisplayMode(mode: com.example.domain.PreviewDisplayMode) {
        _uiState.update {
            val st = it
            val bmp = when (mode) {
                com.example.domain.PreviewDisplayMode.FINAL -> st.previewBitmap
                com.example.domain.PreviewDisplayMode.TARGET -> st.targetPreviewBitmap
                com.example.domain.PreviewDisplayMode.ERROR_GRID -> {
                    val p = st.plan
                    if (p != null) {
                        val target = ExecutionBus.templateGuide.value?.targetGrid()
                            ?: com.example.composition.TargetFieldGenerator.buildForTheme(p.theme).darkness
                        val current = com.example.composition.StrokeSimulator.rasterize(com.example.composition.DarknessGrid(), p.executableStrokes)
                        val pixels = ScribbleRasterizer.renderErrorGridHeatmap(current, target, 800, 800)
                        Bitmap.createBitmap(pixels, 800, 800, Bitmap.Config.ARGB_8888)
                    } else st.previewBitmap
                }
            }
            st.copy(previewDisplayMode = mode, previewBitmap = bmp ?: st.previewBitmap)
        }
    }

    fun openSettings(open: Boolean) {
        _uiState.update { it.copy(showSettingsSheet = open) }
    }

    fun updateProvider(baseUrl: String, apiKey: String, model: String) {
        val cfg = ProviderConfig(baseUrl = baseUrl, apiKey = apiKey, model = model)
        prefs.saveProvider(cfg)
        _uiState.update { it.copy(provider = cfg, visionStatus = VisionCheckResult.Unknown) }
    }

    fun apply9RouterPreset() {
        val cur = _uiState.value.provider
        updateProvider(
            baseUrl = ProviderConfig.DEFAULT_9ROUTER_URL,
            apiKey = cur.apiKey,
            model = cur.model
        )
        _uiState.update { it.copy(feedbackMessage = "Preset 9Router lokal diterapkan (key boleh kosong).") }
    }

    fun testConnectionAndVision() {
        val cfg = _uiState.value.provider
        prefs.saveProvider(cfg)
        _uiState.update { it.copy(visionStatus = VisionCheckResult.Checking("Menguji chat & kemampuan vision asli...")) }
        viewModelScope.launch {
            val result = providerClient.testConnectionAndVision(cfg)
            _uiState.update { it.copy(visionStatus = result) }
        }
    }

    fun loadAndAnalyzeScreenshot(uri: Uri) {
        _uiState.update { it.copy(isAnalyzingScreenshot = true, feedbackMessage = null) }
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            val decoded = withContext(Dispatchers.IO) {
                try {
                    ctx.contentResolver.openInputStream(uri)?.use { stream ->
                        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
                        val raw = BitmapFactory.decodeStream(stream, null, opts) ?: return@use null
                        // Downscale gambar besar agar memori aman & tidak freeze/ANR
                        scaleDownBitmap(raw, maxSide = 1280)
                    }
                } catch (_: Exception) {
                    null
                }
            }
            if (decoded == null) {
                _uiState.update {
                    it.copy(
                        isAnalyzingScreenshot = false,
                        feedbackMessage = "Gagal membaca gambar screenshot."
                    )
                }
                return@launch
            }
            val detected = withContext(Dispatchers.Default) {
                PerceptionAnalyzer.analyzeBitmap(decoded)
            }
            _uiState.update {
                it.copy(
                    screenshotBitmap = decoded,
                    calibration = detected,
                    isAnalyzingScreenshot = false,
                    feedbackMessage = "Analisis piksel selesai. Periksa marker lalu tekan Konfirmasi & Simpan."
                )
            }
        }
    }

    fun updateCanvasRect(rect: NormalizedRect) {
        val left = minOf(rect.left, rect.right).coerceIn(0f, 0.92f)
        val top = minOf(rect.top, rect.bottom).coerceIn(0f, 0.92f)
        val right = maxOf(rect.left, rect.right).coerceIn((left + 0.08f).coerceAtMost(1f), 1f)
        val bottom = maxOf(rect.top, rect.bottom).coerceIn((top + 0.08f).coerceAtMost(1f), 1f)
        val clamped = NormalizedRect(left = left, top = top, right = right, bottom = bottom)
        val updated = _uiState.value.calibration.copy(canvas = clamped, confirmedByUser = false)
        ExecutionBus.syncCalibration(updated)
        _uiState.update { it.copy(calibration = updated) }
    }

    fun updateMarker(kind: String, point: NormalizedPoint?) {
        val clamped = point?.let { NormalizedPoint(it.x.coerceIn(0f, 1f), it.y.coerceIn(0f, 1f)) }
        _uiState.update { st ->
            val updated = when (kind) {
                "pencil" -> st.calibration.copy(pencil = clamped, confirmedByUser = false)
                "colorPanel" -> st.calibration.copy(colorPanel = clamped, confirmedByUser = false)
                "blackColor" -> st.calibration.copy(blackColor = clamped, confirmedByUser = false)
                "undoButton" -> st.calibration.copy(undoButton = clamped, confirmedByUser = false)
                "eraserButton" -> st.calibration.copy(eraserButton = clamped, confirmedByUser = false)
                "hexInput" -> st.calibration.copy(hexInput = clamped, confirmedByUser = false)
                "colorIndicator" -> st.calibration.copy(colorIndicator = clamped, confirmedByUser = false)
                else -> st.calibration
            }
            st.copy(calibration = updated)
        }
    }

    /** Kotak track slider brush (ukuran/opacity) hasil seret pengguna di tab Kalibrasi. */
    fun updateSliderRect(kind: String, rect: NormalizedRect?) {
        val clamped = rect?.let {
            NormalizedRect(
                left = minOf(it.left, it.right).coerceIn(0f, 0.98f),
                top = minOf(it.top, it.bottom).coerceIn(0f, 0.98f),
                right = maxOf(it.left, it.right).coerceIn(0.02f, 1f),
                bottom = maxOf(it.top, it.bottom).coerceIn(0.02f, 1f)
            )
        }
        _uiState.update { st ->
            val updated = when (kind) {
                "sizeSlider" -> st.calibration.copy(sizeSlider = clamped, confirmedByUser = false)
                "opacitySlider" -> st.calibration.copy(opacitySlider = clamped, confirmedByUser = false)
                "colorPalette" -> st.calibration.copy(colorPalette = clamped, confirmedByUser = false)
                "hueSlider" -> st.calibration.copy(hueSlider = clamped, confirmedByUser = false)
                "svBox" -> st.calibration.copy(svBox = clamped, confirmedByUser = false)
                else -> st.calibration
            }
            st.copy(calibration = updated)
        }
    }

    fun addForbiddenZone(rect: NormalizedRect) {
        val clamped = NormalizedRect(
            left = rect.left.coerceIn(0f, 0.96f),
            top = rect.top.coerceIn(0f, 0.96f),
            right = rect.right.coerceIn((rect.left + 0.04f).coerceIn(0.04f, 1f), 1f),
            bottom = rect.bottom.coerceIn((rect.top + 0.04f).coerceIn(0.04f, 1f), 1f)
        )
        _uiState.update { st ->
            st.copy(
                calibration = st.calibration.copy(
                    forbiddenZones = st.calibration.forbiddenZones + clamped,
                    confirmedByUser = false
                )
            )
        }
    }

    fun clearForbiddenZones() {
        _uiState.update { st ->
            st.copy(
                calibration = st.calibration.copy(
                    forbiddenZones = emptyList(),
                    confirmedByUser = false
                ),
                feedbackMessage = "Semua zona terlarang dihapus."
            )
        }
    }

    fun applyRobloxSpeedDrawPreset() {
        val preset = com.example.perception.RobloxPresets.speedDrawLandscape()
        ExecutionBus.syncCalibration(preset)
        _uiState.update {
            it.copy(
                calibration = preset,
                feedbackMessage = "Preset Roblox Speed Draw dimuat (6 zona terlarang terkunci). Periksa & tekan Konfirmasi."
            )
        }
    }

    fun confirmAndSaveCalibration() {
        val cur = _uiState.value.calibration
        if (cur.canvas == null) {
            _uiState.update { it.copy(feedbackMessage = "Canvas masih null. Geser atau tetapkan kotak canvas dulu.") }
            return
        }
        val confirmed = cur.copy(confirmedByUser = true)
        prefs.saveConfirmedCalibration(confirmed)
        // Profil per aplikasi+orientasi: hanya dari kalibrasi terkonfirmasi
        // pengguna untuk aplikasi foreground terakhir yang diketahui.
        com.example.execution.ExecutionBus.foregroundPackage?.let { pkg ->
            prefs.saveCalibrationProfile(
                confirmed, pkg,
                com.example.execution.ExecutionBus.currentOrientation()
            )
        }
        ExecutionBus.syncCalibration(confirmed)
        _uiState.update {
            it.copy(
                calibration = confirmed,
                feedbackMessage = "Kalibrasi dikonfirmasi & disimpan."
            )
        }
    }

    fun resetCalibration() {
        prefs.clearCalibration()
        val empty = CalibrationMap()
        ExecutionBus.syncCalibration(empty)
        _uiState.update {
            it.copy(
                calibration = empty,
                feedbackMessage = "Kalibrasi dihapus."
            )
        }
    }

    fun selectDrawRegionPreset(preset: com.example.domain.DrawRegionPreset) {
        val updated = ExecutionBus.updateDrawRegionPreset(preset)
        _uiState.update {
            it.copy(
                calibration = updated,
                feedbackMessage = if (updated.drawRegionEnabled) {
                    "Region gambar dibatasi: ${updated.regionSummaryLabel()} ${updated.activeGridBounds()?.formatRange().orEmpty()}"
                } else {
                    "Pembatasan region dimatikan (seluruh canvas aktif)."
                }
            )
        }
    }

    fun setCustomDrawRegionFromScreen(screenRect: NormalizedRect) {
        val cur = _uiState.value.calibration
        val rel = cur.screenRegionToCanvasRelative(screenRect)
        if (rel == null) {
            _uiState.update {
                it.copy(feedbackMessage = "Kotak region terlalu kecil atau di luar area canvas.")
            }
            return
        }
        val updated = ExecutionBus.setCustomDrawRegion(rel)
        _uiState.update {
            it.copy(
                calibration = updated,
                feedbackMessage = "Region gambar dibatasi ke kotak ${updated.activeGridBounds()?.formatRange().orEmpty()}."
            )
        }
    }

    fun toggleFloatingBrush(enabled: Boolean) {
        val attached = ExecutionBus.setFloatingBrushVisible(enabled)
        if (enabled) {
            val emb = embeddedTailscale.state.value
            if (emb.hasDaemonBinary && emb.hasSavedState && !emb.funnelActive && ExecutionBus.funnelConfig.value.enabled) {
                startEmbeddedTailscaleFunnel()
            }
        }
        _uiState.update {
            it.copy(
                feedbackMessage = when {
                    !enabled -> "Floating Brush disembunyikan."
                    attached -> "Floating Brush & MCP lokal aktif di tepi layar (ketuk 💬 untuk chat)."
                    else -> "Status Floating Brush disimpan. Aktifkan Accessibility Service & Izin Overlay agar tampil."
                }
            )
        }
    }

    fun toggleFunnelMode(enabled: Boolean) {
        val current = ExecutionBus.funnelConfig.value
        val nextToken = if (enabled && !current.isTokenStrong) {
            com.example.mcp.McpFunnelConfig.generateToken()
        } else {
            current.authToken
        }
        val updated = current.copy(enabled = enabled, authToken = nextToken)
        prefs.saveMcpFunnelConfig(updated)
        ExecutionBus.syncFunnelConfig(updated)
        val restarted = ExecutionBus.restartMcpServerIfRunning()
        val msg = when {
            restarted.isFailure -> "Gagal restart MCP: ${restarted.exceptionOrNull()?.message}"
            enabled -> "Mode Tailscale Funnel AKTIF — siap menyalakan node otomatis di HP."
            else -> "Mode Tailscale Funnel DIMATIKAN (hanya loopback lokal 127.0.0.1)."
        }
        _uiState.update {
            it.copy(
                feedbackMessage = msg,
                funnelVerifyState = com.example.mcp.McpFunnelVerifyState.Idle
            )
        }
        val emb = embeddedTailscale.state.value
        if (enabled) {
            if (emb.hasDaemonBinary) {
                // Tanpa state/auth key pun jalan: URL login browser akan muncul di kartu Funnel.
                startEmbeddedTailscaleFunnel()
            }
        } else if (emb.funnelActive || emb.phase == com.example.mcp.EmbeddedTailscalePhase.STARTING || emb.phase == com.example.mcp.EmbeddedTailscalePhase.CONNECTING) {
            viewModelScope.launch { embeddedTailscale.stopNodeAndFunnel() }
        }
    }

    fun updateFunnelUrl(url: String) {
        val updated = ExecutionBus.funnelConfig.value.copy(publicBaseUrl = url)
        prefs.saveMcpFunnelConfig(updated)
        ExecutionBus.syncFunnelConfig(updated)
        val restarted = ExecutionBus.restartMcpServerIfRunning()
        _uiState.update {
            it.copy(
                funnelVerifyState = com.example.mcp.McpFunnelVerifyState.Idle,
                feedbackMessage = if (restarted.isFailure) {
                    "URL disimpan, tetapi restart MCP gagal: ${restarted.exceptionOrNull()?.message}"
                } else {
                    it.feedbackMessage
                }
            )
        }
    }

    fun updateFunnelHostname(hostname: String) {
        val updated = ExecutionBus.funnelConfig.value.copy(nodeHostname = hostname)
        prefs.saveMcpFunnelConfig(updated)
        ExecutionBus.syncFunnelConfig(updated)
    }

    fun updateTailscaleAuthKeyInput(key: String) {
        _uiState.update { it.copy(tailscaleAuthKeyInput = key) }
    }

    fun startEmbeddedTailscaleFunnel() {
        viewModelScope.launch {
            val cur = ExecutionBus.funnelConfig.value
            val token = if (cur.isTokenStrong) cur.authToken else com.example.mcp.McpFunnelConfig.generateToken()
            val prepared = cur.copy(enabled = true, authToken = token)
            prefs.saveMcpFunnelConfig(prepared)
            ExecutionBus.syncFunnelConfig(prepared)

            val mcpRes = ExecutionBus.startMcpServer()
            if (mcpRes.isFailure) {
                _uiState.update {
                    it.copy(feedbackMessage = "Gagal menyalakan MCP lokal: ${mcpRes.exceptionOrNull()?.message}")
                }
                return@launch
            }

            val rawKey = _uiState.value.tailscaleAuthKeyInput
            val res = embeddedTailscale.startNodeAndFunnel(
                hostname = prepared.normalizedHostname,
                authKey = rawKey,
                mcpPort = com.example.mcp.McpServerState.DEFAULT_PORT
            )
            if (res.isSuccess) {
                val origin = res.getOrThrow()
                val finalized = ExecutionBus.funnelConfig.value.copy(
                    enabled = true,
                    publicBaseUrl = origin,
                    authToken = token
                )
                prefs.saveMcpFunnelConfig(finalized)
                ExecutionBus.syncFunnelConfig(finalized)
                ExecutionBus.restartMcpServerIfRunning()
                _uiState.update {
                    it.copy(
                        tailscaleAuthKeyInput = "",
                        funnelVerifyState = com.example.mcp.McpFunnelVerifyState.Idle,
                        feedbackMessage = "Node & Funnel aktif di $origin/mcp (state tersimpan untuk restart berikutnya)."
                    )
                }
            } else {
                _uiState.update {
                    it.copy(feedbackMessage = res.exceptionOrNull()?.message ?: "Gagal menyalakan node Tailscale di HP.")
                }
            }
        }
    }

    fun stopEmbeddedTailscaleFunnel() {
        viewModelScope.launch {
            embeddedTailscale.stopNodeAndFunnel()
            _uiState.update { it.copy(feedbackMessage = "Node Tailscale dihentikan (state login tetap tersimpan).") }
        }
    }

    fun resetEmbeddedTailscaleState() {
        viewModelScope.launch {
            embeddedTailscale.clearSavedState()
            _uiState.update {
                it.copy(
                    tailscaleAuthKeyInput = "",
                    feedbackMessage = "State Tailscale dihapus — login lagi lewat Browser (atau Auth Key) saat mulai."
                )
            }
        }
    }

    fun handleFunnelDeepLink(rawUri: String?) {
        val validatedOrigin = com.example.mcp.McpFunnelVerifier.extractValidatedFunnelOriginFromDeepLink(rawUri)
        if (validatedOrigin == null) {
            _uiState.update {
                it.copy(
                    activeTab = StudioTab.STUDIO,
                    feedbackMessage = "Tautan Funnel ditolak: hanya menerima HTTPS domain *.ts.net yang valid."
                )
            }
            return
        }
        _uiState.update {
            it.copy(
                activeTab = StudioTab.STUDIO,
                pendingFunnelUrl = validatedOrigin,
                feedbackMessage = "URL Tailscale Funnel diterima. Ketuk Terapkan untuk mengaktifkan."
            )
        }
    }

    fun acceptPendingFunnelUrl() {
        val origin = _uiState.value.pendingFunnelUrl ?: return
        val current = ExecutionBus.funnelConfig.value
        val nextToken = if (current.isTokenStrong) {
            current.authToken
        } else {
            com.example.mcp.McpFunnelConfig.generateToken()
        }
        val updated = current.copy(
            enabled = true,
            publicBaseUrl = origin,
            authToken = nextToken
        )
        prefs.saveMcpFunnelConfig(updated)
        ExecutionBus.syncFunnelConfig(updated)
        val restarted = ExecutionBus.restartMcpServerIfRunning()
        _uiState.update {
            it.copy(
                pendingFunnelUrl = null,
                funnelVerifyState = com.example.mcp.McpFunnelVerifyState.Idle,
                feedbackMessage = if (restarted.isFailure) {
                    "URL diterapkan, tetapi restart MCP gagal: ${restarted.exceptionOrNull()?.message}"
                } else {
                    "URL Funnel diterapkan ($origin). Pastikan MCP Server AKTIF lalu ketuk Cek Funnel & Tools."
                }
            )
        }
    }

    fun dismissPendingFunnelUrl() {
        _uiState.update {
            it.copy(
                pendingFunnelUrl = null,
                feedbackMessage = "Tautan Funnel diabaikan."
            )
        }
    }

    fun verifyFunnelConnection() {
        val cfg = ExecutionBus.funnelConfig.value
        _uiState.update { it.copy(funnelVerifyState = com.example.mcp.McpFunnelVerifyState.Checking) }
        viewModelScope.launch {
            val result = com.example.mcp.McpFunnelVerifier.verify(cfg)
            _uiState.update {
                it.copy(
                    funnelVerifyState = result,
                    feedbackMessage = when (result) {
                        is com.example.mcp.McpFunnelVerifyState.Verified ->
                            "Funnel terhubung! ${result.toolNames.size} tool MCP siap dipakai."
                        is com.example.mcp.McpFunnelVerifyState.Failed -> result.reason
                        else -> it.feedbackMessage
                    }
                )
            }
        }
    }

    fun rotateMcpToken() {
        val newToken = com.example.mcp.McpFunnelConfig.generateToken()
        val updated = ExecutionBus.funnelConfig.value.copy(authToken = newToken)
        prefs.saveMcpFunnelConfig(updated)
        ExecutionBus.syncFunnelConfig(updated)
        val restarted = ExecutionBus.restartMcpServerIfRunning()
        val msg = if (restarted.isFailure) {
            "Token baru gagal diterapkan: ${restarted.exceptionOrNull()?.message}"
        } else {
            "Token Bearer MCP diganti. Perbarui config di klien AI luar."
        }
        _uiState.update {
            it.copy(
                feedbackMessage = msg,
                funnelVerifyState = com.example.mcp.McpFunnelVerifyState.Idle
            )
        }
    }

    fun toggleMcpServer() {
        val res = ExecutionBus.toggleMcpServer()
        if (res.isFailure) {
            _uiState.update {
                it.copy(feedbackMessage = "Gagal membuka server MCP lokal: ${res.exceptionOrNull()?.message}")
            }
        } else {
            val running = res.getOrDefault(false)
            val funnel = ExecutionBus.funnelConfig.value
            _uiState.update {
                it.copy(
                    feedbackMessage = when {
                        !running -> "MCP Bridge dihentikan."
                        funnel.enabled -> "MCP Bridge aktif (mode Tailscale Funnel, Bearer token wajib)."
                        else -> "MCP Bridge aktif di http://127.0.0.1:20129/mcp (lokal)."
                    }
                )
            }
        }
    }

    fun toggleScaffoldOverlay() {
        val nextShow = !_uiState.value.showInternalScaffoldInPreview
        _uiState.update { it.copy(showInternalScaffoldInPreview = nextShow, showTargetInPreview = false) }
        val plan = _uiState.value.plan ?: return
        renderPlanToBitmapAsync(plan, nextShow)
    }

    fun toggleTargetComparison() {
        _uiState.update { it.copy(showTargetInPreview = !it.showTargetInPreview) }
    }

    /**
     * Impor gambar target APA SAJA via Photo Picker -> analisis HighResField (256x256 Sobel+ETF)
     * -> Continuous Looping Ballpoint Scribble siap untuk kleki.com atau Roblox.
     */
    fun importReferenceAndTrace(uri: Uri) {
        _uiState.update { it.copy(isGeneratingPlan = true, feedbackMessage = "Menganalisis gambar target & merencanakan loop scribble...") }
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            val decoded = withContext(Dispatchers.IO) {
                try {
                    ctx.contentResolver.openInputStream(uri)?.use { stream ->
                        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
                        val raw = BitmapFactory.decodeStream(stream, null, opts) ?: return@use null
                        scaleDownBitmap(raw, maxSide = 768)
                    }
                } catch (_: Exception) {
                    null
                }
            }
            if (decoded == null) {
                _uiState.update {
                    it.copy(isGeneratingPlan = false, feedbackMessage = "Gagal membuka gambar referensi.")
                }
                return@launch
            }

            val mode = _uiState.value.budgetMode
            val theme = _uiState.value.themePrompt.ifBlank { "Potret Referensi" }
            val result = withContext(Dispatchers.Default) {
                val pixels = IntArray(decoded.width * decoded.height)
                decoded.getPixels(pixels, 0, decoded.width, 0, 0, decoded.width, decoded.height)
                val field = HighResField.fromArgb(pixels, decoded.width, decoded.height)
                val plan = ContinuousScribbleTracer.traceFromField(
                    field = field,
                    theme = theme,
                    sourceLabel = "Photo-to-Scribble · ${mode.label} (BUKAN AI Gen)",
                    isAiGenerated = false,
                    budgetMode = mode,
                    seed = (System.currentTimeMillis() and 0xFFFF).toInt()
                )
                val renderBmp = renderToBitmap(plan, includeScaffold = false, size = 800)
                val tgtPixels = field.toGrayscaleArgb(800, 800)
                val tgtBmp = Bitmap.createBitmap(tgtPixels, 800, 800, Bitmap.Config.ARGB_8888)
                val guide = com.example.composition.TemplateGuide.fromField(field, theme, decoded.width.toFloat() / decoded.height.coerceAtLeast(1))
                Triple(field, plan, renderBmp to tgtBmp) to guide
            }
            decoded.recycle()

            // Panduan template untuk agent: value map + flow arsir dari gambar acuan
            // yang sama, persisten, dibaca agent via MCP get_template_guide.
            ExecutionBus.syncTemplateGuide(result.second)
            ExecutionBus.saveActiveTemplateToCollection()
            val auto = com.example.composition.AutoTemplate.buildPlan(result.second, canvasAspect = if (_uiState.value.warpToFillCanvas) null else ExecutionBus.canvasAspect(), budgetMode = mode)
            ExecutionBus.syncPlan(auto.plan)
            _uiState.update {
                it.copy(
                    importedField = result.first.first,
                    templateGuideName = result.second.name,
                    plan = auto.plan,
                    previewBitmap = renderToBitmap(auto.plan, includeScaffold = false, size = 800),
                    templateCollection = ExecutionBus.listSavedTemplates(),
                    targetPreviewBitmap = result.first.third.second,
                    showTargetInPreview = false,
                    showInternalScaffoldInPreview = false,
                    isGeneratingPlan = false,
                    activeTab = StudioTab.PREVIEW,
                    feedbackMessage = "Template automation tersimpan: ${auto.plan.executableStrokes.size} garis auto-trace. Preview ini yang digambar tombol Gambar, tanpa AI."
                )
            }
        }
    }

    fun setTemplateUrl(text: String) { _uiState.update { it.copy(templateUrl = text) } }
    fun clearTemplateUrl() { _uiState.update { it.copy(templateUrl = "") } }
    fun setWarpToFillCanvas(warp: Boolean) {
        _uiState.update { it.copy(warpToFillCanvas = warp) }
        ExecutionBus.templateGuide.value?.let { guide ->
            viewModelScope.launch { activateAutoTemplate(guide) }
        }
    }

    /** Decode link gambar -> template automation tersimpan -> Preview siap Gambar, tanpa AI/MCP. */
    fun decodeTemplateFromUrl() {
        val url = _uiState.value.templateUrl.trim()
        if (url.isEmpty()) { _uiState.update { it.copy(feedbackMessage = "Tempel link gambar dulu.") }; return }
        _uiState.update { it.copy(isGeneratingPlan = true, feedbackMessage = "Decode link gambar 560x560...") }
        viewModelScope.launch {
            val name = _uiState.value.themePrompt.ifBlank { "Template Link" }
            val res = withContext(Dispatchers.IO) {
                com.example.composition.TemplateFromUrl.fetchGuide(url, name)
            }
            res.onSuccess { activateAutoTemplate(it.guide) }
            res.onFailure { e ->
                _uiState.update { it.copy(isGeneratingPlan = false, feedbackMessage = "Decode link gagal: ${e.message}") }
            }
        }
    }

    /** Pakai template tersimpan dari daftar: auto-trace -> Preview -> tombol Gambar. */
    fun useSavedTemplate(name: String) {
        val guide = ExecutionBus.loadSavedTemplate(name)
        if (guide == null) {
            _uiState.update { it.copy(feedbackMessage = "Template '$name' tidak ditemukan.") }
            return
        }
        _uiState.update { it.copy(isGeneratingPlan = true, feedbackMessage = "Auto-trace template '$name'...") }
        viewModelScope.launch { activateAutoTemplate(guide) }
    }

    private suspend fun activateAutoTemplate(guide: com.example.composition.TemplateGuide) {
        val mode = _uiState.value.budgetMode
        val built = withContext(Dispatchers.Default) {
            val auto = com.example.composition.AutoTemplate.buildPlan(guide, canvasAspect = if (_uiState.value.warpToFillCanvas) null else ExecutionBus.canvasAspect(), budgetMode = mode)
            auto to renderToBitmap(auto.plan, includeScaffold = false, size = 800)
        }
        ExecutionBus.syncTemplateGuide(guide)
        ExecutionBus.saveActiveTemplateToCollection()
        ExecutionBus.syncPlan(built.first.plan)
        _uiState.update {
            it.copy(
                templateGuideName = guide.name,
                templateCollection = ExecutionBus.listSavedTemplates(),
                plan = built.first.plan,
                previewBitmap = built.second,
                showTargetInPreview = false,
                showInternalScaffoldInPreview = false,
                isGeneratingPlan = false,
                activeTab = StudioTab.PREVIEW,
                feedbackMessage = "Template '${guide.name}' siap: ${built.first.plan.executableStrokes.size} garis. Tekan Gambar untuk menjalankan ke canvas, tanpa AI."
            )
        }
    }

    /** Ulangi trace dari gambar target yang sudah diimpor (bila ada) dengan mode timer saat ini. */
    fun retraceImportedReference() {
        val field = _uiState.value.importedField ?: run {
            generateFallbackPreview(_uiState.value.themePrompt, switchTab = true)
            return
        }
        val mode = _uiState.value.budgetMode
        val theme = _uiState.value.themePrompt.ifBlank { "Potret Referensi" }
        _uiState.update { it.copy(isGeneratingPlan = true, feedbackMessage = "Menghitung ulang loop scribble (${mode.label})...") }
        viewModelScope.launch {
            val (plan, bmp) = withContext(Dispatchers.Default) {
                val p = ContinuousScribbleTracer.traceFromField(
                    field = field,
                    theme = theme,
                    sourceLabel = "Photo-to-Scribble · ${mode.label} (BUKAN AI Gen)",
                    isAiGenerated = false,
                    budgetMode = mode,
                    seed = (System.currentTimeMillis() and 0xFFFF).toInt()
                )
                p to renderToBitmap(p, includeScaffold = false, size = 800)
            }
            _uiState.update {
                it.copy(
                    plan = plan,
                    previewBitmap = bmp,
                    showTargetInPreview = false,
                    isGeneratingPlan = false,
                    feedbackMessage = "Trace ulang selesai: ${plan.executableStrokes.size} rantai."
                )
            }
        }
    }

    /**
     * Cadangan prosedural — selalu dilabeli jujur "BUKAN AI".
     */
    fun generateFallbackPreview(theme: String = _uiState.value.themePrompt, switchTab: Boolean = true) {
        _uiState.update { it.copy(isGeneratingPlan = true, feedbackMessage = null) }
        viewModelScope.launch {
            val seed = (System.currentTimeMillis() and 0xFFFF).toInt()
            val mode = _uiState.value.budgetMode
            val plan = withContext(Dispatchers.Default) {
                ScribbleEngine.buildFallbackPlan(
                    theme = theme.ifBlank { "Profil samping berjanggut" },
                    seed = if (switchTab) seed else 42,
                    budgetMode = mode
                )
            }
            val showScaffold = _uiState.value.showInternalScaffoldInPreview
            val bmp = withContext(Dispatchers.Default) {
                renderToBitmap(plan, showScaffold)
            }
            ExecutionBus.syncPlan(plan)
            _uiState.update {
                it.copy(
                    plan = plan,
                    previewBitmap = bmp,
                    isGeneratingPlan = false,
                    activeTab = if (switchTab) StudioTab.PREVIEW else it.activeTab,
                    feedbackMessage = if (switchTab) "Cadangan prosedural (BUKAN AI) siap di-preview." else it.feedbackMessage
                )
            }
        }
    }

    /**
     * Loop AI Vision nyata: HANYA berjalan bila model telah terverifikasi vision.
     * Menolak berpura-pura vision bila model teks saja atau belum dites.
     */
    fun runAiVisionPlan() {
        val st = _uiState.value
        val vision = st.visionStatus
        if (vision !is VisionCheckResult.VisionCapable) {
            val msg = when (vision) {
                is VisionCheckResult.TextOnlyHonest ->
                    "Model teks saja tidak bisa melihat canvas. Gunakan model vision atau pilih Cadangan Preset (BUKAN AI)."
                else ->
                    "Uji koneksi & pastikan model mendukung vision di Pengaturan terlebih dahulu."
            }
            _uiState.update { it.copy(feedbackMessage = msg, showSettingsSheet = true) }
            return
        }

        _uiState.update { it.copy(isGeneratingPlan = true, feedbackMessage = "AI vision sedang merencanakan stroke...") }
        viewModelScope.launch {
            val theme = st.themePrompt.ifBlank { "Profil samping berjanggut" }
            val currentGrid = DarknessGrid()
            val targetGrid = com.example.composition.TargetFieldGenerator.buildForTheme(theme).darkness
            val initialErr = currentGrid.meanSquaredError(targetGrid)
            val strokes = mutableListOf<com.example.domain.ValidatedStroke>()
            val logs = mutableListOf<DecisionLogEntry>()
            var grid = currentGrid

            val stages = listOf(DrawPhase.GESTURE, DrawPhase.CONTOUR, DrawPhase.SHADING)
            var lastError: String? = null

            for ((idx, phase) in stages.withIndex()) {
                val focus = grid.computeDeficits(targetGrid, cellSize = 10, minDeficit = 0.05f).firstOrNull()
                val sceneIr = SceneIR(
                    theme = theme,
                    phase = phase,
                    macroFormsReady = idx >= 2,
                    meanError = grid.meanAbsoluteError(targetGrid),
                    maxDeficitRegion = focus,
                    topDeficits = grid.computeDeficits(targetGrid, cellSize = 10).take(3),
                    committedStrokeCount = strokes.size,
                    rejectedBatchCount = logs.count { !it.accepted }
                )

                val pngBytes = withContext(Dispatchers.Default) {
                    val tempPlan = ExecutionPlan(
                        theme = theme,
                        strokes = strokes.toList(),
                        internalScaffold = emptyList(),
                        decisionLogs = emptyList(),
                        errorBefore = initialErr,
                        errorAfter = grid.meanSquaredError(targetGrid),
                        isAiGenerated = true,
                        sourceLabel = "AI Vision (${vision.model})",
                        macroFormsReady = idx >= 2
                    )
                    bitmapToPngBytes(renderToBitmap(tempPlan, includeScaffold = false, size = 320))
                }

                val rawResp = providerClient.requestVisionDecisionJson(st.provider, sceneIr, pngBytes)
                if (rawResp.isFailure) {
                    lastError = rawResp.exceptionOrNull()?.message ?: "Gagal menghubungi provider."
                    break
                }

                val (validated, repairs) = StrokeValidator.parseValidateWithRepair(
                    initialRaw = rawResp.getOrThrow(),
                    macroFormsReady = idx >= 2
                ) { errors, _ ->
                    val retry = providerClient.requestVisionDecisionJson(st.provider, sceneIr, pngBytes, errors)
                    retry.getOrNull()
                }

                if (validated.validStrokes.isNotEmpty()) {
                    val commit = StrokeSimulator.tryCommit(grid, targetGrid, validated.validStrokes)
                    if (commit.accepted) {
                        grid = commit.nextGrid
                        strokes.addAll(validated.validStrokes)
                    }
                    logs.add(
                        DecisionLogEntry(
                            stepIndex = idx,
                            phase = phase,
                            diagnosis = "Respons AI vision tahap ${phase.displayName} (repair=$repairs).",
                            focusRegion = focus?.box ?: RegionBox("full", 0, 0, 50, 50),
                            targetValue = validated.validStrokes.first().decision.targetValue,
                            directionDeg = validated.validStrokes.first().decision.directionDeg,
                            reason = commit.reason,
                            accepted = commit.accepted,
                            errorBefore = commit.errorBefore,
                            errorAfter = commit.errorAfter,
                            strokeCount = validated.validStrokes.size,
                            repairAttempts = repairs
                        )
                    )
                } else {
                    lastError = validated.issues.firstOrNull()?.message ?: "AI tidak mengirim stroke valid."
                }
            }

            if (strokes.isEmpty()) {
                _uiState.update {
                    it.copy(
                        isGeneratingPlan = false,
                        feedbackMessage = "AI Vision tidak menghasilkan stroke valid: ${lastError ?: "unknown"}."
                    )
                }
                return@launch
            }

            val plan = ExecutionPlan(
                theme = theme,
                strokes = strokes,
                internalScaffold = emptyList(),
                decisionLogs = logs,
                errorBefore = initialErr,
                errorAfter = grid.meanSquaredError(targetGrid),
                isAiGenerated = true,
                sourceLabel = "AI Vision · ${vision.model}",
                macroFormsReady = strokes.size >= 4
            )
            val bmp = withContext(Dispatchers.Default) {
                renderToBitmap(plan, _uiState.value.showInternalScaffoldInPreview)
            }
            _uiState.update {
                it.copy(
                    plan = plan,
                    previewBitmap = bmp,
                    isGeneratingPlan = false,
                    activeTab = StudioTab.PREVIEW,
                    feedbackMessage = "Rencana AI Vision selesai (${plan.executableStrokes.size} stroke)."
                )
            }
        }
    }

    fun startDrawingOnScreen() {
        val st = _uiState.value
        val plan = st.plan ?: run {
            _uiState.update { it.copy(feedbackMessage = "Belum ada rencana gambar.") }
            return
        }
        if (!st.calibration.isReadyForExecution) {
            _uiState.update {
                it.copy(
                    activeTab = StudioTab.CALIBRATION,
                    feedbackMessage = "Konfirmasi kalibrasi canvas dulu sebelum menggambar."
                )
            }
            return
        }
        if (!ExecutionBus.serviceConnected.value) {
            _uiState.update {
                it.copy(feedbackMessage = "Aktifkan Accessibility Service AI Brush di Pengaturan Android terlebih dahulu.")
            }
            return
        }
        val started = ExecutionBus.startPlan(plan, st.calibration)
        if (started) {
            // Auto-close panel / minimize agar tidak menutupi layar saat menggambar
            _uiState.update {
                it.copy(
                    showSettingsSheet = false,
                    shouldAutoMinimize = true,
                    feedbackMessage = "Eksekusi dimulai. Panel ditutup otomatis."
                )
            }
        }
    }

    fun consumeAutoMinimize() {
        _uiState.update { it.copy(shouldAutoMinimize = false) }
    }

    fun pauseOrResume() = ExecutionBus.togglePause()
    fun stopDrawing() = ExecutionBus.stop()

    fun dismissFeedback() {
        _uiState.update { it.copy(feedbackMessage = null) }
    }

    private fun renderPlanToBitmapAsync(plan: ExecutionPlan, includeScaffold: Boolean) {
        viewModelScope.launch {
            val bmp = withContext(Dispatchers.Default) {
                renderToBitmap(plan, includeScaffold)
            }
            _uiState.update { it.copy(previewBitmap = bmp) }
        }
    }

    private fun renderToBitmap(
        plan: ExecutionPlan,
        includeScaffold: Boolean,
        size: Int = 640
    ): Bitmap {
        val pixels = ScribbleRasterizer.renderPlan(
            plan = plan,
            width = size,
            height = size,
            includeInternalScaffold = includeScaffold
        )
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
    }

    private fun bitmapToPngBytes(bitmap: Bitmap): ByteArray {
        val bos = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 90, bos)
        return bos.toByteArray()
    }

    private fun scaleDownBitmap(src: Bitmap, maxSide: Int): Bitmap {
        val maxDim = maxOf(src.width, src.height)
        if (maxDim <= maxSide) return src
        val ratio = maxSide.toFloat() / maxDim
        val nw = (src.width * ratio).toInt().coerceAtLeast(1)
        val nh = (src.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, nw, nh, true)
    }
}
