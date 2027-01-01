package com.example.composition

import com.example.domain.DecisionLogEntry
import com.example.domain.DrawBudgetMode
import com.example.domain.DrawPhase
import com.example.domain.ExecutionPlan
import com.example.domain.GridPoint
import com.example.domain.RawStrokeCommand
import com.example.domain.RegionBox
import com.example.domain.RegionDeficit
import com.example.domain.ValidatedStroke
import com.example.validation.StrokeValidator
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Mesin inti Decision Loop (Compositional Neural Painter + Hydrogen Brush):
 * 1. Compositor memilih SATU region berikutnya dari defisit kegelapan terbesar.
 * 2. Painter melacak streamline melengkung dengan integrasi RK2 (midpoint) mengikuti
 *    arah bentuk (angleFieldDeg) dan berhenti tepat di batas area terang!
 * 3. Renderer mencoba di simulasi internal; komit HANYA bila error terhadap target turun.
 * 4. Anggaran stroke mengikuti mode timer (60s / 120s / Detail Penuh).
 */
object ScribbleEngine {

    fun buildFallbackPlan(
        theme: String,
        seed: Int = 42,
        budgetMode: DrawBudgetMode = DrawBudgetMode.BALANCED_120S
    ): ExecutionPlan {
        val rng = Random(seed)
        val field = TargetFieldGenerator.buildForTheme(theme)
        val target = field.darkness
        var currentGrid = DarknessGrid()
        val initialError = currentGrid.meanSquaredError(target)

        val committedStrokes = mutableListOf<ValidatedStroke>()
        val decisionLogs = mutableListOf<DecisionLogEntry>()
        var stepIdx = 0

        // 1. Validasi Scaffold Internal (disimpan TERPISAH, TIDAK PERNAH digambar ke canvas final!)
        val scaffoldResult = StrokeValidator.validateBatch(
            commands = field.internalScaffoldRaw,
            macroFormsReady = false,
            allowInternalScaffold = true,
            idPrefix = "scaffold"
        )
        val internalScaffold = scaffoldResult.internalScaffold

        // 2. GESTURE
        stepIdx = commitStage(
            rawCommands = field.gestureRaw,
            phase = DrawPhase.GESTURE,
            macroFormsReady = false,
            currentGrid = currentGrid,
            targetGrid = target,
            stepStart = stepIdx,
            idPrefix = "gesture",
            diagnosis = "Menetapkan arah gestur dan massa besar sebelum outline.",
            committedOut = committedStrokes,
            logsOut = decisionLogs,
            onGridUpdated = { currentGrid = it }
        )

        // 3. CONTOUR / OUTLINE
        stepIdx = commitStage(
            rawCommands = field.contourRaw,
            phase = DrawPhase.CONTOUR,
            macroFormsReady = false,
            currentGrid = currentGrid,
            targetGrid = target,
            stepStart = stepIdx,
            idPrefix = "contour",
            diagnosis = "Membangun kontur utama untuk mengunci proporsi dan menjaga wajah tetap terang.",
            committedOut = committedStrokes,
            logsOut = decisionLogs,
            onGridUpdated = { currentGrid = it },
            forceAcceptAccents = true
        )

        // 4. SHADING — Compositional Neural Painter + Hydrogen Brush RK2 streamline loop
        val suppressedRegions = mutableMapOf<String, Int>()
        var shadingStrokeSeq = 0
        val minRegionDeficit = when (budgetMode) {
            DrawBudgetMode.FAST_60S -> 0.08f
            DrawBudgetMode.BALANCED_120S -> 0.048f
            DrawBudgetMode.FULL_DETAIL -> 0.028f
            DrawBudgetMode.KLEKI_ULTRA -> 0.022f
        }

        for (iter in 0 until budgetMode.maxShadingIterations) {
            if (committedStrokes.size >= budgetMode.maxStrokesCap) break

            val deficits = currentGrid.computeDeficits(
                target = target,
                angleFieldDeg = field.angleFieldDeg,
                cellSize = 5,
                minDeficit = minRegionDeficit
            ).filter { (suppressedRegions[it.box.id] ?: 0) < 4 }

            if (deficits.isEmpty()) break

            val focus: RegionDeficit = deficits.first()
            val candidateRaw = traceFormFollowingStrokes(focus, target, field.angleFieldDeg, budgetMode, rng)
            val validation = StrokeValidator.validateBatch(
                commands = candidateRaw,
                macroFormsReady = false,
                allowInternalScaffold = false,
                idPrefix = "shade_${shadingStrokeSeq++}"
            )
            if (validation.validStrokes.isEmpty()) {
                suppressedRegions[focus.box.id] = (suppressedRegions[focus.box.id] ?: 0) + 1
                continue
            }

            // Gate simulasi internal: komit HANYA bila error MSE terhadap target turun
            val commit = StrokeSimulator.tryCommit(currentGrid, target, validation.validStrokes, minImprovement = 0.000002f)
            if (iter < 140 || commit.accepted) {
                decisionLogs.add(
                    DecisionLogEntry(
                        stepIndex = stepIdx++,
                        phase = DrawPhase.SHADING,
                        diagnosis = "Defisit ${"%.2f".format(focus.deficit)} di ${focus.box.id} (kini ${"%.2f".format(focus.currentDarkness)} vs target ${"%.2f".format(focus.targetDarkness)}).",
                        focusRegion = focus.box,
                        targetValue = focus.targetDarkness,
                        directionDeg = focus.preferredAngleDeg,
                        reason = commit.reason,
                        accepted = commit.accepted,
                        errorBefore = commit.errorBefore,
                        errorAfter = commit.errorAfter,
                        strokeCount = validation.validStrokes.size
                    )
                )
            }
            if (commit.accepted) {
                currentGrid = commit.nextGrid
                committedStrokes.addAll(validation.validStrokes)
                val updatedMean = currentGrid.regionMean(focus.box)
                if (focus.targetDarkness - updatedMean < minRegionDeficit) {
                    suppressedRegions[focus.box.id] = 99
                }
            } else {
                suppressedRegions[focus.box.id] = (suppressedRegions[focus.box.id] ?: 0) + 1
            }
        }

        // 5. Bentuk besar sudah terbentuk — sekarang DETAIL baru diizinkan!
        val finalErrorBeforeDetail = currentGrid.meanSquaredError(target)
        val macroFormsReady = finalErrorBeforeDetail < initialError * 0.72f || committedStrokes.size >= 36

        if (macroFormsReady) {
            stepIdx = commitStage(
                rawCommands = field.detailRaw,
                phase = DrawPhase.DETAIL,
                macroFormsReady = true,
                currentGrid = currentGrid,
                targetGrid = target,
                stepStart = stepIdx,
                idPrefix = "detail",
                diagnosis = "Bentuk besar sudah terverifikasi; menambahkan aksen detail mata, hidung, kumis, dan ujung janggut.",
                committedOut = committedStrokes,
                logsOut = decisionLogs,
                onGridUpdated = { currentGrid = it },
                forceAcceptAccents = true
            )
        }

        val finalError = currentGrid.meanSquaredError(target)

        return ExecutionPlan(
            theme = theme,
            strokes = committedStrokes,
            internalScaffold = internalScaffold,
            decisionLogs = decisionLogs,
            errorBefore = initialError,
            errorAfter = finalError,
            isAiGenerated = false,
            sourceLabel = "BUKAN AI — Cadangan Prosedural",
            macroFormsReady = macroFormsReady,
            budgetMode = budgetMode
        )
    }

    /**
     * Hydrogen Brush Streamline Tracer (RK2 midpoint integration):
     * - Midtone: 1 garis halus searah kontur.
     * - Bayangan dalam: 2 lapis termasuk cross-contour lembut.
     * - Area terang (< 0.14): 0 stroke (kertas putih bersih!).
     */
    private fun traceFormFollowingStrokes(
        focus: RegionDeficit,
        target: DarknessGrid,
        angleFieldDeg: FloatArray,
        budgetMode: DrawBudgetMode,
        rng: Random
    ): List<RawStrokeCommand> {
        val box = focus.box
        var bestX = (box.minX + box.maxX) * 0.5f
        var bestY = (box.minY + box.maxY) * 0.5f
        var bestVal = -1f
        for (attempt in 0 until 8) {
            val rx = box.minX + rng.nextFloat() * (box.maxX - box.minX).coerceAtLeast(1)
            val ry = box.minY + rng.nextFloat() * (box.maxY - box.minY).coerceAtLeast(1)
            val tv = target.get(rx.toInt().coerceIn(0, 49), ry.toInt().coerceIn(0, 49))
            if (tv > bestVal) {
                bestVal = tv
                bestX = rx
                bestY = ry
            }
        }

        if (bestVal < 0.14f) return emptyList()
        val threshold = (bestVal * 0.34f).coerceIn(0.14f, 0.30f)

        val result = mutableListOf<RawStrokeCommand>()
        val passes = when {
            (budgetMode == DrawBudgetMode.FULL_DETAIL || budgetMode == DrawBudgetMode.KLEKI_ULTRA) && bestVal > 0.62f && focus.deficit > 0.25f -> 2
            focus.deficit > 0.35f && bestVal > 0.55f -> 2
            else -> 1
        }
        val maxSteps = when (budgetMode) {
            DrawBudgetMode.FAST_60S -> 9
            DrawBudgetMode.BALANCED_120S -> 8
            DrawBudgetMode.FULL_DETAIL -> 7
            DrawBudgetMode.KLEKI_ULTRA -> 6
        }

        for (p in 0 until passes) {
            val jitterX = if (p == 0) 0f else (rng.nextFloat() - 0.5f) * 1.4f
            val jitterY = if (p == 0) 0f else (rng.nextFloat() - 0.5f) * 1.4f
            val sx = (bestX + jitterX).coerceIn(1f, 49f)
            val sy = (bestY + jitterY).coerceIn(1f, 49f)

            val angleOffset = if (p == 1 && bestVal > 0.62f) {
                (if (rng.nextBoolean()) 22f else -22f)
            } else {
                (rng.nextFloat() - 0.5f) * 8f
            }

            val pts = integrateStreamlineRk2(
                startX = sx,
                startY = sy,
                target = target,
                angleFieldDeg = angleFieldDeg,
                angleOffsetDeg = angleOffset,
                minTargetDarkness = threshold,
                stepLen = 0.80f,
                maxStepsEachWay = maxSteps,
                wobble = (rng.nextFloat() - 0.5f) * 0.10f,
                rng = rng
            )

            if (pts.size < 3) continue
            val localAngle = angleFieldDeg[sy.toInt().coerceIn(0, 49) * 50 + sx.toInt().coerceIn(0, 49)]
            result.add(
                RawStrokeCommand(
                    points = pts,
                    phase = "SHADING",
                    region = box.id,
                    targetValue = bestVal.coerceIn(0f, 1f),
                    directionDeg = (localAngle + angleOffset).coerceIn(-360f, 360f),
                    reason = "RK2 streamline scribble (${budgetMode.label}) mengikuti kontur ${box.id}.",
                    widthGrid = (0.16f + bestVal * 0.20f).coerceIn(0.16f, 0.38f),
                    pressure = (0.40f + bestVal * 0.50f).coerceIn(0.38f, 0.92f)
                )
            )
        }
        return result
    }

    /** Integrasi Runge-Kutta orde 2 (midpoint) untuk kelengkungan scribble halus. */
    private fun integrateStreamlineRk2(
        startX: Float,
        startY: Float,
        target: DarknessGrid,
        angleFieldDeg: FloatArray,
        angleOffsetDeg: Float,
        minTargetDarkness: Float,
        stepLen: Float,
        maxStepsEachWay: Int,
        wobble: Float,
        rng: Random
    ): List<GridPoint> {
        fun sampleAngleRad(x: Float, y: Float, wavePhase: Float): Double {
            val ix = x.toInt().coerceIn(0, 49)
            val iy = y.toInt().coerceIn(0, 49)
            val base = angleFieldDeg[iy * 50 + ix] + angleOffsetDeg + sin(wavePhase) * 6.5f
            return Math.toRadians(base.toDouble())
        }

        fun march(sign: Float): List<GridPoint> {
            val pts = mutableListOf<GridPoint>()
            var cx = startX
            var cy = startY
            var phase = rng.nextFloat() * 6.28f
            for (i in 0 until maxStepsEachWay) {
                val a1 = sampleAngleRad(cx, cy, phase)
                val midX = (cx + sign * cos(a1).toFloat() * stepLen * 0.5f).coerceIn(0.6f, 49.4f)
                val midY = (cy + sign * sin(a1).toFloat() * stepLen * 0.5f).coerceIn(0.6f, 49.4f)
                val a2 = sampleAngleRad(midX, midY, phase + sign * 0.25f)
                val nx = cx + sign * cos(a2).toFloat() * stepLen
                val ny = cy + sign * sin(a2).toFloat() * stepLen
                if (nx !in 0.6f..49.4f || ny !in 0.6f..49.4f) break
                if (target.get(nx.toInt(), ny.toInt()) < minTargetDarkness) break
                pts.add(GridPoint(nx, ny))
                cx = nx
                cy = ny
                phase += sign * (0.48f + wobble)
            }
            return pts
        }

        val backward = march(-1f)
        val forward = march(1f)
        val out = ArrayList<GridPoint>(backward.size + 1 + forward.size)
        for (i in backward.lastIndex downTo 0) out.add(backward[i])
        out.add(GridPoint(startX, startY))
        out.addAll(forward)
        return out
    }

    private fun commitStage(
        rawCommands: List<RawStrokeCommand>,
        phase: DrawPhase,
        macroFormsReady: Boolean,
        currentGrid: DarknessGrid,
        targetGrid: DarknessGrid,
        stepStart: Int,
        idPrefix: String,
        diagnosis: String,
        committedOut: MutableList<ValidatedStroke>,
        logsOut: MutableList<DecisionLogEntry>,
        onGridUpdated: (DarknessGrid) -> Unit,
        forceAcceptAccents: Boolean = false
    ): Int {
        val result = StrokeValidator.validateBatch(
            commands = rawCommands,
            macroFormsReady = macroFormsReady,
            allowInternalScaffold = false,
            idPrefix = idPrefix
        )
        var grid = currentGrid
        var step = stepStart
        val focus = RegionBox(phase.name, 0, 0, 50, 50)
        if (result.validStrokes.isNotEmpty()) {
            val commit = StrokeSimulator.tryCommit(grid, targetGrid, result.validStrokes)
            val shouldAccept = commit.accepted || forceAcceptAccents
            if (shouldAccept) {
                grid = if (commit.accepted) commit.nextGrid else StrokeSimulator.rasterize(grid, result.validStrokes)
                committedOut.addAll(result.validStrokes)
                onGridUpdated(grid)
            }
            logsOut.add(
                DecisionLogEntry(
                    stepIndex = step++,
                    phase = phase,
                    diagnosis = diagnosis,
                    focusRegion = focus,
                    targetValue = result.validStrokes.first().decision.targetValue,
                    directionDeg = result.validStrokes.first().decision.directionDeg,
                    reason = if (commit.accepted) commit.reason else "Garis struktur/detail dipertahankan pada tahap ${phase.displayName}.",
                    accepted = shouldAccept,
                    errorBefore = commit.errorBefore,
                    errorAfter = commit.errorAfter,
                    strokeCount = result.validStrokes.size
                )
            )
        }
        return step
    }
}
