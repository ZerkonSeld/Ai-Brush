package com.example.composition

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Panduan template dari gambar acuan yang ditempel pengguna di Studio.
 *
 * Ini PETA PANDUAN, bukan jiplakan garis: agent membaca di mana area gelap,
 * di mana area terang yang harus dibiarkan putih, dan arah arsir (flow) tiap
 * sel, lalu agent sendiri yang memutuskan stroke-nya mengikuti peta itu.
 *
 * Format yang mudah dibaca agent (grid gambar 0..50, sama dengan draw_strokes):
 * - valueMapAscii: 560 baris x 560 kolom (pembacaan pixel 560x560), digit 0..9 = target kegelapan sel
 *   (0 = biarkan putih, 9 = hitam pekat). Sel (kolom c, baris r) menutupi
 *   grid x c*(50/560)..(c+1)*(50/560), y sama. Ringkasan kasar
 *   valueMapAsciiCoarse100/50/25 disertakan agar agent tetap mudah membaca;
 *   trace internal memakai 560x560 penuh.
 * - flowMapAscii: karakter arah arsir per sel: '-' mendatar, '|' tegak,
 *   '/' naik, '\\' turun, '.' area terang (jangan diarsir).
 * - regions: kotak makro 10x10 grid terklasifikasi dark / mid / keepWhite
 *   lengkap dengan koordinat grid, target kegelapan, dan arah arsir rata-rata.
 */
data class TemplateGuide(
    val name: String,
    val createdAtMs: Long,
    /** Kegelapan target 50x50 (0 putih .. 1 hitam), sumber error simulate/draw. */
    val target50: FloatArray,
    /** Kegelapan per sel panduan 560x560 (pembacaan pixel 560x560). */
    val cellValue: FloatArray,
    /** Arah arsir per sel panduan 560x560 dalam derajat (tangen kontur). */
    val cellFlowDeg: FloatArray,
    /** Rasio lebar/tinggi gambar sumber asli (1 = persegi / tidak diketahui). */
    val sourceAspect: Float = 1f
) {
    fun targetGrid(): DarknessGrid = DarknessGrid(50, target50.copyOf())

    fun valueMapAscii(): List<String> = (0 until CELLS).map { r ->
        buildString(CELLS) {
            for (c in 0 until CELLS) {
                val v = cellValue[r * CELLS + c].coerceIn(0f, 1f)
                append('0' + (v * 9f).roundToInt().coerceIn(0, 9))
            }
        }
    }

    /** Ringkasan kasar [target]x[target] (rata-rata blok proporsional) untuk agent. */
    fun valueMapAsciiCoarse(target: Int): List<String> =
        (0 until target).map { r ->
            buildString(target) {
                val y0 = r * CELLS / target
                val y1 = ((r + 1) * CELLS / target).coerceAtLeast(y0 + 1)
                for (c in 0 until target) {
                    val x0 = c * CELLS / target
                    val x1 = ((c + 1) * CELLS / target).coerceAtLeast(x0 + 1)
                    var sum = 0f; var cnt = 0
                    for (yy in y0 until y1) for (xx in x0 until x1) {
                        sum += cellValue[yy * CELLS + xx]; cnt++
                    }
                    append('0' + ((sum / cnt).coerceIn(0f, 1f) * 9f).roundToInt().coerceIn(0, 9))
                }
            }
        }

    fun valueMapAsciiCoarse25(): List<String> = valueMapAsciiCoarse(25)
    fun valueMapAsciiCoarse50(): List<String> = valueMapAsciiCoarse(50)
    fun valueMapAsciiCoarse100(): List<String> = valueMapAsciiCoarse(100)

    /** Flow ringkasan 100x100 untuk agent (internal tetap 560x560). */
    fun flowMapAsciiCoarse100(): List<String> = (0 until 100).map { r ->
        buildString(100) {
            val cy = (r * CELLS / 100 + CELLS / 200).coerceIn(0, CELLS - 1)
            for (c in 0 until 100) {
                val cx = (c * CELLS / 100 + CELLS / 200).coerceIn(0, CELLS - 1)
                val v = cellValue[cy * CELLS + cx]
                append(if (v < KEEP_WHITE_BELOW) '.' else flowChar(cellFlowDeg[cy * CELLS + cx]))
            }
        }
    }

    fun flowMapAscii(): List<String> = (0 until CELLS).map { r ->
        buildString(CELLS) {
            for (c in 0 until CELLS) {
                val v = cellValue[r * CELLS + c]
                append(if (v < KEEP_WHITE_BELOW) '.' else flowChar(cellFlowDeg[r * CELLS + c]))
            }
        }
    }

    /** Kotak makro 5x5 blok (tiap blok 10x10 grid) terklasifikasi untuk agent. */
    fun regions(): List<JSONObject> {
        val out = mutableListOf<JSONObject>()
        val blockCells = CELLS / 5
        for (br in 0 until 5) {
            for (bc in 0 until 5) {
                var sum = 0f
                var sx = 0f
                var sy = 0f
                var cnt = 0
                for (r in br * blockCells until (br + 1) * blockCells) {
                    for (c in bc * blockCells until (bc + 1) * blockCells) {
                        val v = cellValue[r * CELLS + c]
                        sum += v
                        val rad = Math.toRadians((cellFlowDeg[r * CELLS + c] * 2f).toDouble())
                        sx += cos(rad).toFloat() * v
                        sy += sin(rad).toFloat() * v
                        cnt++
                    }
                }
                val mean = if (cnt == 0) 0f else sum / cnt
                val flow = if (sx == 0f && sy == 0f) 90f
                else (Math.toDegrees(atan2(sy.toDouble(), sx.toDouble())) * 0.5).toFloat()
                val kind = when {
                    mean >= 0.45f -> "dark"
                    mean <= KEEP_WHITE_BELOW -> "keepWhite"
                    else -> "mid"
                }
                out += JSONObject()
                    .put("id", "T_${bc * 10}_${br * 10}")
                    .put("kind", kind)
                    .put("gridBox", JSONObject()
                        .put("minX", bc * 10).put("minY", br * 10)
                        .put("maxX", bc * 10 + 10).put("maxY", br * 10 + 10))
                    .put("targetDarkness", (mean * 100).roundToInt() / 100.0)
                    .put("flowDeg", flow.roundToInt())
            }
        }
        return out.sortedByDescending { it.optDouble("targetDarkness") }
    }

    /** JSON ringkas terstruktur untuk agent MCP. */
    fun toAgentJson(): JSONObject {
        val regs = regions()
        return JSONObject()
            .put("templateGuideActive", true)
            .put("name", name)
            .put("sourceAspect", sourceAspect.toDouble())
            .put("grid", "0..50, sama dengan draw_strokes; x ke kanan, y ke bawah")
            .put("cells", CELLS)
            .put("cellGridSize", 50.0 / CELLS)
            .put("valueMapAsciiCoarse25", JSONArray(valueMapAsciiCoarse25()))
            .put("valueMapAsciiCoarse50", JSONArray(valueMapAsciiCoarse50()))
            .put("valueMapAsciiCoarse100", JSONArray(valueMapAsciiCoarse100()))
            .put("resolutionNote", "Pembacaan pixel 560x560 untuk trace internal (detail wajah/garis tipis dipertahankan). Baca valueMapAsciiCoarse100/50/25 untuk gambaran cepat; detail penuh 560x560 dipakai trace internal. Batas jujur: detail tidak bisa melebihi gambar sumber.")
            .put("valueMapAscii", JSONArray(valueMapAsciiCoarse100()))
            .put("valueMapAsciiNote", "Ringkasan 100x100 untuk dibaca agent; trace internal memakai pembacaan pixel 560x560 penuh.")
            .put("valueLegend", "digit 0..9 per sel ringkasan 100x100 dari internal 560x560: 0=biarkan putih, 9=hitam pekat. Sel kolom c baris r menutupi grid x c*(50/560)..(c+1)*(50/560), y sama. valueMapAsciiCoarse100/50/25 = ringkasan kasar bila perlu cepat.")
            .put("flowMapAscii", JSONArray(flowMapAsciiCoarse100()))
            .put("flowLegend", "arah arsir per sel: '-' mendatar, '|' tegak, '/' naik, '\\' turun, '.' area terang jangan diarsir.")
            .put("regions", JSONArray(regs))
            .put("darkRegions", JSONArray(regs.filter { it.optString("kind") == "dark" }.map { it.optString("id") }))
            .put("keepWhiteRegions", JSONArray(regs.filter { it.optString("kind") == "keepWhite" }.map { it.optString("id") }))
            .put("howToDraw", JSONArray(listOf(
                "1. Baca valueMapAscii: arsir hanya sel berdigit >=2, sel 0-1 biarkan putih.",
                "2. Arah tiap stroke ikuti flowMapAscii sel yang dilewati (directionDeg stroke = arah itu).",
                "3. Mulai dari regions kind=dark terbesar, bentuk besar dulu, detail terakhir.",
                "4. Sebelum draw_strokes, uji batch dengan simulate_strokes; hanya kirim bila error turun.",
                "5. Ini peta panduan, bukan jiplakan: putuskan stroke sendiri mengikuti value+flow."
            )))
            .put("exampleStroke", JSONObject()
                .put("region", "dark-hair")
                .put("targetValue", 0.9)
                .put("directionDeg", 100)
                .put("reason", "sel value 8 flow tegak di region dark")
                .put("points", JSONArray(listOf(JSONArray(listOf(21, 6)), JSONArray(listOf(22, 14)), JSONArray(listOf(21, 22))))))
    }

    fun toPersistJson(): String = JSONObject()
        .put("name", name)
        .put("createdAtMs", createdAtMs)
        .put("target50", JSONArray(target50.map { (it * 1000).roundToInt() / 1000.0 }))
        // Format ringkas 560x560: digit kegelapan + ember arah 0..7 per sel,
        // agar file persist tidak membengkak jutaan angka JSON.
        .put("cellValueDigits", buildString(cellValue.size) {
            for (v in cellValue) append('0' + (v.coerceIn(0f, 1f) * 9f).roundToInt().coerceIn(0, 9))
        })
        .put("cellFlowBuckets", buildString(cellFlowDeg.size) {
            for (f in cellFlowDeg) {
                val a = ((f % 180f) + 180f) % 180f
                append('0' + (a / 22.5f).toInt().coerceIn(0, 7))
            }
        })
        .put("cells", CELLS)
        .put("sourceAspect", sourceAspect.toDouble())
        .toString()

    /** Render PNG bukti: kiri value map, kanan flow map (garis arah per sel). */
    fun renderProofArgb(width: Int = 800, height: Int = 400): IntArray {
        val out = IntArray(width * height) { 0xFFF5F2EB.toInt() }
        val half = width / 2
        val cellPx = half / CELLS
        for (r in 0 until CELLS) {
            for (c in 0 until CELLS) {
                val v = cellValue[r * CELLS + c].coerceIn(0f, 1f)
                val gray = (248 - v * 228).toInt().coerceIn(14, 250)
                val color = (0xFF shl 24) or (gray shl 16) or (gray shl 8) or gray
                for (py in r * cellPx until (r + 1) * cellPx) {
                    if (py >= height) break
                    for (px in c * cellPx until (c + 1) * cellPx) {
                        out[py * width + px] = color
                    }
                }
                // Flow: garis pendek searah arsir di panel kanan.
                if (v >= KEEP_WHITE_BELOW) {
                    val cx = half + c * cellPx + cellPx / 2
                    val cy = r * cellPx + cellPx / 2
                    val rad = Math.toRadians(cellFlowDeg[r * CELLS + c].toDouble())
                    val dx = cos(rad).toFloat()
                    val dy = sin(rad).toFloat()
                    val len = cellPx * 0.42f
                    var t = -len
                    while (t <= len) {
                        val px = (cx + dx * t).toInt()
                        val py = (cy + dy * t).toInt()
                        if (px in half until width && py in 0 until height) {
                            out[py * width + px] = 0xFF17171C.toInt()
                        }
                        t += 0.7f
                    }
                }
            }
        }
        return out
    }

    companion object {
        const val CELLS = 560
        const val KEEP_WHITE_BELOW = 0.08f

        fun flowChar(deg: Float): Char {
            var a = deg % 180f
            if (a < 0) a += 180f
            return when {
                a < 22.5f || a >= 157.5f -> '-'
                a < 67.5f -> '\\'
                a < 112.5f -> '|'
                else -> '/'
            }
        }

        /** Bangun panduan dari HighResField gambar acuan (value + ETF flow). */
        fun fromField(field: HighResField, name: String, sourceAspect: Float = 1f): TemplateGuide {
            val target50 = field.toDarknessGrid50().values.copyOf()
            val cellValue = FloatArray(CELLS * CELLS)
            val cellFlow = FloatArray(CELLS * CELLS)
            for (r in 0 until CELLS) {
                for (c in 0 until CELLS) {
                    // Rentang piksel proporsional: field 512 -> sel 100 tidak
                    // boleh memotong gambar (pembagian bulat lama membuang tepi).
                    val y0 = r * field.size / CELLS
                    val y1 = ((r + 1) * field.size / CELLS).coerceAtLeast(y0 + 1).coerceAtMost(field.size)
                    val x0 = c * field.size / CELLS
                    val x1 = ((c + 1) * field.size / CELLS).coerceAtLeast(x0 + 1).coerceAtMost(field.size)
                    var sum = 0f
                    var maxD = 0f
                    var sx = 0f
                    var sy = 0f
                    var cnt = 0
                    for (py in y0 until y1) {
                        for (px in x0 until x1) {
                            val idx = py * field.size + px
                            val d = field.darkness[idx]
                            sum += d
                            if (d > maxD) maxD = d
                            // Bobot flow oleh kegelapan+edge: arah kontur nyata yang menang.
                            val w = d + field.edgeMag[idx]
                            val ang = atan2(field.tangentY[idx].toDouble(), field.tangentX[idx].toDouble())
                            sx += (cos(2 * ang) * w).toFloat()
                            sy += (sin(2 * ang) * w).toFloat()
                            cnt++
                        }
                    }
                    // Garis tipis wajah (mata/hidung/mulut) tidak boleh hilang
                    // karena rata-rata: nilai sel mempertahankan puncak gelap.
                    cellValue[r * CELLS + c] = if (cnt == 0) 0f
                        else maxOf(sum / cnt, maxD * 0.78f)
                    cellFlow[r * CELLS + c] = if (sx == 0f && sy == 0f) 90f
                    else (Math.toDegrees(atan2(sy.toDouble(), sx.toDouble())) * 0.5).toFloat()
                }
            }
            return TemplateGuide(name, System.currentTimeMillis(), target50, cellValue, cellFlow,
                sourceAspect.coerceIn(0.1f, 10f))
        }

        fun fromPersistJson(raw: String): TemplateGuide? = try {
            val o = JSONObject(raw)
            fun floats(key: String, n: Int): FloatArray {
                val arr = o.getJSONArray(key)
                if (arr.length() == n) return FloatArray(n) { arr.getDouble(it).toFloat() }
                // Migrasi panduan lama 25x25 / 50x50 / 100x100 -> 560x560
                // (upsample blok), template tersimpan tidak hilang saat update.
                val src = kotlin.math.sqrt(arr.length().toDouble()).toInt()
                val dst = kotlin.math.sqrt(n.toDouble()).toInt()
                require(src * src == arr.length() && dst * dst == n && dst > src)
                return FloatArray(n) { i ->
                    val r = i / dst; val c = i % dst
                    arr.getDouble((r * src / dst) * src + (c * src / dst)).toFloat()
                }
            }
            val digits = o.optString("cellValueDigits", "")
            val buckets = o.optString("cellFlowBuckets", "")
            val cellValue = if (digits.length == CELLS * CELLS) {
                FloatArray(CELLS * CELLS) { (digits[it] - '0').coerceIn(0, 9) / 9f }
            } else floats("cellValue", CELLS * CELLS)
            val cellFlow = if (buckets.length == CELLS * CELLS) {
                FloatArray(CELLS * CELLS) { (buckets[it] - '0').coerceIn(0, 7) * 22.5f + 11.25f }
            } else floats("cellFlowDeg", CELLS * CELLS)
            TemplateGuide(
                name = o.optString("name", "Template acuan"),
                createdAtMs = o.optLong("createdAtMs", 0L),
                target50 = floats("target50", 2500),
                cellValue = cellValue,
                cellFlowDeg = cellFlow,
                sourceAspect = o.optDouble("sourceAspect", 1.0).toFloat().coerceIn(0.1f, 10f)
            )
        } catch (_: Exception) {
            null
        }

        fun save(file: File, guide: TemplateGuide) {
            try {
                file.parentFile?.mkdirs()
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.writeText(guide.toPersistJson())
                if (!tmp.renameTo(file)) {
                    file.writeText(guide.toPersistJson())
                    tmp.delete()
                }
            } catch (_: Exception) {
            }
        }

        fun load(file: File): TemplateGuide? = try {
            if (file.exists()) fromPersistJson(file.readText()) else null
        } catch (_: Exception) {
            null
        }
    }
}
