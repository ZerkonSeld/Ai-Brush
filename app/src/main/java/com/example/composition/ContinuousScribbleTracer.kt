package com.example.composition

import com.example.domain.DecisionLogEntry
import com.example.domain.DrawBudgetMode
import com.example.domain.DrawPhase
import com.example.domain.ExecutionPlan
import com.example.domain.GridPoint
import com.example.domain.RegionBox
import com.example.domain.StrokeDecision
import com.example.domain.ValidatedStroke
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

/**
 * Mesin Continuous Looping Ballpoint Scribble (High-Res 256x256 + Sobel + ETF):
 * - Pass 1 (CONTOUR): lacak tepi tajam (mata, hidung, bibir, rambut, jubah).
 * - Pass 2 (SHADING): rantai scribble kontinu panjang mengikuti Edge Tangent Flow (ETF)
 *   dan berputar rapat di area defisit gelap, otomatis menghindari putih bersih.
 * - Pass 3 (SHADING): arsir vertikal padat khusus core shadow (>0.56) agar kontras chiaroscuro dramatis.
 * - Pass 4 (DETAIL): sedikit goresan vertikal tipis ekspresif di tepi massa gelap (khas ballpoint artist).
 */
object ContinuousScribbleTracer {

    fun traceFromField(
        field: HighResField,
        theme: String,
        sourceLabel: String = "Gambar Target (Photo-to-Scribble)",
        isAiGenerated: Boolean = false,
        budgetMode: DrawBudgetMode = DrawBudgetMode.KLEKI_ULTRA,
        seed: Int = 108
    ): ExecutionPlan {
        val rng = Random(seed)
        val n = field.size
        val toGrid = 50f / n.toFloat()

        // Hitung error awal 50x50 untuk metrik jujur
        val target50 = field.toDarknessGrid50()
        val initialError = DarknessGrid(50).meanSquaredError(target50)

        // Residual darkness buffer resolusi tinggi (target - tinta yang sudah ditarik)
        val residual = field.darkness.copyOf()
        val strokes = mutableListOf<ValidatedStroke>()
        val logs = mutableListOf<DecisionLogEntry>()
        var seq = 0
        var stepIdx = 0

        val (contourLimit, loopLimit, verticalLimit, accentLimit) = when (budgetMode) {
            DrawBudgetMode.FAST_60S -> Quad(40, 60, 22, 8)
            DrawBudgetMode.BALANCED_120S -> Quad(75, 130, 52, 16)
            DrawBudgetMode.FULL_DETAIL -> Quad(135, 290, 140, 28)
            DrawBudgetMode.KLEKI_ULTRA -> Quad(220, 620, 360, 48)
        }

        // ---------- PASS 1: CONTOUR (Sobel edge ridges tanpa tumpukan ganda di tepi yang sama) ----------
        val edgeCandidates = collectPeakCoords(field.edgeMag, n, minVal = 0.28f, stride = 3)
            .sortedByDescending { (x, y) -> field.edgeMag[y * n + x] }

        val edgeVisited = BooleanArray(n * n)
        val effContourLimit = (contourLimit * 0.72f).toInt().coerceAtLeast(24)
        for ((sx, sy) in edgeCandidates) {
            if (strokes.size >= effContourLimit) break
            if (edgeVisited[sy * n + sx]) continue
            if (field.getDarkness(sx, sy) < 0.22f) continue

            val chain = traceEdgeRidge(field, sx, sy, edgeVisited, maxSteps = 22)
            if (chain.size < 4) continue

            val pts50 = chain.map { (fx, fy) ->
                GridPoint((fx * toGrid).coerceIn(0.3f, 49.7f), (fy * toGrid).coerceIn(0.3f, 49.7f))
            }
            val avgD = chain.map { (fx, fy) -> field.sampleDarkness(fx, fy) }.average().toFloat()
            val tVec = field.sampleTangent(sx.toFloat(), sy.toFloat())
            val deg = Math.toDegrees(atan2(tVec.second.toDouble(), tVec.first.toDouble())).toFloat()

            strokes.add(
                ValidatedStroke(
                    id = "c_${seq++}",
                    points = pts50,
                    phase = DrawPhase.CONTOUR,
                    decision = StrokeDecision(
                        region = regionIdOf(pts50.first()),
                        targetValue = avgD.coerceIn(0f, 1f),
                        directionDeg = deg,
                        reason = "Kontur tepi Sobel presisi tunggal mengikuti ETF."
                    ),
                    internalOnly = false,
                    widthGrid = (0.055f + avgD * 0.045f).coerceIn(0.05f, 0.11f),
                    pressure = (0.36f + avgD * 0.34f).coerceIn(0.32f, 0.74f)
                )
            )
            stampChainResidual(residual, n, chain, ink = 0.12f, radius = 0)
        }
        logs.add(
            DecisionLogEntry(
                stepIndex = stepIdx++,
                phase = DrawPhase.CONTOUR,
                diagnosis = "Kontur struktural selesai (${strokes.size} garis tepi Sobel+ETF).",
                focusRegion = RegionBox("CONTOUR", 0, 0, 50, 50),
                targetValue = 0.72f,
                directionDeg = 90f,
                reason = "Mengunci anatomi mata, hidung, bibir, rambut, dan bahu sebelum arsiran.",
                accepted = strokes.isNotEmpty(),
                errorBefore = initialError,
                errorAfter = initialError,
                strokeCount = strokes.size
            )
        )

        // ---------- PASS 2: CONTINUOUS ETF SCRIBBLE (ballpoint tegas, tanpa mie bergelombang) ----------
        val loopStartCount = strokes.size
        val loopLen = when (budgetMode) {
            DrawBudgetMode.FAST_60S -> 28
            DrawBudgetMode.BALANCED_120S -> 34
            DrawBudgetMode.FULL_DETAIL -> 38
            DrawBudgetMode.KLEKI_ULTRA -> 44
        }

        val darkPool = collectPeakCoords(field.darkness, n, minVal = 0.22f, stride = 2)
        if (darkPool.isNotEmpty()) {
            var attempts = 0
            val maxAttempts = loopLimit * 6
            while (strokes.size - loopStartCount < loopLimit && attempts < maxAttempts) {
                attempts++
                // Greedy-stochastic: sampel 12 kandidat acak, pilih dengan RESIDUAL tertinggi
                var bestX = 0
                var bestY = 0
                var bestRes = 0f
                for (k in 0 until 12) {
                    val (cx, cy) = darkPool[rng.nextInt(darkPool.size)]
                    val r = residual[cy * n + cx]
                    if (r > bestRes) {
                        bestRes = r
                        bestX = cx
                        bestY = cy
                    }
                }
                if (bestRes < 0.14f) continue

                val chain = traceContinuousLoop(
                    field = field,
                    residual = residual,
                    startX = bestX.toFloat(),
                    startY = bestY.toFloat(),
                    maxSteps = loopLen,
                    rng = rng
                )
                if (chain.size < 5) continue

                val pts50 = chain.map { (fx, fy) ->
                    GridPoint((fx * toGrid).coerceIn(0.3f, 49.7f), (fy * toGrid).coerceIn(0.3f, 49.7f))
                }
                val avgTgt = field.sampleDarkness(bestX.toFloat(), bestY.toFloat())
                val tVec = field.sampleTangent(bestX.toFloat(), bestY.toFloat())
                val deg = Math.toDegrees(atan2(tVec.second.toDouble(), tVec.first.toDouble())).toFloat()

                strokes.add(
                    ValidatedStroke(
                        id = "l_${seq++}",
                        points = pts50,
                        phase = DrawPhase.SHADING,
                        decision = StrokeDecision(
                            region = regionIdOf(pts50.first()),
                            targetValue = avgTgt.coerceIn(0f, 1f),
                            directionDeg = deg,
                            reason = "Arsiran scribble kontinu mengikuti residual & ETF (${"%.2f".format(bestRes)})."
                        ),
                        internalOnly = false,
                        widthGrid = (0.055f + avgTgt * 0.055f).coerceIn(0.05f, 0.12f),
                        pressure = (0.34f + avgTgt * 0.48f).coerceIn(0.28f, 0.84f)
                    )
                )
                stampChainResidual(residual, n, chain, ink = 0.075f + avgTgt * 0.045f, radius = 0)
            }
        }
        logs.add(
            DecisionLogEntry(
                stepIndex = stepIdx++,
                phase = DrawPhase.SHADING,
                diagnosis = "Pass loop kontinu ETF selesai (${strokes.size - loopStartCount} rantai ballpoint).",
                focusRegion = RegionBox("SHADING_ETF", 0, 0, 50, 50),
                targetValue = 0.85f,
                directionDeg = 75f,
                reason = "Membangun volume rambut, janggut, dan jubah tanpa mengangkat pena.",
                accepted = strokes.size > loopStartCount,
                errorBefore = initialError,
                errorAfter = initialError,
                strokeCount = strokes.size - loopStartCount
            )
        )

        // ---------- PASS 3: CORE SHADOW DENSE VERTICAL CROSS-HATCH ----------
        val vertStartCount = strokes.size
        val corePool = collectPeakCoords(field.darkness, n, minVal = 0.46f, stride = 2)
        if (corePool.isNotEmpty()) {
            var attempts = 0
            while (strokes.size - vertStartCount < verticalLimit && attempts < verticalLimit * 6) {
                attempts++
                var bestX = 0
                var bestY = 0
                var bestRes = 0f
                for (k in 0 until 10) {
                    val (cx, cy) = corePool[rng.nextInt(corePool.size)]
                    val r = residual[cy * n + cx]
                    if (r > bestRes) {
                        bestRes = r
                        bestX = cx
                        bestY = cy
                    }
                }
                if (bestRes < 0.10f) continue

                val chain = traceVerticalCoreHatch(field, residual, bestX.toFloat(), bestY.toFloat(), rng)
                if (chain.size < 4) continue

                val pts50 = chain.map { (fx, fy) ->
                    GridPoint((fx * toGrid).coerceIn(0.3f, 49.7f), (fy * toGrid).coerceIn(0.3f, 49.7f))
                }
                val tgt = field.sampleDarkness(bestX.toFloat(), bestY.toFloat())
                strokes.add(
                    ValidatedStroke(
                        id = "v_${seq++}",
                        points = pts50,
                        phase = DrawPhase.SHADING,
                        decision = StrokeDecision(
                            region = regionIdOf(pts50.first()),
                            targetValue = tgt.coerceIn(0f, 1f),
                            directionDeg = 90f,
                            reason = "Arsiran vertikal padat core shadow (residual ${"%.2f".format(bestRes)})."
                        ),
                        internalOnly = false,
                        widthGrid = (0.06f + tgt * 0.06f).coerceIn(0.055f, 0.14f),
                        pressure = (0.48f + tgt * 0.44f).coerceIn(0.42f, 0.92f)
                    )
                )
                stampChainResidual(residual, n, chain, ink = 0.085f, radius = 0)
            }
        }

        // ---------- PASS 4: EXPRESSIVE STRAIGHT VERTICAL TRAILING ACCENTS ----------
        val accentStartCount = strokes.size
        val silhouettePool = collectPeakCoords(field.darkness, n, minVal = 0.48f, stride = 4)
        if (silhouettePool.isNotEmpty()) {
            var count = 0
            var tries = 0
            while (count < accentLimit && tries < accentLimit * 8) {
                tries++
                val (sx, sy) = silhouettePool[rng.nextInt(silhouettePool.size)]
                // Aksen lurus tipis di tepi atas rambut atau ujung bawah jubah (khas pena ballpoint!)
                val isUpperHair = sy < n * 0.40f
                val isLowerRobe = sy > n * 0.56f
                if (!isUpperHair && !isLowerRobe) continue

                val lenPx = (16f + rng.nextFloat() * 34f) * (if (isLowerRobe) 1.3f else 0.85f)
                val dirY = if (isLowerRobe) 1f else -1f
                val driftX = (rng.nextFloat() - 0.5f) * 2.2f
                val chain = ArrayList<Pair<Float, Float>>(5)
                for (i in 0..4) {
                    val t = i / 4f
                    val px = (sx + driftX * t).coerceIn(2f, n - 3f)
                    val py = (sy + dirY * lenPx * t).coerceIn(2f, n - 3f)
                    chain.add(px to py)
                }
                val pts50 = chain.map { (fx, fy) ->
                    GridPoint((fx * toGrid).coerceIn(0.4f, 49.6f), (fy * toGrid).coerceIn(0.4f, 49.6f))
                }
                strokes.add(
                    ValidatedStroke(
                        id = "a_${seq++}",
                        points = pts50,
                        phase = DrawPhase.DETAIL,
                        decision = StrokeDecision(
                            region = regionIdOf(pts50.first()),
                            targetValue = 0.65f,
                            directionDeg = if (dirY > 0) 90f else -90f,
                            reason = "Aksen vertikal lurus tipis khas ballpoint scribble."
                        ),
                        internalOnly = false,
                        widthGrid = 0.065f,
                        pressure = 0.36f + rng.nextFloat() * 0.28f
                    )
                )
                count++
            }
        }

        // Hitung error akhir nyata 50x50 terhadap target50
        val finalError = computeResidualMse50(residual, n)
        logs.add(
            DecisionLogEntry(
                stepIndex = stepIdx++,
                phase = DrawPhase.DETAIL,
                diagnosis = "Selesai: ${strokes.size} rantai kontinu (core=${vertStartCount - loopStartCount}, vert=${accentStartCount - vertStartCount}, aksen=${strokes.size - accentStartCount}).",
                focusRegion = RegionBox("FULL", 0, 0, 50, 50),
                targetValue = 0.90f,
                directionDeg = 90f,
                reason = "Error MSE 50x50 turun dari ${"%.4f".format(initialError)} ke ${"%.4f".format(finalError)}.",
                accepted = finalError < initialError,
                errorBefore = initialError,
                errorAfter = finalError,
                strokeCount = strokes.size
            )
        )

        return ExecutionPlan(
            theme = theme,
            strokes = strokes,
            internalScaffold = emptyList(),
            decisionLogs = logs,
            errorBefore = initialError,
            errorAfter = finalError,
            isAiGenerated = isAiGenerated,
            sourceLabel = sourceLabel,
            macroFormsReady = true,
            budgetMode = budgetMode
        )
    }

    private fun traceEdgeRidge(
        field: HighResField,
        startX: Int,
        startY: Int,
        visited: BooleanArray,
        maxSteps: Int
    ): List<Pair<Float, Float>> {
        val n = field.size
        val out = mutableListOf<Pair<Float, Float>>()
        var cx = startX.toFloat()
        var cy = startY.toFloat()
        var prevDx = 0f
        var prevDy = 0f

        for (step in 0 until maxSteps) {
            val ix = cx.toInt().coerceIn(0, n - 1)
            val iy = cy.toInt().coerceIn(0, n - 1)
            // Tandai radius 2 px agar tidak muncul garis kabel tebal bertumpuk di tepi yang sama
            for (dy in -2..2) {
                val py = iy + dy
                if (py !in 0 until n) continue
                val row = py * n
                for (dx in -2..2) {
                    val px = ix + dx
                    if (px in 0 until n) visited[row + px] = true
                }
            }
            out.add(cx to cy)

            var (tx, ty) = field.sampleTangent(cx, cy)
            if (prevDx != 0f || prevDy != 0f) {
                if (tx * prevDx + ty * prevDy < 0f) {
                    tx = -tx
                    ty = -ty
                }
            }
            val nx = cx + tx * 2.1f
            val ny = cy + ty * 2.1f
            if (nx !in 1f..(n - 2f) || ny !in 1f..(n - 2f)) break
            if (field.sampleEdge(nx, ny) < 0.15f) break
            if (field.sampleDarkness(nx, ny) < 0.12f) break
            prevDx = tx
            prevDy = ty
            cx = nx
            cy = ny
        }
        return out
    }

    /**
     * Inti efek ballpoint scribble manusia berbasis RESIDUAL:
     * dari setiap titik, uji beberapa arah kandidat di sekitar arah ETF dan
     * pilih langkah yang benar-benar jatuh di area defisit gelap tertinggi —
     * menghasilkan gradasi chiaroscuro merata tanpa menumpuk jadi pita hitam!
     */
    private fun traceContinuousLoop(
        field: HighResField,
        residual: FloatArray,
        startX: Float,
        startY: Float,
        maxSteps: Int,
        rng: Random
    ): List<Pair<Float, Float>> {
        val n = field.size
        val out = ArrayList<Pair<Float, Float>>(maxSteps)
        var cx = startX
        var cy = startY
        var dirX = 0f
        var dirY = 1f
        val (initTx, initTy) = field.sampleTangent(startX, startY)
        val initSign = if (rng.nextBoolean()) 1f else -1f
        dirX = initTx * initSign
        dirY = initTy * initSign

        out.add(cx to cy)
        for (i in 0 until maxSteps) {
            val dHere = field.sampleDarkness(cx, cy)
            val eHere = field.sampleEdge(cx, cy)
            if (dHere < 0.16f && i > 2) break

            // Langkah lebih pendek di area wajah/edge tajam agar detail mata, hidung, bibir akurat
            val stepSize = if (eHere > 0.30f) 1.9f + rng.nextFloat() * 1.1f else 2.8f + rng.nextFloat() * 2.2f
            val (txRaw, tyRaw) = field.sampleTangent(cx, cy)
            var tx = txRaw
            var ty = tyRaw
            if (tx * dirX + ty * dirY < 0f) {
                tx = -tx
                ty = -ty
            }
            val baseAngle = atan2((dirY * 0.45f + ty * 0.55f).toDouble(), (dirX * 0.45f + tx * 0.55f).toDouble())

            // Evaluasi 7 sudut kandidat dan pilih yang punya residual gelap tertinggi (greedy scribble!)
            var bestX = cx
            var bestY = cy
            var bestScore = -1f
            var bestDx = dirX
            var bestDy = dirY
            for (k in -3..3) {
                val angle = baseAngle + k * 0.36 + (rng.nextFloat() - 0.5f) * 0.18
                val dx = cos(angle).toFloat()
                val dy = sin(angle).toFloat()
                val nx = cx + dx * stepSize
                val ny = cy + dy * stepSize
                if (nx !in 2f..(n - 3f) || ny !in 2f..(n - 3f)) continue
                val targetD = field.sampleDarkness(nx, ny)
                if (targetD < 0.16f) continue
                val res = residual[ny.toInt().coerceIn(0, n - 1) * n + nx.toInt().coerceIn(0, n - 1)]
                val straightBonus = 1f - kotlin.math.abs(k) * 0.08f
                val score = res * 0.72f + targetD * 0.28f + straightBonus * 0.16f + rng.nextFloat() * 0.08f
                if (score > bestScore) {
                    bestScore = score
                    bestX = nx
                    bestY = ny
                    bestDx = dx
                    bestDy = dy
                }
            }
            if (bestScore < 0.18f) break
            // Reduksi residual sementara sepanjang segmen agar garis tidak berputar di titik yang sama
            val midIdx = ((bestY + cy) * 0.5f).toInt().coerceIn(0, n - 1) * n +
                ((bestX + cx) * 0.5f).toInt().coerceIn(0, n - 1)
            residual[midIdx] = (residual[midIdx] - 0.045f).coerceAtLeast(0f)

            cx = bestX
            cy = bestY
            dirX = bestDx
            dirY = bestDy
            out.add(cx to cy)
        }
        return out
    }

    private fun traceVerticalCoreHatch(
        field: HighResField,
        residual: FloatArray,
        startX: Float,
        startY: Float,
        rng: Random
    ): List<Pair<Float, Float>> {
        val n = field.size
        val out = ArrayList<Pair<Float, Float>>(24)
        var cx = startX
        var cy = startY
        var dirY = if (rng.nextBoolean()) 1f else -1f
        val slantX = (rng.nextFloat() - 0.5f) * 0.22f
        val segs = 12 + rng.nextInt(14)

        out.add(cx to cy)
        for (i in 0 until segs) {
            val stepY = 4.2f + rng.nextFloat() * 3.8f
            val nx = (cx + slantX * stepY + (rng.nextFloat() - 0.5f) * 1.1f).coerceIn(2f, n - 3f)
            val ny = (cy + dirY * stepY).coerceIn(2f, n - 3f)
            val nd = field.sampleDarkness(nx, ny)
            if (nd < 0.34f) {
                dirY = -dirY
                val rx = (cx + (rng.nextFloat() - 0.5f) * 2.4f).coerceIn(2f, n - 3f)
                val ry = (cy + dirY * stepY * 0.85f).coerceIn(2f, n - 3f)
                if (field.sampleDarkness(rx, ry) < 0.32f) break
                cx = rx
                cy = ry
            } else {
                cx = nx
                cy = ny
                if (i % 4 == 3 && residual[cy.toInt().coerceIn(0, n - 1) * n + cx.toInt().coerceIn(0, n - 1)] > 0.16f) {
                    dirY = -dirY
                    cx = (cx + (rng.nextFloat() - 0.5f) * 1.8f).coerceIn(2f, n - 3f)
                }
            }
            out.add(cx to cy)
        }
        return out
    }

    private fun sampleResidualAttraction(
        residual: FloatArray,
        darkness: FloatArray,
        n: Int,
        fx: Float,
        fy: Float
    ): Pair<Float, Float> {
        val ix = fx.toInt().coerceIn(4, n - 5)
        val iy = fy.toInt().coerceIn(4, n - 5)
        val rx = residual[iy * n + (ix + 4)] - residual[iy * n + (ix - 4)]
        val ry = residual[(iy + 4) * n + ix] - residual[(iy - 4) * n + ix]
        val dx = darkness[iy * n + (ix + 4)] - darkness[iy * n + (ix - 4)]
        val dy = darkness[(iy + 4) * n + ix] - darkness[(iy - 4) * n + ix]
        return (rx * 0.7f + dx * 0.3f) to (ry * 0.7f + dy * 0.3f)
    }

    private fun stampChainResidual(
        residual: FloatArray,
        n: Int,
        chain: List<Pair<Float, Float>>,
        ink: Float,
        radius: Int
    ) {
        for ((fx, fy) in chain) {
            val cx = fx.toInt().coerceIn(0, n - 1)
            val cy = fy.toInt().coerceIn(0, n - 1)
            for (dy in -radius..radius) {
                val py = cy + dy
                if (py !in 0 until n) continue
                val row = py * n
                for (dx in -radius..radius) {
                    val px = cx + dx
                    if (px !in 0 until n) continue
                    val falloff = if (dx == 0 && dy == 0) 1f else 0.55f
                    val idx = row + px
                    residual[idx] = (residual[idx] - ink * falloff).coerceAtLeast(0f)
                }
            }
        }
    }

    private fun collectPeakCoords(
        map: FloatArray,
        n: Int,
        minVal: Float,
        stride: Int
    ): List<Pair<Int, Int>> {
        val list = ArrayList<Pair<Int, Int>>()
        var y = 2
        while (y < n - 2) {
            val row = y * n
            var x = 2
            while (x < n - 2) {
                if (map[row + x] >= minVal) {
                    list.add(x to y)
                }
                x += stride
            }
            y += stride
        }
        return list
    }

    private fun computeResidualMse50(residual: FloatArray, n: Int): Float {
        var sumSq = 0f
        for (gy in 0 until 50) {
            val y0 = gy * n / 50
            val y1 = ((gy + 1) * n / 50).coerceAtLeast(y0 + 1).coerceAtMost(n)
            for (gx in 0 until 50) {
                val x0 = gx * n / 50
                val x1 = ((gx + 1) * n / 50).coerceAtLeast(x0 + 1).coerceAtMost(n)
                var s = 0f
                var c = 0
                for (py in y0 until y1) {
                    val row = py * n
                    for (px in x0 until x1) {
                        s += residual[row + px]
                        c++
                    }
                }
                val mean = if (c == 0) 0f else s / c
                sumSq += mean * mean
            }
        }
        return sumSq / 2500f
    }

    private fun regionIdOf(p: GridPoint): String {
        val rx = (p.x.toInt() / 5) * 5
        val ry = (p.y.toInt() / 5) * 5
        return "R_${rx.coerceIn(0, 45)}_${ry.coerceIn(0, 45)}"
    }

    private data class Quad(val a: Int, val b: Int, val c: Int, val d: Int)
}
