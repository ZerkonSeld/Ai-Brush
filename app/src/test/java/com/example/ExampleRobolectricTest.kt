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
import org.junit.Assert.assertTrue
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
        }
}


