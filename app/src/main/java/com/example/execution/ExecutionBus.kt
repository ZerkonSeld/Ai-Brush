package com.example.execution

import com.example.domain.CalibrationMap
import com.example.domain.DrawBudgetMode
import com.example.domain.DrawRegionPreset
import com.example.domain.ExecutionPlan
import com.example.domain.ExecutionStatus
import com.example.domain.NormalizedRect
import com.example.domain.autoConfirmedIfReasonable
import com.example.domain.mergedWithScan
import com.example.domain.overlayDrawBlockReason
import com.example.domain.ValidatedStroke
import com.example.mcp.CapturedFrame
import com.example.mcp.ChatMessageStore
import com.example.mcp.ChatSender
import com.example.mcp.LocalMcpServer
import com.example.mcp.McpBridgeEngine
import com.example.mcp.McpChatMessage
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
import java.util.concurrent.atomic.AtomicInteger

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

    private val _templateGuide = MutableStateFlow<com.example.composition.TemplateGuide?>(null)
    val templateGuide: StateFlow<com.example.composition.TemplateGuide?> = _templateGuide.asStateFlow()

    @Volatile
    private var templateGuideFile: java.io.File? = null

    /** Tempel panduan template acuan: persisten di disk, dibaca agent via MCP get_template_guide. */
    fun syncTemplateGuide(guide: com.example.composition.TemplateGuide?) {
        _templateGuide.value = guide
        val file = templateGuideFile ?: return
        if (guide != null) {
            com.example.composition.TemplateGuide.save(file, guide)
        } else {
            try { file.delete() } catch (_: Exception) {}
        }
    }
    /** Simpan template aktif ke koleksi automation (muncul di daftar Studio). */
    fun saveActiveTemplateToCollection(): Result<String> =
        hostBridge.saveTemplateToCollection(_templateGuide.value?.name ?: "")

    fun listSavedTemplates(): List<String> = hostBridge.listTemplateCollection()

    /** Rasio fisik canvas terkalibrasi; null bila belum ada canvas/ukuran layar. */
    fun canvasAspect(): Float? {
        val canvas = _activeCalibration.value.canvas ?: return null
        val screen = hostBridge.getScreenSizePx() ?: return null
        val h = canvas.height * screen.second
        if (h <= 0f) return null
        return (canvas.width * screen.first) / h
    }

    fun loadSavedTemplate(name: String): com.example.composition.TemplateGuide? =
        hostBridge.loadTemplateFromCollection(name)

    val activePlan: StateFlow<ExecutionPlan?> = _activePlan.asStateFlow()

    private val _activeCalibration = MutableStateFlow(CalibrationMap())
    val activeCalibration: StateFlow<CalibrationMap> = _activeCalibration.asStateFlow()

    private val _mcpState = MutableStateFlow(McpServerState())
    val mcpState: StateFlow<McpServerState> = _mcpState.asStateFlow()

    private val _funnelConfig = MutableStateFlow(McpFunnelConfig())
    val funnelConfig: StateFlow<McpFunnelConfig> = _funnelConfig.asStateFlow()

    private val chatLock = Any()
    private val nextChatId = AtomicInteger(1)
    private const val MAX_CHAT_MESSAGES = 60

    private val _chatMessages = MutableStateFlow<List<McpChatMessage>>(emptyList())
    val chatMessages: StateFlow<List<McpChatMessage>> = _chatMessages.asStateFlow()

    private val _unreadAgentReplyCount = MutableStateFlow(0)

    @Volatile
    private var chatStoreFile: java.io.File? = null

    @Volatile
    var foregroundPackage: String? = null
        private set

    @Volatile
    var foregroundChangedAtMs: Long = 0L
        private set

    @Volatile
    private var appContext: android.content.Context? = null

    /** Catat package foreground (dari Accessibility event); perubahan memicu jeda aman. */
    fun noteForegroundPackage(pkg: String) {
        if (foregroundPackage != pkg) {
            foregroundPackage = pkg
            foregroundChangedAtMs = System.currentTimeMillis()
        }
    }

    fun currentOrientation(): String {
        val ctx = appContext ?: return "portrait"
        val size = ScreenSize.realPx(ctx) ?: return "portrait"
        return if (size.first > size.second) "landscape" else "portrait"
    }

    @Volatile
    private var chatPersistenceLoaded = false

    /**
     * Muat antrean chat persisten dari disk (sekali). Dipanggil saat aplikasi
     * atau Accessibility Service hidup, supaya pesan pengguna tidak hilang
     * karena crash/update/proses dibunuh sebelum agent sempat membaca.
     */
    fun initChatPersistence(context: android.content.Context) {
        appContext = context.applicationContext
        // Panduan template juga dimuat sekali dari disk agar agent tetap bisa
        // membacanya sesudah crash/update tanpa pengguna menempel ulang.
        if (templateGuideFile == null) {
            val guideFile = java.io.File(context.filesDir, "template_guide.json")
            templateGuideFile = guideFile
            if (_templateGuide.value == null) {
                _templateGuide.value = com.example.composition.TemplateGuide.load(guideFile)
            }
        }
        val file = java.io.File(context.filesDir, "chat_queue.json")
        synchronized(chatLock) {
            chatStoreFile = file
            if (chatPersistenceLoaded) return
            chatPersistenceLoaded = true
            val stored = ChatMessageStore.load(file)
            if (stored.isNotEmpty()) {
                val merged = (stored + _chatMessages.value)
                    .distinctBy { it.id }
                    .sortedBy { it.id }
                    .takeLast(MAX_CHAT_MESSAGES)
                _chatMessages.value = merged
                val maxId = merged.maxOfOrNull { it.id } ?: 0
                if (nextChatId.get() <= maxId) nextChatId.set(maxId + 1)
            }
        }
        activeService?.updateFloatingBrushChat(_chatMessages.value, _unreadAgentReplyCount.value)
    }

    private fun persistChatLocked() {
        chatStoreFile?.let { ChatMessageStore.save(it, _chatMessages.value) }
    }
    val unreadAgentReplyCount: StateFlow<Int> = _unreadAgentReplyCount.asStateFlow()

    @Volatile
    private var activeService: AiBrushAccessibilityService? = null

    @Volatile
    private var mcpServer: LocalMcpServer? = null

    @Volatile
    private var mcpStateJob: kotlinx.coroutines.Job? = null

    @Volatile
    private var idleWatchJob: kotlinx.coroutines.Job? = null

    @Volatile
    var lastMcpActivityMs: Long = 0L
        private set

    @Volatile
    var onPlanFromMcp: ((ExecutionPlan) -> Unit)? = null

    @Volatile
    var onCalibrationScanned: ((CalibrationMap) -> Unit)? = null

    @Volatile
    var onCalibrationConfirmed: ((CalibrationMap) -> Unit)? = null

    @Volatile
    var onCalibrationChanged: ((CalibrationMap) -> Unit)? = null

    @Volatile
    var onStartFunnelRequested: (() -> Unit)? = null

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
        override fun getScreenSizePx(): Pair<Int, Int>? {
            // Ukuran FISIK termasuk status/nav bar, sama dengan bitmap
            // screenshot. displayMetrics aplikasi lebih kecil (2466 vs
            // 2712) dan membuat rasio canvas meleset (0.586 vs ~0.53).
            val ctx = appContext ?: return null
            return ScreenSize.realPx(ctx)
        }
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
                Result.failure(IllegalStateException("OS menolak gesture tap pada '$toolName'. Untuk tombol UI di luar canvas pakai press {name} / undo / set_brush terkalibrasi, bukan canvas_point."))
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

        override fun getChatMessages(sinceId: Int, limit: Int): List<McpChatMessage> =
            this@ExecutionBus.getChatMessages(sinceId, limit)

        override fun addAgentChatReply(agentName: String, message: String): McpChatMessage? =
            postAgentChatReply(agentName, message)

        override fun markUserMessagesReadByAgent(upToId: Int, agentName: String) =
            this@ExecutionBus.markUserMessagesReadByAgent(upToId, agentName)

        override fun getTemplateGuide(): com.example.composition.TemplateGuide? = _templateGuide.value

        override fun setTemplateGuide(guide: com.example.composition.TemplateGuide): Result<String> {
            syncTemplateGuide(guide)
            return Result.success("Panduan template '${guide.name}' aktif dan tersimpan persisten.")
        }

        override fun getForegroundPackage(): String? = foregroundPackage

        override fun getOrientation(): String = currentOrientation()

        override fun getProfileCalibration(packageName: String, orientation: String): CalibrationMap? {
            val ctx = appContext ?: return null
            return com.example.data.LocalPreferences(ctx).loadCalibrationProfile(packageName, orientation)
        }

        override fun saveTemplateToCollection(theme: String): Result<String> {
            val ctx = appContext ?: return Result.failure(IllegalStateException("Context belum siap."))
            val guide = _templateGuide.value
                ?: return Result.failure(IllegalStateException("Belum ada template aktif. Tempel gambar acuan di Studio dulu."))
            val slug = theme.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
            if (slug.isEmpty()) return Result.failure(IllegalStateException("Nama tema kosong."))
            val dir = java.io.File(ctx.filesDir, "template_collection").apply { mkdirs() }
            com.example.composition.TemplateGuide.save(
                java.io.File(dir, "$slug.json"),
                guide.copy(name = theme)
            )
            return Result.success("Template '$theme' disimpan ke koleksi Speed Draw.")
        }

        override fun listTemplateCollection(): List<String> {
            val ctx = appContext ?: return emptyList()
            val dir = java.io.File(ctx.filesDir, "template_collection")
            return dir.listFiles { f -> f.name.endsWith(".json") }
                ?.mapNotNull { f ->
                    com.example.composition.TemplateGuide.load(f)?.name
                }?.sorted() ?: emptyList()
        }

        override fun loadTemplateFromCollection(theme: String): com.example.composition.TemplateGuide? {
            val ctx = appContext ?: return null
            val slug = theme.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
            val file = java.io.File(ctx.filesDir, "template_collection/$slug.json")
            return com.example.composition.TemplateGuide.load(file)
        }

        override fun getMcpIndicator(): String {
            val st = _mcpState.value
            val funnel = _funnelConfig.value
            return when {
                st.isRunning && funnel.enabled -> "MCP:ON Funnel:ON (idle mati otomatis 30 menit)"
                st.isRunning -> "MCP:ON Funnel:OFF"
                else -> "MCP:OFF"
            }
        }

        override fun readScreenTexts(): List<String> =
            activeService?.readVisibleTexts() ?: emptyList()

        override suspend fun setTextAtPoint(
            point: com.example.domain.NormalizedPoint,
            text: String
        ): Result<String> {
            val svc = activeService
                ?: return Result.failure(IllegalStateException("Accessibility Service mati. Tidak bisa mengisi input hex."))
            val ok = svc.setTextAtNormalized(point, text)
            return if (ok) Result.success("Teks '$text' diisi ke input terkalibrasi.")
            else Result.failure(IllegalStateException("Node input tidak ditemukan/tidak bisa diisi di titik hex terkalibrasi."))
        }
    }

    fun attachService(service: AiBrushAccessibilityService) {
        initChatPersistence(service)
        activeService = service
        _serviceConnected.value = true
        if (_floatingBrushEnabled.value) {
            if (!_mcpState.value.isRunning) {
                startMcpServer()
            }
            service.setFloatingBrushVisible(true)
        }
        service.updateFloatingBrushMcpState(_mcpState.value.isRunning, _funnelConfig.value.enabled && !_funnelConfig.value.publicBaseUrl.isNullOrBlank())
        service.updateFloatingBrushRegion(_activeCalibration.value.regionSummaryLabel(), _activeCalibration.value.drawRegionEnabled)
        service.updateFloatingBrushChat(_chatMessages.value, _unreadAgentReplyCount.value)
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
        activeService?.updateFloatingBrushRegion(cal.regionSummaryLabel(), cal.drawRegionEnabled)
    }

    fun sendUserChatMessage(rawText: String): McpChatMessage? {
        val clean = rawText.trim()
        if (clean.isEmpty()) return null
        val msg = McpChatMessage(
            id = nextChatId.getAndIncrement(),
            sender = ChatSender.USER,
            author = "Kamu",
            text = clean.take(600),
            readByAgent = false
        )
        synchronized(chatLock) {
            _chatMessages.value = (_chatMessages.value + msg).takeLast(MAX_CHAT_MESSAGES)
            persistChatLocked()
        }
        activeService?.updateFloatingBrushChat(_chatMessages.value, _unreadAgentReplyCount.value)
        return msg
    }

    fun postAgentChatReply(agentName: String, message: String): McpChatMessage? {
        val clean = message.trim()
        if (clean.isEmpty()) return null
        val author = agentName.trim().ifBlank { "Muse" }.take(32)
        val msg = McpChatMessage(
            id = nextChatId.getAndIncrement(),
            sender = ChatSender.AGENT,
            author = author,
            text = clean.take(600),
            readByAgent = true
        )
        synchronized(chatLock) {
            _chatMessages.value = (_chatMessages.value + msg).takeLast(MAX_CHAT_MESSAGES)
            _unreadAgentReplyCount.value = _unreadAgentReplyCount.value + 1
            persistChatLocked()
        }
        activeService?.updateFloatingBrushChat(_chatMessages.value, _unreadAgentReplyCount.value)
        return msg
    }

    fun getChatMessages(sinceId: Int = 0, limit: Int = 20): List<McpChatMessage> {
        val cap = limit.coerceIn(1, MAX_CHAT_MESSAGES)
        return _chatMessages.value
            .filter { it.id > sinceId }
            .takeLast(cap)
    }

    fun markUserMessagesReadByAgent(upToId: Int, agentName: String = "agent") {
        val reader = agentName.trim().ifBlank { "agent" }.take(32)
        synchronized(chatLock) {
            _chatMessages.value = _chatMessages.value.map { msg ->
                if (msg.sender == ChatSender.USER && msg.id <= upToId && reader !in msg.readByAgents) {
                    // Broadcast: catat pembaca, JANGAN hapus pesan — agent lain
                    // yang terhubung lewat funnel tetap harus bisa membacanya.
                    msg.copy(
                        readByAgent = true,
                        readByAgents = msg.readByAgents + reader,
                        readAtMs = if (msg.readAtMs > 0L) msg.readAtMs else System.currentTimeMillis()
                    )
                } else {
                    msg
                }
            }
            persistChatLocked()
        }
        // Pill harus langsung menunjukkan ✓✓ dibaca + nama + jam.
        activeService?.updateFloatingBrushChat(_chatMessages.value, _unreadAgentReplyCount.value)
    }

    fun markAgentRepliesSeenByUser() {
        _unreadAgentReplyCount.value = 0
        activeService?.updateFloatingBrushChat(_chatMessages.value, 0)
    }

    fun clearChatHistory() {
        synchronized(chatLock) {
            _chatMessages.value = emptyList()
            _unreadAgentReplyCount.value = 0
            persistChatLocked()
        }
        activeService?.updateFloatingBrushChat(emptyList(), 0)
    }

    fun updateDrawRegionPreset(preset: DrawRegionPreset): CalibrationMap {
        val cur = _activeCalibration.value
        val updated = if (preset == DrawRegionPreset.FULL || preset.rect == null) {
            cur.copy(drawRegionEnabled = false, allowedDrawRegion = null)
        } else {
            cur.copy(drawRegionEnabled = true, allowedDrawRegion = preset.rect)
        }
        _activeCalibration.value = updated
        activeService?.updateFloatingBrushRegion(updated.regionSummaryLabel(), updated.drawRegionEnabled)
        onCalibrationChanged?.invoke(updated)
        if (updated.confirmedByUser) onCalibrationConfirmed?.invoke(updated)
        return updated
    }

    fun setCustomDrawRegion(canvasRelativeRect: NormalizedRect): CalibrationMap {
        val cur = _activeCalibration.value
        val updated = cur.copy(
            drawRegionEnabled = true,
            allowedDrawRegion = canvasRelativeRect
        )
        val clamped = updated.normalizedDrawRegionClamped()
        val finalCal = updated.copy(allowedDrawRegion = clamped)
        _activeCalibration.value = finalCal
        activeService?.updateFloatingBrushRegion(finalCal.regionSummaryLabel(), finalCal.drawRegionEnabled)
        onCalibrationChanged?.invoke(finalCal)
        if (finalCal.confirmedByUser) onCalibrationConfirmed?.invoke(finalCal)
        return finalCal
    }

    fun setDrawRegionEnabled(enabled: Boolean): CalibrationMap {
        val cur = _activeCalibration.value
        val updated = if (!enabled) {
            cur.copy(drawRegionEnabled = false)
        } else {
            val rect = cur.allowedDrawRegion ?: DrawRegionPreset.CENTER.rect
            cur.copy(drawRegionEnabled = true, allowedDrawRegion = rect)
        }
        _activeCalibration.value = updated
        activeService?.updateFloatingBrushRegion(updated.regionSummaryLabel(), updated.drawRegionEnabled)
        onCalibrationChanged?.invoke(updated)
        if (updated.confirmedByUser) onCalibrationConfirmed?.invoke(updated)
        return updated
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
        if (visible && !_mcpState.value.isRunning) {
            startMcpServer()
        }
        val svc = activeService ?: return false
        svc.setFloatingBrushVisible(visible)
        return true
    }

    fun requestStartFunnelFromOverlay() {
        if (!_mcpState.value.isRunning) {
            startMcpServer()
        }
        onStartFunnelRequested?.invoke()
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
        activeService?.updateFloatingBrushMcpState(
            _mcpState.value.isRunning,
            config.enabled && !config.publicEndpointUrl.isNullOrBlank()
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
        lastMcpActivityMs = System.currentTimeMillis()
        idleWatchJob?.cancel()
        idleWatchJob = busScope.launch {
            // Privasi: Funnel/MCP mati otomatis sesudah idle 30 menit tanpa
            // request. Indikator pill berubah MCP mati; pengguna bisa
            // menyalakan lagi dari pill/aplikasi.
            while (true) {
                kotlinx.coroutines.delay(60_000)
                val running = mcpServer?.state?.value?.isRunning == true
                if (IdlePolicy.shouldAutoOff(
                        serverRunning = running,
                        funnelEnabled = _funnelConfig.value.enabled,
                        lastActivityMs = lastMcpActivityMs,
                        nowMs = System.currentTimeMillis()
                    )
                ) {
                    stopMcpServer()
                    _status.value = _status.value.copy(
                        statusMessage = "MCP/Funnel dimatikan otomatis (idle 30 menit). Nyalakan lagi dari pill bila perlu."
                    )
                    break
                }
            }
        }
        mcpStateJob = busScope.launch {
            server.state.collect { st ->
                if (st.requestCount != _mcpState.value.requestCount) {
                    lastMcpActivityMs = System.currentTimeMillis()
                }
                _mcpState.value = st
                val fCfg = _funnelConfig.value
                activeService?.updateFloatingBrushMcpState(
                    st.isRunning,
                    fCfg.enabled && !fCfg.publicEndpointUrl.isNullOrBlank()
                )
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
        idleWatchJob?.cancel()
        idleWatchJob = null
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

    fun bringAppToFront(context: android.content.Context) {
        val intent = android.content.Intent(context, com.example.MainActivity::class.java).apply {
            addFlags(
                android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                    android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        try {
            (activeService ?: context).startActivity(intent)
        } catch (_: Exception) {
        }
    }
}
