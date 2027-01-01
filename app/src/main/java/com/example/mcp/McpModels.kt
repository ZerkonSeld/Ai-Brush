package com.example.mcp

import com.example.domain.CalibrationMap
import com.example.domain.ExecutionPlan
import com.example.domain.ExecutionStatus
import com.example.domain.ValidatedStroke
import org.json.JSONArray
import org.json.JSONObject

/** Status jujur server MCP lokal (loopback 127.0.0.1 saja). */
data class McpServerState(
    val isRunning: Boolean = false,
    val host: String = DEFAULT_HOST,
    val port: Int = DEFAULT_PORT,
    val requestCount: Int = 0,
    val lastToolName: String? = null,
    val lastError: String? = null,
    val requireToken: Boolean = false
) {
    val endpointUrl: String get() = "http://$host:$port/mcp"
    val healthUrl: String get() = "http://$host:$port/health"

    companion object {
        const val DEFAULT_HOST = "127.0.0.1"
        const val DEFAULT_PORT = 20129
        const val PROTOCOL_VERSION = "2024-11-05"
    }
}

/** Frame screenshot nyata yang dikirim ke Vision AI melalui MCP. */
data class CapturedFrame(
    val pngBytes: ByteArray,
    val width: Int,
    val height: Int,
    val cropMode: String,
    val darknessMean: Float
)

/** Kontrak penghubung antara server MCP dan runtime AI Brush. */
interface McpHostBridge {
    fun getCalibration(): CalibrationMap
    fun getExecutionStatus(): ExecutionStatus
    fun getActivePlan(): ExecutionPlan?
    fun isAccessibilityConnected(): Boolean
    suspend fun captureScreenPng(cropCanvas: Boolean): Result<CapturedFrame>
    suspend fun tapNormalizedPoint(point: com.example.domain.NormalizedPoint, toolName: String): Result<String>
    fun submitValidatedStrokes(
        strokes: List<ValidatedStroke>,
        replacePlan: Boolean,
        sourceLabel: String
    ): Result<String>
    fun pauseOrResume(): String
    fun stopDrawing(): String
}

/** Definisi tool MCP resmi (JSON Schema) untuk host Vision AI eksternal. */
object McpToolDefinitions {

    fun buildToolsListJson(): JSONArray {
        return JSONArray().apply {
            put(
                tool(
                    name = "get_calibration",
                    description = "Membaca koordinat canvas ternormalisasi (0..1), zona tombol terlarang, lokasi marker alat (null jika tidak terdeteksi), dan status eksekusi AI Brush saat ini.",
                    properties = JSONObject(),
                    required = emptyList()
                )
            )
            put(
                tool(
                    name = "capture_screen",
                    description = "Mengambil screenshot layar nyata melalui Accessibility takeScreenshot (Android 11+) dalam format PNG base64 agar Vision AI bisa melihat canvas Roblox Speed Draw / Draw Me / Kleki secara langsung tanpa API key di dalam aplikasi.",
                    properties = JSONObject().put(
                        "crop",
                        JSONObject()
                            .put("type", "string")
                            .put("enum", JSONArray().put("canvas").put("full"))
                            .put("description", "canvas = potong ke area canvas terkalibrasi, full = seluruh layar.")
                    ),
                    required = emptyList()
                )
            )
            put(
                tool(
                    name = "tap_tool",
                    description = "Mengetuk HANYA tombol alat gambar yang aman dan sudah terkalibrasi (pencil, color_panel, black_color, size_slider, atau canvas_point). Memblokir keras Submit, Go Back, Sampah, Toko, tombol berbayar, dan semua zona terlarang.",
                    properties = JSONObject()
                        .put(
                            "tool",
                            JSONObject()
                                .put("type", "string")
                                .put(
                                    "enum",
                                    JSONArray()
                                        .put("pencil")
                                        .put("color_panel")
                                        .put("black_color")
                                        .put("size_slider")
                                        .put("canvas_point")
                                )
                        )
                        .put(
                            "value",
                            JSONObject()
                                .put("type", "number")
                                .put("description", "Opsional 0..1 khusus untuk size_slider.")
                        )
                        .put(
                            "x",
                            JSONObject()
                                .put("type", "number")
                                .put("description", "Koordinat grid 0..50 khusus untuk canvas_point.")
                        )
                        .put(
                            "y",
                            JSONObject()
                                .put("type", "number")
                                .put("description", "Koordinat grid 0..50 khusus untuk canvas_point.")
                        ),
                    required = listOf("tool")
                )
            )
            put(
                tool(
                    name = "draw_strokes",
                    description = "Menggambar batch stroke tervalidasi pada grid semantik 50x50 di dalam canvas yang sudah dikonfirmasi pengguna. Memblokir otomatis zona terlarang (Submit, Go Back, Sampah, Toko) serta scaffold internal.",
                    properties = JSONObject()
                        .put(
                            "label",
                            JSONObject()
                                .put("type", "string")
                                .put("description", "Label singkat batch dari AI vision.")
                        )
                        .put(
                            "replace_plan",
                            JSONObject()
                                .put("type", "boolean")
                                .put("description", "true untuk mengganti rencana preview, false untuk menambahkan.")
                        )
                        .put(
                            "macro_forms_ready",
                            JSONObject()
                                .put("type", "boolean")
                                .put("description", "true hanya jika bentuk besar sudah benar sebelum tahap DETAIL.")
                        )
                        .put(
                            "strokes",
                            JSONObject()
                                .put("type", "array")
                                .put("description", "Daftar perintah stroke grid 50x50 (minimal 2 titik per stroke).")
                                .put(
                                    "items",
                                    JSONObject()
                                        .put("type", "object")
                                        .put(
                                            "properties",
                                            JSONObject()
                                                .put("points", JSONObject().put("type", "array"))
                                                .put("phase", JSONObject().put("type", "string"))
                                                .put("region", JSONObject().put("type", "string"))
                                                .put("target_value", JSONObject().put("type", "number"))
                                                .put("direction_deg", JSONObject().put("type", "number"))
                                                .put("reason", JSONObject().put("type", "string"))
                                                .put("width_grid", JSONObject().put("type", "number"))
                                                .put("pressure", JSONObject().put("type", "number"))
                                        )
                                        .put("required", JSONArray().put("points").put("region").put("target_value").put("direction_deg").put("reason"))
                                )
                        ),
                    required = listOf("strokes")
                )
            )
            put(
                tool(
                    name = "list_active_plan",
                    description = "Mengembalikan ringkasan rencana gambar yang sedang aktif di Preview (jumlah stroke, tahap, error MSE).",
                    properties = JSONObject(),
                    required = emptyList()
                )
            )
            put(
                tool(
                    name = "pause_drawing",
                    description = "Menjeda atau melanjutkan eksekusi stroke aktif.",
                    properties = JSONObject(),
                    required = emptyList()
                )
            )
            put(
                tool(
                    name = "stop_drawing",
                    description = "Menghentikan segera semua eksekusi gesture aktif.",
                    properties = JSONObject(),
                    required = emptyList()
                )
            )
        }
    }

    private fun tool(
        name: String,
        description: String,
        properties: JSONObject,
        required: List<String>
    ): JSONObject {
        val schema = JSONObject()
            .put("type", "object")
            .put("properties", properties)
        if (required.isNotEmpty()) {
            schema.put("required", JSONArray(required))
        }
        return JSONObject()
            .put("name", name)
            .put("description", description)
            .put("inputSchema", schema)
    }
}
