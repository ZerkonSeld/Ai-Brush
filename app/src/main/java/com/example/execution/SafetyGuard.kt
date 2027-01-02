package com.example.execution

import com.example.domain.CalibrationMap
import com.example.domain.NormalizedPoint
import com.example.domain.NormalizedRect
import com.example.domain.ValidatedStroke
import java.util.Locale

sealed class SafetyVerdict {
    data object Allowed : SafetyVerdict()
    data class Blocked(val reason: String) : SafetyVerdict()
}

/**
 * Guardrail keras:
 * - Tidak pernah mengetuk di luar canvas yang sudah dikonfirmasi pengguna.
 * - Tidak pernah menyentuh zona terlarang atau tombol Submit, Go Back, Sampah, Toko, Berbayar.
 * - Tidak pernah mengeksekusi stroke scaffold internal.
 */
object SafetyGuard {

    private val FORBIDDEN_LABELS = listOf(
        "submit",
        "done",
        "selesai",
        "finish",
        "kirim",
        "go back",
        "back",
        "kembali",
        "exit",
        "keluar",
        "trash",
        "delete",
        "hapus",
        "sampah",
        "clear",
        "bin",
        "shop",
        "store",
        "toko",
        "buy",
        "beli",
        "pay",
        "bayar",
        "paid",
        "berbayar",
        "robux",
        "premium",
        "vip",
        "upgrade"
    )

    fun isLabelForbidden(label: String?): Boolean {
        if (label.isNullOrBlank()) return false
        val normalized = label.trim().lowercase(Locale.ROOT)
        return FORBIDDEN_LABELS.any { token ->
            normalized == token || normalized.contains(token)
        }
    }

    fun checkTap(
        point: NormalizedPoint,
        calibration: CalibrationMap,
        targetLabel: String? = null
    ): SafetyVerdict {
        if (isLabelForbidden(targetLabel)) {
            return SafetyVerdict.Blocked("Label terlarang terdeteksi: '$targetLabel'")
        }
        if (!calibration.confirmedByUser) {
            return SafetyVerdict.Blocked("Kalibrasi belum dikonfirmasi pengguna")
        }
        val canvas = calibration.canvas
            ?: return SafetyVerdict.Blocked("Area canvas tidak terdeteksi (null)")
        if (point.x !in 0f..1f || point.y !in 0f..1f) {
            return SafetyVerdict.Blocked("Koordinat di luar layar")
        }
        if (!canvas.contains(point.x, point.y)) {
            return SafetyVerdict.Blocked("Titik (${point.x}, ${point.y}) di luar area canvas")
        }
        val activeRegion = calibration.screenAllowedDrawRect()
        if (activeRegion != null && !activeRegion.contains(point.x, point.y)) {
            val range = calibration.activeGridBounds()?.formatRange() ?: "terpilih"
            return SafetyVerdict.Blocked("Titik (${String.format(Locale.US, "%.2f", point.x)}, ${String.format(Locale.US, "%.2f", point.y)}) di luar region gambar aktif $range")
        }
        val hitForbidden = calibration.forbiddenZones.firstOrNull { it.contains(point.x, point.y) }
        if (hitForbidden != null) {
            return SafetyVerdict.Blocked("Titik berada di zona tombol terlarang")
        }
        return SafetyVerdict.Allowed
    }

    fun checkStroke(
        stroke: ValidatedStroke,
        calibration: CalibrationMap
    ): SafetyVerdict {
        if (stroke.internalOnly || stroke.phase.isInternalOnly) {
            return SafetyVerdict.Blocked("Stroke scaffold internal (${stroke.phase}) dilarang digambar ke canvas final")
        }
        if (!calibration.confirmedByUser) {
            return SafetyVerdict.Blocked("Kalibrasi belum dikonfirmasi pengguna")
        }
        val canvas = calibration.canvas
            ?: return SafetyVerdict.Blocked("Area canvas belum terkalibrasi (null)")
        if (stroke.points.size < 2) {
            return SafetyVerdict.Blocked("Stroke memiliki kurang dari 2 titik")
        }
        val gridBounds = calibration.activeGridBounds()
        for (p in stroke.points) {
            val nx = canvas.left + (p.x / 50f) * canvas.width
            val ny = canvas.top + (p.y / 50f) * canvas.height
            if (!canvas.contains(nx, ny)) {
                return SafetyVerdict.Blocked("Titik stroke keluar dari batas canvas")
            }
            if (gridBounds != null && !gridBounds.contains(p.x, p.y)) {
                return SafetyVerdict.Blocked(
                    "Titik stroke (${String.format(Locale.US, "%.1f", p.x)}, ${String.format(Locale.US, "%.1f", p.y)}) di luar region gambar aktif ${gridBounds.formatRange()}"
                )
            }
            if (calibration.forbiddenZones.any { it.contains(nx, ny) }) {
                return SafetyVerdict.Blocked("Jalur stroke melintasi zona tombol terlarang")
            }
        }
        return SafetyVerdict.Allowed
    }

    fun checkToolTap(
        point: NormalizedPoint,
        calibration: CalibrationMap,
        toolName: String
    ): SafetyVerdict {
        if (isLabelForbidden(toolName)) {
            return SafetyVerdict.Blocked("Alat/label '$toolName' terlarang untuk diketuk AI.")
        }
        if (!calibration.confirmedByUser) {
            return SafetyVerdict.Blocked("Kalibrasi belum dikonfirmasi pengguna.")
        }
        if (point.x !in 0f..1f || point.y !in 0f..1f) {
            return SafetyVerdict.Blocked("Koordinat alat di luar batas layar.")
        }
        if (calibration.forbiddenZones.any { it.contains(point.x, point.y) }) {
            return SafetyVerdict.Blocked("Posisi alat '$toolName' berada di dalam zona terlarang.")
        }
        return SafetyVerdict.Allowed
    }

    fun filterForbiddenZones(
        zones: List<NormalizedRect>,
        canvas: NormalizedRect
    ): Boolean = zones.none { it.intersects(canvas) && it.width > canvas.width * 0.5f }
}
