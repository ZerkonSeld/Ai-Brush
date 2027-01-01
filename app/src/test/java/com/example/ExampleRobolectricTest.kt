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
}

