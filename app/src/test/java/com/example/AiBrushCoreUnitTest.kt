package com.example

import com.example.composition.DarknessGrid
import com.example.composition.ScribbleEngine
import com.example.composition.StrokeSimulator
import com.example.domain.CalibrationMap
import com.example.domain.DrawPhase
import com.example.domain.GridPoint
import com.example.domain.NormalizedPoint
import com.example.domain.NormalizedRect
import com.example.domain.RawStrokeCommand
import com.example.domain.StrokeDecision
import com.example.domain.ValidatedStroke
import com.example.domain.VisionCheckResult
import com.example.domain.autoConfirmedIfReasonable
import com.example.domain.mergedWithScan
import com.example.domain.overlayDrawBlockReason
import com.example.execution.SafetyGuard
import com.example.execution.SafetyVerdict
import com.example.network.NetworkPolicyGuard
import com.example.network.OpenAiCompatibleProvider
import com.example.network.UrlPolicyResult
import com.example.perception.PerceptionAnalyzer
import com.example.validation.ParseResult
import com.example.validation.StrokeValidator
import com.example.validation.TolerantStrokeParser
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiBrushCoreUnitTest {

    // ---------- Lapis 1: Persepsi (positif & negatif) ----------

    @Test
    fun `perception returns null for all tools when image is dark uniform (never guesses)`() {
        val w = 100
        val h = 100
        val dark = IntArray(w * h) { 0xFF18181D.toInt() }
        val result = PerceptionAnalyzer.analyzePixels(dark, w, h)
        assertNull("Canvas tidak boleh ditebak pada layar gelap", result.canvas)
        assertNull("Pensil tidak boleh ditebak", result.pencil)
        assertNull("Panel warna tidak boleh ditebak", result.colorPanel)
        assertNull("Warna hitam tidak boleh ditebak tanpa panel warna", result.blackColor)
        assertNull("Slider ukuran tidak boleh ditebak", result.sizeSlider)
        assertFalse("Kalibrasi awal tidak boleh auto-confirmed", result.confirmedByUser)
    }

    @Test
    fun `perception detects white canvas and multi-hue palette with black swatch`() {
        val w = 120
        val h = 120
        val px = IntArray(w * h) { 0xFF2B2D38.toInt() }
        // Gambar area canvas putih di tengah (x: 15..105, y: 15..85)
        for (y in 15..85) {
            for (x in 15..105) {
                px[y * w + x] = 0xFFFFFFFF.toInt()
            }
        }
        // Pita panel warna multi-hue di bawah canvas (y: 95..112)
        val swatches = intArrayOf(
            0xFFE63946.toInt(), // merah
            0xFF2A9D8F.toInt(), // teal
            0xFFE9C46A.toInt(), // kuning
            0xFF457B9D.toInt(), // biru
            0xFF0A0A0D.toInt()  // hitam
        )
        swatches.forEachIndexed { idx, color ->
            val sx0 = 15 + idx * 18
            for (y in 95..112) {
                for (x in sx0 until sx0 + 16) {
                    px[y * w + x] = color
                }
            }
        }

        val result = PerceptionAnalyzer.analyzePixels(px, w, h)
        assertNotNull("Canvas putih harus terdeteksi", result.canvas)
        assertNotNull("Panel warna multi-hue harus terdeteksi", result.colorPanel)
        assertNotNull("Swatch hitam di dalam panel harus terdeteksi", result.blackColor)
        assertNull("Pensil tetap null bila belum ada bukti kuat", result.pencil)
        assertFalse("Harus menunggu konfirmasi pengguna", result.confirmedByUser)
    }

    // ---------- Lapis 3: Validator Ketat ----------

    @Test
    fun `validator NEGATIVE rejects out of bounds 50x50 stroke`() {
        val cmd = RawStrokeCommand(
            points = listOf(GridPoint(10f, 10f), GridPoint(54f, 12f)),
            phase = "CONTOUR",
            region = "head",
            targetValue = 0.8f,
            directionDeg = 10f,
            reason = "Garis uji batas luar"
        )
        val res = StrokeValidator.validateBatch(listOf(cmd), macroFormsReady = true)
        assertTrue(res.validStrokes.isEmpty())
        assertTrue(res.issues.any { it.message.contains("0..50") })
    }

    @Test
    fun `validator NEGATIVE blocks DETAIL before macroFormsReady`() {
        val cmd = RawStrokeCommand(
            points = listOf(GridPoint(26f, 18f), GridPoint(29f, 18.5f)),
            phase = "DETAIL",
            region = "eye_pupil",
            targetValue = 0.9f,
            directionDeg = 5f,
            reason = "Aksen pupil terlalu cepat"
        )
        val res = StrokeValidator.validateBatch(listOf(cmd), macroFormsReady = false)
        assertTrue(res.validStrokes.isEmpty())
        assertTrue(res.issues.any { it.message.contains("DETAIL dilarang") })
    }

    @Test
    fun `validator NEGATIVE rejects internalOnly construction stroke in final batch`() {
        val cmd = RawStrokeCommand(
            points = listOf(GridPoint(20f, 10f), GridPoint(25f, 30f)),
            phase = "CONSTRUCTION",
            region = "profile_scaffold",
            targetValue = 0f,
            directionDeg = 85f,
            reason = "Garis bantu internal",
            internalOnly = true
        )
        val res = StrokeValidator.validateBatch(listOf(cmd), macroFormsReady = true, allowInternalScaffold = false)
        assertTrue(res.validStrokes.isEmpty())
        assertTrue(res.issues.isNotEmpty())
    }

    @Test
    fun `validator NEGATIVE rejects stroke missing written decision fields`() {
        val cmd = RawStrokeCommand(
            points = listOf(GridPoint(10f, 10f), GridPoint(20f, 20f)),
            phase = "SHADING",
            region = "",
            targetValue = null,
            directionDeg = 45f,
            reason = "ok"
        )
        val res = StrokeValidator.validateBatch(listOf(cmd), macroFormsReady = true)
        assertTrue(res.validStrokes.isEmpty())
        assertTrue(res.issues.isNotEmpty())
    }

    @Test
    fun `repair loop stops strictly after max 2 attempts`() = runTest {
        var calls = 0
        val (_, attempts) = StrokeValidator.parseValidateWithRepair(
            initialRaw = "{broken",
            macroFormsReady = false
        ) { _, _ ->
            calls++
            "{still broken"
        }
        assertEquals(StrokeValidator.MAX_REPAIR_ATTEMPTS, attempts)
        assertEquals(2, calls)
    }

    // ---------- Simulasi Gate Komit (positif & negatif) ----------

    @Test
    fun `simulator commit gate NEGATIVE rejects stroke on pure white target`() {
        val current = DarknessGrid()
        val target = DarknessGrid() // target putih bersih (0.0 semua)
        val darkStroke = ValidatedStroke(
            id = "bad_1",
            points = listOf(GridPoint(20f, 20f), GridPoint(30f, 20f)),
            phase = DrawPhase.SHADING,
            decision = StrokeDecision("bright_face", 0f, 0f, "Uji tolak stroke di area putih"),
            internalOnly = false,
            widthGrid = 1.0f,
            pressure = 0.9f
        )
        val res = StrokeSimulator.tryCommit(current, target, listOf(darkStroke))
        assertFalse("Stroke yang menaikkan error HARUS ditolak", res.accepted)
        assertTrue(res.errorAfter >= res.errorBefore)
    }

    @Test
    fun `simulator commit gate accepts stroke that reduces error`() {
        val current = DarknessGrid()
        val target = DarknessGrid()
        for (y in 18..22) {
            for (x in 18..32) target.set(x, y, 0.9f)
        }
        val goodStroke = ValidatedStroke(
            id = "good_1",
            points = listOf(GridPoint(19f, 20f), GridPoint(31f, 20f)),
            phase = DrawPhase.SHADING,
            decision = StrokeDecision("dark_hair", 0.9f, 0f, "Mengisi massa gelap target"),
            internalOnly = false,
            widthGrid = 1.2f,
            pressure = 0.95f
        )
        val res = StrokeSimulator.tryCommit(current, target, listOf(goodStroke))
        assertTrue("Stroke yang menurunkan error harus dikomit", res.accepted)
        assertTrue(res.errorAfter < res.errorBefore)
    }

    // ---------- SafetyGuard (aturan keras) ----------

    @Test
    fun `safety guard NEGATIVE blocks Submit, Go Back, Trash, Shop, and unconfirmed calibration`() {
        val unconfirmed = CalibrationMap(canvas = NormalizedRect(0.1f, 0.1f, 0.9f, 0.9f), confirmedByUser = false)
        assertTrue(SafetyGuard.checkTap(NormalizedPoint(0.5f, 0.5f), unconfirmed) is SafetyVerdict.Blocked)

        val confirmed = unconfirmed.copy(confirmedByUser = true)
        listOf("Submit", "Go Back", "Sampah", "Toko", "Buy Robux", "Hapus", "Paid").forEach { label ->
            val v = SafetyGuard.checkTap(NormalizedPoint(0.5f, 0.5f), confirmed, targetLabel = label)
            assertTrue("Label '$label' wajib diblokir!", v is SafetyVerdict.Blocked)
        }
        assertTrue(
            "Tap di luar canvas wajib diblokir",
            SafetyGuard.checkTap(NormalizedPoint(0.02f, 0.02f), confirmed) is SafetyVerdict.Blocked
        )
        assertTrue(
            "Tap di dalam canvas terkonfirmasi tanpa label terlarang diizinkan",
            SafetyGuard.checkTap(NormalizedPoint(0.5f, 0.5f), confirmed, targetLabel = "Canvas") is SafetyVerdict.Allowed
        )
    }

    // ---------- Keamanan Jaringan & Vision Jujur ----------

    @Test
    fun `network policy allows cleartext only for loopback and dot-local`() {
        assertTrue(NetworkPolicyGuard.validateBaseUrl("http://127.0.0.1:20128/v1") is UrlPolicyResult.Allowed)
        assertTrue(NetworkPolicyGuard.validateBaseUrl("http://localhost:8080/v1") is UrlPolicyResult.Allowed)
        assertTrue(NetworkPolicyGuard.validateBaseUrl("http://9router.local:20128/v1") is UrlPolicyResult.Allowed)
        assertTrue(NetworkPolicyGuard.validateBaseUrl("https://api.example.com/v1") is UrlPolicyResult.Allowed)

        assertTrue(
            "HTTP remote wajib ditolak",
            NetworkPolicyGuard.validateBaseUrl("http://api.example.com/v1") is UrlPolicyResult.Rejected
        )
        assertTrue(
            "Skema non-HTTP wajib ditolak",
            NetworkPolicyGuard.validateBaseUrl("ftp://127.0.0.1/v1") is UrlPolicyResult.Rejected
        )
    }

    @Test
    fun `vision classifier honestly flags text-only model`() {
        val textOnly = OpenAiCompatibleProvider.classifyVisionReply(
            model = "llama-text",
            latencyMs = 120,
            reply = "Maaf, saya adalah model hanya teks dan tidak bisa melihat gambar."
        )
        assertTrue(textOnly is VisionCheckResult.TextOnlyHonest)

        val vision = OpenAiCompatibleProvider.classifyVisionReply(
            model = "qwen-vl",
            latencyMs = 240,
            reply = "Ya, saya bisa melihat kotak kecil berwarna merah."
        )
        assertTrue(vision is VisionCheckResult.VisionCapable)
    }

    // ---------- Pipeline Cadangan (BUKAN AI) ----------

    @Test
    fun `scribble engine fallback excludes internal scaffold and lowers target error`() {
        val plan = ScribbleEngine.buildFallbackPlan("Profil samping pria berjanggut", seed = 42)
        assertFalse("Fallback wajib ditandai isAiGenerated=false", plan.isAiGenerated)
        assertTrue("Label wajib jujur memuat 'BUKAN AI'", plan.sourceLabel.contains("BUKAN AI"))
        assertTrue("Harus ada scaffold internal untuk inspeksi", plan.internalScaffold.isNotEmpty())
        assertTrue(
            "Stroke final dilarang mengandung CONSTRUCTION / internalOnly",
            plan.executableStrokes.none { it.internalOnly || it.phase == DrawPhase.CONSTRUCTION }
        )
        assertTrue(
            "Error akhir (${plan.errorAfter}) wajib lebih rendah dari error awal (${plan.errorBefore})",
            plan.errorAfter < plan.errorBefore
        )
        assertTrue("Harus ada minimal 35 stroke scribble terarah", plan.executableStrokes.size >= 35)
    }

    @Test
    fun `budget modes scale stroke count cleanly for 60s, 120s, and full detail`() {
        val fast = ScribbleEngine.buildFallbackPlan("Profil samping berjanggut", seed = 42, budgetMode = com.example.domain.DrawBudgetMode.FAST_60S)
        val normal = ScribbleEngine.buildFallbackPlan("Profil samping berjanggut", seed = 42, budgetMode = com.example.domain.DrawBudgetMode.BALANCED_120S)
        val full = ScribbleEngine.buildFallbackPlan("Profil samping berjanggut", seed = 42, budgetMode = com.example.domain.DrawBudgetMode.FULL_DETAIL)

        assertTrue("60s harus <= 120s (${fast.executableStrokes.size} vs ${normal.executableStrokes.size})", fast.executableStrokes.size <= normal.executableStrokes.size)
        assertTrue("120s harus <= Detail Penuh (${normal.executableStrokes.size} vs ${full.executableStrokes.size})", normal.executableStrokes.size <= full.executableStrokes.size)
        assertTrue("Mode Detail Penuh harus menghasilkan error <= mode 60s", full.errorAfter <= fast.errorAfter + 0.001f)
    }

    @Test
    fun `safety guard NEGATIVE blocks stroke crossing user-drawn forbidden zone`() {
        val cal = CalibrationMap(
            canvas = NormalizedRect(0.0f, 0.0f, 1.0f, 1.0f),
            forbiddenZones = listOf(NormalizedRect(0.75f, 0.75f, 0.98f, 0.98f)),
            confirmedByUser = true
        )
        val badStroke = ValidatedStroke(
            id = "cross_forbidden",
            points = listOf(GridPoint(20f, 20f), GridPoint(42f, 42f)),
            phase = DrawPhase.SHADING,
            decision = StrokeDecision("corner", 0.7f, 45f, "Melintasi zona tombol terlarang"),
            internalOnly = false,
            widthGrid = 0.5f,
            pressure = 0.8f
        )
        val verdict = SafetyGuard.checkStroke(badStroke, cal)
        assertTrue("Stroke yang masuk zona terlarang WAJIB diblokir!", verdict is SafetyVerdict.Blocked)
    }

    // ---------- v1.2.0: High-Res 256x256 Sobel + ETF + Continuous Ballpoint Scribble ----------

    @Test
    fun `highResField NEGATIVE pure white image produces zero darkness and zero strokes`() {
        val w = 64
        val h = 64
        val white = IntArray(w * h) { 0xFFFFFFFF.toInt() }
        val field = com.example.composition.HighResField.fromArgb(white, w, h, targetSize = 128)
        assertTrue("Gambar putih bersih harus menghasilkan darkness 0", field.darkness.all { it == 0f })

        val plan = com.example.composition.ContinuousScribbleTracer.traceFromField(
            field = field,
            theme = "Uji negatif putih bersih",
            budgetMode = com.example.domain.DrawBudgetMode.KLEKI_ULTRA,
            seed = 7
        )
        assertEquals("Target putih tidak boleh digambar", 0, plan.executableStrokes.size)
        assertEquals(0f, plan.errorBefore, 0.0001f)
        assertEquals(0f, plan.errorAfter, 0.0001f)
    }

    @Test
    fun `continuous scribble tracer stays in 0-50 bounds, lowers error, and scales with Kleki Ultra`() {
        val w = 96
        val h = 96
        val px = IntArray(w * h) { 0xFFF5F2EB.toInt() }
        // Buat bentuk kepala & bahu gelap kontras tinggi dengan highlight wajah putih
        for (y in 0 until h) {
            for (x in 0 until w) {
                val dx = (x - 48) / 22f
                val dy = (y - 34) / 24f
                val inHead = dx * dx + dy * dy <= 1f
                val inRobe = y in 52..88 && kotlin.math.abs(x - 48) <= (14 + (y - 52) * 0.65f)
                val inHighlight = kotlin.math.abs(x - 42) <= 6 && y in 26..40
                if (inHighlight) {
                    px[y * w + x] = 0xFFFFFFFF.toInt()
                } else if (inHead || inRobe) {
                    val shade = if (y < 46 && x > 44) 24 else 48
                    px[y * w + x] = (0xFF shl 24) or (shade shl 16) or (shade shl 8) or shade
                }
            }
        }
        val field = com.example.composition.HighResField.fromArgb(px, w, h, targetSize = 128)
        val fast = com.example.composition.ContinuousScribbleTracer.traceFromField(
            field = field,
            theme = "Uji kontras",
            budgetMode = com.example.domain.DrawBudgetMode.FAST_60S,
            seed = 11
        )
        val ultra = com.example.composition.ContinuousScribbleTracer.traceFromField(
            field = field,
            theme = "Uji kontras",
            budgetMode = com.example.domain.DrawBudgetMode.KLEKI_ULTRA,
            seed = 11
        )
        assertTrue("Harus ada stroke pada target gelap", ultra.executableStrokes.isNotEmpty())
        assertTrue("Kleki Ultra harus >= 60s", ultra.executableStrokes.size >= fast.executableStrokes.size)
        assertTrue("Error akhir (${ultra.errorAfter}) wajib < error awal (${ultra.errorBefore})", ultra.errorAfter < ultra.errorBefore)
        assertTrue(
            "Semua titik stroke wajib berada di grid 0..50",
            ultra.executableStrokes.all { s -> s.points.all { it.x in 0f..50f && it.y in 0f..50f } }
        )
    }

    @Test
    fun `scan canvas masuk akal auto-konfirmasi, canvas kecil tetap belum`() {
        // Scan dari pill cukup: tidak bolak-balik aplikasi untuk validasi.
        val scan = CalibrationMap(canvas = NormalizedRect(0f, 0.10416666f, 1f, 1f))
        assertTrue(CalibrationMap().mergedWithScan(scan).isReadyForExecution)
        assertTrue(scan.autoConfirmedIfReasonable().confirmedByUser)
        // Canvas serpihan deteksi: tetap belum terkonfirmasi.
        val tiny = CalibrationMap(canvas = NormalizedRect(0.4f, 0.4f, 0.55f, 0.55f))
        assertFalse(CalibrationMap().mergedWithScan(tiny).confirmedByUser)
        assertFalse(tiny.autoConfirmedIfReasonable().isReadyForExecution)
        assertFalse(CalibrationMap().autoConfirmedIfReasonable().confirmedByUser)
    }

    @Test
    fun `alasan blokir Gambar overlay spesifik dan null bila siap`() {
        val ready = CalibrationMap(
            canvas = NormalizedRect(0.1f, 0.2f, 0.9f, 0.8f), confirmedByUser = true
        )
        assertNull(overlayDrawBlockReason(true, 10, ready, serviceConnected = true))
        assertTrue(
            overlayDrawBlockReason(true, 10, ready.copy(confirmedByUser = false), true)!!
                .contains("Simpan")
        )
        assertTrue(overlayDrawBlockReason(false, 0, ready, true)!!.contains("rencana"))
        assertTrue(overlayDrawBlockReason(true, 10, CalibrationMap(), true)!!.contains("Scan"))
        assertTrue(overlayDrawBlockReason(true, 10, ready, false)!!.contains("Accessibility"))
    }

    // ---------- Pembatasan Region Gambar (positif & negatif) ----------

    @Test
    fun `draw region defaults to full canvas, preserves across scan, and rejects out-of-region strokes cleanly`() {
        val base = CalibrationMap(
            canvas = NormalizedRect(0.1f, 0.1f, 0.9f, 0.9f),
            confirmedByUser = true
        )
        assertFalse(base.drawRegionEnabled)
        assertNull(base.activeGridBounds())
        assertEquals("Penuh", base.regionSummaryLabel())

        // Aktifkan preset Tengah -> grid [X:10..40, Y:10..40]
        val centerRestricted = base.copy(
            drawRegionEnabled = true,
            allowedDrawRegion = com.example.domain.DrawRegionPreset.CENTER.rect
        )
        val bounds = centerRestricted.activeGridBounds()
        assertNotNull(bounds)
        assertEquals(10f, bounds!!.minX, 0.01f)
        assertEquals(40f, bounds.maxX, 0.01f)
        assertEquals("Tengah", centerRestricted.regionSummaryLabel())

        // Scan ulang harus mempertahankan region aktif
        val scanned = CalibrationMap(canvas = NormalizedRect(0.08f, 0.12f, 0.92f, 0.88f))
        val merged = centerRestricted.mergedWithScan(scanned)
        assertTrue(merged.drawRegionEnabled)
        assertEquals("Tengah", merged.regionSummaryLabel())

        // Konversi kotak layar ke region relatif canvas
        val rel = base.screenRegionToCanvasRelative(NormalizedRect(0.1f, 0.1f, 0.5f, 0.5f))
        assertNotNull(rel)
        assertEquals(0f, rel!!.left, 0.01f)
        assertEquals(0.5f, rel.right, 0.01f)

        // Validator POSITIVE: stroke di dalam [10..40, 10..40]
        val insideCmd = RawStrokeCommand(
            points = listOf(GridPoint(15f, 15f), GridPoint(35f, 35f)),
            phase = "CONTOUR",
            region = "center_obj",
            targetValue = 0.8f,
            directionDeg = 45f,
            reason = "Stroke di dalam region tengah"
        )
        val okRes = StrokeValidator.validateBatch(listOf(insideCmd), macroFormsReady = true, allowedGridBounds = bounds)
        assertTrue(okRes.issues.isEmpty())
        assertEquals(1, okRes.validStrokes.size)

        // Validator NEGATIVE: stroke di luar [10..40, 10..40] wajib ditolak dengan alasan jelas
        val outsideCmd = RawStrokeCommand(
            points = listOf(GridPoint(2f, 15f), GridPoint(18f, 15f)),
            phase = "CONTOUR",
            region = "left_edge",
            targetValue = 0.8f,
            directionDeg = 0f,
            reason = "Stroke keluar ke kiri region"
        )
        val badRes = StrokeValidator.validateBatch(listOf(outsideCmd), macroFormsReady = true, allowedGridBounds = bounds)
        assertTrue(badRes.validStrokes.isEmpty())
        assertTrue(badRes.issues.any { it.message.contains("luar region gambar aktif") && it.message.contains("10..40") })

        // SafetyGuard checkStroke & checkTap juga memblokir luar region, sambil tetap menjaga zona terlarang
        val badStroke = ValidatedStroke(
            id = "out_reg",
            points = listOf(GridPoint(2f, 20f), GridPoint(15f, 20f)),
            phase = DrawPhase.CONTOUR,
            decision = StrokeDecision("out", 0.8f, 0f, "Keluar region"),
            internalOnly = false,
            widthGrid = 0.5f,
            pressure = 0.8f
        )
        val guardStroke = SafetyGuard.checkStroke(badStroke, centerRestricted)
        assertTrue(guardStroke is SafetyVerdict.Blocked)
        assertTrue((guardStroke as SafetyVerdict.Blocked).reason.contains("region gambar aktif"))

        val guardTapOut = SafetyGuard.checkTap(NormalizedPoint(0.15f, 0.5f), centerRestricted, targetLabel = "canvas")
        assertTrue(guardTapOut is SafetyVerdict.Blocked)

        val guardTapForbidden = SafetyGuard.checkTap(NormalizedPoint(0.5f, 0.5f), centerRestricted, targetLabel = "Submit")
        assertTrue(guardTapForbidden is SafetyVerdict.Blocked)
    }


    @Test
    fun windowOcclusion_blackoutAndPause() {
        val browser = com.example.execution.ScreenWindow(0f,0f,1f,1f,true,false,false,1)
        val bubble = com.example.execution.ScreenWindow(0.8f,0.1f,0.95f,0.25f,false,true,true,2)
        val otherFloat = com.example.execution.ScreenWindow(0.1f,0.4f,0.5f,0.6f,false,false,true,3)
        val wins = listOf(browser, bubble, otherFloat)
        assertEquals(1, com.example.execution.WindowOcclusion.targetWindow(wins)?.windowId)
        // semua selain target ditutup hitam di screenshot
        assertEquals(setOf(2,3), com.example.execution.WindowOcclusion.blackoutRects(wins).map{it.windowId}.toSet())
        val canvas = NormalizedRect(0f,0.2f,1f,0.9f)
        // floating pihak lain di atas canvas -> jeda stroke
        assertTrue(com.example.execution.WindowOcclusion.occludesCanvas(wins, canvas))
        // hanya pill sendiri -> tidak jeda selamanya
        assertTrue(!com.example.execution.WindowOcclusion.occludesCanvas(listOf(browser,bubble), canvas))
        // floating di luar canvas -> tidak jeda
        val outside = com.example.execution.ScreenWindow(0.1f,0.0f,0.5f,0.1f,false,false,true,4)
        assertTrue(!com.example.execution.WindowOcclusion.occludesCanvas(listOf(browser,outside), canvas))
    }
}
