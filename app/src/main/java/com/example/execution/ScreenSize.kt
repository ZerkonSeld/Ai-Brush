package com.example.execution

import android.content.Context
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager

/**
 * Ukuran layar FISIK (termasuk status/nav bar), sama dengan ukuran bitmap
 * screenshot Accessibility. displayMetrics aplikasi bisa lebih kecil
 * (mis. tinggi 2466 vs screenshot 2712 di Redmi) karena area jendela
 * aplikasi dikurangi bar sistem; memakai itu membuat rasio canvas dan
 * pemetaan normalized -> piksel meleset dari screenshot.
 */
object ScreenSize {

    /** Pilih kandidat terbesar (area) dari sumber ukuran layar. */
    fun pickReal(candidates: List<Pair<Int, Int>>): Pair<Int, Int>? =
        candidates.filter { it.first > 0 && it.second > 0 }
            .maxByOrNull { it.first.toLong() * it.second.toLong() }

    fun realPx(context: Context): Pair<Int, Int>? {
        val candidates = mutableListOf<Pair<Int, Int>>()
        val wm = context.getSystemService(WindowManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
            try {
                val b = wm.maximumWindowMetrics.bounds
                candidates.add(b.width() to b.height())
            } catch (_: Exception) {
            }
        }
        if (wm != null) {
            try {
                val dm = DisplayMetrics()
                @Suppress("DEPRECATION")
                wm.defaultDisplay?.getRealMetrics(dm)
                candidates.add(dm.widthPixels to dm.heightPixels)
            } catch (_: Exception) {
            }
        }
        val m = context.resources.displayMetrics
        candidates.add(m.widthPixels to m.heightPixels)
        return pickReal(candidates)
    }
}
