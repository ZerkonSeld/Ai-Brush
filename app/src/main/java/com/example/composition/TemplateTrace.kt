package com.example.composition

import com.example.domain.GridPoint
import com.example.domain.GridRegionBounds
import com.example.domain.RawStrokeCommand
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Trace arsiran bertingkat dari panduan template gambar acuan.
 *
 * Bukan jiplakan garis gambar asli: aplikasi membaca value map 560x560 +
 * flow arsir per sel dari [TemplateGuide], mengarsir global per tingkat kegelapan + ember arah flow —
 * gelap rapat, terang renggang, semua tingkat terwakili,
 * area keepWhite (value < [MIN_VALUE]) kosong sama sekali. Arah garis
 * mengikuti flow rata-rata pita, jadi arsiran mengikuti bentuk rambut/
 * jenggot/jubah, bukan sudut tetap untuk seluruh gambar.
 *
 * Semua stroke yang dihasilkan tetap melewati pipeline yang sama dengan
 * draw_strokes (StrokeValidator + SafetyGuard + region aktif + gate error
 * template) di McpBridgeEngine.
 */
object TemplateTrace {

    /** Sel di bawah nilai ini dianggap keepWhite: tidak diarsir sama sekali. */
    const val MIN_VALUE = 0.12f

    /** Batas keras stroke per panggilan trace_template. */
    const val MAX_STROKES = 1200

    data class BandStat(
        val label: String,
        val minValue: Float,
        val maxValue: Float,
        val spacing: Float,
        val strokeCount: Int
    )

    data class Result(
        val commands: List<RawStrokeCommand>,
        val bands: List<BandStat>,
        /** true bila spacing diperlebar otomatis agar muat di batas stroke. */
        val spacingScaled: Boolean,
        val spacingScale: Float,
        /** Jumlah sel keepWhite yang sengaja dikosongkan. */
        val keepWhiteCells: Int,
        /** Jumlah sel di luar region gambar aktif yang dilewati. */
        val outsideRegionCells: Int,
        /** Skala letterbox grid->grid (1,1 = tanpa letterbox). */
        val letterboxScaleX: Float = 1f,
        val letterboxScaleY: Float = 1f,
        /** Jumlah segmen pendek sebelum digabung jadi stroke panjang. */
        val segmentsBeforeMerge: Int = 0
    )

    /** Jarak arsir per tingkat kegelapan: makin gelap makin rapat. */
    fun spacingForValue(value: Float): Float = when {
        value >= 0.75f -> 0.5f
        value >= 0.55f -> 0.75f
        value >= 0.40f -> 1.05f
        value >= 0.25f -> 1.5f
        else -> 2.1f
    }

    fun bandLabel(value: Float): String = when {
        value >= 0.75f -> "gelap-pekat"
        value >= 0.55f -> "gelap"
        value >= 0.40f -> "sedang"
        value >= 0.25f -> "terang"
        else -> "sangat-terang"
    }

    /**
     * Bangun perintah arsir bertingkat dari [guide].
     * [maxStrokes] dibatasi [MAX_STROKES]; bila hasil mentah melebihi batas,
     * spacing semua tingkat diperlebar bertahap (bukan memotong area gelap
     * secara diam-diam) dan dilaporkan lewat [Result.spacingScaled].
     * [bounds] = region gambar aktif; sel di luarnya dilewati.
     */
    fun generate(
        guide: TemplateGuide,
        maxStrokes: Int = 600,
        minValue: Float = MIN_VALUE,
        bounds: GridRegionBounds? = null,
        widthGrid: Float = 0.3f,
        levels: Int = 5,
        includeContour: Boolean = false,
        silhouetteFirst: Boolean = false,
        /**
         * Rasio lebar/tinggi FISIK canvas. Grid 50x50 dipetakan ke rect canvas
         * yang biasanya tinggi, jadi tanpa letterbox gambar persegi meregang
         * vertikal. Bila diisi, seluruh trace diskalakan letterbox di tengah
         * grid agar rasio fisik gambar terjaga.
         */
        canvasAspect: Float? = null
    ): Result {
        val cap = maxStrokes.coerceIn(10, MAX_STROKES)
        val threshold = minValue.coerceIn(0.03f, 0.9f)
        val cells = TemplateGuide.CELLS
        val cellSize = 50f / cells
        var keepWhite = 0
        var outside = 0

        // Hitung sel keepWhite / di luar region (laporan jujur).
        for (r in 0 until cells) for (c in 0 until cells) {
            val cx = c * cellSize + cellSize / 2f
            val cy = r * cellSize + cellSize / 2f
            if (bounds != null && !bounds.contains(cx, cy)) outside++
            else if (guide.cellValue[r * cells + c] < threshold) keepWhite++
        }
        // Label band yang ada di sumber: laporan wajib lengkap, termasuk
        // bila suatu tingkat akhirnya 0 stroke (tidak hilang diam-diam).
        val sourceLabels = guide.cellValue.filter { it >= threshold }
            .map { bandLabel(it) }.toSet()

        var scale = 1f
        var commands = buildCommands(guide, threshold, bounds, scale, widthGrid, levels)
        while (commands.size > cap && scale < 4f) {
            scale *= 1.3f
            commands = buildCommands(guide, threshold, bounds, scale, widthGrid, levels)
        }
        val truncated = commands.size > cap
        if (truncated) {
            // Potong PROPORSIONAL per tingkat, bukan hanya pertahankan tergelap:
            // cara lama membuang seluruh tingkat terang (wajah tidak lengkap).
            commands = thinProportionally(commands, cap)
        }

        if (includeContour) {
            // Kontur dulu, digabung jadi garis panjang dan dibatasi sepertiga
            // cap agar tidak memakan jatah arsiran semua tingkat.
            val rawContour = contourCommands(guide, bounds, widthGrid)
            // 560x560 bisa menghasilkan puluhan ribu segmen kontur: contoh
            // merata sebelum merge agar tidak O(n^2) meledak di HP.
            val sampledContour = if (rawContour.size <= 6000) rawContour
                else rawContour.filterIndexed { i, _ -> i % (rawContour.size / 6000 + 1) == 0 }
            var contour = mergeCollinear(sampledContour)
            val contourCap = maxOf(1, cap / 3)
            if (contour.size > contourCap) {
                val longest = contour.sortedByDescending { cmd ->
                    val a = cmd.points.first(); val b = cmd.points.last()
                    kotlin.math.hypot(b.x - a.x, b.y - a.y)
                }.take(contourCap).toSet()
                contour = contour.filter { it in longest }
            }
            val room = (cap - contour.size).coerceAtLeast(0)
            commands = contour + if (commands.size > room) thinProportionally(commands, room) else commands
        } else if (silhouetteFirst) {
            commands = commands.sortedByDescending { it.targetValue ?: 0f }
        }

        val segmentsBeforeMerge = commands.size
        commands = chainMerge(mergeCollinear(commands))
        // KETAT keepWhite: potong setiap garis di batas area putih template.
        // Merge segmen dan ujung garis tidak boleh menyeberang area putih;
        // yang digambar hanya area bukan putih, sisanya benar-benar kosong.
        commands = strictClipNonWhite(commands, guide, threshold, bounds)
        val (lbX, lbY) = letterboxScales(canvasAspect)
        if (lbX != 1f || lbY != 1f) {
            commands = commands.map { cmd ->
                cmd.copy(points = cmd.points.map { pt ->
                    GridPoint(25f + (pt.x - 25f) * lbX, 25f + (pt.y - 25f) * lbY)
                })
            }
        }

        // Statistik hanya arsiran (kontur targetValue 0.9 dulu mencemari band
        // gelap-pekat); semua label sumber dilaporkan walau 0 stroke.
        val shading = commands.filter { it.phase != "CONTOUR" }
        val byLabel = shading.groupBy { bandLabel(it.targetValue ?: 0f) }
        val stats = (sourceLabels + byLabel.keys).map { label ->
            val list = byLabel[label].orEmpty()
            if (list.isEmpty()) {
                BandStat(label, 0f, 0f, spacingForValue(
                    when (label) {
                        "gelap-pekat" -> 0.85f; "gelap" -> 0.65f; "sedang" -> 0.47f
                        "terang" -> 0.32f; else -> 0.18f
                    }) * scale, 0)
            } else {
                val values = list.map { it.targetValue ?: 0f }
                BandStat(
                    label = label,
                    minValue = values.min(),
                    maxValue = values.max(),
                    spacing = spacingForLevel(values.average().toFloat(), levels) * scale,
                    strokeCount = list.size
                )
            }
        }.sortedByDescending { it.maxValue }

        return Result(
            commands = commands,
            bands = stats,
            spacingScaled = scale > 1f || truncated,
            spacingScale = scale,
            keepWhiteCells = keepWhite,
            outsideRegionCells = outside,
            letterboxScaleX = lbX,
            letterboxScaleY = lbY,
            segmentsBeforeMerge = segmentsBeforeMerge
        )
    }


    /** Skala letterbox: panduan persegi dipasang utuh di canvas fisik. */
    fun letterboxScales(canvasAspect: Float?): Pair<Float, Float> {
        if (canvasAspect == null || canvasAspect <= 0f || canvasAspect.isNaN()) return 1f to 1f
        val a = canvasAspect.coerceIn(0.1f, 10f)
        return minOf(1f, 1f / a) to minOf(1f, a)
    }

    /**
     * Target kegelapan sesudah letterbox, untuk gate error template:
     * stroke letterbox harus dinilai terhadap target letterbox yang sama,
     * bukan target persegi lama (kalau tidak, trace benar malah ditolak).
     */
    fun letterboxedTarget(guide: TemplateGuide, canvasAspect: Float?): DarknessGrid {
        val (sx, sy) = letterboxScales(canvasAspect)
        if (sx == 1f && sy == 1f) return guide.targetGrid()
        val out = DarknessGrid(50)
        for (gy in 0 until 50) for (gx in 0 until 50) {
            val ox = 25f + ((gx + 0.5f) - 25f) / sx
            val oy = 25f + ((gy + 0.5f) - 25f) / sy
            val v = if (ox in 0f..50f && oy in 0f..50f) {
                guide.target50[oy.toInt().coerceIn(0, 49) * 50 + ox.toInt().coerceIn(0, 49)]
            } else 0f
            out.set(gx, gy, v)
        }
        return out
    }

    /**
     * Gabung segmen pendek searah yang segaris menjadi stroke panjang.
     * Arsiran per pita sel menghasilkan segmen blok pendek; garis yang
     * segaris (offset tegak lurus mirip), searah, kegelapan mirip, dan
     * celahnya kecil disambung jadi satu stroke mengikuti bentuk.
     * Urutan relatif dipertahankan (kontur tetap di depan).
     */
    fun mergeCollinear(commands: List<RawStrokeCommand>): List<RawStrokeCommand> {
        data class Seg(val idx: Int, val cmd: RawStrokeCommand, val ux: Float, val uy: Float,
                       val offset: Float, val t0: Float, val t1: Float)
        val segs = mutableListOf<Seg>()
        val passthrough = mutableListOf<Pair<Int, RawStrokeCommand>>()
        commands.forEachIndexed { idx, cmd ->
            if (cmd.points.size != 2) { passthrough += idx to cmd; return@forEachIndexed }
            val (a, b) = cmd.points
            var ux = b.x - a.x; var uy = b.y - a.y
            val len = kotlin.math.hypot(ux, uy)
            if (len < 0.01f) { passthrough += idx to cmd; return@forEachIndexed }
            ux /= len; uy /= len
            if (ux < 0f || (ux == 0f && uy < 0f)) { ux = -ux; uy = -uy }
            val offset = -uy * a.x + ux * a.y
            val ta = ux * a.x + uy * a.y; val tb = ux * b.x + uy * b.y
            segs += Seg(idx, cmd, ux, uy, offset, minOf(ta, tb), maxOf(ta, tb))
        }
        val used = BooleanArray(segs.size)
        val merged = mutableListOf<Pair<Int, RawStrokeCommand>>()
        val order = segs.indices.sortedWith(compareBy({ segs[it].cmd.phase ?: "" }, { segs[it].offset }, { segs[it].t0 }))
        for (i in order) {
            if (used[i]) continue
            used[i] = true
            var cur = segs[i]
            var t0 = cur.t0; var t1 = cur.t1
            var grew = true
            while (grew) {
                grew = false
                for (j in order) {
                    if (used[j]) continue
                    val o = segs[j]
                    if (o.cmd.phase != cur.cmd.phase) continue
                    if (abs((o.cmd.targetValue ?: 0f) - (cur.cmd.targetValue ?: 0f)) > 0.08f) continue
                    if (abs(o.ux * cur.uy - o.uy * cur.ux) > 0.17f) continue // >~10 derajat
                    if (abs(o.offset - cur.offset) > 0.35f) continue
                    val gap = maxOf(o.t0 - t1, t0 - o.t1)
                    if (gap > 2.0f) continue
                    used[j] = true
                    t0 = minOf(t0, o.t0); t1 = maxOf(t1, o.t1)
                    grew = true
                }
            }
            // Titik ujung pada garis rata-rata offset segmen awal.
            val nx = -cur.uy; val ny = cur.ux
            fun pt(t: Float) = GridPoint(
                (cur.ux * t + nx * cur.offset).coerceIn(0f, 50f),
                (cur.uy * t + ny * cur.offset).coerceIn(0f, 50f)
            )
            merged += cur.idx to cur.cmd.copy(points = listOf(pt(t0), pt(t1)))
        }
        return (passthrough + merged).sortedBy { it.first }.map { it.second }
    }

    /** Spacing per tingkat terkuantisasi 4..6 tingkat (mode Garis realistis). */
    fun spacingForLevel(value: Float, levels: Int): Float {
        val lv = levels.coerceIn(4, 6)
        val step = (value.coerceIn(0f, 1f) * lv).toInt().coerceIn(0, lv - 1)
        // Tingkat tertinggi paling rapat.
        val t = step.toFloat() / (lv - 1).coerceAtLeast(1)
        return 2.1f + (0.5f - 2.1f) * t
    }

    /**
     * Kontur siluet dari value map: segmen batas sel gelap/terang
     * (marching-squares sederhana per tepi sel). Digambar pertama agar
     * bentuk utama terbaca sebelum arsiran gradien.
     */
    fun contourCommands(
        guide: TemplateGuide,
        bounds: GridRegionBounds? = null,
        widthGrid: Float = 0.35f,
        threshold: Float = 0.18f
    ): List<RawStrokeCommand> {
        val cells = TemplateGuide.CELLS
        val cellSize = 50f / cells
        fun dark(c: Int, r: Int): Boolean =
            c in 0 until cells && r in 0 until cells &&
                guide.cellValue[r * cells + c] >= threshold
        val out = mutableListOf<RawStrokeCommand>()
        fun seg(x1: Float, y1: Float, x2: Float, y2: Float, cx: Float, cy: Float) {
            if (bounds != null && !bounds.contains((x1 + x2) / 2f, (y1 + y2) / 2f)) return
            // Geser masuk ke sel gelap: titik kontur tidak boleh jatuh di sel putih.
            val inset = minOf(0.06f, cellSize * 0.2f)
            fun toward(x: Float, y: Float): GridPoint {
                val dx = cx - x; val dy = cy - y
                val len = kotlin.math.hypot(dx, dy).coerceAtLeast(0.001f)
                return GridPoint(x + dx / len * inset, y + dy / len * inset)
            }
            out += RawStrokeCommand(
                points = listOf(toward(x1, y1), toward(x2, y2)),
                phase = "CONTOUR", region = "trace-kontur",
                targetValue = 0.9f, directionDeg = 0f,
                reason = "kontur siluet template (digambar pertama)",
                internalOnly = false,
                widthGrid = widthGrid.coerceIn(0.1f, 2f), pressure = 0.85f,
                smoothing = false
            )
        }
        for (r in 0 until cells) for (c in 0 until cells) {
            if (!dark(c, r)) continue
            val x0 = c * cellSize; val y0 = r * cellSize; val x1 = x0 + cellSize; val y1 = y0 + cellSize
            val ccx = (x0 + x1) / 2f; val ccy = (y0 + y1) / 2f
            if (!dark(c, r - 1)) seg(x0, y0, x1, y0, ccx, ccy)
            if (!dark(c, r + 1)) seg(x0, y1, x1, y1, ccx, ccy)
            if (!dark(c - 1, r)) seg(x0, y0, x0, y1, ccx, ccy)
            if (!dark(c + 1, r)) seg(x1, y0, x1, y1, ccx, ccy)
        }
        return out
    }

    /** Estimasi detik eksekusi: gesture per stroke + jeda antar stroke. */
    fun estimateSeconds(commands: List<RawStrokeCommand>, secondsPerStroke: Float = 0.32f): Float =
        commands.size * secondsPerStroke

    /**
     * Potong daftar terurut (siluet -> fitur -> detail) agar muat deadline:
     * yang dibuang selalu ekor detail, bukan bentuk utama.
     */
    fun trimToDeadline(
        commands: List<RawStrokeCommand>,
        deadlineSeconds: Float,
        secondsPerStroke: Float = 0.32f
    ): List<RawStrokeCommand> {
        if (deadlineSeconds <= 0f) return commands
        val maxCount = (deadlineSeconds / secondsPerStroke).toInt().coerceAtLeast(1)
        return commands.take(maxCount)
    }

    /**
     * Arsiran GLOBAL per tingkat kegelapan + ember arah flow.
     *
     * Cara lama mengarsir pita per baris setinggi 1 sel: spacing tingkat
     * terang (2.1, sesudah skala cap bisa 3.5) lebih besar dari tinggi pita,
     * garis pertama jatuh di luar pita, sehingga tingkat terang menghasilkan
     * NOL garis dan hanya band gelap-pekat yang digambar (wajah tidak semua).
     * Sekarang keluarga garis sejajar per tingkat membentang ke seluruh grid
     * dengan spacing tingkat itu, dipotong ke sel yang kegelapan dan arah
     * flow-nya cocok: semua tingkat di sumber terwakili, spacing bermakna
     * global (gelap rapat, terang renggang), garis panjang mengikuti bentuk.
     */
    private fun buildCommands(
        guide: TemplateGuide,
        threshold: Float,
        bounds: GridRegionBounds?,
        scale: Float,
        widthGrid: Float,
        levels: Int
    ): List<RawStrokeCommand> {
        val lv = levels.coerceIn(4, 6)
        val cells = TemplateGuide.CELLS
        val cellSize = 50f / cells
        // Tingkat = band label kegelapan itu sendiri. Kuantisasi lv lama
        // menggabungkan 0.18 dan 0.32 ke step yang sama sehingga band
        // sangat-terang tidak pernah digambar.
        fun levelOf(v: Float): Int = when {
            v >= 0.75f -> 4; v >= 0.55f -> 3; v >= 0.40f -> 2; v >= 0.25f -> 1; else -> 0
        }
        fun bucketOf(flow: Float): Int {
            val a = ((flow % 180f) + 180f) % 180f
            return (a / 22.5f).toInt().coerceIn(0, 7)
        }
        fun cellAt(x: Float, y: Float): Int {
            if (x < 0f || x >= 50f || y < 0f || y >= 50f) return -1
            val c = (x / cellSize).toInt().coerceIn(0, cells - 1)
            val r = (y / cellSize).toInt().coerceIn(0, cells - 1)
            return r * cells + c
        }
        val out = mutableListOf<RawStrokeCommand>()
        for (step in 4 downTo 0) {
            val members = (0 until cells * cells).filter {
                guide.cellValue[it] >= threshold && levelOf(guide.cellValue[it]) == step
            }
            if (members.isEmpty()) continue
            val repValue = members.map { guide.cellValue[it] }.average().toFloat()
            val spacing = (spacingForLevel(repValue, lv) * scale).coerceIn(0.35f, 5f)
            val label = bandLabel(repValue)
            var produced = 0
            for (bucket in 0..7) {
                val bucketMembers = members.filter { bucketOf(guide.cellFlowDeg[it]) == bucket }
                if (bucketMembers.isEmpty()) continue
                var sx = 0f; var sy = 0f
                for (i in bucketMembers) {
                    val f = guide.cellFlowDeg[i]
                    sx += cos(Math.toRadians((f * 2f).toDouble())).toFloat()
                    sy += sin(Math.toRadians((f * 2f).toDouble())).toFloat()
                }
                val angle = if (sx == 0f && sy == 0f) bucket * 22.5f + 11.25f
                    else ((Math.toDegrees(atan2(sy.toDouble(), sx.toDouble())) * 0.5).toFloat() % 180f + 180f) % 180f
                val rad = Math.toRadians(angle.toDouble())
                val ux = cos(rad).toFloat(); val uy = sin(rad).toFloat()
                val nx = -uy; val ny = ux
                val corners = listOf(0f to 0f, 50f to 0f, 0f to 50f, 50f to 50f)
                val offs = corners.map { it.first * nx + it.second * ny }
                val ts = corners.map { it.first * ux + it.second * uy }
                var cOff = kotlin.math.ceil(offs.min() / spacing) * spacing + spacing * 0.5f
                val sample = 0.25f
                while (cOff < offs.max()) {
                    var runStart: Float? = null
                    fun flush(endT: Float) {
                        val st = runStart ?: return
                        if (endT - st >= 0.85f) {
                            fun pt(tt: Float) = GridPoint(
                                (nx * cOff + ux * tt).coerceIn(0f, 50f),
                                (ny * cOff + uy * tt).coerceIn(0f, 50f)
                            )
                            out += RawStrokeCommand(
                                points = listOf(pt(st - 0.12f), pt(endT + 0.12f)),
                                phase = "SHADING",
                                region = "trace-$label",
                                targetValue = repValue.coerceIn(0f, 1f),
                                directionDeg = angle,
                                reason = "trace template tingkat $label value ${"%.2f".format(repValue)} flow ${angle.toInt()} spacing ${"%.2f".format(spacing)}",
                                internalOnly = false,
                                widthGrid = widthGrid.coerceIn(0.1f, 2f),
                                pressure = 0.8f
                            )
                            produced++
                        }
                        runStart = null
                    }
                    var t = ts.min()
                    while (t <= ts.max()) {
                        val x = nx * cOff + ux * t
                        val y = ny * cOff + uy * t
                        val idx = cellAt(x, y)
                        val inside = idx >= 0 &&
                            guide.cellValue[idx] >= threshold &&
                            levelOf(guide.cellValue[idx]) == step &&
                            bucketOf(guide.cellFlowDeg[idx]) == bucket &&
                            (bounds == null || bounds.contains(x, y))
                        if (inside && runStart == null) runStart = t
                        if (!inside && runStart != null) flush(t - sample)
                        t += sample
                    }
                    flush(ts.max())
                    cOff += spacing
                }
            }
            if (produced == 0) {
                // Tingkat ada di sumber tapi semua run terlalu pendek: garis
                // tengah per run baris agar tingkat ini tetap digambar.
                for (r in 0 until cells) {
                    var c = 0
                    while (c < cells) {
                        val idx = r * cells + c
                        val cx = c * cellSize + cellSize / 2f
                        val cy = r * cellSize + cellSize / 2f
                        if (guide.cellValue[idx] < threshold || levelOf(guide.cellValue[idx]) != step ||
                            (bounds != null && !bounds.contains(cx, cy))) { c++; continue }
                        var end = c
                        while (end + 1 < cells) {
                            val ni = r * cells + end + 1
                            if (guide.cellValue[ni] < threshold || levelOf(guide.cellValue[ni]) != step) break
                            end++
                        }
                        val x0 = c * cellSize; val x1 = (end + 1) * cellSize
                        val midX = (x0 + x1) / 2f
                        val half = ((x1 - x0) / 2f - 0.01f).coerceAtLeast(0.1f)
                        out += RawStrokeCommand(
                            points = listOf(
                                GridPoint((midX - half).coerceIn(0f, 50f), cy),
                                GridPoint((midX + half).coerceIn(0f, 50f), cy)
                            ),
                            phase = "SHADING", region = "trace-$label",
                            targetValue = repValue.coerceIn(0f, 1f),
                            directionDeg = 0f,
                            reason = "trace template tingkat $label (fallback run pendek)",
                            internalOnly = false,
                            widthGrid = widthGrid.coerceIn(0.1f, 2f), pressure = 0.8f
                        )
                        c = end + 1
                    }
                }
            }
        }
        return out
    }

    /**
     * Sambung segmen yang ujungnya bertemu/berdekatan (celah <= 0.4 grid)
     * menjadi satu stroke poliline kontinu, agar garis hasil decode tidak
     * putus-putus jadi dash. Hanya segmen sefase dan kegelapan mirip.
     */
    fun chainMerge(commands: List<RawStrokeCommand>): List<RawStrokeCommand> {
        val used = BooleanArray(commands.size)
        val out = mutableListOf<RawStrokeCommand>()
        fun dist(a: GridPoint, b: GridPoint) = kotlin.math.hypot(a.x - b.x, a.y - b.y)
        for (i in commands.indices) {
            if (used[i]) continue
            used[i] = true
            var pts = commands[i].points.toMutableList()
            var grew = true
            while (grew) {
                grew = false
                for (j in commands.indices) {
                    if (used[j]) continue
                    val o = commands[j]
                    if (o.phase != commands[i].phase) continue
                    if (kotlin.math.abs((o.targetValue ?: 0f) - (commands[i].targetValue ?: 0f)) > 0.08f) continue
                    val head = pts.first(); val tail = pts.last()
                    val oh = o.points.first(); val ot = o.points.last()
                    when {
                        dist(tail, oh) <= 0.4f -> { pts.addAll(o.points.drop(1)); used[j] = true; grew = true }
                        dist(tail, ot) <= 0.4f -> { pts.addAll(o.points.reversed().drop(1)); used[j] = true; grew = true }
                        dist(head, ot) <= 0.4f -> { pts = (o.points.dropLast(1) + pts).toMutableList(); used[j] = true; grew = true }
                        dist(head, oh) <= 0.4f -> { pts = (o.points.reversed().dropLast(1) + pts).toMutableList(); used[j] = true; grew = true }
                    }
                }
            }
            // Buang titik duplikat berurutan.
            val clean = mutableListOf<GridPoint>()
            for (pt in pts) if (clean.isEmpty() || dist(clean.last(), pt) > 0.01f) clean += pt
            if (clean.size >= 2) out += commands[i].copy(points = clean)
        }
        return out
    }

    /**
     * Potong ketat semua stroke ke area BUKAN putih template: sampel rapat
     * 0.05 grid sepanjang garis, hanya run di sel value >= [threshold]
     * (dan di dalam [bounds]) yang dipertahankan. Garis tidak pernah
     * menyeberang keepWhite, termasuk hasil merge segmen dan kontur.
     */
    fun strictClipNonWhite(
        commands: List<RawStrokeCommand>,
        guide: TemplateGuide,
        threshold: Float = MIN_VALUE,
        bounds: GridRegionBounds? = null
    ): List<RawStrokeCommand> {
        val cells = TemplateGuide.CELLS
        val cellSize = 50f / cells
        fun valid(x: Float, y: Float): Boolean {
            if (x < 0f || x >= 50f || y < 0f || y >= 50f) return false
            if (bounds != null && !bounds.contains(x, y)) return false
            val c = (x / cellSize).toInt().coerceIn(0, cells - 1)
            val r = (y / cellSize).toInt().coerceIn(0, cells - 1)
            return guide.cellValue[r * cells + c] >= threshold
        }
        val out = mutableListOf<RawStrokeCommand>()
        for (cmd in commands) {
            if (cmd.points.size < 2) continue
            for (i in 0 until cmd.points.size - 1) {
                val a = cmd.points[i]; val b = cmd.points[i + 1]
                val len = kotlin.math.hypot(b.x - a.x, b.y - a.y)
                if (len < 0.01f) continue
                val steps = maxOf(1, (len / 0.05f).toInt())
                var runStart: GridPoint? = null
                var lastValid: GridPoint? = null
                fun flush() {
                    val st = runStart; val en = lastValid
                    if (st != null && en != null &&
                        kotlin.math.hypot(en.x - st.x, en.y - st.y) >= 0.4f) {
                        out += cmd.copy(points = listOf(st, en))
                    }
                    runStart = null; lastValid = null
                }
                for (k in 0..steps) {
                    val t = k.toFloat() / steps
                    val x = a.x + (b.x - a.x) * t
                    val y = a.y + (b.y - a.y) * t
                    if (valid(x, y)) {
                        if (runStart == null) runStart = GridPoint(x, y)
                        lastValid = GridPoint(x, y)
                    } else flush()
                }
                flush()
            }
        }
        return out
    }

    /**
     * Kurangi stroke ke [cap] proporsional per label tingkat: tiap tingkat
     * mempertahankan jatahnya (minimal 1), yang dibuang garis terpendeknya.
     */
    fun thinProportionally(commands: List<RawStrokeCommand>, cap: Int): List<RawStrokeCommand> {
        if (commands.size <= cap) return commands
        if (cap <= 0) return emptyList()
        val groups = commands.groupBy { bandLabel(it.targetValue ?: 0f) }
        val keep = mutableSetOf<RawStrokeCommand>()
        var remaining = cap
        val sortedGroups = groups.entries.sortedByDescending { it.value.size }
        for ((index, entry) in sortedGroups.withIndex()) {
            val list = entry.value.sortedByDescending { cmd ->
                val a = cmd.points.first(); val b = cmd.points.last()
                kotlin.math.hypot(b.x - a.x, b.y - a.y)
            }
            val groupsLeft = sortedGroups.size - index
            val quota = if (index == sortedGroups.lastIndex) remaining
                else maxOf(1, (cap.toFloat() * list.size / commands.size).toInt())
                    .coerceAtMost(remaining - (groupsLeft - 1))
            keep += list.take(quota.coerceAtLeast(0))
            remaining -= quota.coerceAtLeast(0)
        }
        return commands.filter { it in keep }
    }

    /** Selisih sudut arsir (mod 180: garis 10° dan 190° arahnya sama). */
    fun angleDiffDeg(a: Float, b: Float): Float {
        var d = abs((a - b) % 180f)
        if (d > 90f) d = 180f - d
        return d
    }
}
