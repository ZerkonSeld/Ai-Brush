package com.example.mcp

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.ArrayDeque

/**
 * Server HTTP/1.1 lokal untuk MCP (Model Context Protocol).
 * Keamanan ketat:
 * - WAJIB bind hanya ke loopback 127.0.0.1 (tidak pernah 0.0.0.0 / remote!).
 * - Untuk eksposur lewat Tailscale Funnel, WAJIB token Bearer kuat (perbandingan constant-time),
 *   CORS terbatas ke loopback / origin exact HTTPS *.ts.net yang diset pengguna, dan rate limiting.
 * - Membatasi ukuran body maksimum 2 MB dan timeout baca 15 detik.
 */
class LocalMcpServer(
    private val engine: McpBridgeEngine,
    private val port: Int = McpServerState.DEFAULT_PORT,
    private val authToken: String = "",
    private val requireToken: Boolean = false,
    private val funnelOrigin: String? = null
) {
    private val normalizedFunnelOrigin = funnelOrigin?.let { McpFunnelConfig.normalizeTailscaleOrigin(it) }
    private val enforceAuth = requireToken || authToken.isNotBlank()
    private val expectedTokenBytes = authToken.trim().toByteArray(StandardCharsets.UTF_8)
    private val rateTimestamps = ArrayDeque<Long>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    private val _state = MutableStateFlow(
        McpServerState(
            isRunning = false,
            host = McpServerState.DEFAULT_HOST,
            port = port,
            requireToken = enforceAuth,
            funnelEnabled = normalizedFunnelOrigin != null || requireToken,
            funnelEndpointUrl = normalizedFunnelOrigin?.let { "$it/mcp" }
        )
    )
    val state: StateFlow<McpServerState> = _state.asStateFlow()

    @Synchronized
    fun start(): Result<Unit> {
        if (_state.value.isRunning) return Result.success(Unit)
        if (requireToken && expectedTokenBytes.size < McpFunnelConfig.MIN_TOKEN_LENGTH) {
            val msg = "Mode Tailscale Funnel wajib menggunakan Bearer token minimal ${McpFunnelConfig.MIN_TOKEN_LENGTH} karakter."
            _state.update { it.copy(isRunning = false, lastError = msg) }
            return Result.failure(IllegalArgumentException(msg))
        }
        return try {
            val loopback = InetAddress.getByName(McpServerState.DEFAULT_HOST)
            require(loopback.isLoopbackAddress) { "MCP server hanya boleh bind ke loopback 127.0.0.1" }
            val sock = ServerSocket(port, 16, loopback)
            serverSocket = sock
            _state.update { it.copy(isRunning = true, lastError = null) }

            acceptJob = scope.launch {
                while (isActive && !sock.isClosed) {
                    val client = try {
                        sock.accept()
                    } catch (_: Exception) {
                        if (sock.isClosed) break else continue
                    }
                    launch {
                        try {
                            handleClient(client)
                        } catch (_: Exception) {
                            try { client.close() } catch (_: Exception) {}
                        }
                    }
                }
            }
            Result.success(Unit)
        } catch (e: Exception) {
            _state.update { it.copy(isRunning = false, lastError = e.message ?: "Gagal membuka port $port") }
            Result.failure(e)
        }
    }

    @Synchronized
    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        } finally {
            serverSocket = null
        }
        _state.update { it.copy(isRunning = false) }
    }

    private suspend fun handleClient(socket: Socket) {
        socket.use { sock ->
            sock.soTimeout = 15_000
            val input = BufferedInputStream(sock.getInputStream())
            val output = sock.getOutputStream()

            val headerBytes = readUntilHeaderEnd(input) ?: return
            val headerText = String(headerBytes, StandardCharsets.US_ASCII)
            val lines = headerText.split("\r\n")
            if (lines.isEmpty()) return

            val reqParts = lines[0].split(" ")
            if (reqParts.size < 2) {
                writeHttp(output, 400, "Bad Request", "application/json", """{"error":"Bad request"}""")
                return
            }
            val method = reqParts[0].uppercase()
            val path = reqParts[1].substringBefore("?")

            val headers = mutableMapOf<String, String>()
            for (i in 1 until lines.size) {
                val sep = lines[i].indexOf(':')
                if (sep > 0) {
                    headers[lines[i].substring(0, sep).trim().lowercase()] =
                        lines[i].substring(sep + 1).trim()
                }
            }

            // CORS hanya untuk origin loopback atau origin HTTPS *.ts.net yang diset pengguna
            val origin = headers["origin"]
            val allowedOrigin = if (origin != null && isAllowedOrigin(origin, normalizedFunnelOrigin)) {
                origin
            } else {
                null
            }

            if (method == "OPTIONS") {
                if (origin != null && allowedOrigin == null) {
                    writeHttp(output, 403, "Forbidden", "application/json", """{"error":"Origin tidak diizinkan"}""")
                } else {
                    writeHttp(output, 204, "No Content", "text/plain", "", allowedOrigin)
                }
                return
            }

            if (method == "GET" && path == "/health") {
                val body = JSONObject()
                    .put("status", "ok")
                    .put("service", "ai-brush-mcp")
                    .put("authRequired", enforceAuth)
                    .put("requests", _state.value.requestCount)
                    .toString()
                writeHttp(output, 200, "OK", "application/json", body, allowedOrigin)
                return
            }

            if (!checkRateLimit()) {
                drainSmallBody(input, headers)
                writeHttp(
                    output,
                    429,
                    "Too Many Requests",
                    "application/json",
                    """{"error":"Terlalu banyak permintaan MCP. Coba lagi sebentar."}""",
                    allowedOrigin
                )
                finishSocketOutput(sock)
                return
            }

            if (enforceAuth) {
                val bearer = headers["authorization"]
                    ?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }
                    ?.substring(7)
                    ?.trim()
                val custom = headers["x-mcp-token"]?.trim()
                val tokenValid = (bearer != null && constantTimeEquals(bearer, expectedTokenBytes)) ||
                    (custom != null && constantTimeEquals(custom, expectedTokenBytes))
                if (!tokenValid) {
                    drainSmallBody(input, headers)
                    writeHttp(output, 401, "Unauthorized", "application/json", """{"error":"Token MCP tidak valid"}""", allowedOrigin)
                    finishSocketOutput(sock)
                    return
                }
            }

            if (origin != null && allowedOrigin == null && path != "/health") {
                drainSmallBody(input, headers)
                writeHttp(output, 403, "Forbidden", "application/json", """{"error":"Origin tidak diizinkan"}""")
                finishSocketOutput(sock)
                return
            }

            // Streamable HTTP: GET /mcp dengan Accept text/event-stream
            // membuka stream notifikasi server -> client. Tanpa ini client
            // (mis. Claude) meng-cache daftar tool lama dan tool baru
            // (set_brush/undo/hatch_region) tidak pernah muncul.
            if (method == "GET" && (path == "/mcp" || path == "/") &&
                (headers["accept"]?.contains("text/event-stream") == true)
            ) {
                writeSseHeaders(output, allowedOrigin)
                val listChanged = JSONObject()
                    .put("jsonrpc", "2.0")
                    .put("method", "notifications/tools/list_changed")
                    .toString()
                output.write("event: message\r\ndata: $listChanged\r\n\r\n".toByteArray(StandardCharsets.UTF_8))
                output.flush()
                // Keepalive sampai client memutus / server berhenti.
                while (_state.value.isRunning && !sock.isClosed) {
                    Thread.sleep(15_000)
                    output.write(": keepalive\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                    output.flush()
                }
                return
            }

            if (method != "POST" || (path != "/mcp" && path != "/")) {
                drainSmallBody(input, headers)
                writeHttp(output, 404, "Not Found", "application/json", """{"error":"Gunakan POST /mcp atau GET /health"}""", allowedOrigin)
                finishSocketOutput(sock)
                return
            }

            val contentLength = headers["content-length"]?.toIntOrNull()
            if (contentLength == null || contentLength < 0) {
                writeHttp(output, 411, "Length Required", "application/json", """{"error":"Header Content-Length wajib ada"}""", allowedOrigin)
                finishSocketOutput(sock)
                return
            }
            if (contentLength > MAX_BODY_BYTES) {
                writeHttp(output, 413, "Payload Too Large", "application/json", """{"error":"Body terlalu besar (maks 2 MB)"}""", allowedOrigin)
                finishSocketOutput(sock)
                return
            }

            val bodyBytes = ByteArray(contentLength)
            var readTotal = 0
            while (readTotal < contentLength) {
                val r = input.read(bodyBytes, readTotal, contentLength - readTotal)
                if (r < 0) break
                readTotal += r
            }
            val rawBody = String(bodyBytes, 0, readTotal, StandardCharsets.UTF_8)

            val responseJson = try {
                engine.handleJsonRpc(rawBody) { toolName ->
                    _state.update { it.copy(requestCount = it.requestCount + 1, lastToolName = toolName) }
                }
            } catch (e: Exception) {
                // Jangan diam menutup socket: agent melihat server tidak
                // merespons. Balas error JSON-RPC yang jelas.
                JSONObject()
                    .put("jsonrpc", "2.0")
                    .put("id", JSONObject.NULL)
                    .put("error", JSONObject().put("code", -32603).put("message", "Internal error: ${e.message ?: e.javaClass.simpleName}"))
                    .toString()
            }

            if (responseJson == null) {
                writeHttp(output, 202, "Accepted", "application/json", "", allowedOrigin)
            } else {
                writeHttp(output, 200, "OK", "application/json", responseJson, allowedOrigin)
            }
            finishSocketOutput(sock)
        }
    }

    private fun writeSseHeaders(out: OutputStream, allowedOrigin: String?) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 200 OK\r\n")
        sb.append("Content-Type: text/event-stream; charset=utf-8\r\n")
        sb.append("Cache-Control: no-cache\r\n")
        sb.append("Connection: keep-alive\r\n")
        if (allowedOrigin != null) {
            sb.append("Access-Control-Allow-Origin: ").append(allowedOrigin).append("\r\n")
            sb.append("Access-Control-Allow-Headers: Content-Type, Authorization, X-MCP-Token\r\n")
            sb.append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
        }
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(StandardCharsets.US_ASCII))
        out.flush()
    }

    private fun drainSmallBody(input: BufferedInputStream, headers: Map<String, String>) {
        val len = headers["content-length"]?.toIntOrNull() ?: return
        if (len <= 0 || len > 64 * 1024) return
        val buf = ByteArray(1024)
        var remaining = len
        while (remaining > 0) {
            val r = input.read(buf, 0, minOf(buf.size, remaining))
            if (r < 0) break
            remaining -= r
        }
    }

    private fun finishSocketOutput(sock: Socket) {
        try {
            sock.shutdownOutput()
        } catch (_: Exception) {
        }
    }

    private fun readUntilHeaderEnd(input: BufferedInputStream): ByteArray? {
        val buf = java.io.ByteArrayOutputStream()
        var matched = 0
        while (buf.size() < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b < 0) return null
            buf.write(b)
            matched = when {
                matched == 0 && b == '\r'.code -> 1
                matched == 1 && b == '\n'.code -> 2
                matched == 2 && b == '\r'.code -> 3
                matched == 3 && b == '\n'.code -> 4
                b == '\r'.code -> 1
                else -> 0
            }
            if (matched == 4) return buf.toByteArray()
        }
        return null
    }

    private fun writeHttp(
        out: OutputStream,
        code: Int,
        reason: String,
        contentType: String,
        body: String,
        allowedOrigin: String? = null
    ) {
        val bodyBytes = body.toByteArray(StandardCharsets.UTF_8)
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
        sb.append("Content-Type: ").append(contentType).append("; charset=utf-8\r\n")
        sb.append("Content-Length: ").append(bodyBytes.size).append("\r\n")
        sb.append("Connection: close\r\n")
        if (allowedOrigin != null) {
            sb.append("Access-Control-Allow-Origin: ").append(allowedOrigin).append("\r\n")
            sb.append("Access-Control-Allow-Headers: Content-Type, Authorization, X-MCP-Token\r\n")
            sb.append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
        }
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(StandardCharsets.US_ASCII))
        if (bodyBytes.isNotEmpty()) out.write(bodyBytes)
        out.flush()
    }

    @Synchronized
    private fun checkRateLimit(nowMs: Long = System.currentTimeMillis()): Boolean {
        while (rateTimestamps.isNotEmpty() && nowMs - rateTimestamps.first() > RATE_WINDOW_MS) {
            rateTimestamps.removeFirst()
        }
        if (rateTimestamps.size >= MAX_REQUESTS_PER_WINDOW) {
            return false
        }
        rateTimestamps.addLast(nowMs)
        return true
    }

    companion object {
        private const val MAX_HEADER_BYTES = 16 * 1024
        private const val MAX_BODY_BYTES = 2 * 1024 * 1024
        private const val RATE_WINDOW_MS = 10_000L
        private const val MAX_REQUESTS_PER_WINDOW = 60

        fun constantTimeEquals(provided: String, expectedBytes: ByteArray): Boolean {
            if (expectedBytes.isEmpty()) return false
            val providedBytes = provided.toByteArray(StandardCharsets.UTF_8)
            return MessageDigest.isEqual(providedBytes, expectedBytes)
        }

        fun isLoopbackOrigin(origin: String): Boolean {
            val lower = origin.trim().lowercase().trimEnd('/')
            return lower == "http://127.0.0.1" ||
                lower == "http://localhost" ||
                lower == "https://127.0.0.1" ||
                lower == "https://localhost" ||
                lower.matches(Regex("^https?://(127\\.0\\.0\\.1|localhost):\\d{1,5}$"))
        }

        fun isAllowedOrigin(origin: String, allowedFunnelOrigin: String?): Boolean {
            if (isLoopbackOrigin(origin)) return true
            val normalizedAllowed = allowedFunnelOrigin?.trim()?.lowercase()?.trimEnd('/') ?: return false
            return origin.trim().lowercase().trimEnd('/') == normalizedAllowed
        }
    }
}
