package com.example.mcp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Status hasil cek nyata endpoint HTTPS Tailscale Funnel dan daftar tool MCP. */
sealed class McpFunnelVerifyState {
    data object Idle : McpFunnelVerifyState()
    data object Checking : McpFunnelVerifyState()
    data class Verified(
        val endpointUrl: String,
        val toolNames: List<String>,
        val authRequired: Boolean
    ) : McpFunnelVerifyState()

    data class Failed(val reason: String) : McpFunnelVerifyState()
}

/**
 * Verifikator live untuk URL Tailscale Funnel (*.ts.net HTTPS saja).
 * - Mencegah SSRF/cleartext: menolak host selain domain *.ts.net HTTPS tervalidasi.
 * - Tidak pernah mencatat/membocorkan Bearer token ke pesan error.
 */
object McpFunnelVerifier {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val defaultClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    suspend fun verify(
        config: McpFunnelConfig,
        client: OkHttpClient = defaultClient
    ): McpFunnelVerifyState = withContext(Dispatchers.IO) {
        val origin = config.normalizedOrigin
            ?: return@withContext McpFunnelVerifyState.Failed(
                "URL Funnel tidak valid. Gunakan HTTPS murni *.ts.net (mis. https://pc-ku.tailxxxx.ts.net)."
            )
        val token = config.authToken.trim()
        if (token.length < McpFunnelConfig.MIN_TOKEN_LENGTH) {
            return@withContext McpFunnelVerifyState.Failed(
                "Bearer Token belum kuat (minimal ${McpFunnelConfig.MIN_TOKEN_LENGTH} karakter)."
            )
        }

        val healthUrl = "$origin/health"
        val mcpUrl = "$origin/mcp"

        // Funnel baru aktif bisa lambat di permintaan pertama (pemanasan ingress/DERP
        // teramati 16-25 detik, lalu ~1 detik). Timeout 30 detik + satu retry agar
        // cek tidak gagal palsu padahal funnel sebenarnya jalan.
        val healthCheck = try {
            val req = Request.Builder().url(healthUrl).get().build()
            val call = runCatching { client.newCall(req).execute() }
                .recoverCatching { client.newCall(req).execute() }
                .getOrThrow()
            call.use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext McpFunnelVerifyState.Failed(
                        "Endpoint /health merespons HTTP ${resp.code} — URL ini bukan node AI Brush (hostname bentrok dengan node lain?) atau Funnel belum aktif. Nyalakan Node & Funnel, lalu cek lagi."
                    )
                }
                val body = resp.body?.string().orEmpty()
                parseHealthResponse(body)
            }
        } catch (e: Exception) {
            val dnsDead = e is java.net.UnknownHostException ||
                (e.message?.contains("Unable to resolve host", ignoreCase = true) == true)
            return@withContext McpFunnelVerifyState.Failed(
                if (dnsDead) {
                    "Hostname funnel tidak terdaftar/tidak resolve: $healthUrl. " +
                        "Hostname suffix duplikat (mis. node-brush-1) sudah dimigrasi ke " +
                        "${McpFunnelConfig.DEFAULT_NODE_HOSTNAME}; matikan lalu nyalakan Funnel " +
                        "agar node terdaftar ulang dengan hostname yang benar, lalu cek lagi."
                } else {
                    "Tidak bisa menjangkau $healthUrl: ${e.message ?: e.javaClass.simpleName}"
                }
            )
        }

        if (healthCheck == null) {
            return@withContext McpFunnelVerifyState.Failed(
                "Respons /health bukan server AI Brush MCP yang dikenali."
            )
        }

        val toolsPayload = """{"jsonrpc":"2.0","id":1,"method":"tools/list","params":{}}"""
        try {
            val req = Request.Builder()
                .url(mcpUrl)
                .header("Authorization", "Bearer $token")
                .header("Content-Type", "application/json")
                .post(toolsPayload.toByteArray(Charsets.UTF_8).toRequestBody(jsonMediaType))
                .build()
            client.newCall(req).execute().use { resp ->
                when (resp.code) {
                    401 -> return@withContext McpFunnelVerifyState.Failed(
                        "Token ditolak (HTTP 401). Pastikan MCP server memakai token terbaru."
                    )
                    403 -> return@withContext McpFunnelVerifyState.Failed(
                        "Akses ditolak (HTTP 403). Periksa URL Funnel HTTPS yang diizinkan."
                    )
                    429 -> return@withContext McpFunnelVerifyState.Failed(
                        "Rate limit tercapai (HTTP 429). Tunggu beberapa detik lalu coba lagi."
                    )
                }
                if (!resp.isSuccessful) {
                    return@withContext McpFunnelVerifyState.Failed(
                        "Endpoint /mcp merespons HTTP ${resp.code}."
                    )
                }
                val tools = parseToolsListResponse(resp.body?.string().orEmpty())
                if (tools.isEmpty()) {
                    McpFunnelVerifyState.Failed("Server merespons OK tetapi daftar tool MCP kosong.")
                } else {
                    McpFunnelVerifyState.Verified(
                        endpointUrl = mcpUrl,
                        toolNames = tools,
                        authRequired = healthCheck
                    )
                }
            }
        } catch (e: Exception) {
            McpFunnelVerifyState.Failed(
                "Gagal membaca tools/list dari $mcpUrl: ${e.message ?: e.javaClass.simpleName}"
            )
        }
    }

    /** Mengembalikan nilai authRequired jika body /health berasal dari service ai-brush-mcp. */
    fun parseHealthResponse(rawJson: String): Boolean? {
        return try {
            val obj = JSONObject(rawJson)
            if (obj.optString("status") != "ok") return null
            if (obj.optString("service") != "ai-brush-mcp") return null
            obj.optBoolean("authRequired", false)
        } catch (_: Exception) {
            null
        }
    }

    /** Mengekstrak nama tool MCP dari respons JSON-RPC tools/list. */
    fun parseToolsListResponse(rawJson: String): List<String> {
        return try {
            val root = JSONObject(rawJson)
            val arr = root.optJSONObject("result")?.optJSONArray("tools") ?: return emptyList()
            buildList {
                for (i in 0 until arr.length()) {
                    val name = arr.optJSONObject(i)?.optString("name", "").orEmpty()
                    if (name.isNotBlank()) add(name)
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Mengekstrak URL Funnel dari deep link `aibrush://funnel?url=https://...`.
     * Secara sengaja mengabaikan parameter `token` eksternal agar tautan asing
     * tidak dapat menyuntikkan token pilihan penyerang.
     */
    fun extractValidatedFunnelOriginFromDeepLink(rawUri: String?): String? {
        if (rawUri.isNullOrBlank()) return null
        val uri = try {
            java.net.URI(rawUri)
        } catch (_: Exception) {
            return null
        }
        if (uri.scheme?.lowercase() != "aibrush") return null
        if (uri.host?.lowercase() != "funnel") return null
        val query = uri.rawQuery ?: return null
        val rawUrlParam = query.split("&")
            .mapNotNull { pair ->
                val idx = pair.indexOf('=')
                if (idx <= 0) return@mapNotNull null
                val k = pair.substring(0, idx)
                val v = pair.substring(idx + 1)
                if (k == "url") java.net.URLDecoder.decode(v, "UTF-8") else null
            }
            .firstOrNull() ?: return null
        return McpFunnelConfig.normalizeTailscaleOrigin(rawUrlParam)
    }
}
