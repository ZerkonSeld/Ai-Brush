package com.example.mcp

import android.util.Base64
import com.example.domain.CalibrationMap
import com.example.domain.NormalizedRect
import com.example.execution.SafetyGuard
import com.example.execution.SafetyVerdict
import com.example.validation.ParseResult
import com.example.validation.StrokeValidator
import com.example.validation.TolerantStrokeParser
import org.json.JSONArray
import org.json.JSONObject

/**
 * Dispatcher JSON-RPC 2.0 Model Context Protocol (MCP) murni & teruji.
 * - Tidak pernah berpura-pura memiliki screenshot/vision bila OS belum mendukung.
 * - Semua perintah draw_strokes WAJIB melewati StrokeValidator ketat + SafetyGuard.
 */
class McpBridgeEngine(
    private val host: McpHostBridge
) {
    /**
     * Proses satu pesan JSON-RPC 2.0.
     * Mengembalikan null untuk notifikasi (tanpa `id`).
     */
    suspend fun handleJsonRpc(
        rawBody: String,
        onToolCalled: ((String) -> Unit)? = null
    ): String? {
        val req = try {
            JSONObject(rawBody)
        } catch (e: Exception) {
            return errorResponse(JSONObject.NULL, -32700, "Parse error: ${e.message}").toString()
        }

        val id = if (req.has("id")) req.get("id") else null
        val method = req.optString("method", "")
        val params = req.optJSONObject("params") ?: JSONObject()

        if (method.startsWith("notifications/")) {
            return null
        }
        if (id == null) {
            return null
        }

        return when (method) {
            "initialize" -> {
                val result = JSONObject()
                    .put("protocolVersion", McpServerState.PROTOCOL_VERSION)
                    .put(
                        "capabilities",
                        JSONObject().put("tools", JSONObject().put("listChanged", false))
                    )
                    .put(
                        "serverInfo",
                        JSONObject()
                            .put("name", "ai-brush-mcp")
                            .put("version", "1.6.6")
                    )
                successResponse(id, result).toString()
            }

            "ping" -> successResponse(id, JSONObject()).toString()

            "tools/list" -> {
                val result = JSONObject().put("tools", McpToolDefinitions.buildToolsListJson())
                successResponse(id, result).toString()
            }

            "tools/call" -> {
                val name = params.optString("name", "")
                val args = params.optJSONObject("arguments") ?: JSONObject()
                onToolCalled?.invoke(name)
                val toolResult = dispatchTool(name, args)
                successResponse(id, toolResult).toString()
            }

            else -> errorResponse(id, -32601, "Method tidak dikenal: '$method'").toString()
        }
    }

    private suspend fun dispatchTool(name: String, args: JSONObject): JSONObject {
        return when (name) {
            "get_calibration" -> {
                val cal = host.getCalibration()
                val st = host.getExecutionStatus()
                val activeBounds = cal.activeGridBounds()
                val unreadUserMsgs = host.getChatMessages(sinceId = 0, limit = 20)
                    .filter { it.sender == ChatSender.USER && !it.readByAgent }
                val payload = JSONObject()
                    .put("confirmedByUser", cal.confirmedByUser)
                    .put("readyForExecution", cal.isReadyForExecution)
                    .put("accessibilityConnected", host.isAccessibilityConnected())
                    .put("canvas", cal.canvas?.toJson() ?: JSONObject.NULL)
                    .put("drawRegionEnabled", cal.drawRegionEnabled)
                    .put("drawRegionLabel", cal.regionSummaryLabel())
                    .put("allowedDrawRegionNormalized", cal.normalizedDrawRegionClamped()?.toJson() ?: JSONObject.NULL)
                    .put("allowedDrawRegionScreen", cal.screenAllowedDrawRect()?.toJson() ?: JSONObject.NULL)
                    .put(
                        "allowedDrawRegionGrid",
                        JSONObject()
                            .put("minX", (activeBounds?.minX ?: 0f).toDouble())
                            .put("minY", (activeBounds?.minY ?: 0f).toDouble())
                            .put("maxX", (activeBounds?.maxX ?: 50f).toDouble())
                            .put("maxY", (activeBounds?.maxY ?: 50f).toDouble())
                    )
                    .put("pencil", cal.pencil?.let { JSONObject().put("x", it.x).put("y", it.y) } ?: JSONObject.NULL)
                    .put("colorPanel", cal.colorPanel?.let { JSONObject().put("x", it.x).put("y", it.y) } ?: JSONObject.NULL)
                    .put("blackColor", cal.blackColor?.let { JSONObject().put("x", it.x).put("y", it.y) } ?: JSONObject.NULL)
                    .put("sizeSlider", cal.sizeSlider?.toJson() ?: JSONObject.NULL)
                    .put("forbiddenZones", JSONArray().apply { cal.forbiddenZones.forEach { put(it.toJson()) } })
                    .put("executionRunning", st.isRunning)
                    .put("executionPaused", st.isPaused)
                    .put("executionPercent", st.percent)
                    .put("executionMessage", st.statusMessage)
                    .put("unreadUserChatCount", unreadUserMsgs.size)
                    .put("latestUserChatMessage", unreadUserMsgs.lastOrNull()?.text ?: JSONObject.NULL)
                    .put("templateGuideActive", host.getTemplateGuide() != null)
                    .put("templateGuideName", host.getTemplateGuide()?.name ?: JSONObject.NULL)
                    .put("templateGuideHint", if (host.getTemplateGuide() != null)
                        "Baca get_template_guide sebelum menggambar: value map + flow arsir gambar acuan."
                    else JSONObject.NULL)
                textToolResult(payload.toString(2), isError = false)
            }

            "capture_screen" -> {
                val cropMode = args.optString("crop", "canvas")
                val cropCanvas = cropMode != "full"
                val capture = host.captureScreenPng(cropCanvas)
                if (capture.isFailure) {
                    val reason = capture.exceptionOrNull()?.message
                        ?: "Gagal mengambil screenshot layar (butuh Accessibility aktif & Android 11+)."
                    textToolResult(reason, isError = true)
                } else {
                    val frame = capture.getOrThrow()
                    val b64 = Base64.encodeToString(frame.pngBytes, Base64.NO_WRAP)
                    val meta = JSONObject()
                        .put("width", frame.width)
                        .put("height", frame.height)
                        .put("crop", frame.cropMode)
                        .put("darknessMean", frame.darknessMean.toDouble())
                        .put("bytes", frame.pngBytes.size)
                    JSONObject()
                        .put(
                            "content",
                            JSONArray()
                                .put(
                                    JSONObject()
                                        .put("type", "image")
                                        .put("data", b64)
                                        .put("mimeType", "image/png")
                                )
                                .put(
                                    JSONObject()
                                        .put("type", "text")
                                        .put("text", meta.toString())
                                )
                        )
                        .put("isError", false)
                }
            }

            "tap_tool" -> handleTapTool(args)

            "draw_strokes" -> handleDrawStrokes(args)

            "get_chat_messages" -> handleGetChatMessages(args)

            "send_chat_reply", "reply_chat_message" -> handleSendChatReply(args)

            "list_active_plan" -> {
                val plan = host.getActivePlan()
                if (plan == null) {
                    textToolResult("Belum ada rencana gambar aktif.", isError = false)
                } else {
                    val obj = JSONObject()
                        .put("theme", plan.theme)
                        .put("sourceLabel", plan.sourceLabel)
                        .put("isAiGenerated", plan.isAiGenerated)
                        .put("strokeCount", plan.executableStrokes.size)
                        .put("budgetMode", plan.budgetMode.name)
                        .put("errorBefore", plan.errorBefore.toDouble())
                        .put("errorAfter", plan.errorAfter.toDouble())
                    textToolResult(obj.toString(2), isError = false)
                }
            }

            "get_template_guide" -> {
                val guide = host.getTemplateGuide()
                if (guide == null) {
                    textToolResult(
                        JSONObject()
                            .put("templateGuideActive", false)
                            .put("message", "Belum ada gambar acuan ditempel. Minta pengguna menempel gambar di Studio: tombol 'Tempel Gambar Acuan', lalu panggil get_template_guide lagi.")
                            .toString(2),
                        isError = false
                    )
                } else {
                    textToolResult(guide.toAgentJson().toString(2), isError = false)
                }
            }

            "get_scene_ir" -> {
                val plan = host.getActivePlan()
                val guide = host.getTemplateGuide()
                val target = guide?.targetGrid()
                    ?: com.example.composition.TargetFieldGenerator.buildForTheme(plan?.theme ?: "Potret").darkness
                val current = com.example.composition.StrokeSimulator.rasterize(com.example.composition.DarknessGrid(), plan?.executableStrokes ?: emptyList())
                val mse = current.meanSquaredError(target)
                val deficits = current.computeDeficits(target, cellSize = 10, minDeficit = 0.04f)
                val obj = JSONObject()
                    .put("theme", plan?.theme ?: "Potret")
                    .put("templateGuideActive", guide != null)
                    .put("templateGuideName", guide?.name ?: JSONObject.NULL)
                    .put("errorTargetSource", if (guide != null) "template_guide" else "theme_field")
                    .put("meanError", mse.toDouble())
                    .put("macroFormsReady", plan?.macroFormsReady ?: true)
                    .put("maxDeficitRegion", deficits.firstOrNull()?.let {
                        JSONObject().put("id", it.box.id).put("deficit", it.deficit.toDouble()).put("current", it.currentDarkness.toDouble()).put("target", it.targetDarkness.toDouble())
                    } ?: JSONObject.NULL)
                textToolResult(obj.toString(2), isError = false)
            }

            "simulate_strokes" -> {
                val strokesArr = args.optJSONArray("strokes")
                    ?: return@dispatchTool textToolResult("DITOLAK: field 'strokes' wajib.", isError = true)
                val envelope = JSONObject().put("phase", "SHADING").put("diagnosis", "Simulasi MCP").put("strokes", strokesArr)
                val parsed = TolerantStrokeParser.parse(envelope.toString())
                if (parsed !is ParseResult.Success) {
                    return@dispatchTool textToolResult("Parse error", isError = true)
                }
                val validation = StrokeValidator.validateBatch(parsed.envelope.strokes, macroFormsReady = true, allowInternalScaffold = false)
                if (validation.validStrokes.isEmpty()) {
                    return@dispatchTool textToolResult("Tidak ada stroke valid untuk disimulasikan", isError = true)
                }
                val plan = host.getActivePlan()
                val guide = host.getTemplateGuide()
                val target = guide?.targetGrid()
                    ?: com.example.composition.TargetFieldGenerator.buildForTheme(plan?.theme ?: "Potret").darkness
                val current = com.example.composition.StrokeSimulator.rasterize(com.example.composition.DarknessGrid(), plan?.executableStrokes ?: emptyList())
                val commit = com.example.composition.StrokeSimulator.tryCommit(current, target, validation.validStrokes)
                val summary = JSONObject().put("accepted", commit.accepted).put("errorBefore", commit.errorBefore.toDouble()).put("errorAfter", commit.errorAfter.toDouble()).put("reason", commit.reason)
                    .put("templateGuideActive", guide != null)
                    .put("errorTargetSource", if (guide != null) "template_guide" else "theme_field")
                textToolResult(summary.toString(2), isError = false)
            }

            "pause_drawing" -> textToolResult(host.pauseOrResume(), isError = false)

            "stop_drawing" -> textToolResult(host.stopDrawing(), isError = false)

            else -> textToolResult("Tool MCP tidak dikenal: '$name'", isError = true)
        }
    }

    private suspend fun handleTapTool(args: JSONObject): JSONObject {
        val cal = host.getCalibration()
        if (!cal.confirmedByUser) {
            return textToolResult(
                "DITOLAK: Kalibrasi belum dikonfirmasi pengguna. Tidak boleh mengetuk tombol game.",
                isError = true
            )
        }
        val toolName = args.optString("tool", "").trim().lowercase()
        val targetPoint = when (toolName) {
            "pencil" -> cal.pencil
                ?: return textToolResult("DITOLAK: Marker 'pencil' masih null (belum dikalibrasi).", isError = true)
            "color_panel" -> cal.colorPanel
                ?: return textToolResult("DITOLAK: Marker 'color_panel' masih null (belum dikalibrasi).", isError = true)
            "black_color" -> cal.blackColor
                ?: return textToolResult("DITOLAK: Marker 'black_color' masih null (belum dikalibrasi).", isError = true)
            "size_slider" -> {
                val slider = cal.sizeSlider
                    ?: return textToolResult("DITOLAK: Marker 'size_slider' masih null (belum dikalibrasi).", isError = true)
                val v = args.optDouble("value", 0.35).toFloat().coerceIn(0f, 1f)
                com.example.domain.NormalizedPoint(
                    x = slider.left + v * slider.width,
                    y = (slider.top + slider.bottom) * 0.5f
                )
            }
            "canvas_point" -> {
                val canvas = cal.canvas
                    ?: return textToolResult("DITOLAK: Canvas masih null.", isError = true)
                if (!args.has("x") || !args.has("y")) {
                    return textToolResult("DITOLAK: 'canvas_point' membutuhkan x dan y (grid 0..50).", isError = true)
                }
                val gx = args.optDouble("x", -1.0).toFloat()
                val gy = args.optDouble("y", -1.0).toFloat()
                if (gx !in 0f..50f || gy !in 0f..50f) {
                    return textToolResult("DITOLAK: x/y wajib dalam rentang grid 0..50.", isError = true)
                }
                val activeBounds = cal.activeGridBounds()
                if (activeBounds != null && !activeBounds.contains(gx, gy)) {
                    return textToolResult(
                        "DITOLAK region: titik ($gx, $gy) berada di luar region gambar aktif ${activeBounds.formatRange()}.",
                        isError = true
                    )
                }
                com.example.domain.NormalizedPoint(
                    x = canvas.left + (gx / 50f) * canvas.width,
                    y = canvas.top + (gy / 50f) * canvas.height
                )
            }
            else -> return textToolResult(
                "DITOLAK: Alat '$toolName' tidak diizinkan. Hanya pencil, color_panel, black_color, size_slider, atau canvas_point (Submit/Go Back/Sampah/Toko selalu diblokir).",
                isError = true
            )
        }

        val verdict = if (toolName == "canvas_point") {
            SafetyGuard.checkTap(targetPoint, cal, targetLabel = "canvas")
        } else {
            SafetyGuard.checkToolTap(targetPoint, cal, toolName = toolName)
        }
        if (verdict is SafetyVerdict.Blocked) {
            return textToolResult("DIBLOKIR SafetyGuard: ${verdict.reason}", isError = true)
        }

        val res = host.tapNormalizedPoint(targetPoint, toolName)
        return if (res.isFailure) {
            textToolResult("Gagal mengetuk '$toolName': ${res.exceptionOrNull()?.message}", isError = true)
        } else {
            textToolResult(res.getOrThrow(), isError = false)
        }
    }

    private fun handleDrawStrokes(args: JSONObject): JSONObject {
        val cal: CalibrationMap = host.getCalibration()
        if (!cal.isReadyForExecution) {
            return textToolResult(
                "DITOLAK: Kalibrasi canvas belum dikonfirmasi pengguna. Minta pengguna menekan Konfirmasi & Simpan di tab Kalibrasi.",
                isError = true
            )
        }

        val strokesArr = args.optJSONArray("strokes")
            ?: return textToolResult("DITOLAK: field 'strokes' wajib berupa array.", isError = true)
        val replacePlan = args.optBoolean("replace_plan", false)
        val macroReady = args.optBoolean("macro_forms_ready", true)
        val label = args.optString("label", "MCP Vision AI").ifBlank { "MCP Vision AI" }
        val activeBounds = cal.activeGridBounds()

        // Bungkus ke envelope standar AI Brush agar parser toleran & validator ketat IDENTIK
        val envelope = JSONObject()
            .put("phase", "SHADING")
            .put("diagnosis", label)
            .put("strokes", strokesArr)

        val parsed = TolerantStrokeParser.parse(envelope.toString())
        if (parsed !is ParseResult.Success) {
            val err = (parsed as? ParseResult.Failure)?.error ?: "Format strokes tidak valid."
            return textToolResult("DITOLAK parser: $err", isError = true)
        }

        val validation = StrokeValidator.validateBatch(
            commands = parsed.envelope.strokes,
            macroFormsReady = macroReady,
            allowInternalScaffold = false,
            idPrefix = "mcp",
            allowedGridBounds = activeBounds
        )
        if (activeBounds != null && validation.issues.isNotEmpty()) {
            val details = validation.issues.take(5).joinToString("; ") { it.message }
            return textToolResult(
                "DITOLAK validator (region aktif ${activeBounds.formatRange()}): $details",
                isError = true
            )
        }
        if (validation.validStrokes.isEmpty()) {
            val details = validation.issues.take(5).joinToString("; ") { it.message }
            return textToolResult("DITOLAK validator: $details", isError = true)
        }

        // Periksa SafetyGuard keras per stroke (zona terlarang, luar canvas, internalOnly, region aktif)
        val safeStrokes = validation.validStrokes.filter { s ->
            SafetyGuard.checkStroke(s, cal) is SafetyVerdict.Allowed
        }
        if (safeStrokes.isEmpty()) {
            val sampleReason = (SafetyGuard.checkStroke(validation.validStrokes.first(), cal) as? SafetyVerdict.Blocked)?.reason
                ?: "Melanggar batas canvas atau zona terlarang."
            return textToolResult("DIBLOKIR SafetyGuard: $sampleReason", isError = true)
        }

        val blockedCount = validation.validStrokes.size - safeStrokes.size
        // Error template dihitung SEBELUM submit (sesudah submit plan aktif sudah
        // memuat stroke baru, jadi "before" akan salah).
        val templateGuide = host.getTemplateGuide()
        val templateErrors = templateGuide?.let { guide ->
            val target = guide.targetGrid()
            val before = com.example.composition.StrokeSimulator.rasterize(
                com.example.composition.DarknessGrid(),
                if (replacePlan) emptyList() else host.getActivePlan()?.executableStrokes ?: emptyList()
            )
            val after = com.example.composition.StrokeSimulator.rasterize(before.copy(), safeStrokes)
            before.meanSquaredError(target) to after.meanSquaredError(target)
        }
        val submitRes = host.submitValidatedStrokes(safeStrokes, replacePlan, label)
        return if (submitRes.isFailure) {
            textToolResult(
                "Gagal menjalankan stroke: ${submitRes.exceptionOrNull()?.message}",
                isError = true
            )
        } else {
            val optionalReply = args.optString("reply", "").trim()
            if (optionalReply.isNotEmpty()) {
                val agentName = args.optString("agent_name", "Muse").trim().ifBlank { "Muse" }
                host.addAgentChatReply(agentName, optionalReply.take(600))
            }
            val summary = JSONObject()
                .put("accepted", safeStrokes.size)
                .apply {
                    if (templateGuide != null && templateErrors != null) {
                        put("templateGuideActive", true)
                        put("templateGuideName", templateGuide.name)
                        put("templateErrorBefore", templateErrors.first.toDouble())
                        put("templateErrorAfter", templateErrors.second.toDouble())
                    } else {
                        put("templateGuideActive", false)
                    }
                }
                .put("blockedBySafetyGuard", blockedCount)
                .put("validationIssues", validation.issues.size)
                .put("regionLabel", cal.regionSummaryLabel())
                .put("message", submitRes.getOrThrow())
            textToolResult(summary.toString(), isError = false)
        }
    }

    private suspend fun handleGetChatMessages(args: JSONObject): JSONObject {
        val sinceId = args.optInt("since_id", 0).coerceAtLeast(0)
        val limit = args.optInt("limit", 20).coerceIn(1, 50)
        val markRead = args.optBoolean("mark_read", true)
        val agentName = args.optString("agent_name", "agent").trim().ifBlank { "agent" }.take(32)
        val waitMs = args.optLong("wait_ms", 0L).coerceIn(0L, 25_000L)

        fun unreadForMe(msgs: List<McpChatMessage>) = msgs.filter {
            it.sender == ChatSender.USER && agentName !in it.readByAgents
        }

        var messages = host.getChatMessages(sinceId = sinceId, limit = limit)
        // Long-poll: agent bisa benar-benar MENUNGGU pesan pengguna berikutnya,
        // bukan hanya membaca yang kebetulan sudah ada saat ia memanggil.
        if (waitMs > 0 && unreadForMe(messages).isEmpty()) {
            val deadline = System.currentTimeMillis() + waitMs
            while (System.currentTimeMillis() < deadline) {
                kotlinx.coroutines.delay(400)
                messages = host.getChatMessages(sinceId = sinceId, limit = limit)
                if (unreadForMe(messages).isNotEmpty()) break
            }
        }
        val unreadUser = unreadForMe(messages)
        if (markRead) {
            val maxUserId = messages.filter { it.sender == ChatSender.USER }.maxOfOrNull { it.id }
            if (maxUserId != null) {
                host.markUserMessagesReadByAgent(maxUserId, agentName)
            }
        }
        val arr = JSONArray()
        for (m in messages) {
            val readers = if (markRead && m.sender == ChatSender.USER && agentName !in m.readByAgents) {
                m.readByAgents + agentName
            } else {
                m.readByAgents
            }
            arr.put(
                JSONObject()
                    .put("id", m.id)
                    .put("sender", m.sender.name.lowercase())
                    .put("author", m.author)
                    .put("text", m.text)
                    .put("timestampMs", m.timestampMs)
                    .put("readByAgent", readers.isNotEmpty())
                    .put("readByAgents", JSONArray(readers))
            )
        }
        val payload = JSONObject()
            .put("messages", arr)
            .put("count", messages.size)
            .put("unreadUserCount", unreadUser.size)
            .put("agentName", agentName)
            .put("latestUserMessage", messages.lastOrNull { it.sender == ChatSender.USER }?.text ?: JSONObject.NULL)
            .put("note", "Broadcast: pesan tidak dihapus saat dibaca; agent lain tetap bisa membacanya dengan since_id.")
        return textToolResult(payload.toString(2), isError = false)
    }

    private fun handleSendChatReply(args: JSONObject): JSONObject {
        val message = args.optString("message", "").trim()
        if (message.isEmpty()) {
            return textToolResult(
                "DITOLAK: field 'message' wajib diisi dan tidak boleh kosong.",
                isError = true
            )
        }
        val agentName = args.optString("agent_name", "Muse").trim().ifBlank { "Muse" }.take(32)
        val saved = host.addAgentChatReply(agentName, message.take(600))
            ?: return textToolResult("Gagal mengirim balasan ke composer pill.", isError = true)
        val payload = JSONObject()
            .put("delivered", true)
            .put("messageId", saved.id)
            .put("agentName", saved.author)
            .put("text", saved.text)
        return textToolResult(payload.toString(), isError = false)
    }

    private fun NormalizedRect.toJson(): JSONObject =
        JSONObject()
            .put("left", left.toDouble())
            .put("top", top.toDouble())
            .put("right", right.toDouble())
            .put("bottom", bottom.toDouble())

    private fun textToolResult(text: String, isError: Boolean): JSONObject =
        JSONObject()
            .put(
                "content",
                JSONArray().put(
                    JSONObject()
                        .put("type", "text")
                        .put("text", text)
                )
            )
            .put("isError", isError)

    private fun successResponse(id: Any, result: JSONObject): JSONObject =
        JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", id)
            .put("result", result)

    private fun errorResponse(id: Any, code: Int, message: String): JSONObject =
        JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", id)
            .put(
                "error",
                JSONObject()
                    .put("code", code)
                    .put("message", message)
            )
}
