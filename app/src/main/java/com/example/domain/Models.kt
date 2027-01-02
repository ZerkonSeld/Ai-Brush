package com.example.domain

enum class DrawArtStyle(val label: String) {
    INK_REALISM("Ink Realis"),
    BALLPOINT_HATCH("Ballpoint Arsir")
}

enum class PreviewDisplayMode(val label: String) {
    FINAL("Preview"),
    TARGET("Target"),
    ERROR_GRID("Error Grid")
}

/**
 * Tahap komposisi bertahap seperti manusia.

 * CONSTRUCTION selalu internalOnly = true dan dilarang digambar ke canvas final.
 * DETAIL dilarang sebelum bentuk besar (macroFormsReady) terverifikasi benar.
 */
enum class DrawPhase(
    val displayName: String,
    val order: Int,
    val isInternalOnly: Boolean = false
) {
    GESTURE("Gesture", 0, isInternalOnly = false),
    CONSTRUCTION("Konstruksi (Internal)", 1, isInternalOnly = true),
    PROPORTION("Proporsi", 2, isInternalOnly = false),
    CONTOUR("Contour / Outline", 3, isInternalOnly = false),
    SHADING("Arsiran / Shading", 4, isInternalOnly = false),
    DETAIL("Detail", 5, isInternalOnly = false)
}

/** Koordinat grid semantik 50x50. */
data class GridPoint(
    val x: Float,
    val y: Float
)

/** Kotak region fokus pada grid 50x50. */
data class RegionBox(
    val id: String,
    val minX: Int,
    val minY: Int,
    val maxX: Int,
    val maxY: Int
) {
    val width: Int get() = (maxX - minX).coerceAtLeast(0)
    val height: Int get() = (maxY - minY).coerceAtLeast(0)
}

data class NormalizedPoint(val x: Float, val y: Float)

data class NormalizedRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)

    fun contains(x: Float, y: Float): Boolean =
        x in left..right && y in top..bottom

    fun intersects(other: NormalizedRect): Boolean =
        left < other.right && right > other.left && top < other.bottom && bottom > other.top
}

/**
 * Keputusan tertulis wajib untuk setiap stroke.
 */
data class StrokeDecision(
    val region: String,
    val targetValue: Float,
    val directionDeg: Float,
    val reason: String
)

/** Stroke mentah hasil parser toleran sebelum validasi ketat. */
data class RawStrokeCommand(
    val points: List<GridPoint>,
    val phase: String?,
    val region: String?,
    val targetValue: Float?,
    val directionDeg: Float?,
    val reason: String?,
    val internalOnly: Boolean = false,
    val widthGrid: Float = 0.55f,
    val pressure: Float = 0.8f,
    /** false = pertahankan titik apa adanya (zigzag tajam/short stroke tidak dimuluskan). null = default smoothing. */
    val smoothing: Boolean? = null
)

/** Stroke yang sudah lolos validasi ketat pada grid 50x50. */
data class ValidatedStroke(
    val id: String,
    val points: List<GridPoint>,
    val phase: DrawPhase,
    val decision: StrokeDecision,
    val internalOnly: Boolean,
    val widthGrid: Float,
    val pressure: Float,
    val colorHex: Long = 0xFF17171CL
)

/** Batas region aktif pada grid 50x50 untuk pembatasan gambar agent. */
data class GridRegionBounds(
    val minX: Float,
    val minY: Float,
    val maxX: Float,
    val maxY: Float
) {
    fun contains(x: Float, y: Float, eps: Float = 0.05f): Boolean =
        x in (minX - eps)..(maxX + eps) && y in (minY - eps)..(maxY + eps)

    fun formatRange(): String {
        fun fmt(v: Float): String {
            val rounded = kotlin.math.round(v)
            return if (kotlin.math.abs(v - rounded) < 0.05f) {
                rounded.toInt().toString()
            } else {
                String.format(java.util.Locale.US, "%.1f", v)
            }
        }
        return "[X:${fmt(minX)}..${fmt(maxX)}, Y:${fmt(minY)}..${fmt(maxY)}]"
    }
}

/** Preset cepat area gambar relatif terhadap canvas terkalibrasi (0..1). */
enum class DrawRegionPreset(val label: String, val rect: NormalizedRect?) {
    FULL("Penuh", null),
    CENTER("Tengah", NormalizedRect(0.20f, 0.20f, 0.80f, 0.80f)),
    LEFT("Kiri", NormalizedRect(0.00f, 0.00f, 0.50f, 1.00f)),
    RIGHT("Kanan", NormalizedRect(0.50f, 0.00f, 1.00f, 1.00f)),
    TOP("Atas", NormalizedRect(0.00f, 0.00f, 1.00f, 0.50f)),
    BOTTOM("Bawah", NormalizedRect(0.00f, 0.50f, 1.00f, 1.00f))
}

/**
 * Hasil persepsi piksel screenshot.
 * Elemen yang tidak terlihat jelas WAJIB null (jangan menebak).
 */
data class CalibrationMap(
    val canvas: NormalizedRect? = null,
    val pencil: NormalizedPoint? = null,
    val colorPanel: NormalizedPoint? = null,
    val blackColor: NormalizedPoint? = null,
    val sizeSlider: NormalizedRect? = null,
    /** Slider opacity brush terkalibrasi pengguna; null = belum terdeteksi, jangan menebak. */
    val opacitySlider: NormalizedRect? = null,
    /** Tombol undo aplikasi target terkalibrasi pengguna; null = belum terdeteksi. */
    val undoButton: NormalizedPoint? = null,
    /** Tombol penghapus aplikasi target terkalibrasi pengguna (erase_region). */
    val eraserButton: NormalizedPoint? = null,
    /** Area palet kotak warna siap pakai terkalibrasi pengguna (set_color membaca pixel tiap kotak). */
    val colorPalette: NormalizedRect? = null,
    val paletteCols: Int = 8,
    val paletteRows: Int = 4,
    /** Track slider hue color picker terkalibrasi pengguna. */
    val hueSlider: NormalizedRect? = null,
    /** Kotak gelap-terang (saturation x value) color picker terkalibrasi pengguna. */
    val svBox: NormalizedRect? = null,
    /** Input hex warna terkalibrasi pengguna, bila aplikasi target punya. */
    val hexInput: NormalizedPoint? = null,
    /** Titik indikator warna aktif untuk verifikasi pixel sesudah set_color. */
    val colorIndicator: NormalizedPoint? = null,
    /** Profil kalibrasi ini milik package/orientasi apa; null = profil umum. */
    val profilePackage: String? = null,
    val profileOrientation: String? = null,
    val forbiddenZones: List<NormalizedRect> = emptyList(),
    val confirmedByUser: Boolean = false,
    val sourceWidth: Int = 0,
    val sourceHeight: Int = 0,
    val notes: List<String> = emptyList(),
    val drawRegionEnabled: Boolean = false,
    val allowedDrawRegion: NormalizedRect? = null
) {
    val hasReasonableCanvas: Boolean
        get() = canvas != null &&
            canvas.width >= 0.25f &&
            canvas.height >= 0.25f

    val isReadyForExecution: Boolean
        get() = confirmedByUser && canvas != null && canvas.width > 0.05f && canvas.height > 0.05f

    /** Region gambar ternormalisasi relatif terhadap canvas (0..1), atau null bila seluruh canvas aktif. */
    fun normalizedDrawRegionClamped(): NormalizedRect? {
        if (!drawRegionEnabled) return null
        val r = allowedDrawRegion ?: return null
        val l = minOf(r.left, r.right).coerceIn(0f, 0.92f)
        val t = minOf(r.top, r.bottom).coerceIn(0f, 0.92f)
        val ri = maxOf(r.left, r.right).coerceIn((l + 0.08f).coerceAtMost(1f), 1f)
        val b = maxOf(r.top, r.bottom).coerceIn((t + 0.08f).coerceAtMost(1f), 1f)
        return NormalizedRect(l, t, ri, b)
    }

    /** Batas grid 50x50 yang boleh digambar agent saat pembatasan region aktif; null = seluruh 0..50. */
    fun activeGridBounds(): GridRegionBounds? {
        val r = normalizedDrawRegionClamped() ?: return null
        if (r.left <= 0.005f && r.top <= 0.005f && r.right >= 0.995f && r.bottom >= 0.995f) {
            return null
        }
        return GridRegionBounds(
            minX = r.left * 50f,
            minY = r.top * 50f,
            maxX = r.right * 50f,
            maxY = r.bottom * 50f
        )
    }

    /** Petakan region gambar ke koordinat layar (0..1) berdasarkan canvas terkalibrasi. */
    fun screenAllowedDrawRect(): NormalizedRect? {
        val c = canvas ?: return null
        val r = normalizedDrawRegionClamped() ?: return null
        return NormalizedRect(
            left = c.left + r.left * c.width,
            top = c.top + r.top * c.height,
            right = c.left + r.right * c.width,
            bottom = c.top + r.bottom * c.height
        )
    }

    /** Konversi kotak koordinat layar (0..1) menjadi region relatif canvas (0..1); null bila di luar canvas / terlalu kecil. */
    fun screenRegionToCanvasRelative(screenRect: NormalizedRect): NormalizedRect? {
        val c = canvas ?: return null
        if (c.width <= 0.05f || c.height <= 0.05f) return null
        val sl = maxOf(minOf(screenRect.left, screenRect.right), c.left)
        val st = maxOf(minOf(screenRect.top, screenRect.bottom), c.top)
        val sr = minOf(maxOf(screenRect.left, screenRect.right), c.right)
        val sb = minOf(maxOf(screenRect.top, screenRect.bottom), c.bottom)
        val rl = ((sl - c.left) / c.width).coerceIn(0f, 1f)
        val rt = ((st - c.top) / c.height).coerceIn(0f, 1f)
        val rr = ((sr - c.left) / c.width).coerceIn(0f, 1f)
        val rb = ((sb - c.top) / c.height).coerceIn(0f, 1f)
        if ((rr - rl) < 0.08f || (rb - rt) < 0.08f) return null
        return NormalizedRect(rl, rt, rr, rb)
    }

    fun regionSummaryLabel(): String {
        val r = normalizedDrawRegionClamped() ?: return DrawRegionPreset.FULL.label
        val matched = DrawRegionPreset.entries.firstOrNull { p ->
            p.rect != null && p.rect.approxEquals(r, tolerance = 0.025f)
        }
        if (matched != null) return matched.label
        val g = activeGridBounds() ?: return DrawRegionPreset.FULL.label
        return "${g.minX.toInt()}..${g.maxX.toInt()},${g.minY.toInt()}..${g.maxY.toInt()}"
    }
}

/** Canvas hasil scan dianggap sama bila tiap tepi bergeser <= toleransi (fraksi layar). */
fun NormalizedRect.approxEquals(other: NormalizedRect, tolerance: Float = 0.03f): Boolean =
    kotlin.math.abs(left - other.left) <= tolerance &&
        kotlin.math.abs(top - other.top) <= tolerance &&
        kotlin.math.abs(right - other.right) <= tolerance &&
        kotlin.math.abs(bottom - other.bottom) <= tolerance

/**
 * Auto-konfirmasi canvas hasil scan yang masuk akal, supaya pengguna tidak
 * bolak-balik aplikasi/pill hanya untuk validasi. Zona terlarang tetap
 * diperiksa SafetyGuard per stroke; canvas kecil/ragu tetap belum terkonfirmasi.
 */
fun CalibrationMap.autoConfirmedIfReasonable(): CalibrationMap =
    if (!confirmedByUser && hasReasonableCanvas) copy(confirmedByUser = true) else this

/**
 * Gabung hasil scan ke kalibrasi aktif. Canvas terdeteksi yang masuk akal
 * langsung terkonfirmasi otomatis (scan dari pill cukup, tanpa ke aplikasi);
 * pengaturan region gambar aktif tetap dipertahankan.
 */
fun CalibrationMap.mergedWithScan(scanned: CalibrationMap): CalibrationMap =
    scanned.autoConfirmedIfReasonable().copy(
        // Marker alat yang sudah dikalibrasi pengguna tidak boleh hilang hanya
        // karena scan baru tidak mendeteksinya (scan hanya menemukan canvas).
        pencil = scanned.pencil ?: pencil,
        colorPanel = scanned.colorPanel ?: colorPanel,
        blackColor = scanned.blackColor ?: blackColor,
        sizeSlider = scanned.sizeSlider ?: sizeSlider,
        opacitySlider = scanned.opacitySlider ?: opacitySlider,
        undoButton = scanned.undoButton ?: undoButton,
        eraserButton = scanned.eraserButton ?: eraserButton,
        colorPalette = scanned.colorPalette ?: colorPalette,
        paletteCols = if (scanned.colorPalette != null) scanned.paletteCols else paletteCols,
        paletteRows = if (scanned.colorPalette != null) scanned.paletteRows else paletteRows,
        hueSlider = scanned.hueSlider ?: hueSlider,
        svBox = scanned.svBox ?: svBox,
        hexInput = scanned.hexInput ?: hexInput,
        colorIndicator = scanned.colorIndicator ?: colorIndicator,
        profilePackage = scanned.profilePackage ?: profilePackage,
        profileOrientation = scanned.profileOrientation ?: profileOrientation,
        forbiddenZones = if (scanned.forbiddenZones.isNotEmpty()) scanned.forbiddenZones else forbiddenZones,
        drawRegionEnabled = drawRegionEnabled,
        allowedDrawRegion = allowedDrawRegion
    )

/** Alasan spesifik tombol Gambar overlay tidak bisa jalan; null = boleh menggambar. */
fun overlayDrawBlockReason(
    hasPlan: Boolean,
    planStrokeCount: Int,
    calibration: CalibrationMap,
    serviceConnected: Boolean
): String? = when {
    !serviceConnected -> "Accessibility mati — aktifkan AI Brush di Pengaturan"
    !hasPlan || planStrokeCount <= 0 -> "Belum ada rencana — susun gambar dulu di Studio"
    calibration.canvas == null -> "Canvas belum terdeteksi — tekan Scan dulu"
    !calibration.confirmedByUser -> "Canvas OK — tekan Simpan dulu, lalu Gambar"
    !calibration.isReadyForExecution -> "Canvas terlalu kecil — Scan ulang"
    else -> null
}

/** Ringkasan IR scene + error grid untuk decision loop. */
data class SceneIR(
    val theme: String,
    val phase: DrawPhase,
    val macroFormsReady: Boolean,
    val meanError: Float,
    val maxDeficitRegion: RegionDeficit?,
    val topDeficits: List<RegionDeficit>,
    val committedStrokeCount: Int,
    val rejectedBatchCount: Int
)

data class RegionDeficit(
    val box: RegionBox,
    val currentDarkness: Float,
    val targetDarkness: Float,
    val deficit: Float,
    val preferredAngleDeg: Float
)

data class DecisionLogEntry(
    val stepIndex: Int,
    val phase: DrawPhase,
    val diagnosis: String,
    val focusRegion: RegionBox,
    val targetValue: Float,
    val directionDeg: Float,
    val reason: String,
    val accepted: Boolean,
    val errorBefore: Float,
    val errorAfter: Float,
    val strokeCount: Int,
    val repairAttempts: Int = 0
)

/**
 * Mode anggaran stroke agar pas dengan timer Roblox Speed Draw (60s/120s) atau kleki.com (Detail penuh).
 */
enum class DrawBudgetMode(
    val label: String,
    val maxShadingIterations: Int,
    val maxStrokesCap: Int,
    val gestureDurationScale: Float
) {
    FAST_60S("60s", maxShadingIterations = 140, maxStrokesCap = 95, gestureDurationScale = 0.65f),
    BALANCED_120S("120s", maxShadingIterations = 280, maxStrokesCap = 190, gestureDurationScale = 0.88f),
    FULL_DETAIL("Detail Penuh", maxShadingIterations = 520, maxStrokesCap = 360, gestureDurationScale = 1.0f),
    KLEKI_ULTRA("Kleki Ultra", maxShadingIterations = 900, maxStrokesCap = 1200, gestureDurationScale = 0.72f)
}

/**
 * Satu rencana eksekusi tunggal yang dipakai BERSAMA oleh Preview dan Accessibility Executor.
 */
data class ExecutionPlan(
    val theme: String,
    val strokes: List<ValidatedStroke>,
    val internalScaffold: List<ValidatedStroke>,
    val decisionLogs: List<DecisionLogEntry>,
    val errorBefore: Float,
    val errorAfter: Float,
    val isAiGenerated: Boolean,
    val sourceLabel: String,
    val macroFormsReady: Boolean,
    val budgetMode: DrawBudgetMode = DrawBudgetMode.BALANCED_120S,
    val widthPx: Int = 500,
    val heightPx: Int = 500
) {
    /** Stroke final yang aman dieksekusi: tidak pernah menyertakan scaffold internal. */
    val executableStrokes: List<ValidatedStroke>
        get() = strokes.filter { !it.internalOnly && !it.phase.isInternalOnly }

    fun phaseBreakdown(): Map<DrawPhase, Int> =
        executableStrokes.groupingBy { it.phase }.eachCount()
}

data class ProviderConfig(
    val baseUrl: String = DEFAULT_9ROUTER_URL,
    val apiKey: String = "",
    val model: String = ""
) {
    companion object {
        const val DEFAULT_9ROUTER_URL = "http://127.0.0.1:20128/v1"
    }
}

sealed class VisionCheckResult {
    data object Unknown : VisionCheckResult()
    data class Checking(val message: String) : VisionCheckResult()
    data class VisionCapable(val model: String, val latencyMs: Long, val replySummary: String) : VisionCheckResult()
    data class TextOnlyHonest(val model: String, val reason: String) : VisionCheckResult()
    data class Failed(val reason: String) : VisionCheckResult()
}

data class ExecutionStatus(
    val phase: DrawPhase = DrawPhase.GESTURE,
    val completedStrokes: Int = 0,
    val totalStrokes: Int = 0,
    val isRunning: Boolean = false,
    val isPaused: Boolean = false,
    val isStopped: Boolean = false,
    val statusMessage: String = "Siap"
) {
    val percent: Int
        get() = if (totalStrokes <= 0) 0 else ((completedStrokes * 100f) / totalStrokes).toInt().coerceIn(0, 100)
}
