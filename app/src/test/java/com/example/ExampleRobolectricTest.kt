package com.example

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import com.example.composition.ScribbleEngine
import com.example.composition.ScribbleRasterizer
import com.example.data.LocalPreferences
import com.example.domain.CalibrationMap
import com.example.domain.NormalizedRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import com.example.domain.NormalizedPoint
import com.example.domain.ValidatedStroke
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `app name matches AI Brush`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("AI Brush", appName)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `preferences NEGATIVE refuses saving unconfirmed calibration`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = LocalPreferences(context)
        prefs.saveConfirmedCalibration(
            CalibrationMap(
                canvas = NormalizedRect(0.1f, 0.1f, 0.9f, 0.9f),
                confirmedByUser = false
            )
        )
    }

    @Test
    fun `export real scribble simulation render PNGs from exact execution plan`() {
        val plan = ScribbleEngine.buildFallbackPlan(
            theme = "Profil samping pria berjanggut",
            seed = 42,
            budgetMode = com.example.domain.DrawBudgetMode.FULL_DETAIL
        )
        val size = 640
        val outDir = File("build/reports").apply { mkdirs() }

        val finalPixels = ScribbleRasterizer.renderPlan(plan, size, size, includeInternalScaffold = false)
        val finalBmp = Bitmap.createBitmap(finalPixels, size, size, Bitmap.Config.ARGB_8888)
        val finalFile = File(outDir, "scribble_simulation.png")
        FileOutputStream(finalFile).use { finalBmp.compress(Bitmap.CompressFormat.PNG, 100, it) }

        val scaffoldPixels = ScribbleRasterizer.renderPlan(plan, size, size, includeInternalScaffold = true)
        val scaffoldBmp = Bitmap.createBitmap(scaffoldPixels, size, size, Bitmap.Config.ARGB_8888)
        val scaffoldFile = File(outDir, "scribble_with_scaffold.png")
        FileOutputStream(scaffoldFile).use { scaffoldBmp.compress(Bitmap.CompressFormat.PNG, 100, it) }

        assertTrue(finalFile.exists() && finalFile.length() > 10_000)
        assertTrue(scaffoldFile.exists() && scaffoldFile.length() > 10_000)
    }

    @Test
    fun `preferences persists user-drawn forbiddenZones when confirmed`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = LocalPreferences(context)
        val zone = NormalizedRect(0.8f, 0.02f, 0.98f, 0.14f)
        prefs.saveConfirmedCalibration(
            CalibrationMap(
                canvas = NormalizedRect(0.1f, 0.15f, 0.9f, 0.85f),
                forbiddenZones = listOf(zone),
                confirmedByUser = true
            )
        )
        val loaded = prefs.loadCalibration()
        assertEquals(1, loaded?.forbiddenZones?.size)
        assertEquals(0.8f, loaded?.forbiddenZones?.first()?.left ?: 0f, 0.001f)
    }

    @Test
    fun `export helper builds valid decision log JSON containing budgetMode and decisions`() {
        val plan = ScribbleEngine.buildFallbackPlan(
            theme = "Profil samping pria berjanggut",
            seed = 42,
            budgetMode = com.example.domain.DrawBudgetMode.FAST_60S
        )
        val json = com.example.ui.ExportHelper.buildDecisionLogJson(plan)
        val root = org.json.JSONObject(json)
        assertEquals("FAST_60S", root.getString("budgetMode"))
        assertEquals(false, root.getBoolean("isAiGenerated"))
        assertTrue(root.getJSONArray("decisions").length() > 0)
    }

    @Test
    fun `tolerant parser handles markdown fence and trailing comma on Android org json`() {
        val raw = """
            Berikut rencananya:
            ```json
            {
              "diagnosis": "Defisit rambut kiri",
              "phase": "SHADING",
              "focus_region": {"id": "R_10_10", "minX": 10, "minY": 10, "maxX": 15, "maxY": 15},
              "strokes": [
                {
                  "points": [[10,10],[12,13],[14,16]],
                  "target_value": 0.75,
                  "direction_deg": 65,
                  "reason": "Arsiran rambut mengikuti kontur.",
                },
              ],
            }
            ```
        """.trimIndent()

        val parsed = com.example.validation.TolerantStrokeParser.parse(raw)
        assertTrue(parsed is com.example.validation.ParseResult.Success)
        val env = (parsed as com.example.validation.ParseResult.Success).envelope
        assertEquals("SHADING", env.phase)
        assertEquals(1, env.strokes.size)
        assertEquals("R_10_10", env.strokes.first().region)
        assertEquals(0.75f, env.strokes.first().targetValue ?: 0f, 0.001f)
    }

    @Test
    fun `tolerant parser NEGATIVE fails cleanly on empty or corrupt output`() {
        val bad = com.example.validation.TolerantStrokeParser.parse("tidak ada json di sini")
        assertTrue(bad is com.example.validation.ParseResult.Failure)
    }

    @Test
    fun `export Kleki Ultra continuous scribble render from real photo if present`() {
        val candidates = listOf(
            File("../public/assets/aistudio/FB_IMG_1798816624103_90de7de9.jpg"),
            File("public/assets/aistudio/FB_IMG_1798816624103_90de7de9.jpg")
        )
        val refFile = candidates.firstOrNull { it.exists() } ?: return
        val srcBmp = android.graphics.BitmapFactory.decodeFile(refFile.absolutePath)
            ?: throw AssertionError("Gagal decode gambar uji ${refFile.absolutePath}")

        val maxDim = 512
        val scale = minOf(1f, maxDim.toFloat() / maxOf(srcBmp.width, srcBmp.height))
        val scaled = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                srcBmp,
                (srcBmp.width * scale).toInt().coerceAtLeast(1),
                (srcBmp.height * scale).toInt().coerceAtLeast(1),
                true
            )
        } else {
            srcBmp
        }
        val argb = IntArray(scaled.width * scaled.height)
        scaled.getPixels(argb, 0, scaled.width, 0, 0, scaled.width, scaled.height)

        val field = com.example.composition.HighResField.fromArgb(
            argb = argb,
            srcW = scaled.width,
            srcH = scaled.height,
            targetSize = com.example.composition.HighResField.DEFAULT_SIZE
        )
        val plan = com.example.composition.ContinuousScribbleTracer.traceFromField(
            field = field,
            theme = "Kleki Test Photo-to-Scribble",
            budgetMode = com.example.domain.DrawBudgetMode.KLEKI_ULTRA,
            seed = 108
        )
        assertTrue("Rencana Kleki Ultra harus berisi >= 300 rantai stroke, aktual: ${plan.executableStrokes.size}", plan.executableStrokes.size >= 300)
        assertTrue("Error akhir wajib lebih rendah dari error awal", plan.errorAfter < plan.errorBefore)

        val outSize = 800
        val outDir = File("build/reports").apply { mkdirs() }

        val renderPx = ScribbleRasterizer.renderPlan(plan, outSize, outSize, includeInternalScaffold = false)
        val renderBmp = Bitmap.createBitmap(renderPx, outSize, outSize, Bitmap.Config.ARGB_8888)
        val renderFile = File(outDir, "kleki_scribble_render.png")
        FileOutputStream(renderFile).use { renderBmp.compress(Bitmap.CompressFormat.PNG, 100, it) }

        val targetPx = field.toGrayscaleArgb(outSize, outSize)
        val targetBmp = Bitmap.createBitmap(targetPx, outSize, outSize, Bitmap.Config.ARGB_8888)
        val targetFile = File(outDir, "kleki_target_gray.png")
        FileOutputStream(targetFile).use { targetBmp.compress(Bitmap.CompressFormat.PNG, 100, it) }

        println(
            "KLEKI_ULTRA_METRICS strokes=${plan.executableStrokes.size} " +
                "errorBefore=${"%.4f".format(plan.errorBefore)} " +
                "errorAfter=${"%.4f".format(plan.errorAfter)} " +
                "renderBytes=${renderFile.length()}"
        )
        assertTrue(renderFile.exists() && renderFile.length() > 25_000)
        assertTrue(targetFile.exists() && targetFile.length() > 20_000)
    }

    @Test
    fun `perception detects real Roblox Speed Draw screenshot canvas and keeps hidden tools null`() {
        val candidates = listOf(
            File("../public/assets/aistudio/Screenshot_2026-12-31-23-21-22-103_com.roblox.client_7e0cd2ee.jpg"),
            File("public/assets/aistudio/Screenshot_2026-12-31-23-21-22-103_com.roblox.client_7e0cd2ee.jpg")
        )
        val refFile = candidates.firstOrNull { it.exists() } ?: return
        val bmp = android.graphics.BitmapFactory.decodeFile(refFile.absolutePath)
            ?: throw AssertionError("Gagal decode screenshot Roblox")

        val detected = com.example.perception.PerceptionAnalyzer.analyzeBitmap(bmp)
        println(
            "ROBLOX_DETECT size=${bmp.width}x${bmp.height} canvas=${detected.canvas} " +
                "pencil=${detected.pencil} panel=${detected.colorPanel} black=${detected.blackColor}"
        )
        val c = detected.canvas
        org.junit.Assert.assertNotNull("Canvas putih Roblox harus terdeteksi", c)
        assertTrue("Canvas kiri harus di sekitar 0.25..0.38, aktual=${c?.left}", (c?.left ?: 0f) in 0.25f..0.38f)
        assertTrue("Canvas kanan harus di sekitar 0.62..0.75, aktual=${c?.right}", (c?.right ?: 0f) in 0.62f..0.75f)
        assertTrue("Kalibrasi awal wajib belum dikonfirmasi", !detected.confirmedByUser)
        org.junit.Assert.assertNull("Panel warna tertutup wajib null", detected.colorPanel)
        org.junit.Assert.assertNull("Slider ukuran tertutup wajib null", detected.sizeSlider)
    }

    @Test
    fun `roblox speed draw preset blocks Submit, Go Back, Trash, Shop, and Toolbar once confirmed`() {
        val rawPreset = com.example.perception.RobloxPresets.speedDrawLandscape()
        assertTrue("Preset wajib belum dikonfirmasi", !rawPreset.confirmedByUser)
        assertEquals(6, rawPreset.forbiddenZones.size)
        org.junit.Assert.assertNull(rawPreset.colorPanel)

        val confirmed = rawPreset.copy(confirmedByUser = true)
        val blockedCoords = listOf(
            com.example.domain.NormalizedPoint(0.50f, 0.06f) to "Submit",
            com.example.domain.NormalizedPoint(0.85f, 0.14f) to "Go Back",
            com.example.domain.NormalizedPoint(0.88f, 0.06f) to "Trash",
            com.example.domain.NormalizedPoint(0.94f, 0.34f) to "Shop",
            com.example.domain.NormalizedPoint(0.50f, 0.96f) to "Toolbar"
        )
        for ((pt, label) in blockedCoords) {
            val v = com.example.execution.SafetyGuard.checkTap(pt, confirmed)
            assertTrue("Koordinat $label ($pt) wajib diblokir!", v is com.example.execution.SafetyVerdict.Blocked)
        }
        val ok = com.example.execution.SafetyGuard.checkTap(
            com.example.domain.NormalizedPoint(0.50f, 0.50f),
            confirmed
        )
        assertTrue("Tengah canvas aman wajib diizinkan", ok is com.example.execution.SafetyVerdict.Allowed)
    }

    @Test
    fun `MCP bridge handles initialize, tools list, safe tap_tool, draw_strokes, and NEGATIVE guards`() =
        kotlinx.coroutines.test.runTest {
            var currentCal = com.example.perception.RobloxPresets.speedDrawLandscape()
            val tappedPoints = mutableListOf<String>()
            val submittedCount = mutableListOf<Int>()
            var failCapture = false

            val fakeHost = object : com.example.mcp.McpHostBridge {
                override fun getCalibration() = currentCal
                override fun getExecutionStatus() = com.example.domain.ExecutionStatus()
                override fun getActivePlan() = null
                override fun isAccessibilityConnected() = true
                override suspend fun captureScreenPng(cropCanvas: Boolean): Result<com.example.mcp.CapturedFrame> {
                    return if (failCapture) {
                        Result.failure(IllegalStateException("Rate limited"))
                    } else {
                        Result.success(
                            com.example.mcp.CapturedFrame(
                                pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47),
                                width = 64,
                                height = 64,
                                cropMode = if (cropCanvas) "canvas" else "full",
                                darknessMean = 0.08f
                            )
                        )
                    }
                }
                override suspend fun tapNormalizedPoint(
                    point: com.example.domain.NormalizedPoint,
                    toolName: String
                ): Result<String> {
                    tappedPoints.add(toolName)
                    return Result.success("Tapped $toolName")
                }
                override fun submitValidatedStrokes(
                    strokes: List<com.example.domain.ValidatedStroke>,
                    replacePlan: Boolean,
                    sourceLabel: String
                ): Result<String> {
                    submittedCount.add(strokes.size)
                    return Result.success("OK ${strokes.size}")
                }
                override fun pauseOrResume() = "paused"
                override fun stopDrawing() = "stopped"
            }

            val engine = com.example.mcp.McpBridgeEngine(fakeHost)

            // 1. initialize & tools/list
            val initResp = org.json.JSONObject(engine.handleJsonRpc("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}""")!!)
            assertEquals("ai-brush-mcp", initResp.getJSONObject("result").getJSONObject("serverInfo").getString("name"))

            val toolsResp = org.json.JSONObject(engine.handleJsonRpc("""{"jsonrpc":"2.0","id":2,"method":"tools/list"}""")!!)
            val toolNames = (0 until toolsResp.getJSONObject("result").getJSONArray("tools").length()).map {
                toolsResp.getJSONObject("result").getJSONArray("tools").getJSONObject(it).getString("name")
            }
            assertTrue(toolNames.containsAll(listOf("get_calibration", "capture_screen", "tap_tool", "draw_strokes", "stop_drawing")))

            // 2. NEGATIVE: draw_strokes & tap_tool ditolak sebelum konfirmasi pengguna
            val drawUnconfirmed = org.json.JSONObject(
                engine.handleJsonRpc(
                    """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"draw_strokes","arguments":{"strokes":[{"points":[[10,10],[30,30]],"region":"R_10_10","target_value":0.8,"direction_deg":45,"reason":"uji"}]}}}"""
                )!!
            )
            assertTrue(drawUnconfirmed.getJSONObject("result").getBoolean("isError"))

            // 3. Konfirmasi dengan pencil di luar forbidden zone untuk pengujian positif tap_tool
            currentCal = currentCal.copy(
                pencil = com.example.domain.NormalizedPoint(0.22f, 0.50f),
                colorPanel = null,
                confirmedByUser = true
            )

            // NEGATIVE: tombol terlarang & marker null ditolak
            val tapSubmit = org.json.JSONObject(
                engine.handleJsonRpc("""{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"tap_tool","arguments":{"tool":"submit"}}}""")!!
            )
            assertTrue(tapSubmit.getJSONObject("result").getBoolean("isError"))

            val tapNullPanel = org.json.JSONObject(
                engine.handleJsonRpc("""{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"tap_tool","arguments":{"tool":"color_panel"}}}""")!!
            )
            assertTrue(tapNullPanel.getJSONObject("result").getBoolean("isError"))

            // POSITIVE: pencil terkalibrasi aman berhasil diketuk
            val tapPencil = org.json.JSONObject(
                engine.handleJsonRpc("""{"jsonrpc":"2.0","id":6,"method":"tools/call","params":{"name":"tap_tool","arguments":{"tool":"pencil"}}}""")!!
            )
            assertTrue(!tapPencil.getJSONObject("result").getBoolean("isError"))
            assertEquals(listOf("pencil"), tappedPoints)

            // POSITIVE: draw_strokes lolos validator & SafetyGuard
            val drawOk = org.json.JSONObject(
                engine.handleJsonRpc(
                    """{"jsonrpc":"2.0","id":7,"method":"tools/call","params":{"name":"draw_strokes","arguments":{"label":"uji","strokes":[{"points":[[10,10],[30,30]],"region":"R_10_10","target_value":0.8,"direction_deg":45,"reason":"Garis valid"}]}}}"""
                )!!
            )
            assertTrue(!drawOk.getJSONObject("result").getBoolean("isError"))
            assertEquals(listOf(1), submittedCount)

            // POSITIVE + NEGATIVE: capture_screen PNG asli & jujur saat gagal
            val capOk = org.json.JSONObject(
                engine.handleJsonRpc("""{"jsonrpc":"2.0","id":8,"method":"tools/call","params":{"name":"capture_screen","arguments":{"crop":"canvas"}}}""")!!
            )
            assertTrue(!capOk.getJSONObject("result").getBoolean("isError"))
            assertEquals("image", capOk.getJSONObject("result").getJSONArray("content").getJSONObject(0).getString("type"))

            failCapture = true
            val capFail = org.json.JSONObject(
                engine.handleJsonRpc("""{"jsonrpc":"2.0","id":9,"method":"tools/call","params":{"name":"capture_screen","arguments":{}}}""")!!
            )
            assertTrue(capFail.getJSONObject("result").getBoolean("isError"))

            // Security: loopback CORS guard
            assertTrue(com.example.mcp.LocalMcpServer.isLoopbackOrigin("http://127.0.0.1:20129"))
            assertTrue(com.example.mcp.LocalMcpServer.isLoopbackOrigin("http://localhost:3000"))
            assertTrue(!com.example.mcp.LocalMcpServer.isLoopbackOrigin("https://evil.example.com"))
            assertTrue(!com.example.mcp.LocalMcpServer.isLoopbackOrigin("http://localhost.evil.com"))
        }

    @Test
    fun `Tailscale Funnel config validates HTTPS ts-net URLs, token strength, and safe Origin rules`() {
        // POSITIVE: domain *.ts.net HTTPS valid (dengan/tanpa trailing slash atau /mcp)
        assertEquals(
            "https://pc-ku.tail1234.ts.net",
            com.example.mcp.McpFunnelConfig.normalizeTailscaleOrigin("https://pc-ku.tail1234.ts.net")
        )
        assertEquals(
            "https://pc-ku.tail1234.ts.net",
            com.example.mcp.McpFunnelConfig.normalizeTailscaleOrigin("https://pc-ku.tail1234.ts.net/mcp")
        )
        assertEquals(
            "https://pc-ku.tail1234.ts.net:8443",
            com.example.mcp.McpFunnelConfig.normalizeTailscaleOrigin("https://pc-ku.tail1234.ts.net:8443/")
        )

        // NEGATIVE: skema tidak aman, domain non-ts.net, query/userinfo/path aneh wajib ditolak
        val badUrls = listOf(
            "http://pc-ku.tail1234.ts.net",
            "https://evil.example.com",
            "https://ts.net",
            "https://user:pass@pc-ku.tail1234.ts.net",
            "https://pc-ku.tail1234.ts.net?x=1",
            "https://pc-ku.tail1234.ts.net/admin",
            "https://pc-ku.tail1234.ts.net:9999",
            "javascript:alert(1)"
        )
        for (bad in badUrls) {
            org.junit.Assert.assertNull("URL tidak aman harus ditolak: $bad", com.example.mcp.McpFunnelConfig.normalizeTailscaleOrigin(bad))
        }

        // Token acak kuat & JSON config valid
        val token = com.example.mcp.McpFunnelConfig.generateToken()
        assertEquals(48, token.length)
        val cfg = com.example.mcp.McpFunnelConfig(
            enabled = true,
            publicBaseUrl = "https://pc-ku.tail1234.ts.net",
            authToken = token
        )
        assertTrue(cfg.isReadyForExternal)
        val parsed = org.json.JSONObject(cfg.buildClientConfigJson()!!)
        val serverObj = parsed.getJSONObject("mcpServers").getJSONObject("ai-brush")
        assertEquals("https://pc-ku.tail1234.ts.net/mcp", serverObj.getString("url"))
        assertEquals("Bearer $token", serverObj.getJSONObject("headers").getString("Authorization"))

        // Origin check hanya mengizinkan loopback atau origin Funnel exact
        assertTrue(com.example.mcp.LocalMcpServer.isAllowedOrigin("https://pc-ku.tail1234.ts.net", cfg.normalizedOrigin))
        assertTrue(!com.example.mcp.LocalMcpServer.isAllowedOrigin("https://other.tail1234.ts.net", cfg.normalizedOrigin))
        assertTrue(!com.example.mcp.LocalMcpServer.isAllowedOrigin("https://evil.example.com", cfg.normalizedOrigin))
    }

    @Test
    fun `LocalMcpServer enforces Bearer token, rejects weak Funnel token, and blocks bad Origin over HTTP`() {
        val dummyHost = object : com.example.mcp.McpHostBridge {
            override fun getCalibration() = com.example.domain.CalibrationMap()
            override fun getExecutionStatus() = com.example.domain.ExecutionStatus()
            override fun getActivePlan(): com.example.domain.ExecutionPlan? = null
            override fun isAccessibilityConnected() = false
            override suspend fun captureScreenPng(cropCanvas: Boolean) =
                Result.failure<com.example.mcp.CapturedFrame>(IllegalStateException("off"))
            override suspend fun tapNormalizedPoint(point: com.example.domain.NormalizedPoint, toolName: String) =
                Result.failure<String>(IllegalStateException("off"))
            override fun submitValidatedStrokes(
                strokes: List<com.example.domain.ValidatedStroke>,
                replacePlan: Boolean,
                sourceLabel: String
            ) = Result.failure<String>(IllegalStateException("off"))
            override fun pauseOrResume() = "idle"
            override fun stopDrawing() = "stopped"
        }
        val engine = com.example.mcp.McpBridgeEngine(dummyHost)

        // NEGATIVE: Mode Funnel menolak start jika token kosong/lemah
        val insecureServer = com.example.mcp.LocalMcpServer(
            engine = engine,
            port = 21129,
            authToken = "pendek",
            requireToken = true,
            funnelOrigin = "https://pc-ku.tail1234.ts.net"
        )
        assertTrue(insecureServer.start().isFailure)

        // POSITIVE: Server Funnel dengan token kuat berjalan hanya di 127.0.0.1 & memverifikasi Bearer token
        val token = com.example.mcp.McpFunnelConfig.generateToken()
        val port = 21130
        val server = com.example.mcp.LocalMcpServer(
            engine = engine,
            port = port,
            authToken = token,
            requireToken = true,
            funnelOrigin = "https://pc-ku.tail1234.ts.net"
        )
        assertTrue(server.start().isSuccess)
        try {
            val payload = """{"jsonrpc":"2.0","id":1,"method":"ping"}"""

            fun sendRaw(method: String, path: String, extraHeaders: List<String>, body: String): String {
                java.net.Socket("127.0.0.1", port).use { sock ->
                    sock.soTimeout = 3000
                    val bytes = body.toByteArray(Charsets.UTF_8)
                    val req = buildString {
                        append("$method $path HTTP/1.1\r\n")
                        append("Host: 127.0.0.1:$port\r\n")
                        extraHeaders.forEach { append("$it\r\n") }
                        if (body.isNotEmpty()) append("Content-Length: ${bytes.size}\r\n")
                        append("Connection: close\r\n\r\n")
                    }
                    val out = sock.getOutputStream()
                    out.write(req.toByteArray(Charsets.US_ASCII))
                    if (bytes.isNotEmpty()) out.write(bytes)
                    out.flush()
                    return sock.getInputStream().bufferedReader().readText()
                }
            }

            // GET /health terbuka tanpa membocorkan token
            val health = sendRaw("GET", "/health", emptyList(), "")
            assertTrue("Health harus 200 OK, dapat: $health", health.startsWith("HTTP/1.1 200"))
            assertTrue(health.contains("\"authRequired\":true"))
            assertTrue(!health.contains(token))

            // POST tanpa token -> 401
            val unauth = sendRaw("POST", "/mcp", listOf("Content-Type: application/json"), payload)
            assertTrue("Tanpa token harus 401, dapat: $unauth", unauth.startsWith("HTTP/1.1 401"))

            // POST token salah -> 401
            val wrongTok = sendRaw("POST", "/mcp", listOf("Authorization: Bearer salah_token_banget"), payload)
            assertTrue("Token salah harus 401, dapat: $wrongTok", wrongTok.startsWith("HTTP/1.1 401"))

            // POST origin asing -> 403
            val badOrigin = sendRaw(
                "POST",
                "/mcp",
                listOf("Authorization: Bearer $token", "Origin: https://evil.example.com"),
                payload
            )
            assertTrue("Origin asing harus 403, dapat: $badOrigin", badOrigin.startsWith("HTTP/1.1 403"))

            // POST token valid + origin Funnel valid -> 200 OK
            val ok = sendRaw(
                "POST",
                "/mcp",
                listOf("Authorization: Bearer $token", "Origin: https://pc-ku.tail1234.ts.net"),
                payload
            )
            assertTrue("Token & origin valid harus 200, dapat: $ok", ok.startsWith("HTTP/1.1 200"))
            assertTrue(ok.contains("Access-Control-Allow-Origin: https://pc-ku.tail1234.ts.net"))
        } finally {
            server.stop()
        }
    }

    @Test
    fun `McpFunnelVerifier validates deep links safely, ignores external tokens, and parses live tool list`() =
        kotlinx.coroutines.test.runTest {
            // Deep link valid: menerima origin HTTPS *.ts.net & mengabaikan token eksternal
            assertEquals(
                "https://pc-ku.tail5678.ts.net",
                com.example.mcp.McpFunnelVerifier.extractValidatedFunnelOriginFromDeepLink(
                    "aibrush://funnel?url=https%3A%2F%2Fpc-ku.tail5678.ts.net%2Fmcp&token=evil_injected_token"
                )
            )

            // Deep link tidak aman wajib ditolak
            val badDeepLinks = listOf(
                "aibrush://funnel?url=http://pc-ku.tail5678.ts.net",
                "aibrush://funnel?url=https://evil.example.com",
                "https://pc-ku.tail5678.ts.net",
                "aibrush://other?url=https://pc-ku.tail5678.ts.net"
            )
            for (bad in badDeepLinks) {
                org.junit.Assert.assertNull(
                    "Deep link tidak aman wajib ditolak: $bad",
                    com.example.mcp.McpFunnelVerifier.extractValidatedFunnelOriginFromDeepLink(bad)
                )
            }

            // Parser /health & tools/list
            assertEquals(
                true,
                com.example.mcp.McpFunnelVerifier.parseHealthResponse(
                    """{"status":"ok","service":"ai-brush-mcp","authRequired":true,"requests":3}"""
                )
            )
            org.junit.Assert.assertNull(
                com.example.mcp.McpFunnelVerifier.parseHealthResponse("""{"status":"ok","service":"other-service"}""")
            )
            val tools = com.example.mcp.McpFunnelVerifier.parseToolsListResponse(
                """{"jsonrpc":"2.0","id":1,"result":{"tools":[{"name":"capture_screen"},{"name":"tap_tool"},{"name":"draw_strokes"}]}}"""
            )
            assertEquals(listOf("capture_screen", "tap_tool", "draw_strokes"), tools)

            // verify() menolak host non-ts.net sebelum membuka koneksi jaringan
            val rejected = com.example.mcp.McpFunnelVerifier.verify(
                com.example.mcp.McpFunnelConfig(
                    enabled = true,
                    publicBaseUrl = "https://127.0.0.1:20129",
                    authToken = com.example.mcp.McpFunnelConfig.generateToken()
                )
            )
            assertTrue(rejected is com.example.mcp.McpFunnelVerifyState.Failed)

            // Validasi hostname node anonim & perintah authkey tanpa secret tertanam
            assertEquals("node-1", com.example.mcp.McpFunnelConfig.sanitizeHostname("node-1"))
            assertEquals("mcp-hp", com.example.mcp.McpFunnelConfig.sanitizeHostname("  MCP-HP  "))
            org.junit.Assert.assertNull(com.example.mcp.McpFunnelConfig.sanitizeHostname("node 1; rm -rf /"))
            org.junit.Assert.assertNull(com.example.mcp.McpFunnelConfig.sanitizeHostname("-bad"))
            // Default lama node-1 bentrok dengan node 9Router: migrasi otomatis ke node-brush.
            val cmdCfg = com.example.mcp.McpFunnelConfig(enabled = true, nodeHostname = "node-1")
            assertEquals("node-brush", cmdCfg.normalizedHostname)
            assertTrue(cmdCfg.buildFunnelCommands(20129).contains("TAILSCALE_HOSTNAME=node-brush"))
            assertTrue(cmdCfg.buildDirectAuthKeyCommand(20129).contains("--authkey=<key> --hostname=node-brush"))
            assertEquals("node-brush", com.example.mcp.McpFunnelConfig().normalizedHostname)
            // Origin lama node-1 (9Router) diabaikan; origin node-brush diterima.
            assertEquals(null, com.example.mcp.McpFunnelConfig.normalizeTailscaleOrigin("https://node-1.tail1234.ts.net"))
            assertEquals(
                "https://node-brush.tail1234.ts.net",
                com.example.mcp.McpFunnelConfig.normalizeTailscaleOrigin("https://node-brush.tail1234.ts.net")
            )
            // Suffix duplikat node-brush-1 tidak resolve di HP: hostname dan
            // origin tersimpan dimigrasi ke node-brush, tailnet dipertahankan.
            assertEquals(
                "node-brush",
                com.example.mcp.McpFunnelConfig(nodeHostname = "node-brush-1").normalizedHostname
            )
            assertEquals(
                "node-brush",
                com.example.mcp.McpFunnelConfig(nodeHostname = "node-brush-12").normalizedHostname
            )
            assertEquals(
                "https://node-brush.tail051a28.ts.net",
                com.example.mcp.McpFunnelConfig.normalizeTailscaleOrigin(
                    "https://node-brush-1.tail051a28.ts.net"
                )
            )
            // Hostname pilihan pengguna lain tidak ikut dimigrasi.
            assertEquals(
                "node-brushku",
                com.example.mcp.McpFunnelConfig(nodeHostname = "node-brushku").normalizedHostname
            )
            // URL login browser ditangkap dari output CLI / AuthURL status.
            assertEquals(
                "https://login.tailscale.com/a/abc123XYZ_-",
                com.example.mcp.EmbeddedTailscaleManager.extractLoginUrl(
                    "To authenticate, visit:\n\thttps://login.tailscale.com/a/abc123XYZ_-\n"
                )
            )
            assertEquals(null, com.example.mcp.EmbeddedTailscaleManager.extractLoginUrl("tidak ada url"))
        }

    @Test
    fun `EmbeddedTailscaleManager builds safe daemon args, LocalAPI serve-config, status cap funnel parsing, and redacts secrets`() {
        // 1. AuthKey validation
        org.junit.Assert.assertNull(com.example.mcp.EmbeddedTailscaleManager.validateAuthKey("tskey-auth-1234567890abcdef"))
        org.junit.Assert.assertNotNull(com.example.mcp.EmbeddedTailscaleManager.validateAuthKey("bukan-key"))
        org.junit.Assert.assertNotNull(com.example.mcp.EmbeddedTailscaleManager.validateAuthKey("tskey-short"))
        org.junit.Assert.assertNotNull(com.example.mcp.EmbeddedTailscaleManager.validateAuthKey("tskey-auth-1234 5678\nrm -rf"))

        // 2. Daemon & CLI arg construction (parameterized list, userspace-networking, authkey file)
        val daemonArgs = com.example.mcp.EmbeddedTailscaleManager.buildDaemonArgs(
            daemonBin = File("/data/app/lib/arm64/libtailscaled.so"),
            socketFile = File("/data/user/0/app/files/tailscale/tailscaled.sock"),
            stateDir = File("/data/user/0/app/files/tailscale"),
            stateFile = File("/data/user/0/app/files/tailscale/tailscaled.state")
        )
        assertTrue(daemonArgs.contains("--tun=userspace-networking"))
        assertTrue(daemonArgs.any { it.startsWith("--statedir=") })

        val upArgs = com.example.mcp.EmbeddedTailscaleManager.buildUpArgs(
            cliBin = File("/data/app/lib/arm64/libtailscale.so"),
            socketFile = File("/data/user/0/app/files/tailscale/tailscaled.sock"),
            hostname = "node-1",
            authKeyFile = File("/data/user/0/app/cache/ts_ak_1.key")
        )
        assertTrue(upArgs.contains("--hostname=node-1"))
        assertTrue(upArgs.contains("--authkey=file:/data/user/0/app/cache/ts_ak_1.key"))

        // 3. LocalAPI serve-config targets loopback 127.0.0.1:20129 with AllowFunnel
        val serveJson = org.json.JSONObject(
            com.example.mcp.EmbeddedTailscaleManager.buildLocalApiServeConfigJson("node-1.tail1234.ts.net", 20129, enableFunnel = true)
        )
        val proxyUrl = serveJson
            .getJSONObject("Web")
            .getJSONObject("node-1.tail1234.ts.net:443")
            .getJSONObject("Handlers")
            .getJSONObject("/")
            .getString("Proxy")
        assertEquals("http://127.0.0.1:20129", proxyUrl)
        assertTrue(serveJson.getJSONObject("AllowFunnel").getBoolean("node-1.tail1234.ts.net:443"))

        // 4. Status JSON & cap funnel detection (Capabilities, CapMap v1.78+, unknown null, dan absent)
        val stOk = com.example.mcp.EmbeddedTailscaleManager.parseStatusJson(
            """{"BackendState":"Running","Self":{"DNSName":"node-1.tail1234.ts.net.","Capabilities":["https://tailscale.com/cap/funnel"]}}"""
        )
        assertEquals("Running", stOk?.backendState)
        assertEquals("node-1.tail1234.ts.net", stOk?.dnsName)
        assertEquals(true, stOk?.funnelCapable)

        val stCapMap = com.example.mcp.EmbeddedTailscaleManager.parseStatusJson(
            """{"BackendState":"Running","Self":{"DNSName":"node-1.tail1234.ts.net.","Capabilities":null,"CapMap":{"https://tailscale.com/cap/funnel":[null]}}}"""
        )
        assertEquals(true, stCapMap?.funnelCapable)

        val stUnknownEmpty = com.example.mcp.EmbeddedTailscaleManager.parseStatusJson(
            """{"BackendState":"Running","Self":{"DNSName":"node-1.tail1234.ts.net.","Capabilities":[]}}"""
        )
        org.junit.Assert.assertNull(stUnknownEmpty?.funnelCapable)

        val stNoCap = com.example.mcp.EmbeddedTailscaleManager.parseStatusJson(
            """{"BackendState":"Running","Self":{"DNSName":"node-1.tail1234.ts.net.","Capabilities":["https://tailscale.com/cap/https"]}}"""
        )
        assertEquals(false, stNoCap?.funnelCapable)

        // 5. Secret redaction in logs
        val redacted = com.example.mcp.EmbeddedTailscaleManager.redactSecrets(
            "up auth=tskey-auth-SECRET_999 Authorization: Bearer abcDEF123"
        )
        assertTrue(!redacted.contains("SECRET_999"))
        assertTrue(!redacted.contains("abcDEF123"))
        assertTrue(redacted.contains("tskey-***REDACTED***"))
        assertTrue(redacted.contains("Bearer ***REDACTED***"))
    }

    @Test
    fun `regresi crash draw_strokes MCP payload wajah persis diterima dari thread IO`() = runTest {
        // Payload persis yang membuat aplikasi crash di HP (2027-01-02):
        // validator menerima, lalu executePlan menyentuh View overlay dari
        // thread IO server MCP -> CalledFromWrongThreadException.
        var submitted = -1
        val host = object : com.example.mcp.McpHostBridge {
            override fun getCalibration() = CalibrationMap(
                canvas = NormalizedRect(0f, 0.10416666f, 1f, 1f), confirmedByUser = true
            )
            override fun getExecutionStatus() = com.example.domain.ExecutionStatus()
            override fun getActivePlan(): com.example.domain.ExecutionPlan? = null
            override fun isAccessibilityConnected() = true
            override suspend fun captureScreenPng(cropCanvas: Boolean) =
                Result.failure<com.example.mcp.CapturedFrame>(IllegalStateException("n/a"))
            override suspend fun tapNormalizedPoint(
                point: NormalizedPoint, toolName: String
            ) = Result.success("ok")
            override fun submitValidatedStrokes(
                strokes: List<ValidatedStroke>, replacePlan: Boolean, sourceLabel: String
            ): Result<String> { submitted = strokes.size; return Result.success("ok") }
            override fun pauseOrResume() = "ok"
            override fun stopDrawing() = "ok"
        }
        val engine = com.example.mcp.McpBridgeEngine(host)
        val body = "{\"jsonrpc\": \"2.0\", \"id\": 2, \"method\": \"tools/call\", \"params\": {\"name\": \"draw_strokes\", \"arguments\": {\"label\": \"tes wajah\", \"strokes\": [{\"region\": \"wajah\", \"targetValue\": 0.9, \"directionDeg\": 90, \"reason\": \"tes gambar wajah\", \"points\": [[37.0, 25.0], [36.7694, 27.3411], [36.0866, 29.5922], [34.9776, 31.6668], [33.4853, 33.4853], [31.6668, 34.9776], [29.5922, 36.0866], [27.3411, 36.7694], [25.0, 37.0], [22.6589, 36.7694], [20.4078, 36.0866], [18.3332, 34.9776], [16.5147, 33.4853], [15.0224, 31.6668], [13.9134, 29.5922], [13.2306, 27.3411], [13.0, 25.0], [13.2306, 22.6589], [13.9134, 20.4078], [15.0224, 18.3332], [16.5147, 16.5147], [18.3332, 15.0224], [20.4078, 13.9134], [22.6589, 13.2306], [25.0, 13.0], [27.3411, 13.2306], [29.5922, 13.9134], [31.6668, 15.0224], [33.4853, 16.5147], [34.9776, 18.3332], [36.0866, 20.4078], [36.7694, 22.6589], [37.0, 25.0]]}, {\"region\": \"mata-kiri\", \"targetValue\": 0.9, \"directionDeg\": 90, \"reason\": \"tes gambar wajah\", \"points\": [[21.5, 22.0], [21.3858, 22.574], [21.0607, 23.0607], [20.574, 23.3858], [20.0, 23.5], [19.426, 23.3858], [18.9393, 23.0607], [18.6142, 22.574], [18.5, 22.0], [18.6142, 21.426], [18.9393, 20.9393], [19.426, 20.6142], [20.0, 20.5], [20.574, 20.6142], [21.0607, 20.9393], [21.3858, 21.426], [21.5, 22.0]]}, {\"region\": \"mata-kanan\", \"targetValue\": 0.9, \"directionDeg\": 90, \"reason\": \"tes gambar wajah\", \"points\": [[31.5, 22.0], [31.3858, 22.574], [31.0607, 23.0607], [30.574, 23.3858], [30.0, 23.5], [29.426, 23.3858], [28.9393, 23.0607], [28.6142, 22.574], [28.5, 22.0], [28.6142, 21.426], [28.9393, 20.9393], [29.426, 20.6142], [30.0, 20.5], [30.574, 20.6142], [31.0607, 20.9393], [31.3858, 21.426], [31.5, 22.0]]}, {\"region\": \"mulut\", \"targetValue\": 0.9, \"directionDeg\": 90, \"reason\": \"tes gambar wajah\", \"points\": [[31.0, 27.0], [30.8847, 27.7804], [30.5433, 28.5307], [29.9888, 29.2223], [29.2426, 29.8284], [28.3334, 30.3259], [27.2961, 30.6955], [26.1705, 30.9231], [25.0, 31.0], [23.8295, 30.9231], [22.7039, 30.6955], [21.6666, 30.3259], [20.7574, 29.8284], [20.0112, 29.2223], [19.4567, 28.5307], [19.1153, 27.7804], [19.0, 27.0]]}]}}}"
        val resp = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            engine.handleJsonRpc(body)
        }
        assertNotNull(resp)
        assertTrue("resp=$resp", resp!!.contains("accepted") && !resp.contains("DITOLAK"))
        assertEquals(4, submitted)
    }

    @Test
    fun `preferences persists and clears allowedDrawRegion cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = LocalPreferences(context)
        prefs.clearCalibration()
        val region = NormalizedRect(0.2f, 0.2f, 0.8f, 0.8f)
        prefs.saveConfirmedCalibration(
            CalibrationMap(
                canvas = NormalizedRect(0.1f, 0.1f, 0.9f, 0.9f),
                confirmedByUser = true,
                drawRegionEnabled = true,
                allowedDrawRegion = region
            )
        )
        val loaded = prefs.loadCalibration()
        assertNotNull(loaded)
        assertTrue(loaded!!.drawRegionEnabled)
        assertEquals(0.2f, loaded.allowedDrawRegion?.left ?: 0f, 0.001f)
        assertEquals(0.8f, loaded.allowedDrawRegion?.right ?: 0f, 0.001f)

        prefs.clearCalibration()
        org.junit.Assert.assertNull(prefs.loadCalibration())
    }

    @Test
    fun `MCP engine rejects out-of-region draw_strokes with clear reason and handles chat with Muse`() = runTest {
        com.example.execution.ExecutionBus.clearChatHistory()
        val canvasRect = NormalizedRect(0.1f, 0.1f, 0.9f, 0.9f)
        com.example.execution.ExecutionBus.syncCalibration(
            CalibrationMap(
                canvas = canvasRect,
                confirmedByUser = true,
                drawRegionEnabled = true,
                allowedDrawRegion = com.example.domain.DrawRegionPreset.CENTER.rect
            )
        )

        val submitted = mutableListOf<Int>()
        val chatStore = mutableListOf<com.example.mcp.McpChatMessage>()
        var nextId = 1
        chatStore.add(
            com.example.mcp.McpChatMessage(
                id = nextId++,
                sender = com.example.mcp.ChatSender.USER,
                author = "Kamu",
                text = "Tolong gambar kucing di kotak tengah"
            )
        )

        val host = object : com.example.mcp.McpHostBridge {
            override fun getCalibration() = com.example.execution.ExecutionBus.activeCalibration.value
            override fun getExecutionStatus() = com.example.domain.ExecutionStatus()
            override fun getActivePlan(): com.example.domain.ExecutionPlan? = null
            override fun isAccessibilityConnected() = true
            override suspend fun captureScreenPng(cropCanvas: Boolean) =
                Result.failure<com.example.mcp.CapturedFrame>(IllegalStateException("n/a"))
            override suspend fun tapNormalizedPoint(point: NormalizedPoint, toolName: String) =
                Result.success("Tapped $toolName")
            override fun submitValidatedStrokes(
                strokes: List<ValidatedStroke>,
                replacePlan: Boolean,
                sourceLabel: String
            ): Result<String> {
                submitted.add(strokes.size)
                return Result.success("OK ${strokes.size}")
            }
            override fun pauseOrResume() = "ok"
            override fun stopDrawing() = "ok"
            override fun getChatMessages(sinceId: Int, limit: Int): List<com.example.mcp.McpChatMessage> =
                chatStore.filter { it.id > sinceId }.takeLast(limit)
            override fun addAgentChatReply(agentName: String, message: String): com.example.mcp.McpChatMessage {
                val msg = com.example.mcp.McpChatMessage(
                    id = nextId++,
                    sender = com.example.mcp.ChatSender.AGENT,
                    author = agentName,
                    text = message,
                    readByAgent = true
                )
                chatStore.add(msg)
                return msg
            }
            override fun markUserMessagesReadByAgent(upToId: Int, agentName: String) {
                for (i in chatStore.indices) {
                    if (chatStore[i].sender == com.example.mcp.ChatSender.USER && chatStore[i].id <= upToId && agentName !in chatStore[i].readByAgents) {
                        chatStore[i] = chatStore[i].copy(readByAgent = true, readByAgents = chatStore[i].readByAgents + agentName)
                    }
                }
            }
        }

        val engine = com.example.mcp.McpBridgeEngine(host)

        // 1. tools/list harus memiliki get_chat_messages dan send_chat_reply
        val toolsResp = org.json.JSONObject(engine.handleJsonRpc("""{"jsonrpc":"2.0","id":1,"method":"tools/list"}""")!!)
        val toolNames = (0 until toolsResp.getJSONObject("result").getJSONArray("tools").length()).map {
            toolsResp.getJSONObject("result").getJSONArray("tools").getJSONObject(it).getString("name")
        }
        assertTrue(toolNames.containsAll(listOf("get_chat_messages", "send_chat_reply")))

        // 2. get_calibration melaporkan region aktif [10..40] & unread user chat
        val calResp = org.json.JSONObject(
            engine.handleJsonRpc("""{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"get_calibration","arguments":{}}}""")!!
        )
        val calText = calResp.getJSONObject("result").getJSONArray("content").getJSONObject(0).getString("text")
        val calJson = org.json.JSONObject(calText)
        assertTrue(calJson.getBoolean("drawRegionEnabled"))
        assertEquals("Tengah", calJson.getString("drawRegionLabel"))
        assertEquals(10.0, calJson.getJSONObject("allowedDrawRegionGrid").getDouble("minX"), 0.05)
        assertEquals(40.0, calJson.getJSONObject("allowedDrawRegionGrid").getDouble("maxX"), 0.05)
        assertEquals(1, calJson.getInt("unreadUserChatCount"))
        assertEquals("Tolong gambar kucing di kotak tengah", calJson.getString("latestUserChatMessage"))

        // 3. Batch campuran: stroke di dalam region jalan, yang di luar region
        // gugur SENDIRI dan dilaporkan per index di rejectedStrokes (bukan
        // seluruh batch ditolak diam-diam seperti keluhan Claude 50->36).
        val outOfRegionDraw = org.json.JSONObject(
            engine.handleJsonRpc(
                """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"draw_strokes","arguments":{"strokes":[{"points":[[20,20],[30,30]],"region":"tengah","target_value":0.8,"direction_deg":45,"reason":"Dalam region"},{"points":[[2,20],[15,20]],"region":"tepi","target_value":0.8,"direction_deg":0,"reason":"Keluar region"}]}}}"""
            )!!
        )
        assertTrue(!outOfRegionDraw.getJSONObject("result").getBoolean("isError"))
        val errText = outOfRegionDraw.getJSONObject("result").getJSONArray("content").getJSONObject(0).getString("text")
        val mixedJson = org.json.JSONObject(errText)
        assertEquals(2, mixedJson.getInt("submitted"))
        assertEquals(1, mixedJson.getInt("accepted"))
        assertEquals(1, mixedJson.getInt("rejectedCount"))
        val rejected0 = mixedJson.getJSONArray("rejectedStrokes").getJSONObject(0)
        assertEquals(1, rejected0.getInt("index"))
        assertTrue(
            "Alasan penolakan wajib jelas, aktual=$errText",
            rejected0.getString("reason").contains("region gambar aktif")
        )
        assertEquals("Hanya stroke valid yang dieksekusi", listOf(1), submitted)

        // 4. NEGATIVE: tap_tool canvas_point di luar region juga ditolak
        val tapOutside = org.json.JSONObject(
            engine.handleJsonRpc(
                """{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"tap_tool","arguments":{"tool":"canvas_point","x":4,"y":4}}}"""
            )!!
        )
        assertTrue(tapOutside.getJSONObject("result").getBoolean("isError"))

        // 5. POSITIVE: stroke di dalam region diterima & balasan opsional ikut tersimpan
        val validDraw = org.json.JSONObject(
            engine.handleJsonRpc(
                """{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"draw_strokes","arguments":{"reply":"Siap, mulai sketsa kucing di tengah!","strokes":[{"points":[[15,15],[35,35]],"region":"tengah","target_value":0.8,"direction_deg":45,"reason":"Dalam region tengah"}]}}}"""
            )!!
        )
        assertTrue(!validDraw.getJSONObject("result").getBoolean("isError"))
        assertEquals(listOf(1, 1), submitted)

        // 6. get_chat_messages & send_chat_reply (positif & negatif)
        val chatRead = org.json.JSONObject(
            engine.handleJsonRpc("""{"jsonrpc":"2.0","id":6,"method":"tools/call","params":{"name":"get_chat_messages","arguments":{}}}""")!!
        )
        assertTrue(!chatRead.getJSONObject("result").getBoolean("isError"))
        val readJson = org.json.JSONObject(chatRead.getJSONObject("result").getJSONArray("content").getJSONObject(0).getString("text"))
        assertEquals(2, readJson.getInt("count"))

        val replyBlank = org.json.JSONObject(
            engine.handleJsonRpc("""{"jsonrpc":"2.0","id":7,"method":"tools/call","params":{"name":"send_chat_reply","arguments":{"message":"   "}}}""")!!
        )
        assertTrue(replyBlank.getJSONObject("result").getBoolean("isError"))

        val replyOk = org.json.JSONObject(
            engine.handleJsonRpc("""{"jsonrpc":"2.0","id":8,"method":"tools/call","params":{"name":"send_chat_reply","arguments":{"agent_name":"Muse","message":"Telah selesai menggambar garis awal!"}}}""")!!
        )
        assertTrue(!replyOk.getJSONObject("result").getBoolean("isError"))
        assertEquals("Muse", chatStore.last().author)

        // 7. Matikan region dari pill -> stroke tepi (x=2..15) kembali diizinkan
        com.example.execution.ExecutionBus.updateDrawRegionPreset(com.example.domain.DrawRegionPreset.FULL)
        val afterDisableDraw = org.json.JSONObject(
            engine.handleJsonRpc(
                """{"jsonrpc":"2.0","id":9,"method":"tools/call","params":{"name":"draw_strokes","arguments":{"strokes":[{"points":[[2,20],[15,20]],"region":"tepi","target_value":0.8,"direction_deg":0,"reason":"Region sudah dimatikan"}]}}}"""
            )!!
        )
        assertTrue(!afterDisableDraw.getJSONObject("result").getBoolean("isError"))
        assertEquals(listOf(1, 1, 1), submitted)
    }

    @Test
    fun `chat queue persistent broadcast any agent reads and replies`() = runBlocking {
        // Regresi: Kazaya kirim "hi" dari pill, pesan hilang (antrean hanya di memori)
        // dan tidak jelas agent mana yang bisa menerimanya.
        val store = mutableListOf<com.example.mcp.McpChatMessage>()
        var nextId = 1
        fun userMsg(text: String) = com.example.mcp.McpChatMessage(
            id = nextId++, sender = com.example.mcp.ChatSender.USER, author = "Kamu", text = text
        )
        store.add(userMsg("hi"))
        val host = object : com.example.mcp.McpHostBridge {
            override fun getCalibration() = com.example.domain.CalibrationMap()
            override fun getExecutionStatus() = com.example.domain.ExecutionStatus()
            override fun getActivePlan(): com.example.domain.ExecutionPlan? = null
            override fun isAccessibilityConnected() = true
            override suspend fun captureScreenPng(cropCanvas: Boolean) =
                Result.failure<com.example.mcp.CapturedFrame>(IllegalStateException("n/a"))
            override suspend fun tapNormalizedPoint(point: NormalizedPoint, toolName: String) =
                Result.success("Tapped $toolName")
            override fun submitValidatedStrokes(strokes: List<ValidatedStroke>, replacePlan: Boolean, sourceLabel: String) =
                Result.success("OK")
            override fun pauseOrResume() = "ok"
            override fun stopDrawing() = "ok"
            override fun getChatMessages(sinceId: Int, limit: Int) =
                store.filter { it.id > sinceId }.takeLast(limit)
            override fun addAgentChatReply(agentName: String, message: String): com.example.mcp.McpChatMessage {
                val msg = com.example.mcp.McpChatMessage(
                    id = nextId++, sender = com.example.mcp.ChatSender.AGENT,
                    author = agentName, text = message, readByAgent = true
                )
                store.add(msg); return msg
            }
            override fun markUserMessagesReadByAgent(upToId: Int, agentName: String) {
                for (i in store.indices) {
                    if (store[i].sender == com.example.mcp.ChatSender.USER && store[i].id <= upToId && agentName !in store[i].readByAgents) {
                        store[i] = store[i].copy(readByAgent = true, readByAgents = store[i].readByAgents + agentName)
                    }
                }
            }
        }
        val engine = com.example.mcp.McpBridgeEngine(host)
        suspend fun call(id: Int, name: String, argsJson: String): org.json.JSONObject {
            val resp = org.json.JSONObject(
                engine.handleJsonRpc(
                    "{\"jsonrpc\":\"2.0\",\"id\":$id,\"method\":\"tools/call\",\"params\":{\"name\":\"$name\",\"arguments\":$argsJson}}"
                )!!
            )
            val result = resp.getJSONObject("result")
            assertTrue("$name tidak boleh error: $result", !result.getBoolean("isError"))
            return org.json.JSONObject(result.getJSONArray("content").getJSONObject(0).getString("text"))
        }

        // Agent pertama membaca "hi"
        val first = call(1, "get_chat_messages", "{\"agent_name\":\"Goku\"}")
        assertEquals("hi", first.getString("latestUserMessage"))
        assertEquals(1, first.getInt("unreadUserCount"))

        // Broadcast: agent KEDUA tetap menerima pesan yang sama, belum dibaca olehnya
        val second = call(2, "get_chat_messages", "{\"agent_name\":\"Chun-Li\"}")
        assertEquals("hi", second.getString("latestUserMessage"))
        assertEquals("pesan tidak boleh hilang untuk agent lain", 1, second.getInt("unreadUserCount"))
        val readers = second.getJSONArray("messages").getJSONObject(0).getJSONArray("readByAgents")
        assertEquals(2, readers.length())

        // Balasan lewat alias reply_chat_message tampil di antrean pill
        val reply = call(3, "reply_chat_message", "{\"agent_name\":\"Goku\",\"message\":\"hi juga, Kazaya\"}")
        assertTrue(reply.getBoolean("delivered"))
        assertEquals("hi juga, Kazaya", store.last().text)

        // Long-poll: menunggu pesan berikutnya yang datang belakangan
        val waiter = async {
            call(4, "get_chat_messages", "{\"agent_name\":\"Goku\",\"since_id\":${store.last().id},\"wait_ms\":5000}")
        }
        delay(300)
        store.add(userMsg("gambar kucing"))
        val waited = waiter.await()
        assertEquals("gambar kucing", waited.getString("latestUserMessage"))

        // Persistensi: encode -> decode mempertahankan pesan + pembaca (survive restart)
        val restored = com.example.mcp.ChatMessageStore.decode(
            com.example.mcp.ChatMessageStore.encode(store)
        )
        assertEquals(store.map { it.id }, restored.map { it.id })
        assertEquals("hi", restored.first().text)
        assertTrue(restored.first().readByAgents.containsAll(listOf("Goku", "Chun-Li")))
        // File store round-trip
        val tmp = java.io.File.createTempFile("chat-queue", ".json")
        try {
            com.example.mcp.ChatMessageStore.save(tmp, store)
            assertEquals(store.size, com.example.mcp.ChatMessageStore.load(tmp).size)
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun `FloatingBrushOverlay renders compact chat pill and region controls cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager
        val sentMessages = mutableListOf<String>()
        val selectedPresets = mutableListOf<com.example.domain.DrawRegionPreset>()
        var chatOpenedCount = 0
        var funnelClicks = 0

        val overlay = com.example.execution.FloatingBrushOverlay(
            context = context,
            windowManager = wm,
            useAccessibilityOverlay = true,
            onDrawClick = {},
            onScanClick = {},
            onConfirmClick = {},
            onToggleMcpClick = {},
            onStartFunnelClick = { funnelClicks++ },
            onStopClick = {},
            onCloseClick = {},
            onSendChatClick = { sentMessages.add(it) },
            onChatOpened = { chatOpenedCount++ },
            onRegionPresetClick = { selectedPresets.add(it) },
            onPickRegionBoxClick = {}
        )

        val shown = overlay.show()
        assertTrue(shown.isSuccess)
        assertTrue(overlay.isShowing)
        assertTrue(!overlay.isChatOpen)

        overlay.updateMcpRunning(running = true, funnelIsActive = false)
        overlay.updateMcpRunning(running = true, funnelIsActive = true)
        overlay.updateRegionState("Bebas", enabled = true)
        overlay.updateChatMessages(
            listOf(
                com.example.mcp.McpChatMessage(1, com.example.mcp.ChatSender.USER, "Kamu", "gambar pohon"),
                com.example.mcp.McpChatMessage(2, com.example.mcp.ChatSender.AGENT, "Muse", "Oke siap!")
            ),
            unreadCount = 1
        )
        // Membuka pill tidak boleh langsung membuka panel chat besar
        overlay.setExpanded(true)
        assertTrue(!overlay.isChatOpen)

        // Chat hanya muncul saat diketuk / dibuka eksplisit
        overlay.setChatOpen(true)
        assertTrue(overlay.isChatOpen)
        assertTrue(chatOpenedCount >= 1)

        overlay.setChatOpen(false)
        assertTrue(!overlay.isChatOpen)

        overlay.showTransientMessage("Region aktif: Bebas")
        overlay.hide()
        assertTrue(!overlay.isShowing)
    }

    @Test
    fun `agent reply auto-opens chat pill and renders without reopening app`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager
        var chatOpenedCount = 0
        val overlay = com.example.execution.FloatingBrushOverlay(
            context = context,
            windowManager = wm,
            useAccessibilityOverlay = true,
            onDrawClick = {},
            onScanClick = {},
            onConfirmClick = {},
            onToggleMcpClick = {},
            onStopClick = {},
            onCloseClick = {},
            onSendChatClick = {},
            onChatOpened = { chatOpenedCount++ },
            onRegionPresetClick = {},
            onPickRegionBoxClick = {}
        )
        assertTrue(overlay.show().isSuccess)
        // Sinkron pertama: pesan user saja, chat tertutup.
        overlay.updateChatMessages(
            listOf(com.example.mcp.McpChatMessage(1, com.example.mcp.ChatSender.USER, "Kamu", "hi")),
            unreadCount = 0
        )
        assertTrue(!overlay.isChatOpen)
        // Balasan agent baru (reply_chat_message id 2) saat drawer tertutup:
        // harus langsung membuka chat dan tampil, bukan cuma badge.
        overlay.updateChatMessages(
            listOf(
                com.example.mcp.McpChatMessage(1, com.example.mcp.ChatSender.USER, "Kamu", "hi"),
                com.example.mcp.McpChatMessage(2, com.example.mcp.ChatSender.AGENT, "Goku", "Hi Kazaya, masuk.")
            ),
            unreadCount = 1
        )
        assertTrue("balasan agent baru harus auto-buka chat pill", overlay.isChatOpen)
        assertTrue(chatOpenedCount >= 1)
        overlay.hide()
    }

    @Test
    fun `Floating Brush auto-starts MCP server and applies freeform custom region`() {
        val originalCal = com.example.execution.ExecutionBus.activeCalibration.value
        try {
            com.example.execution.ExecutionBus.syncCalibration(
                CalibrationMap(
                    canvas = NormalizedRect(0.1f, 0.1f, 0.9f, 0.9f),
                    confirmedByUser = true
                )
            )
            val customRel = NormalizedRect(0.2f, 0.3f, 0.7f, 0.8f)
            val updated = com.example.execution.ExecutionBus.setCustomDrawRegion(customRel)
            assertTrue(updated.drawRegionEnabled)
            assertEquals("10..35,15..40", updated.regionSummaryLabel())
            val bounds = updated.activeGridBounds()!!
            assertEquals(10f, bounds.minX, 0.05f)
            assertEquals(35f, bounds.maxX, 0.05f)
            assertEquals(15f, bounds.minY, 0.05f)
            assertEquals(40f, bounds.maxY, 0.05f)

            com.example.execution.ExecutionBus.stopMcpServer()
            assertTrue(!com.example.execution.ExecutionBus.mcpState.value.isRunning)

            com.example.execution.ExecutionBus.setFloatingBrushVisible(true)
            assertTrue(
                "MCP Server harus otomatis menyala saat Floating Brush aktif",
                com.example.execution.ExecutionBus.mcpState.value.isRunning
            )
        } finally {
            com.example.execution.ExecutionBus.setFloatingBrushVisible(false)
            com.example.execution.ExecutionBus.stopMcpServer()
            com.example.execution.ExecutionBus.syncCalibration(originalCal)
        }
    }

    @Test
    fun `template guide value flow map mudah dibaca agent dan simulate memakai target template`() = runTest {
        // Gambar acuan sintetis: separuh kiri hitam pekat, separuh kanan putih.
        val w = 200; val h = 200
        val argb = IntArray(w * h) { i ->
            val x = i % w
            if (x < w / 2) 0xFF101010.toInt() else 0xFFFFFFFF.toInt()
        }
        val field = com.example.composition.HighResField.fromArgb(argb, w, h)
        val guide = com.example.composition.TemplateGuide.fromField(field, "Acuan tes")

        // Value map: kiri gelap (digit tinggi), kanan terang (digit rendah).
        val valueRows = guide.valueMapAscii()
        assertEquals(560, valueRows.size)
        assertTrue(valueRows.all { it.length == 560 })
        val midRow = valueRows[280]
        assertTrue("kiri harus gelap: $midRow", midRow[40] >= '7')
        assertTrue("kanan harus terang: $midRow", midRow[520] <= '1')
        assertEquals(100, guide.valueMapAsciiCoarse100().size)
        assertEquals(50, guide.valueMapAsciiCoarse50().size)
        assertEquals(25, guide.valueMapAsciiCoarse25().size)
        // Flow map: kanan terang = '.' jangan diarsir.
        val flowRows = guide.flowMapAscii()
        assertEquals('.', flowRows[280][520])
        // Regions: ada dark di kiri dan keepWhite di kanan.
        val regs = guide.regions()
        assertTrue(regs.any { it.optString("kind") == "dark" && it.getJSONObject("gridBox").getInt("minX") == 0 })
        assertTrue(regs.any { it.optString("kind") == "keepWhite" && it.getJSONObject("gridBox").getInt("maxX") == 50 })

        // Persistensi round-trip (selamat dari crash/update).
        val restored = com.example.composition.TemplateGuide.fromPersistJson(guide.toPersistJson())
        assertNotNull(restored)
        assertEquals(guide.valueMapAscii(), restored!!.valueMapAscii())
        val tmp = File.createTempFile("template_guide", ".json")
        com.example.composition.TemplateGuide.save(tmp, guide)
        assertEquals("Acuan tes", com.example.composition.TemplateGuide.load(tmp)?.name)
        tmp.delete()

        // Render PNG bukti value+flow.
        val outDir = File("build/reports").apply { mkdirs() }
        val pixels = guide.renderProofArgb(800, 400)
        val bmp = Bitmap.createBitmap(pixels, 800, 400, Bitmap.Config.ARGB_8888)
        val proof = File(outDir, "template_guide_value_flow.png")
        FileOutputStream(proof).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue(proof.exists() && proof.length() > 3_000)

        // MCP: get_template_guide terstruktur + simulate memakai target template.
        val host = object : com.example.mcp.McpHostBridge {
            override fun getCalibration() = CalibrationMap(
                canvas = NormalizedRect(0f, 0f, 1f, 1f), confirmedByUser = true
            )
            override fun getExecutionStatus() = com.example.domain.ExecutionStatus()
            override fun getActivePlan(): com.example.domain.ExecutionPlan? = null
            override fun isAccessibilityConnected() = true
            override suspend fun captureScreenPng(cropCanvas: Boolean) =
                Result.failure<com.example.mcp.CapturedFrame>(IllegalStateException("n/a"))
            override suspend fun tapNormalizedPoint(point: NormalizedPoint, toolName: String) = Result.success("ok")
            override fun submitValidatedStrokes(strokes: List<ValidatedStroke>, replacePlan: Boolean, sourceLabel: String) =
                Result.success("ok")
            override fun pauseOrResume() = "ok"
            override fun stopDrawing() = "ok"
            override fun getTemplateGuide() = guide
        }
        val engine = com.example.mcp.McpBridgeEngine(host)
        fun call(name: String, args: String) =
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"$name\",\"arguments\":$args}}"

        val guideResp = engine.handleJsonRpc(call("get_template_guide", "{}"))!!
        assertTrue(guideResp.contains("valueMapAscii"))
        assertTrue(guideResp.contains("flowMapAscii"))
        assertTrue(guideResp.contains("keepWhiteRegions"))
        assertTrue(guideResp.contains("howToDraw"))
        assertTrue(guideResp.contains("exampleStroke"))

        // Stroke di separuh gelap: error template harus turun (accepted).
        val darkStroke = """{"strokes":[{"region":"kiri-gelap","targetValue":0.9,"directionDeg":90,"reason":"sel value tinggi","points":[[8,10],[8,25],[8,40]]}]}"""
        val simDark = engine.handleJsonRpc(call("simulate_strokes", darkStroke))!!
        assertTrue("simDark=$simDark", simDark.contains("template_guide"))
        assertTrue("simDark=$simDark", simDark.contains("accepted") && simDark.contains(": true"))

        // NEGATIVE: stroke di separuh putih menaikkan error template (ditolak simulasi).
        val whiteStroke = """{"strokes":[{"region":"kanan-putih","targetValue":0.9,"directionDeg":90,"reason":"sengaja salah","points":[[42,10],[42,25],[42,40]]}]}"""
        val simWhite = engine.handleJsonRpc(call("simulate_strokes", whiteStroke))!!
        assertTrue("simWhite=$simWhite", simWhite.contains("accepted") && simWhite.contains(": false"))

        // tools/list memuat get_template_guide dengan contoh format di deskripsi.
        val list = engine.handleJsonRpc(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{}}"
        )!!
        assertTrue(list.contains("get_template_guide"))
        assertTrue(list.contains("valueMapAscii"))
    }

    @Test
    fun `hatch_region arsir rata di dalam poligon sudut jarak dihormati area putih template ditolak`() = runTest {
        // Generator murni: poligon segitiga, arsir 45 derajat spacing 1.
        val triangle = listOf(
            com.example.domain.GridPoint(10f, 10f),
            com.example.domain.GridPoint(40f, 10f),
            com.example.domain.GridPoint(25f, 40f)
        )
        val hatch = com.example.composition.HatchRegion.generate(triangle, angleDeg = 45f, spacing = 1f)
        assertTrue("harus ada garis arsir", hatch.segments.size > 10)
        // Sudut dihormati: semua segmen searah 45 derajat (dx == dy).
        for (seg in hatch.segments) {
            val dx = seg[1].x - seg[0].x
            val dy = seg[1].y - seg[0].y
            assertEquals("segmen harus 45 derajat: $seg", dx, dy, 0.05f)
            // Tidak keluar poligon: titik tengah segmen di dalam segitiga
            // (ujung tepat di batas, jadi uji titik tengah + sedikit masuk).
            val mid = com.example.domain.GridPoint((seg[0].x + seg[1].x) / 2f, (seg[0].y + seg[1].y) / 2f)
            assertTrue(
                "titik tengah $mid keluar poligon",
                com.example.composition.HatchRegion.pointInPolygon(mid, triangle)
            )
            for (p in seg) {
                assertTrue(p.x in 9.9f..40.1f && p.y in 9.9f..40.1f)
            }
        }
        // Jarak rata: offset normal antar garis berurutan == spacing.
        val nx = -kotlin.math.sin(Math.toRadians(45.0)).toFloat()
        val ny = kotlin.math.cos(Math.toRadians(45.0)).toFloat()
        val offsets = hatch.segments.map { it[0].x * nx + it[0].y * ny }.sorted()
        for (i in 1 until offsets.size) {
            assertEquals("jarak antar garis harus rata 1.0", 1f, offsets[i] - offsets[i - 1], 0.05f)
        }
        // Batas jumlah garis: spacing sangat rapat dipotong di MAX_LINES.
        val dense = com.example.composition.HatchRegion.generate(
            listOf(
                com.example.domain.GridPoint(0f, 0f),
                com.example.domain.GridPoint(50f, 0f),
                com.example.domain.GridPoint(50f, 50f),
                com.example.domain.GridPoint(0f, 50f)
            ),
            angleDeg = 90f, spacing = 0.35f
        )
        assertTrue(dense.segments.size <= com.example.composition.HatchRegion.MAX_LINES)

        // MCP end-to-end dengan template separuh kiri hitam / kanan putih.
        val w = 200; val h = 200
        val argb = IntArray(w * h) { i -> if (i % w < w / 2) 0xFF101010.toInt() else 0xFFFFFFFF.toInt() }
        val guide = com.example.composition.TemplateGuide.fromField(
            com.example.composition.HighResField.fromArgb(argb, w, h), "Acuan hatch"
        )
        var submitted: List<ValidatedStroke> = emptyList()
        val host = object : com.example.mcp.McpHostBridge {
            override fun getCalibration() = CalibrationMap(
                canvas = NormalizedRect(0f, 0f, 1f, 1f), confirmedByUser = true
            )
            override fun getExecutionStatus() = com.example.domain.ExecutionStatus()
            override fun getActivePlan(): com.example.domain.ExecutionPlan? = null
            override fun isAccessibilityConnected() = true
            override suspend fun captureScreenPng(cropCanvas: Boolean) =
                Result.failure<com.example.mcp.CapturedFrame>(IllegalStateException("n/a"))
            override suspend fun tapNormalizedPoint(point: NormalizedPoint, toolName: String) = Result.success("ok")
            override fun submitValidatedStrokes(strokes: List<ValidatedStroke>, replacePlan: Boolean, sourceLabel: String): Result<String> {
                submitted = strokes
                return Result.success("ok")
            }
            override fun pauseOrResume() = "ok"
            override fun stopDrawing() = "ok"
            override fun getTemplateGuide() = guide
        }
        val engine = com.example.mcp.McpBridgeEngine(host)
        fun call(name: String, args: String) =
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"$name\",\"arguments\":$args}}"

        // Arsir area gelap kiri: diterima, garis benar-benar disubmit.
        val darkArgs = """{"polygon":[[4,8],[20,8],[20,42],[4,42]],"angle_deg":45,"spacing":1.2,"region":"rambut","targetValue":0.9,"reason":"massa gelap template"}"""
        val darkResp = engine.handleJsonRpc(call("hatch_region", darkArgs))!!
        assertTrue("darkResp=$darkResp", darkResp.contains("generatedLines"))
        assertTrue("darkResp=$darkResp", submitted.isNotEmpty())
        assertTrue(submitted.all { s -> s.points.all { it.x <= 20.1f } })

        // NEGATIVE: arsir area putih kanan menaikkan error template -> ditolak, tidak disubmit ulang.
        val submittedBefore = submitted
        val whiteArgs = """{"polygon":[[32,8],[46,8],[46,42],[32,42]],"angle_deg":45,"spacing":1.2,"region":"wajah","targetValue":0.9,"reason":"sengaja area putih"}"""
        val whiteResp = engine.handleJsonRpc(call("hatch_region", whiteArgs))!!
        assertTrue("whiteResp=$whiteResp", whiteResp.contains("DITOLAK"))
        assertTrue("whiteResp=$whiteResp", whiteResp.contains("keepWhite"))
        assertTrue(submitted === submittedBefore)

        // dry_run: menghitung tanpa menggambar.
        val dryResp = engine.handleJsonRpc(
            call("hatch_region", darkArgs.dropLast(1) + ""","dry_run":true}""")
        )!!
        assertTrue("dryResp=$dryResp", dryResp.contains("dryRun"))
        assertTrue(submitted === submittedBefore)

        // tools/list memuat hatch_region + contoh pemakaian.
        val list = engine.handleJsonRpc(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{}}"
        )!!
        assertTrue(list.contains("hatch_region"))
        assertTrue(list.contains("ARSIR MATEMATIS"))
    }

    @Test
    fun `trace_template bertingkat set_brush undo dan laporan penolakan per stroke`() = runTest {
        // Template sintetis: kiri hitam pekat, tengah abu, kanan putih.
        val w = 300; val h = 200
        val argb = IntArray(w * h) { i ->
            when {
                i % w < w / 3 -> 0xFF101010.toInt()
                i % w < 2 * w / 3 -> 0xFF909090.toInt()
                else -> 0xFFFFFFFF.toInt()
            }
        }
        val guide = com.example.composition.TemplateGuide.fromField(
            com.example.composition.HighResField.fromArgb(argb, w, h), "Acuan trace"
        )

        // Generator murni: gelap lebih rapat dari terang, keepWhite kosong.
        val trace = com.example.composition.TemplateTrace.generate(guide, maxStrokes = 600)
        assertTrue("trace harus menghasilkan stroke", trace.commands.isNotEmpty())
        assertTrue("sel putih harus dikosongkan", trace.keepWhiteCells > 0)
        assertTrue(
            "tidak ada stroke di sepertiga kanan putih: " +
                trace.commands.flatMap { it.points }.maxOf { it.x },
            trace.commands.all { cmd -> cmd.points.all { it.x <= 34f } }
        )
        val darkBand = trace.bands.firstOrNull { it.label.startsWith("gelap") }
        val lightBand = trace.bands.firstOrNull { it.label.contains("terang") || it.label == "sedang" }
        assertNotNull("band gelap harus ada: ${trace.bands}", darkBand)
        if (lightBand != null) {
            assertTrue(
                "spacing gelap (${darkBand!!.spacing}) harus lebih rapat dari terang (${lightBand.spacing})",
                darkBand.spacing < lightBand.spacing
            )
        }

        var submitted: List<ValidatedStroke> = emptyList()
        val taps = mutableListOf<Pair<NormalizedPoint, String>>()
        var calibration = CalibrationMap(
            canvas = NormalizedRect(0f, 0f, 1f, 1f), confirmedByUser = true,
            sizeSlider = NormalizedRect(0.1f, 0.9f, 0.4f, 0.93f),
            opacitySlider = NormalizedRect(0.5f, 0.9f, 0.8f, 0.93f),
            undoButton = NormalizedPoint(0.92f, 0.08f)
        )
        val host = object : com.example.mcp.McpHostBridge {
            override fun getCalibration() = calibration
            override fun getExecutionStatus() = com.example.domain.ExecutionStatus()
            override fun getActivePlan(): com.example.domain.ExecutionPlan? = null
            override fun isAccessibilityConnected() = true
            override suspend fun captureScreenPng(cropCanvas: Boolean) =
                Result.failure<com.example.mcp.CapturedFrame>(IllegalStateException("n/a"))
            override suspend fun tapNormalizedPoint(point: NormalizedPoint, toolName: String): Result<String> {
                taps += point to toolName
                return Result.success("ok")
            }
            override fun submitValidatedStrokes(strokes: List<ValidatedStroke>, replacePlan: Boolean, sourceLabel: String): Result<String> {
                submitted = strokes
                return Result.success("ok")
            }
            override fun pauseOrResume() = "ok"
            override fun stopDrawing() = "ok"
            override fun getTemplateGuide() = guide
        }
        val engine = com.example.mcp.McpBridgeEngine(host)
        fun call(name: String, args: String) =
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"$name\",\"arguments\":$args}}"

        // dry_run default: menghitung, TIDAK menggambar, error template turun.
        val dryResp = engine.handleJsonRpc(call("trace_template", "{}"))!!
        assertTrue("dryResp=$dryResp", dryResp.contains("dryRun"))
        assertTrue("dryResp=$dryResp", dryResp.contains("generatedStrokes"))
        assertTrue("dryResp=$dryResp", dryResp.contains("bands"))
        assertTrue("dry_run tidak boleh submit", submitted.isEmpty())

        // dry_run=false: benar-benar submit arsiran bertingkat.
        val drawResp = engine.handleJsonRpc(call("trace_template", "{\"dry_run\":false}"))!!
        assertTrue("drawResp=$drawResp", submitted.isNotEmpty())
        assertTrue("drawResp=$drawResp", drawResp.contains("rejectedStrokes"))

        // set_brush: size 0.1 -> x di 10% track; opacity 0.85 -> 85% track.
        val brushResp = engine.handleJsonRpc(call("set_brush", "{\"size\":0.1,\"opacity\":0.85}"))!!
        assertTrue("brushResp=$brushResp", brushResp.contains("applied"))
        val sizeTap = taps.firstOrNull { it.second == "size_slider" }?.first
        val opacityTap = taps.firstOrNull { it.second == "opacity_slider" }?.first
        assertTrue("sizeTap null, taps=$taps resp=$brushResp", sizeTap != null)
        assertTrue("opacityTap null, taps=$taps", opacityTap != null)
        assertEquals(0.13f, sizeTap!!.x, 0.01f)
        assertEquals(0.755f, opacityTap!!.x, 0.01f)

        // undo: 3 ketuk ke marker undo.
        taps.clear()
        val undoResp = engine.handleJsonRpc(call("undo", "{\"count\":3}"))!!
        assertTrue("undoResp=$undoResp", undoResp.contains("\\\"undone\\\":3"))
        assertEquals("taps=$taps undoResp=$undoResp", 3, taps.count { it.second == "undo" })

        // NEGATIVE marker null: jujur menolak, tidak menebak koordinat, tidak mengetuk.
        calibration = CalibrationMap(canvas = NormalizedRect(0f, 0f, 1f, 1f), confirmedByUser = true)
        taps.clear()
        val noBrush = engine.handleJsonRpc(call("set_brush", "{\"size\":0.1,\"opacity\":0.5}"))!!
        assertTrue("noBrush=$noBrush", noBrush.contains("notApplied"))
        assertTrue("noBrush=$noBrush", noBrush.contains("belum terkalibrasi"))
        assertTrue("tidak boleh mengetuk tanpa marker", taps.isEmpty())
        val noUndo = engine.handleJsonRpc(call("undo", "{}"))!!
        assertTrue("noUndo=$noUndo", noUndo.contains("belum terkalibrasi"))
        assertTrue(taps.isEmpty())

        // Laporan penolakan per stroke: batch 50, 14 rusak -> 36 diterima,
        // 14 entri rejectedStrokes ber-index dan beralasan (kasus Claude).
        calibration = CalibrationMap(canvas = NormalizedRect(0f, 0f, 1f, 1f), confirmedByUser = true)
        val strokesJson = (0 until 50).joinToString(",") { i ->
            if (i < 36) {
                "{\"region\":\"rambut\",\"targetValue\":0.9,\"directionDeg\":90,\"reason\":\"stroke valid\",\"points\":[[${5 + i % 10},10],[${5 + i % 10},30]]}"
            } else {
                // targetValue di luar 0..1 -> gugur validator.
                "{\"region\":\"rusak\",\"targetValue\":2.5,\"directionDeg\":90,\"reason\":\"sengaja rusak\",\"points\":[[10,10],[10,30]]}"
            }
        }
        val batchResp = engine.handleJsonRpc(call("draw_strokes", "{\"strokes\":[$strokesJson]}"))!!
        assertTrue("batchResp=$batchResp", batchResp.contains("\\\"submitted\\\":50"))
        assertTrue("batchResp=$batchResp", batchResp.contains("\\\"accepted\\\":36"))
        assertTrue("batchResp=$batchResp", batchResp.contains("\\\"rejectedCount\\\":14"))
        assertTrue("batchResp=$batchResp", batchResp.contains("rejectedStrokes"))
        assertTrue("batchResp=$batchResp", batchResp.contains("\\\"index\\\":49"))
        assertTrue("batchResp=$batchResp", batchResp.contains("validator"))
        assertEquals("batchResp=$batchResp", 36, submitted.size)

        // tools/list memuat tool baru + petunjuk dry_run/set_brush.
        val list = engine.handleJsonRpc(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{}}"
        )!!
        assertTrue("list=$list", list.contains("trace_template"))
        assertTrue(list.contains("set_brush"))
        assertTrue(list.contains("rejectedStrokes"))
    }

    @Test
    fun `fase1 smoothing false stroke pendek koordinat desimal dan status tunggu`() = runTest {
        var submitted: List<ValidatedStroke> = emptyList()
        var running = true
        val host = object : com.example.mcp.McpHostBridge {
            override fun getCalibration() = CalibrationMap(
                canvas = NormalizedRect(0f, 0f, 0.8f, 1f), confirmedByUser = true
            )
            override fun getExecutionStatus() = com.example.domain.ExecutionStatus(
                isRunning = running, completedStrokes = if (running) 1 else 3, totalStrokes = 3,
                statusMessage = if (running) "Menggambar" else "Selesai"
            )
            override fun getActivePlan(): com.example.domain.ExecutionPlan? = null
            override fun isAccessibilityConnected() = true
            override suspend fun captureScreenPng(cropCanvas: Boolean) =
                Result.failure<com.example.mcp.CapturedFrame>(IllegalStateException("n/a"))
            override suspend fun tapNormalizedPoint(point: NormalizedPoint, toolName: String) = Result.success("ok")
            override fun submitValidatedStrokes(strokes: List<ValidatedStroke>, replacePlan: Boolean, sourceLabel: String): Result<String> {
                submitted = strokes; running = false
                return Result.success("ok")
            }
            override fun pauseOrResume() = "ok"
            override fun stopDrawing() = "ok"
        }
        val engine = com.example.mcp.McpBridgeEngine(host)
        fun call(name: String, args: String) =
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"$name\",\"arguments\":$args}}"

        // Zigzag tajam + stroke pendek dengan smoothing:false dan koordinat
        // desimal 0..1: titik harus dipertahankan apa adanya (x*50).
        val zigzag = "{\"coordinate_space\":\"normalized\",\"smoothing\":false,\"strokes\":[" +
            "{\"region\":\"zigzag\",\"targetValue\":0.9,\"directionDeg\":45,\"reason\":\"sudut tajam disengaja\",\"points\":[[0.2,0.2],[0.3,0.4],[0.4,0.2],[0.5,0.4],[0.6,0.2]]}," +
            "{\"region\":\"detail-mata\",\"targetValue\":0.9,\"directionDeg\":0,\"reason\":\"garis pendek detail\",\"points\":[[0.5,0.5],[0.508,0.5]]}]}"
        val resp = engine.handleJsonRpc(call("draw_strokes", zigzag))!!
        assertTrue("resp=$resp", resp.contains("\\\"accepted\\\":2"))
        assertEquals(5, submitted[0].points.size)
        assertEquals(10f, submitted[0].points[0].x, 0.01f)
        assertEquals(15f, submitted[0].points[1].x, 0.01f)
        assertEquals(20f, submitted[0].points[1].y, 0.01f)
        assertEquals("stroke pendek dipertahankan", 2, submitted[1].points.size)

        // grid1000 halus tetap didukung, grid50 lama tidak rusak.
        val fine = engine.handleJsonRpc(call("draw_strokes",
            "{\"coordinate_space\":\"grid1000\",\"strokes\":[{\"region\":\"halus\",\"targetValue\":0.8,\"directionDeg\":90,\"reason\":\"grid halus\",\"points\":[[500,100],[500,900]]}]}"))!!
        assertTrue("fine=$fine", fine.contains("\\\"accepted\\\":1"))
        assertEquals(25f, submitted[0].points[0].x, 0.6f)

        // get_execution_status mode tunggu: sudah idle -> finishedWithinWait.
        val status = engine.handleJsonRpc(call("get_execution_status", "{\"wait_ms\":5000}"))!!
        assertTrue("status=$status", status.contains("finishedWithinWait"))
        assertTrue("status=$status", status.contains("idle"))

        // NEGATIVE ruang koordinat tidak dikenal ditolak jelas.
        val bad = engine.handleJsonRpc(call("draw_strokes",
            "{\"coordinate_space\":\"pixel-acak\",\"strokes\":[{\"region\":\"x\",\"targetValue\":0.8,\"directionDeg\":90,\"reason\":\"salah ruang\",\"points\":[[1,1],[2,2]]}]}"))!!
        assertTrue("bad=$bad", bad.contains("coordinate_space"))
    }

    @Test
    fun `fase2 list_controls press set_color palet hue profil dan not_calibrated`() = runTest {
        // Screenshot sintetis 200x200: kiri cokelat #8B5A2B, kanan biru.
        val bmp = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        for (y in 0 until 200) for (x in 0 until 200) {
            bmp.setPixel(x, y, if (x < 100) android.graphics.Color.rgb(0x8B, 0x5A, 0x2B)
            else android.graphics.Color.rgb(0x22, 0x44, 0xCC))
        }
        val png = java.io.ByteArrayOutputStream().also {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()

        var calibration = CalibrationMap(
            canvas = NormalizedRect(0f, 0f, 1f, 0.8f), confirmedByUser = true,
            pencil = NormalizedPoint(0.1f, 0.9f),
            colorPanel = NormalizedPoint(0.2f, 0.9f),
            colorPalette = NormalizedRect(0f, 0f, 1f, 1f), paletteCols = 2, paletteRows = 1,
            colorIndicator = NormalizedPoint(0.25f, 0.5f)
        )
        val profileCal = calibration.copy(
            pencil = NormalizedPoint(0.33f, 0.9f),
            profilePackage = "com.roblox.client", profileOrientation = "landscape"
        )
        val taps = mutableListOf<Pair<NormalizedPoint, String>>()
        val host = object : com.example.mcp.McpHostBridge {
            override fun getCalibration() = calibration
            override fun getExecutionStatus() = com.example.domain.ExecutionStatus()
            override fun getActivePlan(): com.example.domain.ExecutionPlan? = null
            override fun isAccessibilityConnected() = true
            override suspend fun captureScreenPng(cropCanvas: Boolean) =
                Result.success(com.example.mcp.CapturedFrame(png, 200, 200, "full", 0f))
            override suspend fun tapNormalizedPoint(point: NormalizedPoint, toolName: String): Result<String> {
                taps += point to toolName
                return Result.success("ok")
            }
            override fun submitValidatedStrokes(strokes: List<ValidatedStroke>, replacePlan: Boolean, sourceLabel: String) =
                Result.success("ok")
            override fun pauseOrResume() = "ok"
            override fun stopDrawing() = "ok"
            override fun getForegroundPackage() = "com.roblox.client"
            override fun getOrientation() = "landscape"
            override fun getProfileCalibration(packageName: String, orientation: String) =
                if (packageName == "com.roblox.client" && orientation == "landscape") profileCal else null
        }
        val engine = com.example.mcp.McpBridgeEngine(host)
        fun call(name: String, args: String) =
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"$name\",\"arguments\":$args}}"

        // list_controls: profil per package+landscape dipakai, status jujur.
        val list = engine.handleJsonRpc(call("list_controls", "{}"))!!
        assertTrue("list=$list", list.contains("profile:com.roblox.client"))
        assertTrue("list=$list", list.contains("color_palette"))
        assertTrue("list=$list", list.contains("not_calibrated"))

        // press pencil memakai titik profil; submit diblokir keras; undo belum terkalibrasi.
        val press = engine.handleJsonRpc(call("press", "{\"name\":\"pencil\"}"))!!
        assertTrue("press=$press", press.contains("pressed"))
        assertEquals(0.33f, taps.last { it.second == "pencil" }.first.x, 0.01f)
        val blocked = engine.handleJsonRpc(call("press", "{\"name\":\"submit\"}"))!!
        assertTrue("blocked=$blocked", blocked.contains("blocked"))
        val notCal = engine.handleJsonRpc(call("press", "{\"name\":\"undo\"}"))!!
        assertTrue("notCal=$notCal", notCal.contains("not_calibrated"))

        // set_color palet: kotak cokelat terdekat diketuk, indikator terverifikasi.
        taps.clear()
        val color = engine.handleJsonRpc(call("set_color", "{\"hex\":\"#8B5A2B\"}"))!!
        assertTrue("color=$color", color.contains("verified"))
        assertTrue("color=$color", color.contains("palette"))
        val paletteTap = taps.firstOrNull { it.second == "color_palette" }?.first
        assertNotNull("taps=$taps", paletteTap)
        assertEquals(0.25f, paletteTap!!.x, 0.01f)

        // NEGATIVE hex tidak valid + belum terkalibrasi: jujur, tanpa tebakan.
        val badHex = engine.handleJsonRpc(call("set_color", "{\"hex\":\"cokelat\"}"))!!
        assertTrue("badHex=$badHex", badHex.contains("tidak valid"))
        calibration = CalibrationMap(canvas = NormalizedRect(0f, 0f, 1f, 1f), confirmedByUser = true)
        // Profil masih ada untuk package ini, jadi pakai host tanpa profil:
        val hostNoProfile = object : com.example.mcp.McpHostBridge by host {
            override fun getCalibration() = calibration
            override fun getProfileCalibration(packageName: String, orientation: String): CalibrationMap? = null
        }
        val noCal = com.example.mcp.McpBridgeEngine(hostNoProfile)
            .handleJsonRpc(call("set_color", "{\"hex\":\"#8B5A2B\"}"))!!
        assertTrue("noCal=$noCal", noCal.contains("not_calibrated"))

        // Matematika hue/SV murni.
        val math = com.example.composition.ColorPickerMath
        val rgb = math.parseHex("#8B5A2B")!!
        val (hue, sat, value) = math.toHsv(rgb)
        assertTrue("hue=$hue", hue in 20f..35f)
        val huePt = math.huePoint(NormalizedRect(0f, 0f, 1f, 0.1f), hue)
        assertEquals(hue / 360f, huePt.x, 0.01f)
        val svPt = math.svPoint(NormalizedRect(0f, 0f, 1f, 1f), sat, value)
        assertEquals(sat, svPt.x, 0.01f)
        assertEquals(1f - value, svPt.y, 0.01f)
        assertTrue(math.isCloseEnough(rgb, rgb))
        assertTrue(!math.isCloseEnough(rgb, com.example.composition.ColorPickerMath.Rgb(0, 0, 255)))

        val tools = engine.handleJsonRpc(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{}}"
        )!!
        assertTrue(tools.contains("list_controls"))
        assertTrue(tools.contains("set_color"))
        assertTrue(tools.contains("press"))
    }

    @Test
    fun `fase3 hatch cross curve erase_region dan undo batch`() = runTest {
        val square = listOf(
            com.example.domain.GridPoint(10f, 10f), com.example.domain.GridPoint(40f, 10f),
            com.example.domain.GridPoint(40f, 40f), com.example.domain.GridPoint(10f, 40f)
        )
        val cross = com.example.composition.HatchRegion.generateCross(square, 45f, 2f)
        val lines = com.example.composition.HatchRegion.generate(square, 45f, 2f)
        assertTrue("cross=${cross.segments.size} lines=${lines.segments.size}",
            cross.segments.size > lines.segments.size)
        val curve = com.example.composition.HatchRegion.generateCurved(square, 0f, 3f, amplitude = 1f)
        assertTrue(curve.segments.isNotEmpty())
        assertTrue("curve harus multi-titik melengkung",
            curve.segments.any { it.size > 2 })
        assertTrue("titik curve tetap dalam kotak",
            curve.segments.flatten().all { it.x in 9f..41f && it.y in 9f..41f })

        var calibration = CalibrationMap(
            canvas = NormalizedRect(0f, 0f, 1f, 1f), confirmedByUser = true,
            pencil = NormalizedPoint(0.1f, 0.9f),
            eraserButton = NormalizedPoint(0.2f, 0.9f),
            undoButton = NormalizedPoint(0.9f, 0.1f)
        )
        var submitted: List<ValidatedStroke> = emptyList()
        val taps = mutableListOf<String>()
        val host = object : com.example.mcp.McpHostBridge {
            override fun getCalibration() = calibration
            override fun getExecutionStatus() = com.example.domain.ExecutionStatus()
            override fun getActivePlan(): com.example.domain.ExecutionPlan? = null
            override fun isAccessibilityConnected() = true
            override suspend fun captureScreenPng(cropCanvas: Boolean) =
                Result.failure<com.example.mcp.CapturedFrame>(IllegalStateException("n/a"))
            override suspend fun tapNormalizedPoint(point: NormalizedPoint, toolName: String): Result<String> {
                taps += toolName
                return Result.success("ok")
            }
            override fun submitValidatedStrokes(strokes: List<ValidatedStroke>, replacePlan: Boolean, sourceLabel: String): Result<String> {
                submitted = strokes
                return Result.success("ok")
            }
            override fun pauseOrResume() = "ok"
            override fun stopDrawing() = "ok"
        }
        val engine = com.example.mcp.McpBridgeEngine(host)
        fun call(name: String, args: String) =
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"$name\",\"arguments\":$args}}"

        val crossResp = engine.handleJsonRpc(call("hatch_region",
            "{\"polygon\":[[10,10],[40,10],[40,40],[10,40]],\"angle_deg\":45,\"spacing\":2,\"mode\":\"cross\",\"region\":\"rambut\",\"targetValue\":0.9,\"reason\":\"gelap pekat cross\",\"dry_run\":true}"))!!
        assertTrue("crossResp=$crossResp", crossResp.contains("cross"))
        val curveResp = engine.handleJsonRpc(call("hatch_region",
            "{\"polygon\":[[10,10],[40,10],[40,40],[10,40]],\"angle_deg\":0,\"spacing\":3,\"mode\":\"curve\",\"region\":\"jubah\",\"targetValue\":0.8,\"reason\":\"flow jubah melengkung\",\"dry_run\":true}"))!!
        assertTrue("curveResp=$curveResp", curveResp.contains("curve"))
        val badMode = engine.handleJsonRpc(call("hatch_region",
            "{\"polygon\":[[10,10],[40,10],[40,40]],\"mode\":\"spiral\",\"region\":\"x\",\"reason\":\"mode salah\"}"))!!
        assertTrue("badMode=$badMode", badMode.contains("tidak dikenal"))

        // erase_region: penghapus dipilih, area diarsir-hapus, kembali ke pensil.
        val erase = engine.handleJsonRpc(call("erase_region",
            "{\"polygon\":[[10,10],[30,10],[30,30],[10,30]],\"spacing\":2,\"region\":\"coretan\",\"wait_until_done_ms\":1000}"))!!
        assertTrue("erase=$erase", erase.contains("erase_region"))
        assertTrue("taps=$taps", taps.contains("eraser"))
        assertTrue("submitted hapus tidak kosong", submitted.isNotEmpty())
        assertTrue("kembali ke pensil taps=$taps", taps.last() == "pencil")

        // NEGATIVE penghapus belum terkalibrasi: not_calibrated, tidak mengetuk.
        calibration = calibration.copy(eraserButton = null)
        taps.clear()
        val noEraser = engine.handleJsonRpc(call("erase_region",
            "{\"polygon\":[[10,10],[30,10],[30,30],[10,30]]}"))!!
        assertTrue("noEraser=$noEraser", noEraser.contains("not_calibrated"))
        assertTrue("tidak boleh mengetuk apa pun", taps.isEmpty())

        // undo batch count.
        val undo = engine.handleJsonRpc(call("undo", "{\"count\":5}"))!!
        assertTrue("undo=$undo", undo.contains("\\\"undone\\\":5"))
        assertEquals(5, taps.count { it == "undo" })
    }

    @Test
    fun `fase4 trace kontur tingkat deadline koleksi tema speed draw`() = runTest {
        val w = 200; val h = 200
        val argb = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            if (x in 50..150 && y in 50..150) 0xFF202020.toInt() else 0xFFFFFFFF.toInt()
        }
        val guide = com.example.composition.TemplateGuide.fromField(
            com.example.composition.HighResField.fromArgb(argb, w, h), "Monster"
        )
        // Kontur + tingkat 4..6 + estimasi + trim deadline.
        val trace = com.example.composition.TemplateTrace.generate(
            guide, maxStrokes = 900, levels = 6, includeContour = true, silhouetteFirst = true
        )
        assertTrue(trace.commands.isNotEmpty())
        assertTrue("kontur digambar pertama",
            trace.commands.first().region == "trace-kontur")
        assertTrue(com.example.composition.TemplateTrace.spacingForLevel(0.95f, 6) <
            com.example.composition.TemplateTrace.spacingForLevel(0.2f, 6))
        val trimmed = com.example.composition.TemplateTrace.trimToDeadline(trace.commands, 10f)
        assertTrue("trim deadline 10s: ${trimmed.size} vs ${trace.commands.size}",
            trimmed.size <= 32 && trimmed.isNotEmpty())
        assertTrue(com.example.composition.TemplateTrace.estimateSeconds(trimmed) <= 11f)

        // Pencocokan tema + timer murni.
        assertEquals(170, com.example.composition.ThemeMatch.parseTimerSeconds(listOf("Monster", "02:50")))
        val match = com.example.composition.ThemeMatch.bestMatch(
            "monster", listOf("Kucing", "Monster", "Rumah")
        )!!
        assertEquals("Monster", match.theme)
        assertTrue(match.exact)
        val near = com.example.composition.ThemeMatch.bestMatch(
            "Monsterr", listOf("Kucing", "Monster")
        )!!
        assertEquals("Monster", near.theme)
        assertTrue(!near.exact)
        assertEquals("Monster", com.example.composition.ThemeMatch.findThemeInTexts(
            listOf("Tema: Monster", "02:50"), listOf("Monster", "Kucing")
        ))

        var submitted: List<ValidatedStroke> = emptyList()
        val collection = mutableMapOf<String, com.example.composition.TemplateGuide>()
        val host = object : com.example.mcp.McpHostBridge {
            override fun getCalibration() = CalibrationMap(
                canvas = NormalizedRect(0f, 0f, 1f, 1f), confirmedByUser = true
            )
            override fun getExecutionStatus() = com.example.domain.ExecutionStatus()
            override fun getActivePlan(): com.example.domain.ExecutionPlan? = null
            override fun isAccessibilityConnected() = true
            override suspend fun captureScreenPng(cropCanvas: Boolean) =
                Result.failure<com.example.mcp.CapturedFrame>(IllegalStateException("n/a"))
            override suspend fun tapNormalizedPoint(point: NormalizedPoint, toolName: String) =
                Result.success("ok")
            override fun submitValidatedStrokes(strokes: List<ValidatedStroke>, replacePlan: Boolean, sourceLabel: String): Result<String> {
                submitted = strokes
                return Result.success("ok")
            }
            override fun pauseOrResume() = "ok"
            override fun stopDrawing() = "ok"
            override fun getTemplateGuide() = guide
            override fun saveTemplateToCollection(theme: String): Result<String> {
                collection[theme] = guide.copy(name = theme)
                return Result.success("ok")
            }
            override fun listTemplateCollection() = collection.keys.toList()
            override fun loadTemplateFromCollection(theme: String) = collection[theme]
            override fun readScreenTexts() = listOf("Monster", "00:40")
        }
        val engine = com.example.mcp.McpBridgeEngine(host)
        fun call(name: String, args: String) =
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"$name\",\"arguments\":$args}}"

        // Koleksi kosong: jujur menolak, tidak mengarang.
        val empty = engine.handleJsonRpc(call("draw_theme", "{\"theme\":\"Monster\"}"))!!
        assertTrue("empty=$empty", empty.contains("collection_empty"))

        val saved = engine.handleJsonRpc(call("save_template_to_collection", "{\"theme\":\"Monster\"}"))!!
        assertTrue("saved=$saved", saved.contains("Monster"))

        // Tema dibaca dari layar, timer 40s - reserve 5 = deadline 35 walau diminta 45.
        val drawn = engine.handleJsonRpc(call("draw_theme",
            "{\"deadline_s\":45,\"reserve_s\":5,\"dry_run\":true}"))!!
        assertTrue("drawn=$drawn", drawn.contains("screen_text"))
        assertTrue("drawn=$drawn", drawn.contains("matchedTemplate"))
        assertTrue("drawn=$drawn", drawn.contains("35"))
        assertTrue("drawn=$drawn", drawn.contains("Submit TIDAK"))
        assertTrue("dry_run tidak submit", submitted.isEmpty())

        // Tema mirip dipilih dari koleksi, bukan karangan koordinat.
        val nearResp = engine.handleJsonRpc(call("draw_theme",
            "{\"theme\":\"Monsterr\",\"deadline_s\":20,\"dry_run\":true}"))!!
        assertTrue("nearResp=$nearResp", nearResp.contains("Monster"))
        assertTrue("nearResp=$nearResp", nearResp.contains("matchSimilarity"))
    }

    @Test
    fun `fase5 idle auto off jeda aplikasi berubah indikator`() {
        val policy = com.example.execution.IdlePolicy
        val now = 10_000_000L
        assertTrue(policy.shouldAutoOff(true, true, now - policy.IDLE_OFF_MS, now))
        assertTrue(!policy.shouldAutoOff(true, true, now - 60_000, now))
        assertTrue(!policy.shouldAutoOff(true, false, now - policy.IDLE_OFF_MS * 2, now))
        assertTrue(!policy.shouldAutoOff(false, true, now - policy.IDLE_OFF_MS * 2, now))
        assertTrue(policy.shouldPauseForAppChange("com.roblox.client", "com.whatsapp"))
        assertTrue(!policy.shouldPauseForAppChange("com.roblox.client", "com.roblox.client"))
        assertTrue(!policy.shouldPauseForAppChange(null, "com.whatsapp"))
        // WindowOcclusion: jendela pihak ketiga di atas canvas = occluded,
        // jendela aplikasi target sendiri tidak.
        val canvas = NormalizedRect(0.1f, 0.1f, 0.9f, 0.9f)
        val target = com.example.execution.ScreenWindow(
            0f, 0f, 1f, 1f, isApplication = true, isOwnPackage = false, isOverlayType = false
        )
        val floating = com.example.execution.ScreenWindow(
            0.3f, 0.3f, 0.7f, 0.7f, isApplication = false, isOwnPackage = false, isOverlayType = true
        )
        assertTrue(com.example.execution.WindowOcclusion.occludesCanvas(listOf(target, floating), canvas))
        assertTrue(!com.example.execution.WindowOcclusion.occludesCanvas(listOf(target), canvas))
    }

    @Test
    fun `regresi kleki simulate garis biasa aspect piksel tools list ujung stroke`() = runTest {
        val host = object : com.example.mcp.McpHostBridge {
            // Canvas ternormalisasi w/h = 0.8/0.675 = 1.185 (kasus Claude),
            // layar 1080x2400 -> aspek piksel harus ~0.53, bukan 1.185.
            override fun getCalibration() = CalibrationMap(
                canvas = NormalizedRect(0.1f, 0.1f, 0.9f, 0.775f), confirmedByUser = true,
                undoButton = NormalizedPoint(0.9f, 0.95f)
            )
            override fun getExecutionStatus() = com.example.domain.ExecutionStatus()
            override fun getActivePlan(): com.example.domain.ExecutionPlan? = null
            override fun isAccessibilityConnected() = true
            override suspend fun captureScreenPng(cropCanvas: Boolean) =
                Result.failure<com.example.mcp.CapturedFrame>(IllegalStateException("n/a"))
            override suspend fun tapNormalizedPoint(point: NormalizedPoint, toolName: String) = Result.success("ok $toolName")
            override fun submitValidatedStrokes(strokes: List<ValidatedStroke>, replacePlan: Boolean, sourceLabel: String) =
                Result.success("ok")
            override fun pauseOrResume() = "ok"
            override fun stopDrawing() = "ok"
            override fun getScreenSizePx() = 1080 to 2400
        }
        val engine = com.example.mcp.McpBridgeEngine(host)
        fun call(name: String, args: String) =
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"$name\",\"arguments\":$args}}"

        // 1) Satu garis biasa tanpa field keputusan: diterima simulasi.
        val sim = engine.handleJsonRpc(call("simulate_strokes", "{\"strokes\":[{\"points\":[[10,10],[40,10]]}]}"))!!
        assertTrue("sim=$sim", !sim.contains("Tidak ada stroke valid"))
        assertTrue("sim=$sim", sim.contains("rejectedCount"))
        // normalized juga jalan.
        val simN = engine.handleJsonRpc(call("simulate_strokes",
            "{\"coordinate_space\":\"normalized\",\"strokes\":[{\"points\":[[0.2,0.2],[0.8,0.2]]}]}"))!!
        assertTrue("simN=$simN", !simN.contains("Tidak ada stroke valid"))
        // NEGATIVE: titik di luar grid ditolak DENGAN alasan per stroke.
        val simBad = engine.handleJsonRpc(call("simulate_strokes", "{\"strokes\":[{\"points\":[[10,10],[99,10]]}]}"))!!
        assertTrue("simBad=$simBad", simBad.contains("rejectedStrokes") && simBad.contains("keluar dari grid"))

        // 3) Aspek piksel ~0.53.
        val cal = engine.handleJsonRpc(call("get_calibration", "{}"))!!
        val calText = org.json.JSONObject(cal).getJSONObject("result").getJSONArray("content")
            .getJSONObject(0).getString("text")
        val aspect = org.json.JSONObject(calText).getDouble("canvasAspectWidthOverHeight")
        assertEquals(0.533, aspect, 0.01)

        // 2) press undo terkalibrasi jalan (bukan canvas_point).
        val undoResp = engine.handleJsonRpc(call("press", "{\"name\":\"undo\"}"))!!
        assertTrue("undoResp=$undoResp", undoResp.contains("ok"))

        // 5) tools/list memuat set_brush + undo dengan skema.
        val list = engine.handleJsonRpc(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{}}"
        )!!
        val tools = org.json.JSONObject(list).getJSONObject("result").getJSONArray("tools")
        val names = (0 until tools.length()).map { tools.getJSONObject(it).getString("name") }
        assertTrue("tools=$names", names.contains("set_brush") && names.contains("undo"))
        for (i in 0 until tools.length()) {
            val t = tools.getJSONObject(i)
            if (t.getString("name") in listOf("set_brush", "undo")) {
                assertTrue(t.has("inputSchema"))
                assertTrue(t.getJSONObject("inputSchema").has("properties"))
            }
        }

        // 4) Smoothing mempertahankan ujung lingkaran tertutup persis.
        val circle = (0..16).map { i ->
            val a = i * 2 * Math.PI / 16
            com.example.domain.GridPoint(25f + 10f * kotlin.math.cos(a).toFloat(), 25f + 10f * kotlin.math.sin(a).toFloat())
        }
        val smoothed = com.example.execution.StrokeStabilizer.smooth(circle, iterations = 1, minSpacingGrid = 0.45f, maxPoints = 24)
        assertEquals(circle.first().x, smoothed.first().x, 0.001f)
        assertEquals(circle.first().y, smoothed.first().y, 0.001f)
        assertEquals(circle.last().x, smoothed.last().x, 0.001f)
        assertEquals(circle.last().y, smoothed.last().y, 0.001f)
        // Titik kedua tidak melompat jauh dari ujung (q segmen pertama ada).
        val gap = kotlin.math.hypot(smoothed[1].x - smoothed[0].x, smoothed[1].y - smoothed[0].y)
        assertTrue("gap ujung=$gap", gap < 3.0f)
    }

    @Test
    fun `regresi kotak sudut tajam aspek layar fisik tools list lengkap`() = runTest {
        // 1) Kotak: sudut 90 derajat harus PERSIS dipertahankan smoothing default.
        val box = listOf(
            com.example.domain.GridPoint(10f, 10f),
            com.example.domain.GridPoint(40f, 10f),
            com.example.domain.GridPoint(40f, 40f),
            com.example.domain.GridPoint(10f, 40f),
            com.example.domain.GridPoint(10f, 10f)
        )
        val smoothedBox = com.example.execution.StrokeStabilizer.smooth(box, iterations = 1, minSpacingGrid = 0.45f, maxPoints = 24)
        for (corner in box) {
            assertTrue(
                "sudut $corner hilang dari $smoothedBox",
                smoothedBox.any { it.x == corner.x && it.y == corner.y }
            )
        }
        // Tidak ada titik yang memotong sudut (di dalam kotak dekat sudut
        // tapi bukan di sisi): semua titik harus di keliling kotak.
        for (pt in smoothedBox) {
            val onEdge = pt.x == 10f || pt.x == 40f || pt.y == 10f || pt.y == 40f
            assertTrue("titik $pt memotong sudut", onEdge)
        }
        // Kurva landai tetap dihaluskan (titik bertambah).
        val arc = (0..8).map { i ->
            val a = i * Math.PI / 8
            com.example.domain.GridPoint(25f + 10f * kotlin.math.cos(a).toFloat(), 25f + 10f * kotlin.math.sin(a).toFloat())
        }
        assertTrue(com.example.execution.StrokeStabilizer.smooth(arc).size > arc.size)

        // 2) Aspek: layar fisik 1220x2712 (screenshot) dipilih atas
        // displayMetrics aplikasi 1220x2466; rasio canvas cocok screenshot.
        val picked = com.example.execution.ScreenSize.pickReal(listOf(1220 to 2466, 1220 to 2712))
        assertEquals(1220 to 2712, picked)
        val host = object : com.example.mcp.McpHostBridge {
            override fun getCalibration() = CalibrationMap(
                canvas = NormalizedRect(0.1f, 0.1f, 0.9f, 0.775f), confirmedByUser = true
            )
            override fun getExecutionStatus() = com.example.domain.ExecutionStatus()
            override fun getActivePlan(): com.example.domain.ExecutionPlan? = null
            override fun isAccessibilityConnected() = true
            override suspend fun captureScreenPng(cropCanvas: Boolean) =
                Result.failure<com.example.mcp.CapturedFrame>(IllegalStateException("n/a"))
            override suspend fun tapNormalizedPoint(point: NormalizedPoint, toolName: String) = Result.success("ok")
            override fun submitValidatedStrokes(strokes: List<ValidatedStroke>, replacePlan: Boolean, sourceLabel: String) =
                Result.success("ok")
            override fun pauseOrResume() = "ok"
            override fun stopDrawing() = "ok"
            override fun getScreenSizePx() = picked
        }
        val engine = com.example.mcp.McpBridgeEngine(host)
        val cal = engine.handleJsonRpc(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"get_calibration\",\"arguments\":{}}}"
        )!!
        val calText = org.json.JSONObject(cal).getJSONObject("result").getJSONArray("content")
            .getJSONObject(0).getString("text")
        val aspect = org.json.JSONObject(calText).getDouble("canvasAspectWidthOverHeight")
        // 0.8*1220 / (0.675*2712) = 0.533, bukan 0.586 (2466).
        assertEquals(0.533, aspect, 0.01)
        assertEquals(2712, org.json.JSONObject(calText).getJSONObject("screenSizePx").getInt("height"))

        // 3) tools/list lengkap tanpa filter kalibrasi + initialize
        // mengiklankan listChanged dan versi baru.
        val init = engine.handleJsonRpc(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}"
        )!!
        assertTrue(init.contains("listChanged"))
        assertTrue(init.contains("1.8.8"))
        val list = engine.handleJsonRpc(
            "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\",\"params\":{}}"
        )!!
        val tools = org.json.JSONObject(list).getJSONObject("result").getJSONArray("tools")
        val names = (0 until tools.length()).map { tools.getJSONObject(it).getString("name") }
        for (required in listOf("set_brush", "undo", "hatch_region", "trace_template", "set_color")) {
            assertTrue("tool $required hilang dari $names", names.contains(required))
        }
        // Deskripsi smoothing mendokumentasikan default sudut tajam + false tanpa smoothing.
        assertTrue(list.contains("sudut tajam dipertahankan"))
        assertTrue(list.contains("TANPA smoothing sama sekali"))
    }

    @Test
    fun `set_template_from_url decode gambar sintetis dan tolak URL tidak valid`() = runTest {
        // Gambar sintetis PNG: separuh kiri hitam, kanan putih.
        val bmp = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        for (y in 0 until 200) for (x in 0 until 200) {
            bmp.setPixel(x, y, if (x < 100) 0xFF101010.toInt() else 0xFFFFFFFF.toInt())
        }
        val baos = java.io.ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
        val png = baos.toByteArray()
        val decoded = com.example.composition.TemplateFromUrl.decodeToGuide(png, "Dari link", "https://example.com/a.png")
        assertTrue("decode gagal: ${decoded.exceptionOrNull()}", decoded.isSuccess)
        val img = decoded.getOrThrow()
        assertEquals(200, img.width); assertEquals(200, img.height)
        assertTrue("format=${img.format}", img.format.startsWith("image/"))
        val mid = img.guide.valueMapAscii()[280]
        assertTrue("kiri gelap: $mid", mid[40] >= '7')
        assertTrue("kanan terang: $mid", mid[520] <= '1')
        assertEquals('.', img.guide.flowMapAscii()[280][520])

        // NEGATIVE: bukan gambar, URL skema salah, host lokal/private.
        assertTrue(com.example.composition.TemplateFromUrl.decodeToGuide(
            "bukan gambar".toByteArray(), "x", "https://example.com/x").isFailure)
        for (bad in listOf(
            "file:///etc/passwd", "ftp://example.com/a.png", "bukan-url",
            "https://localhost/a.png", "http://127.0.0.1/a.png",
            "http://192.168.1.5/a.png", "http://10.0.0.3/a.png",
            "https://printer.local/a.png", "https://user@example.com/a.png"
        )) {
            val err = com.example.composition.TemplateFromUrl.validateUrlShape(bad)
            assertTrue("harus ditolak: $bad", err != null)
            assertTrue(com.example.composition.TemplateFromUrl.fetchGuide(bad, "x").isFailure)
        }
        assertEquals(null, com.example.composition.TemplateFromUrl.validateUrlShape("https://example.com/a.png"))

        // MCP: tools/list memuat tool; URL lokal ditolak jujur, template lama utuh.
        var installed: com.example.composition.TemplateGuide? = img.guide
        val host = object : com.example.mcp.McpHostBridge {
            override fun getCalibration() = CalibrationMap(
                canvas = NormalizedRect(0f, 0f, 1f, 1f), confirmedByUser = true
            )
            override fun getExecutionStatus() = com.example.domain.ExecutionStatus()
            override fun getActivePlan(): com.example.domain.ExecutionPlan? = null
            override fun isAccessibilityConnected() = true
            override suspend fun captureScreenPng(cropCanvas: Boolean) =
                Result.failure<com.example.mcp.CapturedFrame>(IllegalStateException("n/a"))
            override suspend fun tapNormalizedPoint(point: NormalizedPoint, toolName: String) = Result.success("ok")
            override fun submitValidatedStrokes(strokes: List<ValidatedStroke>, replacePlan: Boolean, sourceLabel: String) =
                Result.success("ok")
            override fun pauseOrResume() = "ok"
            override fun stopDrawing() = "ok"
            override fun getTemplateGuide() = installed
            override fun setTemplateGuide(guide: com.example.composition.TemplateGuide): Result<String> {
                installed = guide; return Result.success("aktif")
            }
        }
        val engine = com.example.mcp.McpBridgeEngine(host)
        val list = engine.handleJsonRpc(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{}}"
        )!!
        assertTrue(list.contains("set_template_from_url"))
        val rejected = engine.handleJsonRpc(
            "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"set_template_from_url\",\"arguments\":{\"url\":\"http://127.0.0.1/secret.png\"}}}"
        )!!
        assertTrue(rejected.contains("DITOLAK"))
        assertTrue(rejected.contains("tidak ditimpa"))
        assertEquals("Dari link", installed?.name)
    }

    @Test
    fun `trace letterbox rasio terjaga stroke panjang kontur dulu brush diperingatkan`() = runTest {
        // Gambar persegi: blok gelap tengah, pinggir putih (kasus link Kazaya).
        val n = 236
        val argb = IntArray(n * n) { i ->
            val x = i % n; val y = i / n
            if (x in 60..175 && y in 60..175) 0xFF101010.toInt() else 0xFFFFFFFF.toInt()
        }
        val guide = com.example.composition.TemplateGuide.fromField(
            com.example.composition.HighResField.fromArgb(argb, n, n), "Persegi", 1f
        )
        // Canvas fisik tinggi rasio 0.53: tanpa letterbox gambar meregang vertikal.
        val trace = com.example.composition.TemplateTrace.generate(
            guide, maxStrokes = 900, includeContour = true, canvasAspect = 0.53f
        )
        assertTrue(trace.commands.isNotEmpty())
        assertEquals(1f, trace.letterboxScaleX, 0.001f)
        assertEquals(0.53f, trace.letterboxScaleY, 0.001f)
        val xs = trace.commands.flatMap { it.points }.map { it.x }
        val ys = trace.commands.flatMap { it.points }.map { it.y }
        val gridW = xs.max() - xs.min(); val gridH = ys.max() - ys.min()
        // Rasio fisik = (gridW * canvasW) / (gridH * canvasH); canvasW/canvasH=0.53
        // dan blok sumber persegi, jadi rasio fisik harus ~1, bukan ~0.53.
        val physicalAspect = (gridW / gridH) * 0.53f
        assertTrue("rasio fisik $physicalAspect grid ${gridW}x$gridH",
            physicalAspect in 0.8f..1.25f)
        // Kontur siluet pertama.
        assertEquals("CONTOUR", trace.commands.first().phase)
        // Segmen pendek digabung: jumlah turun dan ada stroke panjang.
        assertTrue("merge ${trace.segmentsBeforeMerge} -> ${trace.commands.size}",
            trace.commands.size < trace.segmentsBeforeMerge)
        val maxLen = trace.commands.maxOf { cmd ->
            val a = cmd.points.first(); val b = cmd.points.last()
            kotlin.math.hypot(b.x - a.x, b.y - a.y)
        }
        assertTrue("stroke terpanjang $maxLen harus panjang", maxLen >= 8f)
        // Target letterbox: tengah gelap, atas/bawah kosong.
        val target = com.example.composition.TemplateTrace.letterboxedTarget(guide, 0.53f)
        assertTrue(target.get(25, 25) > 0.5f)
        assertEquals(0f, target.get(25, 2), 0.001f)
        assertEquals(0f, target.get(25, 47), 0.001f)

        // MCP: brush belum terkalibrasi -> brushWarning eksplisit, tetap gambar;
        // slider terkalibrasi -> brush kecil diatur otomatis (tap size_slider).
        var submitted: List<ValidatedStroke> = emptyList()
        val taps = mutableListOf<Pair<NormalizedPoint, String>>()
        var calibration = CalibrationMap(
            canvas = NormalizedRect(0.05f, 0.2f, 0.95f, 0.9f), confirmedByUser = true
        )
        val host = object : com.example.mcp.McpHostBridge {
            override fun getCalibration() = calibration
            override fun getExecutionStatus() = com.example.domain.ExecutionStatus()
            override fun getActivePlan(): com.example.domain.ExecutionPlan? = null
            override fun isAccessibilityConnected() = true
            override fun getScreenSizePx() = 1220 to 2712
            override suspend fun captureScreenPng(cropCanvas: Boolean) =
                Result.failure<com.example.mcp.CapturedFrame>(IllegalStateException("n/a"))
            override suspend fun tapNormalizedPoint(point: NormalizedPoint, toolName: String): Result<String> {
                taps += point to toolName; return Result.success("ok")
            }
            override fun submitValidatedStrokes(strokes: List<ValidatedStroke>, replacePlan: Boolean, sourceLabel: String): Result<String> {
                submitted = strokes; return Result.success("ok")
            }
            override fun pauseOrResume() = "ok"
            override fun stopDrawing() = "ok"
            override fun getTemplateGuide() = guide
        }
        val engine = com.example.mcp.McpBridgeEngine(host)
        fun call(args: String) =
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"trace_template\",\"arguments\":$args}}"
        val warned = engine.handleJsonRpc(call("{\"dry_run\":false,\"max_strokes\":900}"))!!
        assertTrue("warned=$warned", warned.contains("PERINGATAN BRUSH"))
        assertTrue("warned=$warned", warned.contains("letterboxScaleY"))
        assertTrue("trace letterbox tidak boleh ditolak gate: $warned", submitted.isNotEmpty())
        assertTrue("tidak ada tap tanpa marker", taps.isEmpty())

        calibration = calibration.copy(sizeSlider = NormalizedRect(0.1f, 0.92f, 0.4f, 0.95f))
        val auto = engine.handleJsonRpc(call("{\"dry_run\":false,\"max_strokes\":900}"))!!
        assertTrue("auto=$auto", auto.contains("brushAppliedSize"))
        assertTrue("slider ukuran harus diketuk kecil: taps=$taps",
            taps.any { it.second == "size_slider" && it.first.x < 0.16f })
    }

    @Test
    fun `trace gradien semua tingkat digambar dan sumber HD detail di atas 50`() = runTest {
        // Gradien 5 tingkat kegelapan berdampingan: SEMUA band harus digambar,
        // bukan hanya gelap-pekat (bug wajah tidak semua di HP Kazaya).
        val cells = com.example.composition.TemplateGuide.CELLS
        val values = FloatArray(cells * cells)
        val flows = FloatArray(cells * cells) { 90f }
        val levels5 = listOf(0.95f, 0.65f, 0.47f, 0.32f, 0.18f)
        for (r in 0 until cells) for (c in 0 until cells) {
            values[r * cells + c] = levels5[(c * 5 / cells).coerceIn(0, 4)]
        }
        val guide = com.example.composition.TemplateGuide(
            "Gradien", 1L, FloatArray(2500), values, flows, 1f
        )
        val trace = com.example.composition.TemplateTrace.generate(
            guide, maxStrokes = 600, levels = 6, includeContour = true, canvasAspect = 0.53f
        )
        val labels = trace.bands.map { it.label }.toSet()
        for (label in listOf("gelap-pekat", "gelap", "sedang", "terang", "sangat-terang")) {
            assertTrue("band $label hilang dari laporan: ${trace.bands}", label in labels)
            val band = trace.bands.first { it.label == label }
            assertTrue("band $label tidak digambar: $band", band.strokeCount > 0)
        }
        // Spacing masuk akal: gelap lebih rapat dari terang.
        val darkSpacing = trace.bands.first { it.label == "gelap-pekat" }.spacing
        val lightSpacing = trace.bands.first { it.label == "sangat-terang" }.spacing
        assertTrue("spacing gelap $darkSpacing harus < terang $lightSpacing",
            darkSpacing < lightSpacing)
        // Cap kecil pun tidak boleh membuang tingkat terang seluruhnya.
        val capped = com.example.composition.TemplateTrace.generate(
            guide, maxStrokes = 60, levels = 6, includeContour = false
        )
        assertTrue("cap kecil membuang band: ${capped.bands}",
            capped.bands.all { it.strokeCount > 0 })

        // KETAT keepWhite: garis putih pemisah di tengah gradien, tidak ada
        // titik stroke (disampel rapat) yang jatuh di sel putih, garis
        // dipotong di batas putih bukan menyeberang.
        val stripeValues = values.copyOf()
        for (r in 0 until cells) for (c in cells * 2 / 5 until cells * 3 / 5) {
            stripeValues[r * cells + c] = 0f
        }
        val stripeGuide = com.example.composition.TemplateGuide(
            "Stripe", 1L, FloatArray(2500), stripeValues, flows, 1f
        )
        val stripeTrace = com.example.composition.TemplateTrace.generate(
            stripeGuide, maxStrokes = 900, levels = 6, includeContour = true
        )
        assertTrue(stripeTrace.commands.isNotEmpty())
        for (cmd in stripeTrace.commands) {
            for (i in 0 until cmd.points.size - 1) {
                val a = cmd.points[i]; val b = cmd.points[i + 1]
                val steps = maxOf(1, (kotlin.math.hypot(b.x - a.x, b.y - a.y) / 0.05f).toInt())
                for (k in 0..steps) {
                    val x = a.x + (b.x - a.x) * k / steps
                    val y = a.y + (b.y - a.y) * k / steps
                    val c = (x / (50f / cells)).toInt().coerceIn(0, cells - 1)
                    val r = (y / (50f / cells)).toInt().coerceIn(0, cells - 1)
                    assertTrue(
                        "titik stroke di sel keepWhite ($x,$y) sel $c,$r",
                        stripeValues[r * cells + c] >= com.example.composition.TemplateTrace.MIN_VALUE
                    )
                }
            }
        }
        // strictClip langsung: garis menyeberang putih dipotong jadi dua sisi.
        val crossing = com.example.composition.TemplateTrace.strictClipNonWhite(
            listOf(com.example.domain.RawStrokeCommand(
                points = listOf(
                    com.example.domain.GridPoint(5f, 25f),
                    com.example.domain.GridPoint(45f, 25f)
                ),
                phase = "SHADING", region = "tes", targetValue = 0.8f,
                directionDeg = 0f, reason = "garis menyeberang putih"
            )), stripeGuide
        )
        assertTrue("garis menyeberang harus terpotong: $crossing", crossing.size >= 2)
        assertTrue(crossing.none { cmd ->
            cmd.points.any { it.x in 20.1f..29.9f }
        })

        // Sumber HD 1600px: garis detail tipis 8px harus tertangkap sel
        // 560x560 (di 50x50 garis ini tercampur hilang).
        val n = 1600
        val argb = IntArray(n * n) { 0xFFFFFFFF.toInt() }
        for (y in 0 until n) for (x in 796..803) argb[y * n + x] = 0xFF000000.toInt()
        val hd = com.example.composition.TemplateGuide.fromField(
            com.example.composition.HighResField.fromArgb(argb, n, n), "HD", 1f
        )
        assertEquals(560, hd.valueMapAscii().size)
        assertTrue(hd.valueMapAscii().all { it.length == 560 })
        val midRow = hd.valueMapAscii()[280]
        assertTrue("garis detail HD harus gelap di tengah: $midRow", midRow[280] >= '5')
        assertTrue("pinggir tetap terang: $midRow", midRow[20] <= '1')
        assertEquals(100, hd.valueMapAsciiCoarse100().size)
        assertEquals(50, hd.valueMapAsciiCoarse50().size)
        assertEquals(25, hd.valueMapAsciiCoarse25().size)

        // Wajah detail: garis tipis mata/hidung/mulut di sumber 800px harus
        // tertangkap 280x280 dan muncul di trace, menyambung kontinu.
        val fn = 800
        val face = IntArray(fn * fn) { 0xFFFFFFFF.toInt() }
        fun hline(y: Int, x0: Int, x1: Int) { for (x in x0..x1) for (dy in 0..3) face[(y + dy) * fn + x] = 0xFF000000.toInt() }
        fun vline(x: Int, y0: Int, y1: Int) { for (y in y0..y1) for (dx in 0..3) face[y * fn + x + dx] = 0xFF000000.toInt() }
        hline(300, 250, 350); hline(300, 450, 550) // mata
        vline(398, 320, 470)                        // hidung
        hline(540, 320, 480)                        // mulut
        val faceGuide = com.example.composition.TemplateGuide.fromField(
            com.example.composition.HighResField.fromArgb(face, fn, fn), "Wajah", 1f
        )
        assertEquals(560, faceGuide.valueMapAscii().size)
        val eyeRow = faceGuide.valueMapAscii().maxOf { row -> row.count { it >= '5' } }
        assertTrue("garis mata tipis harus tertangkap", eyeRow >= 10)
        val faceTrace = com.example.composition.TemplateTrace.generate(
            faceGuide, maxStrokes = 900, levels = 6, includeContour = true
        )
        assertTrue("trace wajah kosong", faceTrace.commands.isNotEmpty())
        // Kontinu: ada stroke poliline panjang menyambung, bukan dash pendek semua.
        val longest = faceTrace.commands.maxOf { cmd ->
            var len = 0f
            for (i in 0 until cmd.points.size - 1) {
                len += kotlin.math.hypot(
                    cmd.points[i + 1].x - cmd.points[i].x,
                    cmd.points[i + 1].y - cmd.points[i].y
                )
            }
            len
        }
        assertTrue("garis terpanjang $longest harus kontinu panjang", longest >= 5f)
        // chainMerge langsung: segmen dash berdekatan jadi satu stroke.
        fun seg(x0: Float, x1: Float) = com.example.domain.RawStrokeCommand(
            points = listOf(
                com.example.domain.GridPoint(x0, 25f),
                com.example.domain.GridPoint(x1, 25f)
            ),
            phase = "CONTOUR", region = "tes", targetValue = 0.9f,
            directionDeg = 0f, reason = "dash tes"
        )
        val chained = com.example.composition.TemplateTrace.chainMerge(
            listOf(seg(10f, 14f), seg(14.2f, 18f), seg(18.2f, 22f))
        )
        assertEquals("dash harus menyambung jadi satu: $chained", 1, chained.size)
        assertTrue(chained.first().points.size >= 4)
    }

    @Test
    fun `panduan 560x560 detail halus migrasi lama dan indikator status chat pill`() = runTest {
        // Detail kecil 1 sel grid harus tertangkap panduan 50x50 (25x25 membuangnya).
        val n = 250
        val argb = IntArray(n * n) { 0xFFFFFFFF.toInt() }
        for (y in 120..129) for (x in 120..129) argb[y * n + x] = 0xFF000000.toInt()
        val guide = com.example.composition.TemplateGuide.fromField(
            com.example.composition.HighResField.fromArgb(argb, n, n), "Detail", 1f
        )
        assertEquals(560, com.example.composition.TemplateGuide.CELLS)
        assertTrue("detail tengah harus gelap", guide.cellValue[280 * 560 + 280] > 0.4f)
        val json = guide.toAgentJson()
        assertEquals(100, json.getJSONArray("valueMapAscii").length())
        assertEquals(100, json.getJSONArray("valueMapAscii").getString(0).length)
        assertEquals(560, json.getInt("cells"))
        assertEquals(100, json.getJSONArray("valueMapAsciiCoarse100").length())
        assertEquals(50, json.getJSONArray("valueMapAsciiCoarse50").length())
        assertEquals(25, json.getJSONArray("valueMapAsciiCoarse25").length())
        assertEquals(50.0 / 560, json.getDouble("cellGridSize"), 0.001)
        // Migrasi persist lama 25x25 -> 560x560 tidak hilang.
        val oldJson = org.json.JSONObject()
            .put("name", "Lama").put("createdAtMs", 1L)
            .put("target50", org.json.JSONArray(List(2500) { 0.0 }))
            .put("cellValue", org.json.JSONArray(List(625) { if (it == 12 * 25 + 12) 0.9 else 0.0 }))
            .put("cellFlowDeg", org.json.JSONArray(List(625) { 90 }))
            .toString()
        val migrated = com.example.composition.TemplateGuide.fromPersistJson(oldJson)
        assertNotNull(migrated)
        assertEquals(560 * 560, migrated!!.cellValue.size)
        assertTrue(migrated.cellValue[280 * 560 + 280] > 0.8f)
        // Trace memakai resolusi halus: kontur detail kecil tetap dihasilkan.
        val trace = com.example.composition.TemplateTrace.generate(
            guide, maxStrokes = 300, includeContour = true, canvasAspect = 0.53f
        )
        assertTrue(trace.commands.isNotEmpty())
        assertEquals("CONTOUR", trace.commands.first().phase)

        // Indikator chat: menunggu -> basi jujur -> dibaca nama+jam -> dibalas.
        val t0 = 1_700_000_000_000L
        val user = com.example.mcp.McpChatMessage(
            id = 1, sender = com.example.mcp.ChatSender.USER,
            author = "Kamu", text = "gambar kucing", timestampMs = t0
        )
        assertEquals(com.example.mcp.ChatStatus.State.WAITING,
            com.example.mcp.ChatStatus.state(listOf(user), t0 + 30_000))
        assertTrue(com.example.mcp.ChatStatus.statusLine(listOf(user), t0 + 30_000)
            .contains("menunggu agent membaca"))
        assertEquals("💬⏳", com.example.mcp.ChatStatus.miniPillText(listOf(user), 0, t0 + 30_000))
        val stale = com.example.mcp.ChatStatus.statusLine(listOf(user), t0 + 5 * 60_000)
        assertTrue(stale.contains("Belum ada agent membaca"))
        assertTrue(stale.contains("long-poll"))
        assertEquals("💬⚠", com.example.mcp.ChatStatus.miniPillText(listOf(user), 0, t0 + 5 * 60_000))
        val read = user.copy(readByAgent = true, readByAgents = listOf("Claude"), readAtMs = t0 + 60_000)
        val readLine = com.example.mcp.ChatStatus.statusLine(listOf(read), t0 + 61_000)
        assertTrue(readLine.contains("✓✓ Dibaca Claude"))
        assertEquals("💬✓✓", com.example.mcp.ChatStatus.miniPillText(listOf(read), 0, t0 + 61_000))
        val reply = com.example.mcp.McpChatMessage(
            id = 2, sender = com.example.mcp.ChatSender.AGENT,
            author = "Claude", text = "siap", timestampMs = t0 + 90_000
        )
        assertTrue(com.example.mcp.ChatStatus.statusLine(listOf(read, reply), t0 + 91_000)
            .contains("Claude membalas"))
        assertEquals("💬 1", com.example.mcp.ChatStatus.miniPillText(listOf(read, reply), 1, t0 + 91_000))
        // readAtMs persisten round-trip.
        val restoredChat = com.example.mcp.ChatMessageStore.decode(
            com.example.mcp.ChatMessageStore.encode(listOf(read))
        )
        assertEquals(t0 + 60_000, restoredChat.single().readAtMs)
        assertEquals(listOf("Claude"), restoredChat.single().readByAgents)
    }

    @Test
    fun `template automation tanpa AI plan preview sama dengan yang digambar`() {
        // Guide sintetis: separuh kiri gelap, kanan putih.
        val cells = com.example.composition.TemplateGuide.CELLS
        val values = FloatArray(cells * cells) { i -> if ((i % cells) < cells / 2) 0.9f else 0f }
        val guide = com.example.composition.TemplateGuide(
            name = "auto-test", createdAtMs = 1L,
            target50 = FloatArray(2500) { 0.45f },
            cellValue = values,
            cellFlowDeg = FloatArray(cells * cells) { 90f }
        )
        val built = com.example.composition.AutoTemplate.buildPlan(guide, canvasAspect = 0.53f)
        assertTrue(built.plan.executableStrokes.isNotEmpty())
        assertEquals(false, built.plan.isAiGenerated)
        assertTrue(built.plan.sourceLabel.contains("tanpa AI"))
        // Plan yang sama untuk Preview & Gambar: stroke eksekusi = stroke plan.
        assertEquals(built.plan.strokes.size, built.plan.executableStrokes.size)
        // Hanya area bukan putih (kiri, x<=25 letterbox) yang digambar.
        assertTrue(built.plan.executableStrokes.all { st -> st.points.all { it.x <= 26f } })
        // Template tersimpan bisa dimuat lagi persis (daftar template Studio).
        val tmp = java.io.File.createTempFile("auto-template", ".json")
        com.example.composition.TemplateGuide.save(tmp, guide)
        val loaded = com.example.composition.TemplateGuide.load(tmp)
        assertEquals("auto-test", loaded!!.name)
        val rebuilt = com.example.composition.AutoTemplate.buildPlan(loaded, canvasAspect = 0.53f)
        assertTrue(rebuilt.plan.executableStrokes.isNotEmpty())
        tmp.delete()
        // Warp to Fill Canvas: tanpa letterbox gambar memenuhi grid;
        // default jaga rasio (canvasAspect) mengompres vertikal.
        val full = guide.copy(cellValue = FloatArray(cells * cells) { 0.9f })
        val warp = com.example.composition.AutoTemplate.buildPlan(full, canvasAspect = null)
        val keep = com.example.composition.AutoTemplate.buildPlan(full, canvasAspect = 0.53f)
        val warpMaxY = warp.plan.executableStrokes.flatMap { it.points }.maxOf { it.y }
        val keepMaxY = keep.plan.executableStrokes.flatMap { it.points }.maxOf { it.y }
        assertTrue("warp harus lebih memenuhi canvas: $warpMaxY vs $keepMaxY", warpMaxY > keepMaxY)
    }
}
