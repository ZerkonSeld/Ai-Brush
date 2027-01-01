package com.example.perception

import com.example.domain.CalibrationMap
import com.example.domain.NormalizedPoint
import com.example.domain.NormalizedRect

/**
 * Preset tata letak Roblox Speed Draw (landscape) yang mengikuti screenshot nyata pengguna.
 * Tetap confirmedByUser = false agar pengguna WAJIB memeriksa & menekan Konfirmasi & Simpan.
 */
object RobloxPresets {

    /**
     * Canvas putih tengah di Roblox Speed Draw (dipangkas aman 2% di atas/bawah agar tidak menyentuh
     * pil "+90/+30/+60 Seconds" di atas atau toolbar alat "1..7" di bawah).
     * Panel warna, swatch hitam, dan slider ukuran diset null karena tertutup pada tampilan awal!
     */
    fun speedDrawLandscape(): CalibrationMap = CalibrationMap(
        canvas = NormalizedRect(
            left = 0.316f,
            top = 0.142f,
            right = 0.673f,
            bottom = 0.905f
        ),
        pencil = NormalizedPoint(0.372f, 0.955f), // Ikon "1" Pen di toolbar bawah
        colorPanel = null,                         // Tertutup sampai brush diketuk — jangan menebak
        blackColor = null,
        sizeSlider = null,
        forbiddenZones = listOf(
            // Atas tengah: Theme, tombol hijau Submit, Round, pil +90/+30/+60 Seconds
            NormalizedRect(0.33f, 0.00f, 0.67f, 0.135f),
            // Kanan atas: Undo Z, Redo Y, Ikon Kuas/Sampah, tombol biru Go Back
            NormalizedRect(0.68f, 0.00f, 0.92f, 0.20f),
            // Sisi kanan: Shop hijau, Brush+, Musik, Settings
            NormalizedRect(0.90f, 0.27f, 1.00f, 0.72f),
            // Kanan bawah: Layers
            NormalizedRect(0.91f, 0.88f, 1.00f, 1.00f),
            // Kiri bawah: Koin + & Bintang ?
            NormalizedRect(0.03f, 0.80f, 0.18f, 0.99f),
            // Bawah tengah: toolbar alat 1..7 (menghindari ketuk tak sengaja saat menggambar)
            NormalizedRect(0.34f, 0.912f, 0.66f, 1.00f)
        ),
        confirmedByUser = false,
        notes = listOf(
            "Preset Roblox Speed Draw (landscape) — wajib diperiksa & dikonfirmasi manual.",
            "Canvas dipangkas aman dari pil '+Seconds' (atas) & toolbar '1..7' (bawah).",
            "6 zona terlarang terkunci: Submit, Go Back, Sampah, Shop, Koin/Bintang, Toolbar.",
            "Panel warna/hitam/slider ukuran diset null karena tidak terlihat pada tampilan awal."
        )
    )
}
