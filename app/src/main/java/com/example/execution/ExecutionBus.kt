package com.example.execution

import com.example.domain.CalibrationMap
import com.example.domain.DrawBudgetMode
import com.example.domain.ExecutionPlan
import com.example.domain.ExecutionStatus
import com.example.domain.autoConfirmedIfReasonable
import com.example.domain.mergedWithScan
import com.example.domain.overlayDrawBlockReason
import com.example.domain.ValidatedStroke
import com.example.mcp.CapturedFrame
import com.example.mcp.LocalMcpServer
import com.example.mcp.McpBridgeEngine
import com.example.mcp.McpFunnelConfig
import com.example.mcp.McpHostBridge
import com.example.mcp.McpServerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Bus status eksekusi jujur antara UI, Floating Brush Overlay, MCP Server lokal,
 * dan AiBrushAccessibilityService.
 */
object ExecutionBus {
    private val busScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _serviceConnected = MutableStateFlow(false)
    val serviceConnected: StateFlow<Boolean> = _serviceConnected.asStateFlow()

    private val _status = MutableStateFlow(ExecutionStatus())
    val status: StateFlow<ExecutionStatus> = _status.asStateFlow()

    private val _floatingBrushEnabled = MutableStateFlow(false)
    val floatingBrushEnabled: StateFlow<Boolean> = _floatingBrushEnabled.asStateFlow()

    private val _activePlan = MutableStateFlow<ExecutionPlan?>(null)
    val activePlan: StateFlow<ExecutionPlan?> = _activePlan.asStateFlow()

    private val _activeCalibration = MutableStateFlow(CalibrationMap())
    val activeCalibration: StateFlow<CalibrationMap> = _activeCalibration.asStateFlow()

    private val _mcpState = MutableStateFlow(McpServerState())
    val mcpState: StateFlow<McpServerState> = _mcpState.asStateFlow()

    private val _funnelConfig = MutableStateFlow(McpFunnelConfig())
    val funnelConfig: StateFlow<McpFunnelConfig> = _funnelConfig.asStateFlow()

    @Volatile
    private var activeService: AiBrushAccessibilityService? = null

    @Volatile
    private var mcpServer: LocalMcpServer? = null

    @Volatile
    private var mcpStateJob: kotlinx.coroutines.Job? = null

    @Volatile
    var onPlanFromMcp: ((ExecutionPlan) -> Unit)? = null

    @Volatile
    var onCalibrationScanned: ((CalibrationMap) -> Unit)? = null

    @Volatile
    var onCalibrationConfirmed: ((CalibrationMap) -> Unit)? = null

    private val hostBridge = object : McpHostBridge {
        override fun getCalibration(): CalibrationMap {
            // draw_strokes MCP jangan ditolak hanya karena konfirmasi manual
            // belum dilakukan bila canvas hasil scan sudah masuk akal.
            val cal = _activeCalibration.value.autoConfirmedIfReasonable()
            if (cal !== _activeCalibration.value) {
                _activeCalibration.value = cal
                onCalibrationConfirmed?.invoke(cal)
            }
            return cal
        }
        override fun getExecutionStatus(): ExecutionStatus = _status.value
        override fun getActivePlan(): ExecutionPlan? = _activePlan.value
        override fun isAccessibilityConnected(): Boolean = _serviceConnected.value

        override suspend fun captureScreenPng(cropCanvas: Boolean): Result<CapturedFrame> {
            val svc = activeService
                ?: return Result.failure(
                    IllegalStateException("Accessibility Service AI Brush belum aktif. Aktifkan di Pengaturan Android untuk mengambil screenshot layar nyata.")
                )
            return svc.captureScreenPng(
                cropCanvas = cropCanvas,
                canvas = _activeCalibration.value.canvas
            )
        }

        override suspend fun tapNormalizedPoint(
            point: com.example.domain.NormalizedPoint,
            toolName: String
        ): Result<String> {
            val svc = activeService
                ?: return Result.failure(
                    IllegalStateException("Accessibility Service mati. Tidak bisa mengetuk '$toolName'.")
                )
            val ok = svc.dispatchTapAtNormalized(point)
            return if (ok) {
                Result.success("Berhasil mengetuk '$toolName' di (${"%.2f".format(point.x)}, ${"%.2f".format(point.y)}).")
            } else {
                Result.failure(IllegalStateException("OS menolak gesture tap pada '$toolName'."))
            }
        }

        override fun submitValidatedStrokes(
            strokes: List<ValidatedStroke>,
            replacePlan: Boolean,
            sourceLabel: String
        ): Result<String> {
            val svc = activeService
                ?: return Result.failure(
                    IllegalStateException("Accessibility Service mati. Stroke divalidasi tapi tidak dapat dieksekusi di layar.")
                )
            val cal = _activeCalibration.value
            val prev = _activePlan.value
            val combinedStrokes = if (replacePlan || prev == null) strokes else prev.executableStrokes + strokes
            val updatedPlan = ExecutionPlan(
                theme = prev?.theme ?: sourceLabel,
                strokes = combinedStrokes,
                internalScaffold = emptyList(),
                decisionLogs = prev?.decisionLogs ?: emptyList(),
                errorBefore = prev?.errorBefore ?: 0f,
                errorAfter = prev?.errorAfter ?: 0f,
                isAiGenerated = true,
                sourceLabel = "MCP Vision · $sourceLabel",
                macroFormsReady = true,
                budgetMode = prev?.budgetMode ?: DrawBudgetMode.BALANCED_120S
            )
            _activePlan.value = updatedPlan
            onPlanFromMcp?.invoke(updatedPlan)
            val started = svc.executeBatch(strokes, cal, sourceLabel)
            return if (started) {
                Result.success("Menjalankan ${strokes.size} stroke tervalidasi dari MCP.")
            } else {
                Result.failure(IllegalStateException("Gagal memulai eksekusi (periksa kalibrasi canvas)."))
            }
        }

        override fun pauseOrResume(): String {
            togglePause()
            return if (_status.value.isPaused) "Eksekusi dijeda." else "Eksekusi dilanjutkan."
        }

        override fun stopDrawing(): String {
            stop()
            return "Eksekusi dihentikan."
        }
    }

    fun attachService(service: AiBrushAccessibilityService) {
        activeService = service
        _serviceConnected.value = true
        if (_floatingBrushEnabled.value) {
            service.setFloatingBrushVisible(true)
        }
        service.updateFloatingBrushMcpState(_mcpState.value.isRunning)
    }

    fun detachService() {
        activeService = null
        _serviceConnected.value = false
    }

    fun syncPlan(plan: ExecutionPlan?) {
        _activePlan.value = plan
    }

    fun syncCalibration(cal: CalibrationMap) {
        _activeCalibration.value = cal
    }

    fun updateStatus(status: ExecutionStatus) {
        _status.value = status
    }

    fun startPlan(plan: ExecutionPlan, calibration: CalibrationMap): Boolean {
        _activePlan.value = plan
        _activeCalibration.value = calibration
        val svc = activeService ?: return false
        return svc.executePlan(plan, calibration)
    }

    fun startCurrentPlanFromOverlay(): Result<Unit> {
        val plan = _activePlan.value
        val cal = _activeCalibration.value
        val reason = overlayDrawBlockReason(
            hasPlan = plan != null,
            planStrokeCount = plan?.executableStrokes?.size ?: 0,
            calibration = cal,
            serviceConnected = activeService != null
        )
        if (reason != null || plan == null) {
            return Result.failure(IllegalStateException(reason ?: "Belum ada rencana gambar."))
        }
        val svc = activeService
            ?: return Result.failure(IllegalStateException("Accessibility mati — aktifkan AI Brush di Pengaturan"))
        return if (svc.executePlan(plan, cal)) {
            Result.success(Unit)
        } else {
            Result.failure(IllegalStateException("Eksekusi ditolak — periksa kalibrasi canvas"))
        }
    }

    /** Konfirmasi eksplisit dari pill overlay (tap Simpan oleh pengguna). */
    fun confirmCurrentCalibration(): Result<CalibrationMap> {
        val cal = _activeCalibration.value
        if (cal.canvas == null) {
            return Result.failure(IllegalStateException("Canvas belum terdeteksi — tekan Scan dulu"))
        }
        val confirmed = cal.copy(confirmedByUser = true)
        _activeCalibration.value = confirmed
        onCalibrationConfirmed?.invoke(confirmed)
        return Result.success(confirmed)
    }

    fun setFloatingBrushVisible(visible: Boolean): Boolean {
        _floatingBrushEnabled.value = visible
        val svc = activeService ?: return false
        svc.setFloatingBrushVisible(visible)
        return true
    }

    fun reportOverlayError(reason: String) {
        _floatingBrushEnabled.value = false
        _status.value = _status.value.copy(
            statusMessage = "Floating Brush gagal tampil: $reason"
        )
    }

    fun syncFunnelConfig(config: McpFunnelConfig) {
        _funnelConfig.value = config
        _mcpState.value = _mcpState.value.copy(
            requireToken = config.enabled || config.authToken.isNotBlank(),
            funnelEnabled = config.enabled,
            funnelEndpointUrl = if (config.enabled) config.publicEndpointUrl else null
        )
    }

    fun toggleMcpServer(port: Int = McpServerState.DEFAULT_PORT): Result<Boolean> {
        val cur = mcpServer
        return if (cur != null && cur.state.value.isRunning) {
            stopMcpServer()
            Result.success(false)
        } else {
            startMcpServer(port).map { true }
        }
    }

    fun startMcpServer(port: Int = McpServerState.DEFAULT_PORT): Result<Unit> {
        val existing = mcpServer
        if (existing != null && existing.state.value.isRunning) {
            return Result.success(Unit)
        }
        val funnel = _funnelConfig.value
        val engine = McpBridgeEngine(hostBridge)
        val server = LocalMcpServer(
            engine = engine,
            port = port,
            authToken = if (funnel.enabled) funnel.authToken else "",
            requireToken = funnel.enabled,
            funnelOrigin = if (funnel.enabled) funnel.normalizedOrigin else null
        )
        mcpServer = server
        mcpStateJob?.cancel()
        mcpStateJob = busScope.launch {
            server.state.collect { st ->
                _mcpState.value = st
                activeService?.updateFloatingBrushMcpState(st.isRunning)
            }
        }
        return server.start()
    }

    fun restartMcpServerIfRunning(port: Int = McpServerState.DEFAULT_PORT): Result<Boolean> {
        val running = mcpServer?.state?.value?.isRunning == true
        if (!running) return Result.success(false)
        stopMcpServer()
        return startMcpServer(port).map { true }
    }

    fun stopMcpServer() {
        mcpStateJob?.cancel()
        mcpStateJob = null
        mcpServer?.stop()
        _mcpState.value = _mcpState.value.copy(isRunning = false)
        activeService?.updateFloatingBrushMcpState(false)
    }

    fun notifyCalibrationScanned(cal: CalibrationMap): CalibrationMap {
        val merged = _activeCalibration.value.mergedWithScan(cal)
        _activeCalibration.value = merged
        onCalibrationScanned?.invoke(merged)
        return merged
    }

    fun togglePause() {
        activeService?.togglePause()
    }

    fun stop() {
        activeService?.stopExecution()
    }
}
