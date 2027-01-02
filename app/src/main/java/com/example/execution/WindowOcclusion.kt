package com.example.execution

import com.example.domain.NormalizedRect

/** Jendela layar dalam koordinat ternormalisasi 0..1. */
data class ScreenWindow(
    val left: Float, val top: Float, val right: Float, val bottom: Float,
    val isApplication: Boolean, val isOwnPackage: Boolean, val isOverlayType: Boolean,
    val windowId: Int = -1
) {
    val area: Float get() = (right - left).coerceAtLeast(0f) * (bottom - top).coerceAtLeast(0f)
    fun overlaps(r: NormalizedRect): Boolean =
        left < r.right && right > r.left && top < r.bottom && bottom > r.top
}

object WindowOcclusion {
    /** Jendela target = aplikasi terbesar bukan milik sendiri (browser/Roblox). */
    fun targetWindow(windows: List<ScreenWindow>): ScreenWindow? =
        windows.filter { it.isApplication && !it.isOwnPackage }.maxByOrNull { it.area }

    /** Area yang wajib ditutup hitam sebelum screenshot dikirim ke AI: semua jendela selain target. */
    fun blackoutRects(windows: List<ScreenWindow>): List<ScreenWindow> {
        val target = targetWindow(windows)
        return windows.filter { it !== target && it.area > 0.0005f }
    }

    /** Floating window (overlay / jendela bukan target) di atas canvas -> stroke harus jeda. */
    fun occludesCanvas(windows: List<ScreenWindow>, canvas: NormalizedRect): Boolean {
        val target = targetWindow(windows)
        return windows.any { it !== target && !it.isOwnPackage && it.area > 0.0005f && it.overlaps(canvas) }
    }
}
