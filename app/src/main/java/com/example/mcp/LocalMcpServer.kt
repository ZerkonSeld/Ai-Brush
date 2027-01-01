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

/**
 * Server HTTP/1.1 lokal untuk MCP (Model Context Protocol).
 * Keamanan ketat:
 * - WAJIB bind hanya ke loopback 127.0.0.1 (tidak pernah 0.0.0.0 / remote!).
 * - Membatasi ukuran body maksimum 2 MB dan timeout baca 15 detik.
 * - Mendukung opsional Bearer token lokal bila diset.
 */
class LocalMcpServer(
    private val engine: McpBridgeEngine,
    private val port: Int = McpServerState.DEFAULT_PORT,
    private val authToken: String = ""
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    private val _state = MutableStateFlow(
        McpServerState(
            isRunning = false,
            host = McpServerState.DEFAULT_HOST,
            port = port,
            requireToken = authToken.isNotBlank()
        )
    )
    val state: StateFlow<McpServerState> = _state.asStateFlow()

    @Synchronized
    fun start(): Result<Unit> {
        if (_state.value.isRunning) return Result.success(Unit)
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
                        break
                    }
                    launch { handleClient(client) }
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

            // CORS hanya untuk origin loopback / kosong
            val origin = headers["origin"]
            val allowedOrigin = if (origin != null && isLoopbackOrigin(origin)) origin else null

            if (method == "OPTIONS") {
                writeHttp(output, 204, "No Content", "text/plain", "", allowedOrigin)
                return
            }

            if (method == "GET" && path == "/health") {
                val body = JSONObject()
                    .put("status", "ok")
                    .put("service", "ai-brush-mcp")
                    .put("endpoint", _state.value.endpointUrl)
                    .put("requests", _state.value.requestCount)
                    .toString()
                writeHttp(output, 200, "OK", "application/json", body, allowedOrigin)
                return
            }

            if (authToken.isNotBlank()) {
                val bearer = headers["authorization"]?.removePrefix("Bearer ")?.trim()
                val custom = headers["x-mcp-token"]?.trim()
                if (bearer != authToken && custom != authToken) {
                    writeHttp(output, 401, "Unauthorized", "application/json", """{"error":"Token MCP tidak valid"}""", allowedOrigin)
                    return
                }
            }

            if (method != "POST" || (path != "/mcp" && path != "/")) {
                writeHttp(output, 404, "Not Found", "application/json", """{"error":"Gunakan POST /mcp atau GET /health"}""", allowedOrigin)
                return
            }

            val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
            if (contentLength < 0 || contentLength > MAX_BODY_BYTES) {
                writeHttp(output, 413, "Payload Too Large", "application/json", """{"error":"Body terlalu besar"}""", allowedOrigin)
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

            val responseJson = engine.handleJsonRpc(rawBody) { toolName ->
                _state.update { it.copy(requestCount = it.requestCount + 1, lastToolName = toolName) }
            }

            if (responseJson == null) {
                writeHttp(output, 202, "Accepted", "application/json", "", allowedOrigin)
            } else {
                writeHttp(output, 200, "OK", "application/json", responseJson, allowedOrigin)
            }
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

    companion object {
        private const val MAX_HEADER_BYTES = 16 * 1024
        private const val MAX_BODY_BYTES = 2 * 1024 * 1024

        fun isLoopbackOrigin(origin: String): Boolean {
            val lower = origin.trim().lowercase()
            return lower.startsWith("http://127.0.0.1") ||
                lower.startsWith("http://localhost") ||
                lower.startsWith("https://127.0.0.1") ||
                lower.startsWith("https://localhost")
        }
    }
}
