package com.example.composition

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL

/**
 * Gambar dari link -> panduan arsir template yang sama seperti tempel gambar
 * acuan di Studio (value map + flow + regions + keepWhite).
 *
 * Keamanan: hanya http/https, redirect diikuti manual maks [MAX_REDIRECTS]
 * dan SETIAP tujuan redirect divalidasi ulang; host localhost/private/
 * link-local/.local ditolak (termasuk hasil resolusi DNS), batas ukuran
 * unduhan [MAX_BYTES], batas dimensi [MAX_SIDE]px/[MAX_PIXELS] piksel,
 * timeout connect/read. Kegagalan dilaporkan jujur, template lama tidak
 * ditimpa bila unduhan/decode gagal.
 */
object TemplateFromUrl {
    const val MAX_BYTES = 8 * 1024 * 1024
    const val MAX_SIDE = 4096
    const val MAX_PIXELS = 16_000_000L
    const val MAX_REDIRECTS = 5
    const val CONNECT_TIMEOUT_MS = 10_000
    const val READ_TIMEOUT_MS = 20_000
    private const val DECODE_MAX_SIDE = 768

    data class DecodedImage(
        val guide: TemplateGuide,
        val format: String,
        val width: Int,
        val height: Int,
        val bytes: Int,
        val finalUrl: String
    )

    /** Validasi URL tanpa jaringan. Mengembalikan pesan error atau null bila lolos bentuk dasar. */
    fun validateUrlShape(raw: String): String? {
        val uri = try {
            URI(raw.trim())
        } catch (_: Exception) {
            return "URL tidak valid."
        }
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            return "Hanya link http/https yang diterima (skema '${uri.scheme ?: "?"}' ditolak)."
        }
        if (uri.userInfo != null) return "URL dengan userinfo ditolak."
        val host = uri.host?.lowercase() ?: return "URL tanpa host yang valid."
        if (isPrivateHostName(host)) {
            return "Host lokal/private ditolak: $host"
        }
        return null
    }

    fun isPrivateHostName(host: String): Boolean {
        val h = host.trim().lowercase().removeSurrounding("[", "]")
        if (h == "localhost" || h.endsWith(".local") || h.endsWith(".localhost")) return true
        // Literal IPv4
        val v4 = h.split(".")
        if (v4.size == 4 && v4.all { it.toIntOrNull() in 0..255 }) {
            val a = v4[0].toInt(); val b = v4[1].toInt()
            return a == 10 || a == 127 || a == 0 ||
                (a == 172 && b in 16..31) ||
                (a == 192 && b == 168) ||
                (a == 169 && b == 254) ||
                (a == 100 && b in 64..127)
        }
        // Literal IPv6 loopback / link-local / unique-local
        if (h.contains(":")) {
            return h == "::1" || h == "::" ||
                h.startsWith("fe8") || h.startsWith("fe9") ||
                h.startsWith("fea") || h.startsWith("feb") ||
                h.startsWith("fc") || h.startsWith("fd")
        }
        return false
    }

    /** Resolusi DNS host; tolak bila ada alamat private/loopback/link-local. */
    private fun checkResolvedHost(host: String): String? {
        if (isPrivateHostName(host)) return "Host lokal/private ditolak: $host"
        val addrs = try {
            InetAddress.getAllByName(host)
        } catch (e: Exception) {
            return "Host tidak bisa diresolusi: $host (${e.message ?: "DNS gagal"})"
        }
        if (addrs.isEmpty()) return "Host tidak bisa diresolusi: $host"
        for (addr in addrs) {
            if (addr.isLoopbackAddress || addr.isSiteLocalAddress ||
                addr.isLinkLocalAddress || addr.isAnyLocalAddress
            ) {
                return "Host $host mengarah ke alamat lokal/private, ditolak."
            }
        }
        return null
    }

    /** Decode byte gambar jadi TemplateGuide. Dipakai unduhan dan tes sintetis. */
    fun decodeToGuide(bytes: ByteArray, name: String, finalUrl: String): Result<DecodedImage> {
        if (bytes.isEmpty()) return Result.failure(IllegalArgumentException("Unduhan kosong, bukan gambar."))
        if (bytes.size > MAX_BYTES) {
            return Result.failure(IllegalArgumentException("Gambar terlalu besar: ${bytes.size} byte (batas $MAX_BYTES)."))
        }
        if (!hasImageMagic(bytes)) {
            return Result.failure(IllegalArgumentException("Isi link bukan file gambar (PNG/JPEG/WebP/GIF/BMP)."))
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return Result.failure(IllegalArgumentException("Isi link bukan gambar yang bisa di-decode (PNG/JPEG/WebP/GIF)."))
        }
        if (bounds.outWidth > MAX_SIDE || bounds.outHeight > MAX_SIDE ||
            bounds.outWidth.toLong() * bounds.outHeight > MAX_PIXELS
        ) {
            return Result.failure(
                IllegalArgumentException(
                    "Dimensi gambar terlalu besar: ${bounds.outWidth}x${bounds.outHeight} (batas ${MAX_SIDE}px/sisi, $MAX_PIXELS piksel)."
                )
            )
        }
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= DECODE_MAX_SIDE ||
            bounds.outHeight / (sample * 2) >= DECODE_MAX_SIDE
        ) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            ?: return Result.failure(IllegalArgumentException("Gambar gagal di-decode."))
        val bmp = scaleDown(raw, DECODE_MAX_SIDE)
        val pixels = IntArray(bmp.width * bmp.height)
        bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        val field = HighResField.fromArgb(pixels, bmp.width, bmp.height)
        val guide = TemplateGuide.fromField(field, name, bmp.width.toFloat() / bmp.height.coerceAtLeast(1))
        if (bmp !== raw) bmp.recycle()
        raw.recycle()
        return Result.success(
            DecodedImage(
                guide = guide,
                format = bounds.outMimeType ?: "image/*",
                width = bounds.outWidth,
                height = bounds.outHeight,
                bytes = bytes.size,
                finalUrl = finalUrl
            )
        )
    }

    /** Magic bytes format gambar yang didukung; halaman HTML/teks ditolak sebelum decode. */
    fun hasImageMagic(b: ByteArray): Boolean {
        fun starts(vararg v: Int) = b.size >= v.size && v.indices.all { (b[it].toInt() and 0xFF) == v[it] }
        return starts(0x89, 0x50, 0x4E, 0x47) || // PNG
            starts(0xFF, 0xD8, 0xFF) || // JPEG
            starts(0x47, 0x49, 0x46, 0x38) || // GIF8
            starts(0x42, 0x4D) || // BMP
            (b.size >= 12 && String(b, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                String(b, 8, 4, Charsets.US_ASCII) == "WEBP")
    }

    private fun scaleDown(raw: Bitmap, maxSide: Int): Bitmap {
        val longest = maxOf(raw.width, raw.height)
        if (longest <= maxSide) return raw
        val scale = maxSide.toFloat() / longest
        return Bitmap.createScaledBitmap(
            raw,
            (raw.width * scale).toInt().coerceAtLeast(1),
            (raw.height * scale).toInt().coerceAtLeast(1),
            true
        )
    }

    /** Unduh + decode. Blokir thread pemanggil (server MCP di thread IO). */
    fun fetchGuide(rawUrl: String, name: String): Result<DecodedImage> {
        validateUrlShape(rawUrl)?.let { return Result.failure(IllegalArgumentException(it)) }
        var current = rawUrl.trim()
        var redirects = 0
        while (true) {
            val uri = URI(current)
            checkResolvedHost(uri.host)?.let { return Result.failure(IllegalArgumentException(it)) }
            val conn = try {
                (URL(current).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    setRequestProperty("Accept", "image/png,image/jpeg,image/webp,image/gif,image/*")
                    setRequestProperty("User-Agent", "AiBrush-TemplateFetch")
                }
            } catch (e: Exception) {
                return Result.failure(IllegalArgumentException("Gagal membuka link: ${e.message ?: e.javaClass.simpleName}"))
            }
            try {
                val code = conn.responseCode
                if (code in 301..308) {
                    val location = conn.getHeaderField("Location")
                        ?: return Result.failure(IllegalArgumentException("Redirect HTTP $code tanpa Location."))
                    if (++redirects > MAX_REDIRECTS) {
                        return Result.failure(IllegalArgumentException("Redirect terlalu banyak (>${MAX_REDIRECTS})."))
                    }
                    val next = URI(current).resolve(location).toString()
                    validateUrlShape(next)?.let {
                        return Result.failure(IllegalArgumentException("Redirect ditolak: $it"))
                    }
                    current = next
                    continue
                }
                if (code !in 200..299) {
                    return Result.failure(IllegalArgumentException("Link menjawab HTTP $code, gambar tidak diunduh."))
                }
                val declared = conn.contentLengthLong
                if (declared > MAX_BYTES) {
                    return Result.failure(
                        IllegalArgumentException("Gambar terlalu besar: $declared byte (batas $MAX_BYTES).")
                    )
                }
                val out = ByteArrayOutputStream()
                conn.inputStream.use { input ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        if (out.size() > MAX_BYTES) {
                            return Result.failure(
                                IllegalArgumentException("Gambar terlalu besar: >$MAX_BYTES byte, unduhan dihentikan.")
                            )
                        }
                    }
                }
                return decodeToGuide(out.toByteArray(), name, current)
            } catch (e: Exception) {
                return Result.failure(
                    IllegalArgumentException("Gagal mengunduh gambar: ${e.message ?: e.javaClass.simpleName}")
                )
            } finally {
                conn.disconnect()
            }
        }
    }
}
