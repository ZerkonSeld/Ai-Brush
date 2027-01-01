package com.example.composition

import com.example.domain.ValidatedStroke
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class CommitResult(
    val accepted: Boolean,
    val errorBefore: Float,
    val errorAfter: Float,
    val nextGrid: DarknessGrid,
    val reason: String
)

/**
 * Simulasi internal sebelum stroke dikomit ke rencana eksekusi.
 * Aturan keras: stroke dikomit HANYA bila error terhadap target turun!
 */
object StrokeSimulator {

    /**
     * Rasterisasi stroke ke salinan grid internal 50x50.
     * Tidak pernah menggambar stroke internalOnly ke simulasi akhir.
     */
    fun rasterize(
        base: DarknessGrid,
        strokes: List<ValidatedStroke>,
        inkScale: Float = 0.28f
    ): DarknessGrid {
        val next = base.copy()
        for (stroke in strokes) {
            if (stroke.internalOnly || stroke.phase.isInternalOnly) continue
            val pts = stroke.points
            if (pts.size < 2) continue
            val radius = (stroke.widthGrid * 0.58f).coerceAtLeast(0.28f)
            val inkStrength = (stroke.pressure * inkScale).coerceIn(0.05f, 0.55f)
            for (i in 0 until pts.lastIndex) {
                drawCapsule(
                    grid = next,
                    x0 = pts[i].x,
                    y0 = pts[i].y,
                    x1 = pts[i + 1].x,
                    y1 = pts[i + 1].y,
                    radius = radius,
                    ink = inkStrength
                )
            }
        }
        return next
    }

    /**
     * Gate komit ketat: kembalikan accepted=true HANYA jika MSE turun.
     */
    fun tryCommit(
        current: DarknessGrid,
        target: DarknessGrid,
        candidates: List<ValidatedStroke>,
        minImprovement: Float = 0.00001f
    ): CommitResult {
        val executable = candidates.filter { !it.internalOnly && !it.phase.isInternalOnly }
        if (executable.isEmpty()) {
            val err = current.meanSquaredError(target)
            return CommitResult(
                accepted = false,
                errorBefore = err,
                errorAfter = err,
                nextGrid = current,
                reason = "Tidak ada stroke non-internal untuk dikomit."
            )
        }

        val errBefore = current.meanSquaredError(target)
        val trial = rasterize(current, executable)
        val errAfter = trial.meanSquaredError(target)

        return if (errAfter < errBefore - minImprovement) {
            CommitResult(
                accepted = true,
                errorBefore = errBefore,
                errorAfter = errAfter,
                nextGrid = trial,
                reason = "Error turun dari ${"%.5f".format(errBefore)} ke ${"%.5f".format(errAfter)}."
            )
        } else {
            CommitResult(
                accepted = false,
                errorBefore = errBefore,
                errorAfter = errAfter,
                nextGrid = current,
                reason = "Ditolak: error tidak turun (${"%.5f".format(errBefore)} -> ${"%.5f".format(errAfter)})."
            )
        }
    }

    private fun drawCapsule(
        grid: DarknessGrid,
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
        radius: Float,
        ink: Float
    ) {
        val minX = floor(min(x0, x1) - radius).toInt().coerceIn(0, grid.size - 1)
        val maxX = ceil(max(x0, x1) + radius).toInt().coerceIn(0, grid.size - 1)
        val minY = floor(min(y0, y1) - radius).toInt().coerceIn(0, grid.size - 1)
        val maxY = ceil(max(y0, y1) + radius).toInt().coerceIn(0, grid.size - 1)

        val dx = x1 - x0
        val dy = y1 - y0
        val segLenSq = dx * dx + dy * dy

        for (gy in minY..maxY) {
            for (gx in minX..maxX) {
                val px = gx + 0.5f
                val py = gy + 0.5f
                val t = if (segLenSq < 0.0001f) 0f else {
                    (((px - x0) * dx + (py - y0) * dy) / segLenSq).coerceIn(0f, 1f)
                }
                val cx = x0 + t * dx
                val cy = y0 + t * dy
                val dist = hypot(px - cx, py - cy)
                if (dist <= radius) {
                    val falloff = 1f - (dist / radius) * 0.65f
                    grid.addInk(gx, gy, ink * falloff)
                }
            }
        }
    }
}
