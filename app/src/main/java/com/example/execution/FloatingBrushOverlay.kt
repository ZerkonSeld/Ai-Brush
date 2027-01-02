package com.example.execution

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.example.domain.DrawRegionPreset
import com.example.mcp.ChatSender
import com.example.mcp.ChatStatus
import com.example.mcp.McpChatMessage
import kotlin.math.abs

/**
 * Floating Brush overlay ringkas di tepi layar tanpa menutupi canvas.
 * - Kondisi tertutup: gelembung kuas `✎` + pill mini `💬` (hanya ~52dp di tepi layar).
 * - Kondisi terbuka (ketuk `✎`): hanya bilah tombol ringkas 2 baris (tanpa panel chat besar);
 *   semua label utuh terbaca tanpa terpotong di tepi kiri.
 * - Chat composer hanya muncul saat pengguna mengetuk pill `💬` / `Chat`, dan bisa dilipat lagi.
 * - Region mendukung preset cepat + mode `Bebas (Geser/Ubah)` langsung di atas canvas.
 */
class FloatingBrushOverlay(
    private val context: Context,
    private val windowManager: WindowManager,
    private val useAccessibilityOverlay: Boolean = true,
    private val onDrawClick: () -> Unit,
    private val onScanClick: () -> Unit,
    private val onConfirmClick: () -> Unit,
    private val onToggleMcpClick: () -> Unit,
    private val onStartFunnelClick: () -> Unit = {},
    private val onStopClick: () -> Unit,
    private val onCloseClick: () -> Unit,
    private val onSendChatClick: (String) -> Unit = {},
    private val onChatOpened: () -> Unit = {},
    private val onRegionPresetClick: (DrawRegionPreset) -> Unit = {},
    private val onPickRegionBoxClick: () -> Unit = {}
) {
    private var rootView: LinearLayout? = null
    private var windowParams: WindowManager.LayoutParams? = null
    private var panelView: LinearLayout? = null
    private var regionPanelView: LinearLayout? = null
    private var chatDrawerView: LinearLayout? = null
    private var controlRows: List<View> = emptyList()
    private var bubbleView: TextView? = null
    private var miniChatPill: TextView? = null
    private var mcpBtn: TextView? = null
    private var funnelBtn: TextView? = null
    private var regionToggleBtn: TextView? = null
    private var chatToggleBtn: TextView? = null
    private var chatConnHint: TextView? = null
    private var chatStatusHint: TextView? = null
    private var feedbackText: TextView? = null
    private var chatListContainer: LinearLayout? = null
    private var chatScrollView: ScrollView? = null
    private var chatInput: EditText? = null

    private var expanded = false
    private var regionStripOpen = false
    private var chatDrawerOpen = false
    private var mcpRunning = false
    private var funnelActive = false
    private var regionLabel = DrawRegionPreset.FULL.label
    private var regionEnabled = false
    private var currentMessages: List<McpChatMessage> = emptyList()
    private var unreadAgentCount = 0
    // Id balasan agent terakhir yang sudah disinkronkan ke pill. -1 = belum
    // sinkron pertama (pesan lama dari antrean persisten tidak auto-buka).
    private var lastAgentReplyIdSynced = -1

    val isShowing: Boolean get() = rootView != null
    val isChatOpen: Boolean get() = expanded && chatDrawerOpen

    @SuppressLint("ClickableViewAccessibility")
    fun show(): Result<Unit> {
        if (!useAccessibilityOverlay && !Settings.canDrawOverlays(context)) {
            return Result.failure(IllegalStateException("Izin 'Tampil di atas aplikasi lain' belum aktif."))
        }
        if (rootView != null) return Result.success(Unit)

        val density = context.resources.displayMetrics.density
        val screenWidthPx = context.resources.displayMetrics.widthPixels
        fun dp(v: Int): Int = (v * density).toInt()

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP or Gravity.END
        }

        val panelBg = GradientDrawable().apply {
            setColor(Color.parseColor("#F217181E"))
            cornerRadius = dp(16).toFloat()
            setStroke(dp(1), Color.parseColor("#55FAF7F2"))
        }
        val maxPanelWidthPx = minOf(dp(292), (screenWidthPx - dp(68)).coerceAtLeast(dp(210)))
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = panelBg
            setPadding(dp(8), dp(7), dp(8), dp(7))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            visibility = if (expanded) View.VISIBLE else View.GONE
        }

        fun makeChipButton(label: String, textColor: String, bgColor: String = "#232530", onClick: () -> Unit): TextView {
            val bg = GradientDrawable().apply {
                setColor(Color.parseColor(bgColor))
                cornerRadius = dp(10).toFloat()
            }
            return TextView(context).apply {
                text = label
                textSize = 11f
                setSingleLine(true)
                setTextColor(Color.parseColor(textColor))
                background = bg
                setPadding(dp(8), dp(5), dp(8), dp(5))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = dp(4) }
                setOnClickListener { onClick() }
            }
        }

        // Baris 1: Aksi utama (rapi tanpa terpotong di kiri)
        val row1 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val drawBtn = makeChipButton("Gambar", "#8CE99A", "#1E352B") {
            setExpanded(false)
            onDrawClick()
        }
        val scanBtn = makeChipButton("Scan", "#FAF7F2") {
            onScanClick()
        }
        val confirmBtn = makeChipButton("Simpan", "#F5C36A") {
            onConfirmClick()
        }
        val stopBtn = makeChipButton("Stop", "#F07167") {
            onStopClick()
        }
        val closeBtn = makeChipButton("✕", "#ADB5BD") {
            setInputFocusable(false)
            onCloseClick()
        }.apply {
            (layoutParams as LinearLayout.LayoutParams).rightMargin = 0
        }

        row1.addView(drawBtn)
        row1.addView(scanBtn)
        row1.addView(confirmBtn)
        row1.addView(stopBtn)
        row1.addView(closeBtn)
        panel.addView(row1)

        // Baris 2: MCP, Funnel, Region, dan toggle Chat pill
        val row2 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(5) }
        }
        val mcpToggle = makeChipButton(formatMcpBtnText(), if (mcpRunning) "#63E6BE" else "#F5C36A") {
            onToggleMcpClick()
        }
        val funnelToggle = makeChipButton(formatFunnelBtnText(), if (funnelActive) "#63E6BE" else "#F5C36A") {
            onStartFunnelClick()
        }
        val regionBtn = makeChipButton(formatRegionBtnText(), if (regionEnabled) "#F5C36A" else "#ADB5BD") {
            regionStripOpen = !regionStripOpen
            regionPanelView?.visibility = if (regionStripOpen) View.VISIBLE else View.GONE
            clampWindowToScreen()
        }
        val chatToggle = makeChipButton(formatChatBtnText(), "#63E6BE", "#1B2E2B") {
            toggleChatDrawer()
        }.apply {
            (layoutParams as LinearLayout.LayoutParams).rightMargin = 0
        }

        row2.addView(mcpToggle)
        row2.addView(funnelToggle)
        row2.addView(regionBtn)
        row2.addView(chatToggle)
        panel.addView(row2)

        // Panel Region (tersembunyi kecuali diketuk Reg:...) — 2 baris rapi tanpa scroll clipping
        val regionPanel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (regionStripOpen) View.VISIBLE else View.GONE
            setPadding(0, dp(6), 0, dp(2))
        }
        val regRowA = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val regRowB = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        }
        fun makeRegionChip(label: String, strokeHex: String, onClick: () -> Unit): TextView {
            val bg = GradientDrawable().apply {
                setColor(Color.parseColor("#262833"))
                cornerRadius = dp(9).toFloat()
                setStroke(dp(1), Color.parseColor(strokeHex))
            }
            return TextView(context).apply {
                text = label
                textSize = 10.5f
                setSingleLine(true)
                setTextColor(Color.parseColor("#FAF7F2"))
                background = bg
                setPadding(dp(8), dp(4), dp(8), dp(4))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = dp(4) }
                setOnClickListener { onClick() }
            }
        }
        regRowA.addView(makeRegionChip("Penuh (Off)", "#ADB5BD") { onRegionPresetClick(DrawRegionPreset.FULL) })
        regRowA.addView(makeRegionChip("Tengah", "#F5C36A") { onRegionPresetClick(DrawRegionPreset.CENTER) })
        regRowA.addView(makeRegionChip("Kiri", "#F5C36A") { onRegionPresetClick(DrawRegionPreset.LEFT) })
        regRowA.addView(makeRegionChip("Kanan", "#F5C36A") { onRegionPresetClick(DrawRegionPreset.RIGHT) })

        regRowB.addView(makeRegionChip("Atas", "#F5C36A") { onRegionPresetClick(DrawRegionPreset.TOP) })
        regRowB.addView(makeRegionChip("Bawah", "#F5C36A") { onRegionPresetClick(DrawRegionPreset.BOTTOM) })
        regRowB.addView(makeRegionChip("⛶ Bebas (Geser/Ubah)", "#63E6BE") {
            setExpanded(false)
            onPickRegionBoxClick()
        })

        regionPanel.addView(regRowA)
        regionPanel.addView(regRowB)
        panel.addView(regionPanel)

        val statusHint = TextView(context).apply {
            text = ""
            textSize = 10.5f
            setTextColor(Color.parseColor("#CCF5C36A"))
            setPadding(dp(4), dp(5), dp(4), dp(1))
            maxWidth = maxPanelWidthPx
            visibility = View.GONE
        }
        panel.addView(statusHint)

        // Drawer Chat Ringkas (TERTUTUP secara default — HANYA terbuka saat pill Chat/💬 diketuk!)
        val chatDrawer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (chatDrawerOpen) View.VISIBLE else View.GONE
            layoutParams = LinearLayout.LayoutParams(
                maxPanelWidthPx,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        }

        val divider = View(context).apply {
            setBackgroundColor(Color.parseColor("#33FAF7F2"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(1)
            ).apply { bottomMargin = dp(5) }
        }
        chatDrawer.addView(divider)

        val chatHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(2), dp(3))
        }
        val connHint = TextView(context).apply {
            text = formatChatConnText()
            textSize = 10f
            setTextColor(Color.parseColor(if (mcpRunning && funnelActive) "#63E6BE" else "#F5C36A"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val collapseChatBtn = TextView(context).apply {
            text = "Tutup"
            textSize = 10.5f
            setTextColor(Color.parseColor("#ADB5BD"))
            setPadding(dp(8), dp(2), dp(4), dp(2))
            setOnClickListener { setChatOpen(false) }
        }
        chatHeader.addView(connHint)
        chatHeader.addView(collapseChatBtn)
        chatDrawer.addView(chatHeader)
        // Indikator status jelas: terkirim menunggu / dibaca nama+jam /
        // dibalas / belum dibaca agent (jujur, dengan batas MCP).
        val chatStatusHintView = TextView(context).apply {
            text = ChatStatus.statusLine(currentMessages)
            textSize = 10f
            setTextColor(Color.parseColor("#F5C36A"))
            setPadding(dp(2), 0, dp(2), dp(3))
        }
        chatDrawer.addView(chatStatusHintView)

        val chatMsgList = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(2))
        }
        val chatScroll = ScrollView(context).apply {
            val scrollBg = GradientDrawable().apply {
                setColor(Color.parseColor("#AA111217"))
                cornerRadius = dp(10).toFloat()
            }
            background = scrollBg
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(74)
            )
            addView(chatMsgList)
        }
        chatDrawer.addView(chatScroll)

        val composerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(5) }
        }

        val inputBg = GradientDrawable().apply {
            setColor(Color.parseColor("#242630"))
            cornerRadius = dp(10).toFloat()
            setStroke(dp(1), Color.parseColor("#44FAF7F2"))
        }
        val inputBox = EditText(context).apply {
            hint = "Pesan ke Muse / MCP..."
            setHintTextColor(Color.parseColor("#88FAF7F2"))
            setTextColor(Color.parseColor("#FAF7F2"))
            textSize = 11.5f
            background = inputBg
            setPadding(dp(9), dp(5), dp(9), dp(5))
            maxLines = 2
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEND
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnTouchListener { _, ev ->
                if (ev.action == MotionEvent.ACTION_UP) {
                    focusComposerInput()
                }
                false
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    submitComposerInput()
                    true
                } else {
                    false
                }
            }
        }

        val sendBtnBg = GradientDrawable().apply {
            setColor(Color.parseColor("#2D6A4F"))
            cornerRadius = dp(10).toFloat()
        }
        val sendBtn = TextView(context).apply {
            text = "Kirim"
            textSize = 11f
            setTextColor(Color.parseColor("#FAF7F2"))
            background = sendBtnBg
            setPadding(dp(10), dp(6), dp(10), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = dp(6) }
            setOnClickListener { submitComposerInput() }
        }

        composerRow.addView(inputBox)
        composerRow.addView(sendBtn)
        chatDrawer.addView(composerRow)
        controlRows = listOf(row1, row2, regionPanel, statusHint)
        panel.addView(chatDrawer)

        // Kolom pill kecil di tepi kanan (tetap mungil agar canvas tidak tertutup)
        val pillCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }

        val bubbleBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#EE16161A"))
            setStroke(dp(2), Color.parseColor(if (mcpRunning) "#63E6BE" else "#F5C36A"))
        }
        val bubble = TextView(context).apply {
            text = "✎"
            textSize = 17f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#FAF7F2"))
            background = bubbleBg
            width = dp(42)
            height = dp(42)
            contentDescription = "Floating Brush AI Brush"
        }

        val miniPillBg = GradientDrawable().apply {
            setColor(Color.parseColor("#EE16161A"))
            cornerRadius = dp(12).toFloat()
            setStroke(dp(1), Color.parseColor("#6663E6BE"))
        }
        val miniPill = TextView(context).apply {
            text = formatMiniChatPillText()
            textSize = 10f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#63E6BE"))
            background = miniPillBg
            setPadding(dp(7), dp(4), dp(7), dp(4))
            contentDescription = "Buka composer chat Muse MCP"
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
            setOnClickListener {
                setChatOpen(!isChatOpen)
                if (isChatOpen) focusComposerInput()
            }
        }

        pillCol.addView(bubble)
        pillCol.addView(miniPill)

        val spacer = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(6), dp(1))
        }

        root.addView(panel)
        root.addView(spacer)
        root.addView(pillCol)

        val type = when {
            useAccessibilityOverlay -> WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else -> {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(6)
            y = dp(120)
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        }

        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragged = false

        bubble.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startX = params.x
                    startY = params.y
                    dragged = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = downRawX - ev.rawX
                    val dy = ev.rawY - downRawY
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) {
                        dragged = true
                        val maxX = (screenWidthPx - dp(56)).coerceAtLeast(0)
                        params.x = (startX + dx.toInt()).coerceIn(0, maxX)
                        params.y = (startY + dy.toInt()).coerceAtLeast(dp(24))
                        try {
                            windowManager.updateViewLayout(root, params)
                        } catch (_: Exception) {
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragged) setExpanded(!expanded)
                    true
                }
                else -> false
            }
        }

        return try {
            windowManager.addView(root, params)
            rootView = root
            windowParams = params
            panelView = panel
            regionPanelView = regionPanel
            chatDrawerView = chatDrawer
            bubbleView = bubble
            miniChatPill = miniPill
            mcpBtn = mcpToggle
            funnelBtn = funnelToggle
            regionToggleBtn = regionBtn
            chatToggleBtn = chatToggle
            chatConnHint = connHint
            chatStatusHint = chatStatusHintView
            feedbackText = statusHint
            chatListContainer = chatMsgList
            chatScrollView = chatScroll
            chatInput = inputBox
            renderChatMessages()
            Result.success(Unit)
        } catch (e: Exception) {
            rootView = null
            windowParams = null
            Result.failure(e)
        }
    }

    private fun submitComposerInput() {
        val box = chatInput ?: return
        val text = box.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return
        box.setText("")
        hideSoftKeyboard()
        setInputFocusable(false)
        onSendChatClick(text)
    }

    private fun focusComposerInput() {
        setInputFocusable(true)
        chatInput?.let { box ->
            box.requestFocus()
            box.post {
                try {
                    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                    imm?.showSoftInput(box, InputMethodManager.SHOW_IMPLICIT)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun hideSoftKeyboard() {
        val box = chatInput ?: return
        try {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(box.windowToken, 0)
        } catch (_: Exception) {
        }
    }

    private fun setInputFocusable(focusable: Boolean) {
        val root = rootView ?: return
        val params = windowParams ?: return
        val targetFlags = if (focusable) {
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        }
        if (params.flags != targetFlags) {
            params.flags = targetFlags
            try {
                windowManager.updateViewLayout(root, params)
            } catch (_: Exception) {
            }
        }
    }

    private fun clampWindowToScreen() {
        val root = rootView ?: return
        val params = windowParams ?: return
        root.post {
            val sw = context.resources.displayMetrics.widthPixels
            val w = root.width
            if (w > 0 && params.x + w > sw) {
                params.x = (sw - w).coerceAtLeast(0)
                try {
                    windowManager.updateViewLayout(root, params)
                } catch (_: Exception) {
                }
            }
        }
    }

    fun setExpanded(open: Boolean) {
        expanded = open
        panelView?.visibility = if (open) View.VISIBLE else View.GONE
        if (!open) {
            chatDrawerOpen = false
            chatDrawerView?.visibility = View.GONE
            regionStripOpen = false
            regionPanelView?.visibility = View.GONE
            hideSoftKeyboard()
            setInputFocusable(false)
        } else {
            clampWindowToScreen()
        }
        if (open) renderChatMessages()
        miniChatPill?.text = formatMiniChatPillText()
        chatToggleBtn?.text = formatChatBtnText()
    }

    fun setChatOpen(open: Boolean) {
        if (open) {
            expanded = true
            chatDrawerOpen = true
            panelView?.visibility = View.VISIBLE
            chatDrawerView?.visibility = View.VISIBLE
            controlRows.forEach { it.visibility = View.GONE }
            if (unreadAgentCount > 0) onChatOpened()
            renderChatMessages()
            clampWindowToScreen()
        } else {
            chatDrawerOpen = false
            chatDrawerView?.visibility = View.GONE
            controlRows.forEach { it.visibility = View.VISIBLE }
            regionPanelView?.visibility = if (regionStripOpen) View.VISIBLE else View.GONE
            hideSoftKeyboard()
            setInputFocusable(false)
        }
        miniChatPill?.text = formatMiniChatPillText()
        chatToggleBtn?.text = formatChatBtnText()
    }

    private fun toggleChatDrawer() {
        setChatOpen(!isChatOpen)
        if (isChatOpen) focusComposerInput()
    }

    fun updateMcpRunning(running: Boolean, funnelIsActive: Boolean = funnelActive) {
        mcpRunning = running
        funnelActive = funnelIsActive
        mcpBtn?.apply {
            text = formatMcpBtnText()
            setTextColor(Color.parseColor(if (running) "#63E6BE" else "#F5C36A"))
        }
        funnelBtn?.apply {
            text = formatFunnelBtnText()
            setTextColor(Color.parseColor(if (funnelIsActive) "#63E6BE" else "#F5C36A"))
        }
        chatConnHint?.apply {
            text = formatChatConnText()
            setTextColor(Color.parseColor(if (running && funnelIsActive) "#63E6BE" else "#F5C36A"))
        }
        val bg = bubbleView?.background as? GradientDrawable
        val density = context.resources.displayMetrics.density
        bg?.setStroke((2 * density).toInt(), Color.parseColor(if (running) "#63E6BE" else "#F5C36A"))
    }

    fun updateRegionState(label: String, enabled: Boolean) {
        regionLabel = label
        regionEnabled = enabled
        regionToggleBtn?.apply {
            text = formatRegionBtnText()
            setTextColor(Color.parseColor(if (enabled) "#F5C36A" else "#ADB5BD"))
        }
    }

    private val chatTickHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val chatTick = object : Runnable {
        override fun run() {
            // Umur pesan menunggu harus berubah jadi peringatan jujur
            // walau tidak ada pesan baru yang memicu update.
            refreshChatStatusViews()
            if (isShowing) chatTickHandler.postDelayed(this, 30_000L)
        }
    }

    private fun refreshChatStatusViews() {
        chatStatusHint?.text = ChatStatus.statusLine(currentMessages)
        miniChatPill?.text = formatMiniChatPillText()
        chatToggleBtn?.text = formatChatBtnText()
        if (isChatOpen) renderChatMessages()
    }

    fun updateChatMessages(messages: List<McpChatMessage>, unreadCount: Int) {
        currentMessages = messages
        val latestAgentReplyId = messages
            .filter { it.sender == ChatSender.AGENT }
            .maxOfOrNull { it.id } ?: 0
        val isFirstSync = lastAgentReplyIdSynced < 0
        val hasNewAgentReply = !isFirstSync && latestAgentReplyId > lastAgentReplyIdSynced
        lastAgentReplyIdSynced = maxOf(lastAgentReplyIdSynced, latestAgentReplyId)
        unreadAgentCount = if (isChatOpen) 0 else unreadCount
        if (isChatOpen && unreadCount > 0) {
            onChatOpened()
        }
        renderChatMessages()
        // Balasan agent baru harus langsung terlihat, bukan cuma badge:
        // buka drawer chat otomatis supaya Kazaya tidak perlu buka-tutup aplikasi.
        if (hasNewAgentReply && unreadCount > 0 && isShowing && !isChatOpen) {
            setChatOpen(true)
        }
        refreshChatStatusViews()
        chatTickHandler.removeCallbacks(chatTick)
        if (isShowing) chatTickHandler.postDelayed(chatTick, 30_000L)
    }

    private fun renderChatMessages() {
        val container = chatListContainer ?: return
        container.removeAllViews()
        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        if (currentMessages.isEmpty()) {
            val emptyView = TextView(context).apply {
                text = "Ketik perintah gambar untuk Muse / agent MCP..."
                textSize = 10.5f
                setTextColor(Color.parseColor("#88FAF7F2"))
                setPadding(dp(4), dp(4), dp(4), dp(4))
            }
            container.addView(emptyView)
            return
        }

        for (msg in currentMessages.takeLast(12)) {
            val isAgent = msg.sender == ChatSender.AGENT
            val row = TextView(context).apply {
                text = "${msg.author}: ${msg.text}${ChatStatus.messageSuffix(msg, currentMessages)}"
                textSize = 10.5f
                setTextColor(Color.parseColor(if (isAgent) "#8CE99A" else "#FAF7F2"))
                setPadding(dp(4), dp(2), dp(4), dp(3))
            }
            container.addView(row)
        }
        chatScrollView?.post { chatScrollView?.fullScroll(View.FOCUS_DOWN) }
    }

    private fun formatMcpBtnText(): String =
        if (mcpRunning) "MCP:ON" else "Mulai MCP"

    private fun formatFunnelBtnText(): String =
        if (funnelActive) "Funnel:ON" else "Funnel"

    private fun formatChatConnText(): String = when {
        mcpRunning && funnelActive -> "Muse / MCP · Funnel Aktif"
        mcpRunning -> "MCP Lokal Aktif · Funnel Belum Aktif"
        else -> "MCP Mati · Ketuk Mulai MCP"
    }

    private fun formatChatBtnText(): String = when {
        isChatOpen -> "💬 Tutup"
        unreadAgentCount > 0 -> "💬 ($unreadAgentCount)"
        else -> when (ChatStatus.state(currentMessages)) {
            ChatStatus.State.WAITING -> "💬⏳"
            ChatStatus.State.STALE -> "💬⚠"
            ChatStatus.State.READ -> "💬✓✓"
            else -> "💬 Chat"
        }
    }

    private fun formatRegionBtnText(): String =
        if (regionEnabled) "Reg:$regionLabel" else "Reg:Penuh"

    private fun formatMiniChatPillText(): String =
        ChatStatus.miniPillText(currentMessages, unreadAgentCount)

    fun showTransientMessage(msg: String) {
        setExpanded(true)
        feedbackText?.apply {
            text = msg
            visibility = View.VISIBLE
        }
        clampWindowToScreen()
    }

    fun hide() {
        chatTickHandler.removeCallbacks(chatTick)
        hideSoftKeyboard()
        val view = rootView ?: return
        try {
            windowManager.removeView(view)
        } catch (_: Exception) {
        } finally {
            rootView = null
            windowParams = null
            panelView = null
            regionPanelView = null
            chatDrawerView = null
            bubbleView = null
            miniChatPill = null
            mcpBtn = null
            funnelBtn = null
            regionToggleBtn = null
            chatToggleBtn = null
            chatConnHint = null
            chatStatusHint = null
            feedbackText = null
            chatListContainer = null
            chatScrollView = null
            chatInput = null
            expanded = false
            regionStripOpen = false
            chatDrawerOpen = false
        }
    }
}
