package com.example.network

import java.net.URI
import java.util.Locale

sealed class UrlPolicyResult {
    data class Allowed(val normalizedBaseUrl: String, val isLocal: Boolean) : UrlPolicyResult()
    data class Rejected(val reason: String) : UrlPolicyResult()
}

/**
 * Kebijakan keamanan jaringan:
 * - Cleartext HTTP HANYA diizinkan untuk loopback (127.0.0.1, localhost, ::1) atau host .local.
 * - Semua endpoint eksternal WAJIB HTTPS.
 */
object NetworkPolicyGuard {

    fun validateBaseUrl(rawUrl: String): UrlPolicyResult {
        val trimmed = rawUrl.trim().trimEnd('/')
        if (trimmed.isEmpty()) {
            return UrlPolicyResult.Rejected("Base URL tidak boleh kosong.")
        }
        val uri = try {
            URI(trimmed)
        } catch (e: Exception) {
            return UrlPolicyResult.Rejected("Format URL tidak valid: ${e.message}")
        }

        val scheme = uri.scheme?.lowercase(Locale.ROOT)
            ?: return UrlPolicyResult.Rejected("URL harus diawali http:// atau https://.")
        val host = uri.host?.lowercase(Locale.ROOT)
            ?: return UrlPolicyResult.Rejected("Host URL tidak ditemukan.")

        val isLocalHost = isLoopbackOrDotLocal(host)

        return when (scheme) {
            "https" -> UrlPolicyResult.Allowed(trimmed, isLocal = isLocalHost)
            "http" -> {
                if (isLocalHost) {
                    UrlPolicyResult.Allowed(trimmed, isLocal = true)
                } else {
                    UrlPolicyResult.Rejected(
                        "HTTP tanpa enkripsi ditolak untuk host '$host'. Cleartext hanya diizinkan untuk loopback (127.0.0.1/localhost) atau .local."
                    )
                }
            }
            else -> UrlPolicyResult.Rejected("Skema '$scheme' tidak didukung. Gunakan https:// (atau http:// khusus lokal).")
        }
    }

    fun isLoopbackOrDotLocal(host: String): Boolean {
        val clean = host.trim().lowercase(Locale.ROOT).removePrefix("[").removeSuffix("]")
        return clean == "127.0.0.1" ||
            clean == "localhost" ||
            clean == "::1" ||
            clean.endsWith(".local")
    }
}
