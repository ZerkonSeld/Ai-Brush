package com.example.domain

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
    val pressure: Float = 0.8f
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
    val forbiddenZones: List<NormalizedRect> = emptyList(),
    val confirmedByUser: Boolean = false,
    val sourceWidth: Int = 0,
    val sourceHeight: Int = 0,
    val notes: List<String> = emptyList()
) {
    val isReadyForExecution: Boolean
        get() = confirmedByUser && canvas != null && canvas.width > 0.05f && canvas.height > 0.05f
}

/** Canvas hasil scan dianggap sama bila tiap tepi bergeser <= toleransi (fraksi layar). */
fun NormalizedRect.approxEquals(other: NormalizedRect, tolerance: Float = 0.03f): Boolean =
    kotlin.math.abs(left - other.left) <= tolerance &&
        kotlin.math.abs(top - other.top) <= tolerance &&
        kotlin.math.abs(right - other.right) <= tolerance &&
        kotlin.math.abs(bottom - other.bottom) <= tolerance

/** Canvas hasil scan masuk akal: cukup besar untuk digambar, bukan serpihan deteksi. */
val CalibrationMap.hasReasonableCanvas: Boolean
    get() = canvas != null && canvas.width >= 0.25f && canvas.height >= 0.25f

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
 * canvas kecil/ragu tetap belum terkonfirmasi.
 */
fun CalibrationMap.mergedWithScan(scanned: CalibrationMap): CalibrationMap =
    scanned.autoConfirmedIfReasonable()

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
