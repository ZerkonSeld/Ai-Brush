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
    companion object {
        /** Batas entri rejectedStrokes per respons; sisanya dihitung di rejectedCount. */
        const val MAX_REJECTED_REPORT = 100
    }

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
                        JSONObject().put("tools", JSONObject().put("listChanged", true))
                    )
                    .put(
                        "serverInfo",
                        JSONObject()
                            .put("name", "ai-brush-mcp")
                            .put("version", "1.8.5")
                    )
                    .put(
                        "instructions",
                        "Daftar tool LENGKAP selalu dari tools/list (tanpa filter kalibrasi): " +
                            "get_calibration, capture_screen, tap_tool, draw_strokes, simulate_strokes, " +
                            "hatch_region, trace_template, set_brush, undo, set_color, list_controls, press, " +
                            "get_chat_messages, reply_chat_message, set_template_from_url, get_template_guide, dan lainnya. " +
                            "Bila tool baru belum muncul di client, buka stream GET /mcp (Accept: text/event-stream) " +
                            "untuk menerima notifications/tools/list_changed lalu panggil tools/list lagi, " +
                            "atau putus-sambung connector. smoothing default RINGAN dan mempertahankan sudut tajam; " +
                            "smoothing=false berarti TANPA smoothing sama sekali, titik persis apa adanya."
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

    /** Rasio canvas dalam PIKSEL layar: rect ternormalisasi dikali ukuran layar. */
    private fun canvasAspect(canvas: NormalizedRect?): Any {
        if (canvas == null || canvas.height <= 0f) return JSONObject.NULL
        val screen = host.getScreenSizePx()
        return if (screen != null && screen.second > 0) {
            (canvas.width * screen.first) / (canvas.height * screen.second).toDouble()
        } else {
            (canvas.width / canvas.height).toDouble()
        }
    }

    private fun canvasAspectFloat(canvas: NormalizedRect?): Float? {
        val a = canvasAspect(canvas)
        return (a as? Double)?.toFloat()?.takeIf { it > 0f }
    }

    private fun canvasSizePx(canvas: NormalizedRect?): Any {
        val screen = host.getScreenSizePx() ?: return JSONObject.NULL
        if (canvas == null) return JSONObject.NULL
        return JSONObject()
            .put("width", (canvas.width * screen.first).toDouble())
            .put("height", (canvas.height * screen.second).toDouble())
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
                    .put("canvasAspectWidthOverHeight", canvasAspect(cal.canvas))
                    .put("screenSizePx", host.getScreenSizePx()?.let { JSONObject().put("width", it.first).put("height", it.second) } ?: JSONObject.NULL)
                    .put("canvasSizePx", canvasSizePx(cal.canvas))
                    .put("coordinateSpaces", JSONArray(listOf("grid50 (default 0..50)", "normalized (desimal 0..1, rasio canvas dipertahankan)", "grid100 (0..100)", "grid1000 (0..1000 halus)")))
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
                    .put("opacitySlider", cal.opacitySlider?.toJson() ?: JSONObject.NULL)
                    .put("undoButton", cal.undoButton?.let { JSONObject().put("x", it.x).put("y", it.y) } ?: JSONObject.NULL)
                    .put(
                        "brushToolsCalibrated",
                        JSONObject()
                            .put("size", cal.sizeSlider != null)
                            .put("opacity", cal.opacitySlider != null)
                            .put("undo", cal.undoButton != null)
                            .put("hint", "false = belum terkalibrasi; set_brush/undo akan menolak jujur, minta pengguna menandai marker-nya di tab Kalibrasi (Slider Ukuran / Slider Opacity / Undo).")
                    )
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

            "hatch_region" -> handleHatchRegion(args)

            "trace_template" -> handleTraceTemplate(args)

            "set_brush" -> handleSetBrush(args)

            "list_controls" -> handleListControls()

            "press" -> handlePress(args)

            "set_color" -> handleSetColor(args)

            "undo" -> handleUndo(args)

            "erase_region" -> handleEraseRegion(args)

            "set_template_from_url" -> handleSetTemplateFromUrl(args)

            "save_template_to_collection" -> handleSaveTemplateToCollection(args)

            "list_template_collection" -> handleListTemplateCollection()

            "draw_theme" -> handleDrawTheme(args)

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
                if (args.has("smoothing") && !args.isNull("smoothing")) {
                    envelope.put("smoothing", args.optBoolean("smoothing", true))
                }
                val parsed = TolerantStrokeParser.parse(envelope.toString())
                if (parsed !is ParseResult.Success) {
                    return@dispatchTool textToolResult("Parse error: ${(parsed as? ParseResult.Failure)?.error}", isError = true)
                }
                val simSpace = args.optString("coordinate_space", "grid50").trim().lowercase()
                val simScale = coordinateScale(simSpace)
                    ?: return@dispatchTool textToolResult(
                        "DITOLAK: coordinate_space '$simSpace' tidak dikenal. Pakai grid50 (default), normalized (0..1), grid100, atau grid1000.",
                        isError = true
                    )
                // Simulasi garis biasa TANPA field keputusan lengkap tetap valid:
                // isi default keputusan (region/target/arah dari titik/alasan)
                // supaya agent bisa menguji satu garis sederhana.
                val simCommands = parsed.envelope.strokes.map { cmd ->
                    val scaled = if (simScale == 1f) cmd.points else cmd.points.map {
                        com.example.domain.GridPoint(it.x * simScale, it.y * simScale)
                    }
                    val dir = cmd.directionDeg ?: run {
                        val a = scaled.firstOrNull(); val b = scaled.lastOrNull()
                        if (a != null && b != null) Math.toDegrees(kotlin.math.atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble())).toFloat() else 0f
                    }
                    cmd.copy(
                        points = scaled,
                        phase = cmd.phase ?: "SHADING",
                        region = cmd.region?.takeIf { it.isNotBlank() } ?: "simulasi",
                        targetValue = cmd.targetValue ?: 0.8f,
                        directionDeg = dir,
                        reason = cmd.reason?.takeIf { it.trim().length >= 4 } ?: "simulasi stroke agent"
                    )
                }
                val validation = StrokeValidator.validateBatch(simCommands, macroFormsReady = true, allowInternalScaffold = false)
                if (validation.validStrokes.isEmpty()) {
                    val reasons = validation.issues.joinToString("; ") { "[${it.index}] ${it.message}" }
                    return@dispatchTool textToolResult(
                        JSONObject()
                            .put("accepted", false)
                            .put("submitted", simCommands.size)
                            .put("rejectedCount", validation.issues.size)
                            .put("rejectedStrokes", JSONArray(validation.issues.take(MAX_REJECTED_REPORT).map { issue ->
                                JSONObject().put("index", issue.index)
                                    .put("region", simCommands.getOrNull(issue.index)?.region ?: JSONObject.NULL)
                                    .put("stage", "validator").put("reason", issue.message)
                            }))
                            .put("message", "Tidak ada stroke valid untuk disimulasikan: $reasons")
                            .toString(2),
                        isError = true
                    )
                }
                val plan = host.getActivePlan()
                val guide = host.getTemplateGuide()
                val target = guide?.targetGrid()
                    ?: com.example.composition.TargetFieldGenerator.buildForTheme(plan?.theme ?: "Potret").darkness
                val current = com.example.composition.StrokeSimulator.rasterize(com.example.composition.DarknessGrid(), plan?.executableStrokes ?: emptyList())
                val commit = com.example.composition.StrokeSimulator.tryCommit(current, target, validation.validStrokes)
                val summary = JSONObject().put("accepted", commit.accepted).put("errorBefore", commit.errorBefore.toDouble()).put("errorAfter", commit.errorAfter.toDouble()).put("reason", commit.reason)
                    .put("submitted", simCommands.size)
                    .put("coordinateSpace", simSpace)
                    .put("rejectedCount", validation.issues.size)
                    .put(
                        "rejectedStrokes",
                        JSONArray(validation.issues.take(MAX_REJECTED_REPORT).map { issue ->
                            JSONObject()
                                .put("index", issue.index)
                                .put("region", simCommands.getOrNull(issue.index)?.region ?: JSONObject.NULL)
                                .put("stage", "validator")
                                .put("reason", issue.message)
                        })
                    )
                    .put("templateGuideActive", guide != null)
                    .put("errorTargetSource", if (guide != null) "template_guide" else "theme_field")
                textToolResult(summary.toString(2), isError = false)
            }

            "get_execution_status" -> handleExecutionStatus(args)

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
                sliderPointForValue(slider, v)
            }
            "opacity_slider" -> {
                val slider = cal.opacitySlider
                    ?: return textToolResult("DITOLAK: Marker 'opacity_slider' masih null (belum dikalibrasi). Minta pengguna menandai Slider Opacity di tab Kalibrasi; koordinat tidak ditebak.", isError = true)
                val v = args.optDouble("value", 0.8).toFloat().coerceIn(0f, 1f)
                sliderPointForValue(slider, v)
            }
            "undo" -> cal.undoButton
                ?: return textToolResult("DITOLAK: Marker 'undo' masih null (belum dikalibrasi). Minta pengguna menandai tombol Undo di tab Kalibrasi; koordinat tidak ditebak.", isError = true)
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
                "DITOLAK: Alat '$toolName' tidak diizinkan. Hanya pencil, color_panel, black_color, size_slider, opacity_slider, undo, atau canvas_point (Submit/Go Back/Sampah/Toko selalu diblokir).",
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

    private suspend fun handleDrawStrokes(args: JSONObject): JSONObject {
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
        if (args.has("smoothing") && !args.isNull("smoothing")) {
            envelope.put("smoothing", args.optBoolean("smoothing", true))
        }

        val parsed = TolerantStrokeParser.parse(envelope.toString())
        if (parsed !is ParseResult.Success) {
            val err = (parsed as? ParseResult.Failure)?.error ?: "Format strokes tidak valid."
            return textToolResult("DITOLAK parser: $err", isError = true)
        }

        val space = args.optString("coordinate_space", "grid50").trim().lowercase()
        val scale = coordinateScale(space)
            ?: return textToolResult(
                "DITOLAK: coordinate_space '$space' tidak dikenal. Pakai grid50 (default), normalized (0..1), grid100, atau grid1000.",
                isError = true
            )
        val commands = parsed.envelope.strokes.map { cmd ->
            if (scale == 1f) cmd else cmd.copy(
                points = cmd.points.map { com.example.domain.GridPoint(it.x * scale, it.y * scale) }
            )
        }
        return executeStrokeCommands(
            commands = commands,
            cal = cal,
            label = label,
            replacePlan = replacePlan,
            macroReady = macroReady,
            reply = args.optString("reply", "").trim(),
            agentName = args.optString("agent_name", "Muse").trim().ifBlank { "Muse" },
            extraSummary = JSONObject().put("coordinateSpace", space),
            waitUntilDoneMs = args.optLong("wait_until_done_ms", 0L).coerceIn(0L, 120_000L)
        )
    }

    /**
     * hatch_region: agent mengirim poligon area + sudut + jarak/kepadatan,
     * aplikasi membuat garis arsir sejajar berjarak rata secara matematis
     * (dipotong tepat di batas poligon), lalu pipeline validasi yang SAMA
     * dengan draw_strokes: StrokeValidator + SafetyGuard + region aktif.
     * Bila template acuan aktif dan arsir menaikkan error template (mis.
     * mengarsir area keepWhite), ditolak seperti simulate_strokes, kecuali
     * force=true. dry_run=true hanya menghitung tanpa menggambar.
     */
    private suspend fun handleHatchRegion(args: JSONObject): JSONObject {
        val cal: CalibrationMap = host.getCalibration()
        if (!cal.isReadyForExecution) {
            return textToolResult(
                "DITOLAK: Kalibrasi canvas belum dikonfirmasi pengguna. Minta pengguna menekan Konfirmasi & Simpan di tab Kalibrasi.",
                isError = true
            )
        }
        val polygonArr = args.optJSONArray("polygon")
            ?: return textToolResult(
                "DITOLAK: field 'polygon' wajib berupa array titik grid 0..50, contoh [[15,10],[35,10],[38,30],[20,38],[13,25]].",
                isError = true
            )
        val polygon = mutableListOf<com.example.domain.GridPoint>()
        for (i in 0 until polygonArr.length()) {
            val pt = polygonArr.optJSONArray(i)
                ?: return textToolResult("DITOLAK: polygon[$i] wajib berupa [x,y].", isError = true)
            if (pt.length() < 2) {
                return textToolResult("DITOLAK: polygon[$i] wajib berupa [x,y].", isError = true)
            }
            val x = pt.optDouble(0, Double.NaN).toFloat()
            val y = pt.optDouble(1, Double.NaN).toFloat()
            if (x.isNaN() || y.isNaN() || x !in 0f..50f || y !in 0f..50f) {
                return textToolResult("DITOLAK: polygon[$i] ($x,$y) di luar grid 0..50.", isError = true)
            }
            polygon.add(com.example.domain.GridPoint(x, y))
        }
        if (polygon.size < 3) {
            return textToolResult("DITOLAK: polygon minimal 3 titik.", isError = true)
        }

        val region = args.optString("region", "").trim()
        val reason = args.optString("reason", "").trim()
        if (region.isEmpty()) {
            return textToolResult("DITOLAK: wajib menyertakan 'region' (nama area, mis. \"rambut\").", isError = true)
        }
        if (reason.length < 4) {
            return textToolResult("DITOLAK: 'reason' wajib tertulis jelas (>= 4 karakter).", isError = true)
        }
        val targetValue = args.optDouble("targetValue", args.optDouble("target_value", 0.85)).toFloat()
        if (targetValue.isNaN() || targetValue !in 0f..1f) {
            return textToolResult("DITOLAK: 'targetValue' harus 0.0..1.0.", isError = true)
        }
        val angleDeg = args.optDouble("angle_deg", args.optDouble("angleDeg", 45.0)).toFloat()
        if (angleDeg.isNaN() || angleDeg !in -360f..360f) {
            return textToolResult("DITOLAK: 'angle_deg' harus -360..360.", isError = true)
        }
        val spacing = when {
            args.has("spacing") -> args.optDouble("spacing", 1.0).toFloat()
            args.has("density") -> com.example.composition.HatchRegion
                .spacingFromDensity(args.optDouble("density", 0.5).toFloat())
            else -> 1.0f
        }
        if (spacing.isNaN() || spacing <= 0f) {
            return textToolResult("DITOLAK: 'spacing' harus > 0 (satuan grid, mis. 0.8).", isError = true)
        }

        val mode = args.optString("mode", "lines").trim().lowercase()
        val hatch = when (mode) {
            "lines" -> com.example.composition.HatchRegion.generate(polygon, angleDeg, spacing)
            "cross" -> com.example.composition.HatchRegion.generateCross(
                polygon, angleDeg, spacing,
                crossAngleOffsetDeg = args.optDouble("cross_angle_deg", 90.0).toFloat()
            )
            "curve" -> com.example.composition.HatchRegion.generateCurved(
                polygon, angleDeg, spacing,
                amplitude = args.optDouble("curve_amplitude", 0.8).toFloat()
            )
            else -> return textToolResult(
                "DITOLAK: mode '$mode' tidak dikenal. Pakai lines|cross|curve.",
                isError = true
            )
        }
        if (hatch.segments.isEmpty()) {
            return textToolResult(
                "DITOLAK: poligon terlalu kecil/sempit untuk spacing ${hatch.spacingUsed}, tidak ada garis arsir yang muat.",
                isError = true
            )
        }
        val widthGrid = args.optDouble("width_grid", 0.35).toFloat().coerceIn(0.1f, 2f)
        var commands = hatch.segments.map { segment ->
            com.example.domain.RawStrokeCommand(
                points = segment,
                phase = "SHADING",
                region = region,
                targetValue = targetValue,
                directionDeg = hatch.angleDegUsed,
                reason = reason,
                internalOnly = false,
                widthGrid = widthGrid,
                pressure = 0.8f,
                // Lengkungan curve jangan diratakan smoothing validator.
                smoothing = if (mode == "curve") false else null
            )
        }
        // KETAT keepWhite: bila template aktif, potong arsir di batas area
        // putih template (kecuali force=true). Garis tidak menyeberang putih.
        var keepWhiteClipped = 0
        val activeGuide = host.getTemplateGuide()
        if (activeGuide != null && !args.optBoolean("force", false)) {
            val before = commands.size
            commands = com.example.composition.TemplateTrace.strictClipNonWhite(
                commands, activeGuide,
                com.example.composition.TemplateTrace.MIN_VALUE, cal.activeGridBounds()
            )
            keepWhiteClipped = before - commands.size
            if (commands.isEmpty()) {
                return textToolResult(
                    "DITOLAK: seluruh arsir berada di area putih (keepWhite) template '${activeGuide.name}', tidak ada yang digambar. Pindahkan poligon ke area bukan putih, atau force=true bila memang disengaja.",
                    isError = true
                )
            }
        }
        val label = args.optString("label", "Arsir $region").ifBlank { "Arsir $region" }
        val extra = JSONObject()
            .put("tool", "hatch_region")
            .put("mode", mode)
            .put("generatedLines", commands.size)
            .put("keepWhiteClippedLines", keepWhiteClipped)
            .put("angleDeg", hatch.angleDegUsed.toDouble())
            .put("spacing", hatch.spacingUsed.toDouble())
            .put("truncatedAtMaxLines", hatch.truncated)
            .put("maxLines", com.example.composition.HatchRegion.MAX_LINES)
        return executeStrokeCommands(
            commands = commands,
            cal = cal,
            label = label,
            replacePlan = args.optBoolean("replace_plan", false),
            macroReady = true,
            reply = args.optString("reply", "").trim(),
            agentName = args.optString("agent_name", "Muse").trim().ifBlank { "Muse" },
            extraSummary = extra,
            templateGate = !args.optBoolean("force", false),
            dryRun = args.optBoolean("dry_run", false)
        )
    }


    /**
     * trace_template: arsiran bertingkat otomatis dari panduan template aktif.
     * Aplikasi membaca value map + flow, mengarsir gelap rapat / terang
     * renggang / keepWhite kosong. dry_run default TRUE (hitung dulu);
     * kirim dry_run=false untuk benar-benar menggambar.
     */
    private suspend fun handleTraceTemplate(args: JSONObject): JSONObject {
        val cal: CalibrationMap = host.getCalibration()
        if (!cal.isReadyForExecution) {
            return textToolResult(
                "DITOLAK: Kalibrasi canvas belum dikonfirmasi pengguna. Minta pengguna menekan Konfirmasi & Simpan di tab Kalibrasi.",
                isError = true
            )
        }
        val guide = host.getTemplateGuide()
            ?: return textToolResult(
                JSONObject()
                    .put("templateGuideActive", false)
                    .put("message", "DITOLAK: belum ada gambar acuan ditempel. Minta pengguna menempel gambar di Studio (tombol 'Tempel Gambar Acuan'), lalu panggil trace_template lagi. Tanpa template, pakai hatch_region/draw_strokes manual.")
                    .toString(),
                isError = true
            )
        val maxStrokes = args.optInt("max_strokes", 600)
        val minValue = args.optDouble("min_value", com.example.composition.TemplateTrace.MIN_VALUE.toDouble()).toFloat()
        val widthGrid = args.optDouble("width_grid", 0.3).toFloat()
        val levels = args.optInt("levels", 5).coerceIn(4, 6)
        val canvasAspect = canvasAspectFloat(cal.canvas)
        var trace = com.example.composition.TemplateTrace.generate(
            guide = guide,
            maxStrokes = maxStrokes,
            minValue = minValue,
            bounds = cal.activeGridBounds(),
            widthGrid = widthGrid,
            levels = levels,
            // Kontur siluet jelas dulu secara default (contour=false untuk mematikan).
            includeContour = args.optBoolean("contour", true),
            silhouetteFirst = args.optBoolean("silhouette_first", false),
            canvasAspect = canvasAspect
        )
        val deadlineSec = args.optDouble("deadline_s", 0.0).toFloat()
        var trimmedToDeadline = false
        if (deadlineSec > 0f) {
            // Kontur tetap pertama, baru arsir gelap->terang.
            val ordered = trace.commands.sortedWith(
                compareBy({ if (it.phase == "CONTOUR") 0 else 1 }, { -(it.targetValue ?: 0f) })
            )
            val trimmed = com.example.composition.TemplateTrace.trimToDeadline(ordered, deadlineSec)
            trimmedToDeadline = trimmed.size < trace.commands.size
            trace = trace.copy(commands = trimmed)
        }
        if (trace.commands.isEmpty()) {
            return textToolResult(
                "DITOLAK: template '${guide.name}' tidak menghasilkan arsiran (semua sel keepWhite/di luar region aktif, atau min_value terlalu tinggi). Turunkan min_value atau periksa region aktif.",
                isError = true
            )
        }
        val dryRun = args.optBoolean("dry_run", true)
        // Brush: arsir trace butuh brush kecil. Bila slider ukuran terkalibrasi,
        // atur kecil dulu (kecuali auto_brush=false); bila belum, beri peringatan
        // eksplisit di respons, jangan menggambar tebal diam-diam.
        var brushWarning: String? = null
        var brushApplied: Double? = null
        if (!dryRun && args.optBoolean("auto_brush", true)) {
            val brushSize = args.optDouble("brush_size", 0.08)
            if (cal.sizeSlider != null) {
                val brushResp = handleSetBrush(
                    JSONObject().put("size", brushSize)
                )
                if (!brushResp.optBoolean("isError", true)) brushApplied = brushSize
                else brushWarning = "set_brush kecil gagal: $brushResp"
            } else {
                brushWarning = "PERINGATAN BRUSH: slider ukuran belum terkalibrasi, ukuran brush saat ini tidak diketahui dan bisa terlalu tebal untuk arsir. Kecilkan brush manual (mis. ukuran 1) atau tandai Slider Ukuran di tab Kalibrasi agar aplikasi mengaturnya otomatis."
            }
        } else if (!dryRun) {
            brushWarning = "auto_brush=false: ukuran brush tidak diubah aplikasi; pastikan brush sudah kecil sebelum trace."
        }
        val extra = JSONObject()
            .put("tool", "trace_template")
            .put("canvasAspect", canvasAspect?.toDouble() ?: JSONObject.NULL)
            .put("letterboxScaleX", trace.letterboxScaleX.toDouble())
            .put("letterboxScaleY", trace.letterboxScaleY.toDouble())
            .put("segmentsBeforeMerge", trace.segmentsBeforeMerge)
            .put("contourFirst", trace.commands.firstOrNull()?.phase == "CONTOUR")
            .put("brushAppliedSize", brushApplied ?: JSONObject.NULL)
            .put("brushWarning", brushWarning ?: JSONObject.NULL)
            .put("templateGuideName", guide.name)
            .put("generatedStrokes", trace.commands.size)
            .put("keepWhiteCellsSkipped", trace.keepWhiteCells)
            .put("outsideRegionCellsSkipped", trace.outsideRegionCells)
            .put("spacingScaled", trace.spacingScaled)
            .put("spacingScale", trace.spacingScale.toDouble())
            .put("levels", levels)
            .put("estimatedSeconds", com.example.composition.TemplateTrace.estimateSeconds(trace.commands).toDouble())
            .put("trimmedToDeadline", trimmedToDeadline)
            .put(
                "bands",
                JSONArray(trace.bands.map { b ->
                    JSONObject()
                        .put("label", b.label)
                        .put("valueRange", JSONArray(listOf(b.minValue.toDouble(), b.maxValue.toDouble())))
                        .put("spacing", b.spacing.toDouble())
                        .put("strokeCount", b.strokeCount)
                })
            )
            .put(
                "nextStep",
                if (dryRun) "Ini dry_run: belum digambar. Bila error template turun dan band masuk akal, panggil lagi dengan dry_run=false (brush kecil dulu via set_brush)."
                else "Arsiran trace dijalankan."
            )
        return executeStrokeCommands(
            commands = trace.commands,
            cal = cal,
            label = args.optString("label", "Trace template ${guide.name}").ifBlank { "Trace template" },
            replacePlan = args.optBoolean("replace_plan", false),
            macroReady = true,
            reply = args.optString("reply", "").trim(),
            agentName = args.optString("agent_name", "Muse").trim().ifBlank { "Muse" },
            extraSummary = extra,
            templateGate = !args.optBoolean("force", false),
            dryRun = dryRun,
            templateTargetOverride = com.example.composition.TemplateTrace
                .letterboxedTarget(guide, canvasAspect)
        )
    }



    /**
     * set_template_from_url: link gambar -> decode -> panduan arsir template
     * yang sama seperti tempel gambar acuan, persisten. Gagal = template lama utuh.
     */
    private fun handleSetTemplateFromUrl(args: JSONObject): JSONObject {
        val url = args.optString("url", "").trim()
        if (url.isEmpty()) {
            return textToolResult("DITOLAK: sertakan 'url' link langsung gambar http/https.", isError = true)
        }
        val theme = args.optString("theme", "").trim().ifBlank { "Template dari link" }
        val decoded = com.example.composition.TemplateFromUrl.fetchGuide(url, theme)
        if (decoded.isFailure) {
            return textToolResult(
                JSONObject()
                    .put("templateGuideActive", host.getTemplateGuide() != null)
                    .put("message", "DITOLAK: " + (decoded.exceptionOrNull()?.message ?: "gagal mengunduh/decode gambar") +
                        " Template lama tidak ditimpa.")
                    .toString(2),
                isError = true
            )
        }
        val img = decoded.getOrThrow()
        val installed = host.setTemplateGuide(img.guide)
        if (installed.isFailure) {
            return textToolResult(
                "Gambar ter-decode (${img.width}x${img.height} ${img.format}) tapi gagal dipasang: " +
                    (installed.exceptionOrNull()?.message ?: "host menolak"),
                isError = true
            )
        }
        val regs = img.guide.regions()
        return textToolResult(
            JSONObject()
                .put("tool", "set_template_from_url")
                .put("templateGuideActive", true)
                .put("templateGuideName", img.guide.name)
                .put("sourceUrl", img.finalUrl)
                .put("format", img.format)
                .put("width", img.width)
                .put("height", img.height)
                .put("bytes", img.bytes)
                .put("darkRegions", org.json.JSONArray(regs.filter { it.optString("kind") == "dark" }.map { it.optString("id") }))
                .put("keepWhiteRegions", org.json.JSONArray(regs.filter { it.optString("kind") == "keepWhite" }.map { it.optString("id") }))
                .put("message", installed.getOrThrow() +
                    " Baca get_template_guide (valueMapAscii+flowMapAscii), lalu trace_template {dry_run:true} atau hatch_region mengikuti arsirnya.")
                .toString(2),
            isError = false
        )
    }

    private fun handleSaveTemplateToCollection(args: JSONObject): JSONObject {
        val theme = args.optString("theme", "").trim()
        if (theme.isEmpty()) {
            return textToolResult("DITOLAK: sertakan 'theme' nama tema koleksi, mis. Monster.", isError = true)
        }
        val res = host.saveTemplateToCollection(theme)
        return if (res.isFailure) {
            textToolResult("Gagal menyimpan koleksi: ${res.exceptionOrNull()?.message}", isError = true)
        } else {
            textToolResult(
                JSONObject().put("tool", "save_template_to_collection").put("theme", theme)
                    .put("collection", JSONArray(host.listTemplateCollection()))
                    .put("message", res.getOrThrow() + " Template diproses jadi stroke SEBELUM main; saat ronde jalan aplikasi langsung menggambar tanpa menunggu AI.")
                    .toString(),
                isError = false
            )
        }
    }

    private fun handleListTemplateCollection(): JSONObject {
        val collection = host.listTemplateCollection()
        return textToolResult(
            JSONObject().put("tool", "list_template_collection")
                .put("collection", JSONArray(collection))
                .put("count", collection.size)
                .put("message", if (collection.isEmpty())
                    "Koleksi kosong. Tempel gambar acuan tema yang sering muncul di Studio, lalu save_template_to_collection {theme} sebelum main."
                else "Koleksi tema siap: draw_theme langsung menggambar tanpa AI mengarang koordinat.")
                .toString(),
            isError = false
        )
    }

    /**
     * draw_theme: Speed Draw tanpa AI mikir saat ronde jalan.
     * Tema dari argumen, atau dibaca dari teks layar (tema+timer, baca saja),
     * dicocokkan ke koleksi template yang diproses sebelum main. Urutan
     * siluet/kontur -> fitur utama (gelap) -> detail (terang), dipotong
     * deadline agar waktu habis pun gambar terbaca. Timer layar dibaca dan
     * disisakan reserve_s detik untuk Submit yang ditekan PENGGUNA sendiri —
     * tool ini TIDAK PERNAH mengetuk Submit. Tema tidak ada di koleksi:
     * template paling mirip dipilih dan dilaporkan, koordinat tidak dikarang.
     * Durasi bisa diatur lewat deadline_s (tidak dikunci 120s).
     */
    private suspend fun handleDrawTheme(args: JSONObject): JSONObject {
        val cal = host.getCalibration()
        if (!cal.isReadyForExecution) {
            return textToolResult("DITOLAK: Kalibrasi canvas belum dikonfirmasi pengguna.", isError = true)
        }
        val collection = host.listTemplateCollection()
        if (collection.isEmpty()) {
            return textToolResult(
                JSONObject().put("tool", "draw_theme").put("status", "collection_empty")
                    .put("message", "Koleksi template kosong. Sebelum main: tempel gambar acuan tema yang sering muncul di Studio lalu save_template_to_collection {theme}. Saat ronde jalan tidak ada AI yang mengarang koordinat.")
                    .toString(),
                isError = true
            )
        }
        val texts = host.readScreenTexts()
        val timerSec = com.example.composition.ThemeMatch.parseTimerSeconds(texts)
        val themeArg = args.optString("theme", "").trim()
        val themeFromScreen = if (themeArg.isEmpty())
            com.example.composition.ThemeMatch.findThemeInTexts(texts, collection) else null
        val theme = themeArg.ifEmpty { themeFromScreen ?: "" }
        if (theme.isEmpty()) {
            return textToolResult(
                JSONObject().put("tool", "draw_theme").put("status", "theme_not_found")
                    .put("collection", JSONArray(collection))
                    .put("timerSeconds", timerSec ?: JSONObject.NULL)
                    .put("message", "Tema tidak terbaca dari teks layar dan tidak diberikan. Panggil draw_theme {theme:\"...\"} dengan tema yang tampil; aplikasi mencocokkan ke koleksi, bukan mengarang gambar.")
                    .toString(),
                isError = true
            )
        }
        val match = com.example.composition.ThemeMatch.bestMatch(theme, collection)!!
        val guide = host.loadTemplateFromCollection(match.theme)
            ?: return textToolResult(
                "Gagal memuat template koleksi '${match.theme}'.",
                isError = true
            )
        val reserveSec = args.optDouble("reserve_s", 5.0).toFloat().coerceIn(0f, 30f)
        var deadlineSec = args.optDouble("deadline_s", 45.0).toFloat().coerceIn(5f, 600f)
        if (timerSec != null) {
            deadlineSec = minOf(deadlineSec, (timerSec - reserveSec).coerceAtLeast(5f))
        }
        val levels = args.optInt("levels", 5).coerceIn(4, 6)
        val trace = com.example.composition.TemplateTrace.generate(
            guide = guide,
            maxStrokes = args.optInt("max_strokes", 900),
            bounds = cal.activeGridBounds(),
            widthGrid = args.optDouble("width_grid", 0.35).toFloat(),
            levels = levels,
            includeContour = true,
            silhouetteFirst = true,
            canvasAspect = canvasAspectFloat(cal.canvas)
        )
        if (trace.commands.isEmpty()) {
            return textToolResult("Template '${match.theme}' tidak menghasilkan stroke.", isError = true)
        }
        // Kontur siluet pertama, baru arsir gelap->terang (sort nilai saja
        // membuang kontur ke tengah karena targetValue-nya sama-sama tinggi).
        val ordered = trace.commands.sortedWith(
            compareBy({ if (it.phase == "CONTOUR") 0 else 1 }, { -(it.targetValue ?: 0f) })
        )
        val trimmed = com.example.composition.TemplateTrace.trimToDeadline(ordered, deadlineSec)
        val dryRun = args.optBoolean("dry_run", false)
        val extra = JSONObject()
            .put("tool", "draw_theme")
            .put("theme", theme)
            .put("themeSource", if (themeArg.isNotEmpty()) "argument" else "screen_text")
            .put("matchedTemplate", match.theme)
            .put("matchSimilarity", match.similarity.toDouble())
            .put("exactMatch", match.exact)
            .put("timerSeconds", timerSec ?: JSONObject.NULL)
            .put("reserveSecondsForUserSubmit", reserveSec.toDouble())
            .put("deadlineSeconds", deadlineSec.toDouble())
            .put("estimatedSeconds", com.example.composition.TemplateTrace.estimateSeconds(trimmed).toDouble())
            .put("generatedStrokes", trace.commands.size)
            .put("strokesAfterDeadlineTrim", trimmed.size)
            .put("order", "siluet/kontur -> fitur utama gelap -> detail terang")
            .put("submitNote", "Submit TIDAK pernah diketuk aplikasi; sisakan reserve detik dan tekan Submit sendiri.")
            .put("riskNote", "Otomatisasi menggambar di Roblox berisiko ban; pakai private server/akun tes, untuk pemakaian sendiri.")
        return executeStrokeCommands(
            commands = trimmed, cal = cal,
            label = "Speed Draw tema $theme",
            replacePlan = true, macroReady = true,
            reply = args.optString("reply", "").trim(),
            agentName = args.optString("agent_name", "Muse").trim().ifBlank { "Muse" },
            extraSummary = extra, templateGate = false, dryRun = dryRun,
            waitUntilDoneMs = args.optLong("wait_until_done_ms", 0L).coerceIn(0L, 120_000L)
        )
    }

    /**
     * Kalibrasi efektif untuk kontrol: profil terkonfirmasi pengguna untuk
     * package foreground + orientasi saat ini bila ada; selain itu kalibrasi
     * aktif. Kalibrasi HANYA dari pengguna — agent tidak pernah membuat/
     * mengubah marker, deteksi otomatis hanya saran di UI.
     */
    private fun effectiveCalibration(): Pair<CalibrationMap, String> {
        val active = host.getCalibration()
        val pkg = host.getForegroundPackage()
        val orientation = host.getOrientation()
        if (pkg != null) {
            host.getProfileCalibration(pkg, orientation)?.let {
                return it to "profile:$pkg/$orientation"
            }
            if (active.profilePackage != null && active.profilePackage != pkg) {
                return active to "mismatch:kalibrasi milik ${active.profilePackage}, foreground $pkg"
            }
        }
        return active to "active"
    }

    private data class ControlDef(
        val name: String,
        val kind: String,
        val calibrated: Boolean,
        val point: com.example.domain.NormalizedPoint? = null,
        val rect: NormalizedRect? = null,
        val hint: String
    )

    private fun controlDefs(cal: CalibrationMap): List<ControlDef> = listOf(
        ControlDef("pencil", "button", cal.pencil != null, cal.pencil, hint = "Tandai Pensil di tab Kalibrasi."),
        ControlDef("color_panel", "button", cal.colorPanel != null, cal.colorPanel, hint = "Tandai Panel Warna di tab Kalibrasi."),
        ControlDef("black_color", "button", cal.blackColor != null, cal.blackColor, hint = "Tandai Hitam di tab Kalibrasi."),
        ControlDef("size_slider", "slider", cal.sizeSlider != null, rect = cal.sizeSlider, hint = "Seret kotak Slider Ukuran di tab Kalibrasi."),
        ControlDef("opacity_slider", "slider", cal.opacitySlider != null, rect = cal.opacitySlider, hint = "Seret kotak Slider Opacity di tab Kalibrasi."),
        ControlDef("undo", "button", cal.undoButton != null, cal.undoButton, hint = "Tandai Undo di tab Kalibrasi."),
        ControlDef("eraser", "button", cal.eraserButton != null, cal.eraserButton, hint = "Tandai Penghapus di tab Kalibrasi."),
        ControlDef("color_palette", "palette", cal.colorPalette != null, rect = cal.colorPalette, hint = "Seret kotak Palet Warna (${cal.paletteCols}x${cal.paletteRows}) di tab Kalibrasi."),
        ControlDef("hue_slider", "slider", cal.hueSlider != null, rect = cal.hueSlider, hint = "Seret kotak Slider Hue di tab Kalibrasi."),
        ControlDef("sv_box", "sv_box", cal.svBox != null, rect = cal.svBox, hint = "Seret kotak Gelap-Terang (SV) di tab Kalibrasi."),
        ControlDef("hex_input", "text_input", cal.hexInput != null, cal.hexInput, hint = "Tandai Input Hex di tab Kalibrasi bila aplikasi punya."),
        ControlDef("color_indicator", "indicator", cal.colorIndicator != null, cal.colorIndicator, hint = "Tandai Indikator Warna aktif di tab Kalibrasi untuk verifikasi set_color.")
    )

    private fun handleListControls(): JSONObject {
        val (cal, profileStatus) = effectiveCalibration()
        val controls = JSONArray(controlDefs(cal).map { c ->
            JSONObject()
                .put("name", c.name)
                .put("kind", c.kind)
                .put("status", if (c.calibrated) "calibrated" else "not_calibrated")
                .put("calibrated", c.calibrated)
                .put("hint", if (c.calibrated) JSONObject.NULL else c.hint)
        })
        val payload = JSONObject()
            .put("mcpIndicator", host.getMcpIndicator())
            .put("foregroundPackage", host.getForegroundPackage() ?: JSONObject.NULL)
            .put("orientation", host.getOrientation())
            .put("profileStatus", profileStatus)
            .put("confirmedByUser", cal.confirmedByUser)
            .put("controls", controls)
            .put(
                "blockedAlways",
                JSONArray(listOf("submit", "go_back", "trash", "shop", "paid"))
            )
            .put(
                "note",
                "Kalibrasi hanya oleh pengguna di tab Kalibrasi (deteksi otomatis hanya saran, konfirmasi wajib). " +
                    "Kontrol not_calibrated tidak akan ditebak koordinatnya. Simpan profil per aplikasi+orientasi dari tab Kalibrasi."
            )
        return textToolResult(payload.toString(2), isError = false)
    }

    /**
     * press: ketuk kontrol generik terkalibrasi berdasarkan nama.
     * Slider menerima value 0..1. Nama terlarang selalu diblokir;
     * belum terkalibrasi = status not_calibrated tanpa tebakan.
     */
    private suspend fun handlePress(args: JSONObject): JSONObject {
        val name = args.optString("name", args.optString("control", "")).trim().lowercase()
        if (name.isEmpty()) {
            return textToolResult("DITOLAK: sertakan 'name' kontrol. Lihat list_controls.", isError = true)
        }
        if (SafetyGuard.isLabelForbidden(name)) {
            return textToolResult(
                JSONObject().put("status", "blocked").put("name", name)
                    .put("message", "DIBLOKIR: '$name' termasuk tombol terlarang (Submit/Go Back/Sampah/Toko/berbayar tidak pernah diketuk agent).")
                    .toString(),
                isError = true
            )
        }
        val (cal, profileStatus) = effectiveCalibration()
        if (!cal.confirmedByUser) {
            return textToolResult(
                JSONObject().put("status", "not_calibrated").put("name", name)
                    .put("message", "Kalibrasi belum dikonfirmasi pengguna.")
                    .toString(),
                isError = true
            )
        }
        val control = controlDefs(cal).firstOrNull { it.name == name }
            ?: return textToolResult(
                JSONObject().put("status", "unknown_control").put("name", name)
                    .put("message", "Kontrol '$name' tidak dikenal. Lihat list_controls.")
                    .toString(),
                isError = true
            )
        if (!control.calibrated) {
            return textToolResult(
                JSONObject().put("status", "not_calibrated").put("name", name)
                    .put("profileStatus", profileStatus)
                    .put("message", "Kontrol '$name' belum terkalibrasi untuk aplikasi/orientasi ini. ${control.hint} Koordinat tidak ditebak.")
                    .toString(),
                isError = true
            )
        }
        val point = when (control.kind) {
            "slider" -> sliderPointForValue(
                control.rect!!,
                args.optDouble("value", 0.5).toFloat().coerceIn(0f, 1f)
            )
            "palette", "sv_box", "indicator" -> return textToolResult(
                JSONObject().put("status", "not_pressable").put("name", name)
                    .put("message", "'$name' bukan tombol: pakai set_color untuk palet/hue/SV; indikator hanya dibaca untuk verifikasi.")
                    .toString(),
                isError = true
            )
            else -> control.point!!
        }
        val verdict = SafetyGuard.checkToolTap(point, cal, toolName = name)
        if (verdict is SafetyVerdict.Blocked) {
            return textToolResult("DIBLOKIR SafetyGuard: ${verdict.reason}", isError = true)
        }
        val res = host.tapNormalizedPoint(point, name)
        return if (res.isFailure) {
            textToolResult("Gagal menekan '$name': ${res.exceptionOrNull()?.message}", isError = true)
        } else {
            textToolResult(
                JSONObject().put("status", "pressed").put("name", name)
                    .put("profileStatus", profileStatus)
                    .put("message", res.getOrThrow()).toString(),
                isError = false
            )
        }
    }

    /** Ambil pixel screenshot layar penuh; null bila gagal (jujur, tidak mengarang). */
    private suspend fun capturePixels(): Triple<IntArray, Int, Int>? {
        val capture = host.captureScreenPng(cropCanvas = false)
        if (capture.isFailure) return null
        val frame = capture.getOrThrow()
        val bmp = try {
            android.graphics.BitmapFactory.decodeByteArray(frame.pngBytes, 0, frame.pngBytes.size)
        } catch (_: Exception) {
            null
        } ?: return null
        val pixels = IntArray(bmp.width * bmp.height)
        bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        val result = Triple(pixels, bmp.width, bmp.height)
        bmp.recycle()
        return result
    }

    /**
     * set_color(hex): agent cukup menyebut warna, aplikasi yang mencari.
     * Urutan strategi dari area TERKALIBRASI pengguna:
     * 1) palet kotak warna: buka panel, baca pixel tiap kotak, ketuk terdekat;
     * 2) slider hue + kotak SV: hitung titik ketuk dari HSV;
     * 3) input hex bila ada.
     * Lalu tutup panel dan verifikasi pixel indikator warna aktif;
     * meleset jauh = status failed, agent jangan lanjut menggambar.
     */
    private suspend fun handleSetColor(args: JSONObject): JSONObject {
        val hexRaw = args.optString("hex", args.optString("color", "")).trim()
        val target = com.example.composition.ColorPickerMath.parseHex(hexRaw)
            ?: return textToolResult(
                "DITOLAK: hex '$hexRaw' tidak valid. Contoh set_color {\"hex\":\"#8B5A2B\"}",
                isError = true
            )
        val (cal, profileStatus) = effectiveCalibration()
        if (!cal.confirmedByUser) {
            return textToolResult(
                JSONObject().put("status", "not_calibrated").put("hex", target.toHex())
                    .put("message", "Kalibrasi belum dikonfirmasi pengguna.").toString(),
                isError = true
            )
        }
        val hasPalette = cal.colorPalette != null
        val hasHueSv = cal.hueSlider != null && cal.svBox != null
        val hasHex = cal.hexInput != null
        if (!hasPalette && !hasHueSv && !hasHex) {
            return textToolResult(
                JSONObject().put("status", "not_calibrated").put("hex", target.toHex())
                    .put("profileStatus", profileStatus)
                    .put(
                        "message",
                        "Belum ada area warna terkalibrasi untuk aplikasi/orientasi ini. Minta pengguna menandai salah satu di tab Kalibrasi: " +
                            "Palet Warna, atau Slider Hue + Kotak Gelap-Terang, atau Input Hex; plus Indikator Warna untuk verifikasi. Koordinat tidak ditebak."
                    )
                    .toString(),
                isError = true
            )
        }

        suspend fun tapChecked(point: com.example.domain.NormalizedPoint, label: String): String? {
            val verdict = SafetyGuard.checkToolTap(point, cal, toolName = label)
            if (verdict is SafetyVerdict.Blocked) return "DIBLOKIR SafetyGuard: ${verdict.reason}"
            val res = host.tapNormalizedPoint(point, label)
            return if (res.isFailure) res.exceptionOrNull()?.message ?: "gagal mengetuk $label" else null
        }

        // Buka panel warna bila marker-nya ada.
        var panelOpened = false
        if (cal.colorPanel != null) {
            tapChecked(cal.colorPanel, "color_panel")?.let {
                return textToolResult(
                    JSONObject().put("status", "failed").put("hex", target.toHex())
                        .put("message", "Gagal membuka panel warna: $it").toString(),
                    isError = true
                )
            }
            panelOpened = true
            kotlinx.coroutines.delay(500)
        }

        var strategy = ""
        var chosenHex: String? = null
        var failure: String? = null
        when {
            hasPalette -> {
                strategy = "palette"
                val palette = cal.colorPalette!!
                val shot = capturePixels()
                if (shot == null) {
                    failure = "gagal membaca pixel palet dari screenshot; warna tidak dipilih asal"
                } else {
                    val (pixels, w, h) = shot
                    val cols = cal.paletteCols.coerceIn(1, 32)
                    val rows = cal.paletteRows.coerceIn(1, 32)
                    val centers = (0 until rows).flatMap { row ->
                        (0 until cols).map { col ->
                            com.example.composition.ColorPickerMath.paletteCellCenter(palette, cols, rows, col, row)
                        }
                    }
                    val colors = centers.map { c ->
                        com.example.composition.ColorPickerMath.sampleAverage(pixels, w, h, c.x, c.y)
                            ?: com.example.composition.ColorPickerMath.Rgb(0, 0, 0)
                    }
                    val idx = com.example.composition.ColorPickerMath.nearestIndex(target, colors)
                    chosenHex = colors[idx].toHex()
                    failure = tapChecked(centers[idx], "color_palette")
                    if (failure == null) kotlinx.coroutines.delay(400)
                }
            }
            hasHueSv -> {
                strategy = "hue_sv"
                val (hue, sat, value) = com.example.composition.ColorPickerMath.toHsv(target)
                failure = tapChecked(
                    com.example.composition.ColorPickerMath.huePoint(cal.hueSlider!!, hue),
                    "hue_slider"
                )
                if (failure == null) {
                    kotlinx.coroutines.delay(350)
                    failure = tapChecked(
                        com.example.composition.ColorPickerMath.svPoint(cal.svBox!!, sat, value),
                        "sv_box"
                    )
                }
                if (failure == null) kotlinx.coroutines.delay(400)
            }
            else -> {
                strategy = "hex_input"
                val res = host.setTextAtPoint(cal.hexInput!!, target.toHex())
                if (res.isFailure) {
                    failure = res.exceptionOrNull()?.message ?: "gagal mengisi input hex"
                } else {
                    kotlinx.coroutines.delay(400)
                }
            }
        }

        // Tutup panel lagi (ketuk tombol panel yang sama) sebelum verifikasi.
        if (panelOpened && cal.colorPanel != null) {
            tapChecked(cal.colorPanel, "color_panel")
            kotlinx.coroutines.delay(450)
        }
        if (failure != null) {
            return textToolResult(
                JSONObject().put("status", "failed").put("hex", target.toHex())
                    .put("strategy", strategy).put("profileStatus", profileStatus)
                    .put("message", "set_color gagal di strategi $strategy: $failure. Jangan lanjut menggambar sebelum warna benar.")
                    .toString(),
                isError = true
            )
        }

        // Verifikasi pixel indikator warna aktif.
        val indicator = cal.colorIndicator
        if (indicator == null) {
            return textToolResult(
                JSONObject().put("status", "unverified").put("hex", target.toHex())
                    .put("strategy", strategy).put("chosenHex", chosenHex ?: JSONObject.NULL)
                    .put("profileStatus", profileStatus)
                    .put(
                        "message",
                        "Warna dipilih via $strategy, tapi indikator warna belum terkalibrasi jadi tidak terverifikasi. " +
                            "Tandai Indikator Warna di tab Kalibrasi agar set_color berikutnya terverifikasi pixel."
                    )
                    .toString(),
                isError = false
            )
        }
        val shot = capturePixels()
        val actual = shot?.let { (pixels, w, h) ->
            com.example.composition.ColorPickerMath.sampleAverage(pixels, w, h, indicator.x, indicator.y)
        }
        if (actual == null) {
            return textToolResult(
                JSONObject().put("status", "failed").put("hex", target.toHex())
                    .put("strategy", strategy)
                    .put("message", "Verifikasi indikator gagal: screenshot tidak terbaca. Jangan lanjut menggambar.")
                    .toString(),
                isError = true
            )
        }
        val dist = com.example.composition.ColorPickerMath.distance(target, actual)
        val ok = com.example.composition.ColorPickerMath.isCloseEnough(target, actual)
        return textToolResult(
            JSONObject()
                .put("status", if (ok) "verified" else "failed")
                .put("hex", target.toHex())
                .put("strategy", strategy)
                .put("chosenHex", chosenHex ?: JSONObject.NULL)
                .put("indicatorHex", actual.toHex())
                .put("distance", dist)
                .put("profileStatus", profileStatus)
                .put(
                    "message",
                    if (ok) "Warna aktif terverifikasi ${actual.toHex()} (jarak ${"%.1f".format(dist)} dari ${target.toHex()}) via $strategy."
                    else "Warna aktif ${actual.toHex()} meleset jauh dari ${target.toHex()} (jarak ${"%.1f".format(dist)}). FAILED: jangan lanjut menggambar; periksa kalibrasi palet/panel."
                )
                .toString(),
            isError = !ok
        )
    }

    /** Titik ketuk slider untuk nilai 0..1, menghormati orientasi track terkalibrasi. */
    private fun sliderPointForValue(
        slider: NormalizedRect,
        value: Float
    ): com.example.domain.NormalizedPoint {
        val v = value.coerceIn(0f, 1f)
        return if (slider.height > slider.width) {
            // Slider tegak: nilai besar di atas.
            com.example.domain.NormalizedPoint(
                x = (slider.left + slider.right) * 0.5f,
                y = slider.bottom - v * slider.height
            )
        } else {
            com.example.domain.NormalizedPoint(
                x = slider.left + v * slider.width,
                y = (slider.top + slider.bottom) * 0.5f
            )
        }
    }

    /**
     * set_brush: atur ukuran dan/atau opacity brush lewat slider yang SUDAH
     * terkalibrasi. Marker null = ditolak jujur per bagian, koordinat tidak
     * pernah ditebak. Hasil parsial dilaporkan apa adanya.
     */
    private suspend fun handleSetBrush(args: JSONObject): JSONObject {
        val cal = host.getCalibration()
        if (!cal.confirmedByUser) {
            return textToolResult(
                "DITOLAK: Kalibrasi belum dikonfirmasi pengguna. Tidak boleh mengetuk tombol game.",
                isError = true
            )
        }
        val hasSize = args.has("size") && !args.isNull("size")
        val hasOpacity = args.has("opacity") && !args.isNull("opacity")
        if (!hasSize && !hasOpacity) {
            return textToolResult(
                "DITOLAK: sertakan 'size' dan/atau 'opacity' (0.0..1.0). Contoh {\"size\":0.1,\"opacity\":0.85} untuk brush kecil arsir.",
                isError = true
            )
        }
        val applied = JSONObject()
        val notApplied = JSONObject()
        suspend fun applySlider(kind: String, slider: NormalizedRect?, value: Float, markerLabel: String) {
            if (value.isNaN() || value !in 0f..1f) {
                notApplied.put(kind, "nilai harus 0.0..1.0, diterima $value")
                return
            }
            if (slider == null) {
                notApplied.put(
                    kind,
                    "marker '$markerLabel' belum terkalibrasi (null). Minta pengguna menandainya di tab Kalibrasi lalu Konfirmasi & Simpan; koordinat tidak ditebak."
                )
                return
            }
            val point = sliderPointForValue(slider, value)
            val verdict = SafetyGuard.checkToolTap(point, cal, toolName = markerLabel)
            if (verdict is SafetyVerdict.Blocked) {
                notApplied.put(kind, "DIBLOKIR SafetyGuard: ${verdict.reason}")
                return
            }
            val res = host.tapNormalizedPoint(point, markerLabel)
            if (res.isFailure) {
                notApplied.put(kind, "gagal mengetuk slider: ${res.exceptionOrNull()?.message}")
            } else {
                applied.put(kind, value.toDouble())
            }
        }
        if (hasSize) {
            applySlider("size", cal.sizeSlider, args.optDouble("size", Double.NaN).toFloat(), "size_slider")
        }
        if (hasOpacity) {
            applySlider("opacity", cal.opacitySlider, args.optDouble("opacity", Double.NaN).toFloat(), "opacity_slider")
        }
        val summary = JSONObject()
            .put("tool", "set_brush")
            .put("applied", applied)
            .put("notApplied", notApplied)
            .put(
                "message",
                when {
                    notApplied.length() == 0 -> "Brush diatur: ${applied}."
                    applied.length() == 0 -> "Tidak ada yang diatur; lihat notApplied."
                    else -> "Sebagian diatur: applied=$applied, sisanya lihat notApplied."
                }
            )
        return textToolResult(summary.toString(), isError = applied.length() == 0)
    }

    /**
     * undo: ketuk tombol undo aplikasi target yang SUDAH terkalibrasi,
     * [count] kali (1..10). Marker null = ditolak jujur, tidak menebak.
     */
    private suspend fun handleUndo(args: JSONObject): JSONObject {
        val cal = host.getCalibration()
        if (!cal.confirmedByUser) {
            return textToolResult(
                "DITOLAK: Kalibrasi belum dikonfirmasi pengguna. Tidak boleh mengetuk tombol game.",
                isError = true
            )
        }
        val point = cal.undoButton
            ?: return textToolResult(
                JSONObject()
                    .put("tool", "undo")
                    .put("undone", 0)
                    .put("message", "DITOLAK: tombol undo belum terkalibrasi (marker null). Minta pengguna menandai tombol Undo aplikasi target di tab Kalibrasi lalu Konfirmasi & Simpan; koordinat tidak ditebak. Garis salah belum bisa di-undo dari MCP sampai marker itu ada.")
                    .toString(),
                isError = true
            )
        val verdict = SafetyGuard.checkToolTap(point, cal, toolName = "undo")
        if (verdict is SafetyVerdict.Blocked) {
            return textToolResult("DIBLOKIR SafetyGuard: ${verdict.reason}", isError = true)
        }
        val count = args.optInt("count", 1).coerceIn(1, 10)
        var done = 0
        var failure: String? = null
        repeat(count) {
            if (failure != null) return@repeat
            val res = host.tapNormalizedPoint(point, "undo")
            if (res.isFailure) {
                failure = res.exceptionOrNull()?.message ?: "gagal mengetuk undo"
            } else {
                done++
            }
        }
        val summary = JSONObject()
            .put("tool", "undo")
            .put("requested", count)
            .put("undone", done)
            .put(
                "message",
                if (failure == null) "Undo diketuk $done kali. Periksa canvas dengan capture_screen; satu ketuk biasanya membatalkan satu stroke/aksi terakhir aplikasi target."
                else "Undo berhenti di $done dari $count: $failure"
            )
        return textToolResult(summary.toString(), isError = done == 0)
    }


    /**
     * erase_region: hapus area poligon dengan penghapus aplikasi target.
     * Ketuk tombol penghapus TERKALIBRASI, arsir area itu (gesture yang sama
     * seperti menggambar, tapi alat aktif penghapus), tunggu selesai, lalu
     * kembali ke pensil bila terkalibrasi. Marker penghapus null =
     * not_calibrated jujur, koordinat tidak ditebak. Untuk membatalkan
     * stroke terakhir pakai undo {count} (batch 1..10).
     */
    private suspend fun handleEraseRegion(args: JSONObject): JSONObject {
        val (cal, profileStatus) = effectiveCalibration()
        if (!cal.isReadyForExecution) {
            return textToolResult(
                "DITOLAK: Kalibrasi canvas belum dikonfirmasi pengguna.",
                isError = true
            )
        }
        val eraser = cal.eraserButton
            ?: return textToolResult(
                JSONObject().put("tool", "erase_region").put("status", "not_calibrated")
                    .put("profileStatus", profileStatus)
                    .put("message", "Tombol penghapus belum terkalibrasi. Minta pengguna menandai Penghapus di tab Kalibrasi lalu Konfirmasi & Simpan; koordinat tidak ditebak. Alternatif: undo {count} bila marker Undo ada.")
                    .toString(),
                isError = true
            )
        val polygonArr = args.optJSONArray("polygon")
            ?: return textToolResult(
                "DITOLAK: field 'polygon' wajib array titik grid 0..50.",
                isError = true
            )
        val polygon = mutableListOf<com.example.domain.GridPoint>()
        for (i in 0 until polygonArr.length()) {
            val pt = polygonArr.optJSONArray(i)
                ?: return textToolResult("DITOLAK: polygon[$i] wajib [x,y].", isError = true)
            val x = pt.optDouble(0, Double.NaN).toFloat()
            val y = pt.optDouble(1, Double.NaN).toFloat()
            if (x.isNaN() || y.isNaN() || x !in 0f..50f || y !in 0f..50f) {
                return textToolResult("DITOLAK: polygon[$i] di luar grid 0..50.", isError = true)
            }
            polygon.add(com.example.domain.GridPoint(x, y))
        }
        if (polygon.size < 3) {
            return textToolResult("DITOLAK: polygon minimal 3 titik.", isError = true)
        }
        val spacing = args.optDouble("spacing", 1.2).toFloat()
        if (spacing.isNaN() || spacing <= 0f) {
            return textToolResult("DITOLAK: spacing harus > 0.", isError = true)
        }
        val verdict = SafetyGuard.checkToolTap(eraser, cal, toolName = "eraser")
        if (verdict is SafetyVerdict.Blocked) {
            return textToolResult("DIBLOKIR SafetyGuard: ${verdict.reason}", isError = true)
        }
        val dryRun = args.optBoolean("dry_run", false)
        if (!dryRun) {
            val tap = host.tapNormalizedPoint(eraser, "eraser")
            if (tap.isFailure) {
                return textToolResult(
                    "Gagal memilih penghapus: ${tap.exceptionOrNull()?.message}",
                    isError = true
                )
            }
            kotlinx.coroutines.delay(400)
        }
        val hatch = com.example.composition.HatchRegion.generate(polygon, 0f, spacing)
        if (hatch.segments.isEmpty()) {
            return textToolResult("DITOLAK: poligon terlalu kecil untuk dihapus dengan spacing $spacing.", isError = true)
        }
        val region = args.optString("region", "hapus").trim().ifBlank { "hapus" }
        val commands = hatch.segments.map { segment ->
            com.example.domain.RawStrokeCommand(
                points = segment, phase = "SHADING", region = region,
                targetValue = 0f, directionDeg = 0f,
                reason = "hapus area $region dengan penghapus terkalibrasi",
                internalOnly = false, widthGrid = 1.2f, pressure = 0.8f
            )
        }
        val extra = JSONObject()
            .put("tool", "erase_region")
            .put("generatedLines", commands.size)
            .put("keepWhiteClippedLines", keepWhiteClipped)
            .put("spacing", hatch.spacingUsed.toDouble())
            .put("profileStatus", profileStatus)
        val result = executeStrokeCommands(
            commands = commands, cal = cal, label = "Hapus $region",
            replacePlan = false, macroReady = true,
            reply = args.optString("reply", "").trim(),
            agentName = args.optString("agent_name", "Muse").trim().ifBlank { "Muse" },
            extraSummary = extra, templateGate = false, dryRun = dryRun,
            waitUntilDoneMs = args.optLong("wait_until_done_ms", 60_000L).coerceIn(0L, 120_000L)
        )
        // Kembali ke pensil hanya bila eksekusi benar-benar sudah idle;
        // mengganti alat di tengah gesture akan merusak hapusan.
        if (!dryRun && cal.pencil != null) {
            val status = host.getExecutionStatus()
            if (!status.isRunning && !status.isPaused) {
                host.tapNormalizedPoint(cal.pencil, "pencil")
            }
        }
        return result
    }

    /**
     * Pipeline bersama draw_strokes & hatch_region: validasi ketat per
     * potongan MAX_BATCH_STROKES, SafetyGuard per stroke, error template,
     * lalu submit. [templateGate]=true menolak batch yang menaikkan error
     * template (area keepWhite), sama seperti simulate_strokes.
     */
    private suspend fun executeStrokeCommands(
        commands: List<com.example.domain.RawStrokeCommand>,
        cal: CalibrationMap,
        label: String,
        replacePlan: Boolean,
        macroReady: Boolean,
        reply: String,
        agentName: String,
        extraSummary: JSONObject? = null,
        templateGate: Boolean = false,
        dryRun: Boolean = false,
        waitUntilDoneMs: Long = 0L,
        templateTargetOverride: com.example.composition.DarknessGrid? = null
    ): JSONObject {
        val activeBounds = cal.activeGridBounds()
        // Laporan penolakan PER STROKE (index global sesuai urutan kiriman agent),
        // bukan hanya jumlah: agent harus tahu stroke mana yang gugur dan kenapa,
        // mis. batch 50 terkirim 36 diterima -> 14 entri rejectedStrokes beralasan.
        data class Rejected(val index: Int, val region: String?, val stage: String, val reason: String)
        val rejected = mutableListOf<Rejected>()
        fun rejectedJson(): JSONArray = JSONArray(rejected.take(MAX_REJECTED_REPORT).map { r ->
            JSONObject()
                .put("index", r.index)
                .put("region", r.region ?: JSONObject.NULL)
                .put("stage", r.stage)
                .put("reason", r.reason)
        })
        fun attachReport(summary: JSONObject): JSONObject = summary
            .put("submitted", commands.size)
            .put("rejectedCount", rejected.size)
            .put("rejectedStrokes", rejectedJson())
            .put("rejectedReportTruncated", rejected.size > MAX_REJECTED_REPORT)

        val validStrokes = mutableListOf<Pair<Int, com.example.domain.ValidatedStroke>>()
        commands.chunked(StrokeValidator.MAX_BATCH_STROKES).forEachIndexed { chunkIdx, chunk ->
            val offset = chunkIdx * StrokeValidator.MAX_BATCH_STROKES
            val validation = StrokeValidator.validateBatch(
                commands = chunk,
                macroFormsReady = macroReady,
                allowInternalScaffold = false,
                idPrefix = "mcp$chunkIdx",
                allowedGridBounds = activeBounds
            )
            // id validator = "mcp<chunk>_<indexDalamChunk>"; petakan ke index global.
            for (stroke in validation.validStrokes) {
                val localIdx = stroke.id.substringAfterLast('_').toIntOrNull() ?: -1
                validStrokes += (offset + localIdx) to stroke
            }
            for (issue in validation.issues) {
                val globalIdx = if (issue.index >= 0) offset + issue.index else -1
                rejected += Rejected(
                    index = globalIdx,
                    region = commands.getOrNull(globalIdx)?.region,
                    stage = "validator",
                    reason = issue.message
                )
            }
        }
        if (validStrokes.isEmpty()) {
            val summary = JSONObject()
                .put("accepted", 0)
                .put("message", "DITOLAK validator: tidak ada stroke valid; lihat rejectedStrokes per index.")
            attachReport(summary)
            extraSummary?.keys()?.forEach { key -> summary.put(key, extraSummary.get(key)) }
            return textToolResult(summary.toString(), isError = true)
        }

        // Periksa SafetyGuard keras per stroke (zona terlarang, luar canvas, internalOnly, region aktif)
        val safePairs = mutableListOf<Pair<Int, com.example.domain.ValidatedStroke>>()
        for ((globalIdx, stroke) in validStrokes) {
            when (val verdict = SafetyGuard.checkStroke(stroke, cal)) {
                is SafetyVerdict.Allowed -> safePairs += globalIdx to stroke
                is SafetyVerdict.Blocked -> rejected += Rejected(
                    index = globalIdx,
                    region = stroke.decision.region,
                    stage = "safety_guard",
                    reason = verdict.reason
                )
            }
        }
        val safeStrokes = safePairs.map { it.second }
        if (safeStrokes.isEmpty()) {
            val summary = JSONObject()
                .put("accepted", 0)
                .put("blockedBySafetyGuard", rejected.count { it.stage == "safety_guard" })
                .put("message", "DIBLOKIR SafetyGuard: semua stroke melanggar; lihat rejectedStrokes per index.")
            attachReport(summary)
            extraSummary?.keys()?.forEach { key -> summary.put(key, extraSummary.get(key)) }
            return textToolResult(summary.toString(), isError = true)
        }

        val blockedCount = rejected.count { it.stage == "safety_guard" }
        val validationIssueCount = rejected.count { it.stage == "validator" }
        // Error template dihitung SEBELUM submit (sesudah submit plan aktif sudah
        // memuat stroke baru, jadi "before" akan salah).
        val templateGuide = host.getTemplateGuide()
        val templateErrors = templateGuide?.let { guide ->
            val target = templateTargetOverride ?: guide.targetGrid()
            val before = com.example.composition.StrokeSimulator.rasterize(
                com.example.composition.DarknessGrid(),
                if (replacePlan) emptyList() else host.getActivePlan()?.executableStrokes ?: emptyList()
            )
            val after = com.example.composition.StrokeSimulator.rasterize(before.copy(), safeStrokes)
            before.meanSquaredError(target) to after.meanSquaredError(target)
        }
        if (templateGate && templateGuide != null && templateErrors != null &&
            templateErrors.second > templateErrors.first
        ) {
            for ((globalIdx, stroke) in safePairs) {
                rejected += Rejected(
                    index = globalIdx,
                    region = stroke.decision.region,
                    stage = "template",
                    reason = "batch menaikkan error template (${templateErrors.first} -> ${templateErrors.second}), kemungkinan area keepWhite"
                )
            }
            val summary = JSONObject()
                .put("accepted", 0)
                .put("templateGuideActive", true)
                .put("templateGuideName", templateGuide.name)
                .put("templateErrorBefore", templateErrors.first.toDouble())
                .put("templateErrorAfter", templateErrors.second.toDouble())
                .put(
                    "message",
                    "DITOLAK template: arsir menaikkan error (${templateErrors.first} -> ${templateErrors.second}), " +
                        "kemungkinan mengarsir area keepWhite. Periksa get_template_guide, atau kirim force=true bila memang disengaja."
                )
            attachReport(summary)
            extraSummary?.keys()?.forEach { key -> summary.put(key, extraSummary.get(key)) }
            return textToolResult(summary.toString(), isError = true)
        }
        if (dryRun) {
            val summary = JSONObject()
                .put("dryRun", true)
                .put("accepted", safeStrokes.size)
                .put("blockedBySafetyGuard", blockedCount)
                .put("validationIssues", validationIssueCount)
                .put("regionLabel", cal.regionSummaryLabel())
                .put("message", "Simulasi saja: ${safeStrokes.size} garis valid, tidak digambar.")
            if (templateGuide != null && templateErrors != null) {
                summary.put("templateGuideActive", true)
                    .put("templateErrorBefore", templateErrors.first.toDouble())
                    .put("templateErrorAfter", templateErrors.second.toDouble())
            } else {
                summary.put("templateGuideActive", false)
            }
            attachReport(summary)
            extraSummary?.keys()?.forEach { key -> summary.put(key, extraSummary.get(key)) }
            return textToolResult(summary.toString(), isError = false)
        }
        val submitRes = host.submitValidatedStrokes(safeStrokes, replacePlan, label)
        return if (submitRes.isFailure) {
            val summary = JSONObject()
                .put("accepted", 0)
                .put("message", "Gagal menjalankan stroke: ${submitRes.exceptionOrNull()?.message}")
            attachReport(summary)
            extraSummary?.keys()?.forEach { key -> summary.put(key, extraSummary.get(key)) }
            textToolResult(summary.toString(), isError = true)
        } else {
            if (reply.isNotEmpty()) {
                host.addAgentChatReply(agentName, reply.take(600))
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
                .put("validationIssues", validationIssueCount)
                .put("regionLabel", cal.regionSummaryLabel())
                .put("message", submitRes.getOrThrow())
            if (waitUntilDoneMs > 0) {
                val deadline = System.currentTimeMillis() + waitUntilDoneMs
                var st = host.getExecutionStatus()
                // Beri kesempatan eksekusi mulai, lalu tunggu sampai idle/selesai.
                var waitedStart = 0L
                while (!st.isRunning && waitedStart < 3_000L && System.currentTimeMillis() < deadline) {
                    kotlinx.coroutines.delay(200); waitedStart += 200
                    st = host.getExecutionStatus()
                }
                while (st.isRunning && System.currentTimeMillis() < deadline) {
                    kotlinx.coroutines.delay(400)
                    st = host.getExecutionStatus()
                }
                summary.put("waitedUntilDoneMs", waitUntilDoneMs)
                    .put("executionRunning", st.isRunning)
                    .put("executionPercent", st.percent)
                    .put("executionMessage", st.statusMessage)
                    .put("finishedWithinWait", !st.isRunning)
            }
            attachReport(summary)
            extraSummary?.keys()?.forEach { key -> summary.put(key, extraSummary.get(key)) }
            textToolResult(summary.toString(), isError = false)
        }
    }

    /** Faktor skala ruang koordinat agent -> grid internal 50x50. */
    private fun coordinateScale(space: String): Float? = when (space) {
        "grid50", "grid", "50" -> 1f
        "normalized", "normalised", "decimal", "0..1" -> 50f
        "grid100", "100" -> 0.5f
        "grid1000", "1000" -> 0.05f
        else -> null
    }

    /**
     * get_execution_status: status eksekusi nyata; wait_ms = mode tunggu
     * (long-poll) sampai eksekusi selesai/idle atau timeout, agar agent
     * tidak menebak apakah gambar sudah selesai.
     */
    private suspend fun handleExecutionStatus(args: JSONObject): JSONObject {
        val waitMs = args.optLong("wait_ms", 0L).coerceIn(0L, 120_000L)
        var st = host.getExecutionStatus()
        if (waitMs > 0 && st.isRunning) {
            val deadline = System.currentTimeMillis() + waitMs
            while (st.isRunning && System.currentTimeMillis() < deadline) {
                kotlinx.coroutines.delay(400)
                st = host.getExecutionStatus()
            }
        }
        val payload = JSONObject()
            .put("running", st.isRunning)
            .put("paused", st.isPaused)
            .put("stopped", st.isStopped)
            .put("phase", st.phase.name)
            .put("completedStrokes", st.completedStrokes)
            .put("totalStrokes", st.totalStrokes)
            .put("percent", st.percent)
            .put("message", st.statusMessage)
            .put("idle", !st.isRunning)
            .put("waitedMs", waitMs)
            .put("finishedWithinWait", !st.isRunning)
        return textToolResult(payload.toString(2), isError = false)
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
                    .put("readAtMs", if (readers.isNotEmpty() && m.readAtMs == 0L) System.currentTimeMillis() else m.readAtMs)
            )
        }
        val payload = JSONObject()
            .put("messages", arr)
            .put("count", messages.size)
            .put("unreadUserCount", unreadUser.size)
            .put("agentName", agentName)
            .put("latestUserMessage", messages.lastOrNull { it.sender == ChatSender.USER }?.text ?: JSONObject.NULL)
            .put("note", "Broadcast: pesan tidak dihapus saat dibaca; agent lain tetap bisa membacanya dengan since_id. Lanjut long-poll wait_ms=25000 agar pesan pill berikutnya diterima tanpa trigger manual.")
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
