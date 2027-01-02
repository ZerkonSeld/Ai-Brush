package com.example.composition

import com.example.domain.NormalizedPoint
import com.example.domain.NormalizedRect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Matematika set_color: agent cukup menyebut hex, aplikasi yang mencari
 * titik ketuknya di palet / slider hue + kotak gelap-terang yang sudah
 * dikalibrasi pengguna. Tidak ada koordinat yang ditebak di sini — semua
 * titik diturunkan dari area terkalibrasi.
 */
object ColorPickerMath {

    data class Rgb(val r: Int, val g: Int, val b: Int) {
        fun toHex(): String = "#%02X%02X%02X".format(r, g, b)
    }

    /** Parse "#8B5A2B", "8B5A2B", "#RGB". Null bila tidak valid. */
    fun parseHex(raw: String): Rgb? {
        val clean = raw.trim().removePrefix("#")
        return try {
            when (clean.length) {
                3 -> Rgb(
                    clean[0].toString().repeat(2).toInt(16),
                    clean[1].toString().repeat(2).toInt(16),
                    clean[2].toString().repeat(2).toInt(16)
                )
                6 -> Rgb(
                    clean.substring(0, 2).toInt(16),
                    clean.substring(2, 4).toInt(16),
                    clean.substring(4, 6).toInt(16)
                )
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    /** Jarak warna berbobot (mata lebih peka hijau). 0 = sama persis. */
    fun distance(a: Rgb, b: Rgb): Double {
        val dr = (a.r - b.r).toDouble()
        val dg = (a.g - b.g).toDouble()
        val db = (a.b - b.b).toDouble()
        return sqrt(0.30 * dr * dr + 0.59 * dg * dg + 0.11 * db * db)
    }

    /** HSV: hue 0..360, saturation 0..1, value 0..1. */
    fun toHsv(c: Rgb): Triple<Float, Float, Float> {
        val r = c.r / 255f; val g = c.g / 255f; val b = c.b / 255f
        val mx = max(r, max(g, b)); val mn = min(r, min(g, b))
        val d = mx - mn
        val hue = when {
            d == 0f -> 0f
            mx == r -> (60f * ((g - b) / d) + 360f) % 360f
            mx == g -> 60f * ((b - r) / d) + 120f
            else -> 60f * ((r - g) / d) + 240f
        }
        val sat = if (mx == 0f) 0f else d / mx
        return Triple(hue, sat, mx)
    }

    /**
     * Titik ketuk slider hue: track mendatar kiri=0° kanan=360°,
     * track tegak atas=0° bawah=360° (konvensi umum color picker).
     */
    fun huePoint(slider: NormalizedRect, hueDeg: Float): NormalizedPoint {
        val t = ((hueDeg % 360f) + 360f) % 360f / 360f
        return if (slider.height > slider.width) {
            NormalizedPoint((slider.left + slider.right) / 2f, slider.top + t * slider.height)
        } else {
            NormalizedPoint(slider.left + t * slider.width, (slider.top + slider.bottom) / 2f)
        }
    }

    /**
     * Titik ketuk kotak gelap-terang: x = saturation (kiri pudar, kanan pekat),
     * y = value (atas terang, bawah gelap) — konvensi SV box umum.
     */
    fun svPoint(box: NormalizedRect, saturation: Float, value: Float): NormalizedPoint =
        NormalizedPoint(
            x = box.left + saturation.coerceIn(0f, 1f) * box.width,
            y = box.top + (1f - value.coerceIn(0f, 1f)) * box.height
        )

    /** Titik tengah kotak palet (kolom, baris) di dalam area palet terkalibrasi. */
    fun paletteCellCenter(palette: NormalizedRect, cols: Int, rows: Int, col: Int, row: Int): NormalizedPoint {
        val c = cols.coerceIn(1, 32); val r = rows.coerceIn(1, 32)
        return NormalizedPoint(
            x = palette.left + (col.coerceIn(0, c - 1) + 0.5f) / c * palette.width,
            y = palette.top + (row.coerceIn(0, r - 1) + 0.5f) / r * palette.height
        )
    }

    /** Indeks warna terdekat dari daftar warna kotak palet yang terbaca pixel-nya. */
    fun nearestIndex(target: Rgb, candidates: List<Rgb>): Int {
        var best = -1; var bestDist = Double.MAX_VALUE
        candidates.forEachIndexed { i, c ->
            val d = distance(target, c)
            if (d < bestDist) { bestDist = d; best = i }
        }
        return best
    }

    /** Ambang verifikasi indikator: meleset lebih jauh dari ini = failed. */
    const val VERIFY_MAX_DISTANCE = 60.0

    fun isCloseEnough(target: Rgb, actual: Rgb, maxDistance: Double = VERIFY_MAX_DISTANCE): Boolean =
        distance(target, actual) <= maxDistance

    /** Rata-rata warna area kecil di sekitar titik dari pixel ARGB screenshot. */
    fun sampleAverage(
        argb: IntArray, width: Int, height: Int,
        centerXNorm: Float, centerYNorm: Float, radiusPx: Int = 3
    ): Rgb? {
        if (width <= 0 || height <= 0 || argb.size < width * height) return null
        val cx = (centerXNorm.coerceIn(0f, 1f) * (width - 1)).toInt()
        val cy = (centerYNorm.coerceIn(0f, 1f) * (height - 1)).toInt()
        var sr = 0L; var sg = 0L; var sb = 0L; var n = 0
        for (y in max(0, cy - radiusPx)..min(height - 1, cy + radiusPx)) {
            for (x in max(0, cx - radiusPx)..min(width - 1, cx + radiusPx)) {
                val px = argb[y * width + x]
                sr += (px shr 16) and 0xFF; sg += (px shr 8) and 0xFF; sb += px and 0xFF; n++
            }
        }
        if (n == 0) return null
        return Rgb((sr / n).toInt(), (sg / n).toInt(), (sb / n).toInt())
    }
}
