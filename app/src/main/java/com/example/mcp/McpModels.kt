package com.example.mcp

import com.example.domain.CalibrationMap
import com.example.domain.ExecutionPlan
import com.example.domain.ExecutionStatus
import com.example.domain.ValidatedStroke
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.security.SecureRandom

/** Konfigurasi & validasi mode eksternal Tailscale Funnel untuk server MCP lokal. */
data class McpFunnelConfig(
    val enabled: Boolean = false,
    val publicBaseUrl: String = "",
    val authToken: String = "",
    val nodeHostname: String = DEFAULT_NODE_HOSTNAME
) {
    val normalizedHostname: String
        get() {
            val clean = sanitizeHostname(nodeHostname) ?: return DEFAULT_NODE_HOSTNAME
            return migrateHostname(clean)
        }

    /** URL origin HTTPS tervalidasi (mis. https://node-1.tail1234.ts.net) atau null jika tidak valid/kosong. */
    val normalizedOrigin: String? get() = normalizeTailscaleOrigin(publicBaseUrl)

    /** Endpoint MCP publik lengkap (https://<host>.ts.net/mcp) atau null bila URL belum valid. */
    val publicEndpointUrl: String? get() = normalizedOrigin?.let { "$it/mcp" }

    val isTokenStrong: Boolean get() = authToken.trim().length >= MIN_TOKEN_LENGTH

    val isReadyForExternal: Boolean
        get() = enabled && isTokenStrong && normalizedOrigin != null

    /** Perintah siap salin (tanpa menyimpan auth key di kode/aplikasi) untuk node terisolasi persisten. */
    fun buildFunnelCommands(port: Int = McpServerState.DEFAULT_PORT): String =
        "TAILSCALE_AUTHKEY=\"\$TS_AUTHKEY\" TAILSCALE_HOSTNAME=$normalizedHostname MCP_PORT=$port ISOLATED_NODE=1 ./scripts/start-tailscale-funnel.sh"

    fun buildDirectAuthKeyCommand(port: Int = McpServerState.DEFAULT_PORT): String =
        "tailscale up --authkey=<key> --hostname=$normalizedHostname && tailscale funnel --bg $port"

    fun buildDisableCommand(): String = "tailscale funnel --bg off"

    /** JSON konfigurasi siap tempel untuk klien MCP eksternal (menggunakan escaping JSONObject). */
    fun buildClientConfigJson(): String? {
        val url = publicEndpointUrl ?: return null
        val token = authToken.trim()
        if (token.length < MIN_TOKEN_LENGTH) return null
        val headers = JSONObject().put("Authorization", "Bearer $token")
        val server = JSONObject()
            .put("url", url)
            .put("headers", headers)
        return JSONObject()
            .put("mcpServers", JSONObject().put("ai-brush", server))
            .toString(2)
    }

    companion object {
        const val MIN_TOKEN_LENGTH = 24
        const val DEFAULT_NODE_HOSTNAME = "node-brush"
        const val LEGACY_NODE_HOSTNAME = "node-1"
        private const val HEX_CHARS = "0123456789abcdef"
        private val HOSTNAME_REGEX = Regex("^[a-z0-9]([a-z0-9-]*[a-z0-9])?$")
        private val secureRandom = SecureRandom()

        /**
         * Migrasi hostname tersimpan yang mati/bentrok:
         * - "node-1" default lama bentrok node 9Router -> node-brush.
         * - "node-brush-1"/"node-brush-<angka>" suffix duplikat dari Tailscale saat
         *   node-brush sudah terdaftar; endpoint suffix itu tidak resolve di HP
         *   pemilik (cek /health gagal Unable to resolve host), jadi dimigrasi
         *   kembali ke node-brush yang benar-benar terdaftar.
         */
        fun migrateHostname(clean: String): String = when {
            clean == LEGACY_NODE_HOSTNAME -> DEFAULT_NODE_HOSTNAME
            clean.matches(Regex("^" + Regex.escape(DEFAULT_NODE_HOSTNAME) + "-[0-9]+$")) ->
                DEFAULT_NODE_HOSTNAME
            else -> clean
        }

        fun sanitizeHostname(raw: String): String? {
            val clean = raw.trim().lowercase()
            if (clean.isEmpty() || clean.length > 63) return null
            return clean.takeIf { HOSTNAME_REGEX.matches(it) }
        }

        /** Token acak kriptografis 192-bit (48 karakter hex, aman di API 24+ & JVM). */
        fun generateToken(): String {
            val bytes = ByteArray(24)
            secureRandom.nextBytes(bytes)
            val sb = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                val v = b.toInt() and 0xFF
                sb.append(HEX_CHARS[v ushr 4])
                sb.append(HEX_CHARS[v and 0x0F])
            }
            return sb.toString()
        }

        /**
         * Hanya mengizinkan origin HTTPS murni menuju domain *.ts.net (Tailscale MagicDNS/Funnel)
         * tanpa userinfo, query, atau fragment.
         */
        fun normalizeTailscaleOrigin(raw: String): String? {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isEmpty()) return null
            val candidate = trimmed.removeSuffix("/mcp")
            val uri = try {
                URI(candidate)
            } catch (_: Exception) {
                return null
            }
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme != "https") return null
            if (uri.userInfo != null || uri.query != null || uri.fragment != null) return null
            val host = uri.host?.lowercase() ?: return null
            if (!host.endsWith(".ts.net") || host.length <= ".ts.net".length) return null
            // Origin lama node-1 menunjuk node 9Router, bukan AI Brush — abaikan.
            if (host.startsWith("$LEGACY_NODE_HOSTNAME.")) return null
            // Origin suffix duplikat node-brush-<angka> tidak resolve: migrasi
            // label pertamanya ke node-brush, tailnet-nya dipertahankan.
            val migratedHost = host.replaceFirst(
                Regex("^" + Regex.escape(DEFAULT_NODE_HOSTNAME) + "-[0-9]+(?=\\.)"),
                DEFAULT_NODE_HOSTNAME
            )
            if (!host.matches(Regex("^[a-z0-9.-]+$")) || host.contains("..")) return null
            val path = uri.path.orEmpty()
            if (path.isNotEmpty() && path != "/") return null
            val portPart = if (uri.port != -1 && uri.port != 443) {
                if (uri.port !in listOf(443, 8443, 10000)) return null
                ":${uri.port}"
            } else {
                ""
            }
            return "https://$migratedHost$portPart"
        }
    }
}

/** Status jujur server MCP lokal (loopback 127.0.0.1 saja). */
data class McpServerState(
    val isRunning: Boolean = false,
    val host: String = DEFAULT_HOST,
    val port: Int = DEFAULT_PORT,
    val requestCount: Int = 0,
    val lastToolName: String? = null,
    val lastError: String? = null,
    val requireToken: Boolean = false,
    val funnelEnabled: Boolean = false,
    val funnelEndpointUrl: String? = null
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

enum class ChatSender {
    USER,
    AGENT
}

data class McpChatMessage(
    val id: Int,
    val sender: ChatSender,
    val author: String,
    val text: String,
    val timestampMs: Long = System.currentTimeMillis(),
    /** Sudah dibaca minimal satu agent (broadcast: pesan tetap tersimpan untuk agent lain). */
    val readByAgent: Boolean = false,
    /** Nama agent-agent yang sudah membaca pesan ini. */
    val readByAgents: List<String> = emptyList(),
    /** Jam pertama kali dibaca agent (epoch ms, 0 = belum dibaca). */
    val readAtMs: Long = 0L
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
    fun getChatMessages(sinceId: Int = 0, limit: Int = 20): List<McpChatMessage> = emptyList()
    fun addAgentChatReply(agentName: String, message: String): McpChatMessage? = null
    fun markUserMessagesReadByAgent(upToId: Int, agentName: String = "agent") {}
    /** Panduan template gambar acuan aktif (value map + flow), null bila belum ditempel. */
    fun getTemplateGuide(): com.example.composition.TemplateGuide? = null
    /** Pasang panduan template baru (mis. dari link gambar), persisten. Default jujur gagal. */
    fun setTemplateGuide(guide: com.example.composition.TemplateGuide): Result<String> =
        Result.failure(IllegalStateException("Memasang template tidak didukung host ini."))
    /** Package aplikasi foreground terakhir (bukan AI Brush sendiri), null bila belum diketahui. */
    fun getForegroundPackage(): String? = null
    /** Orientasi layar saat ini: "portrait" / "landscape". */
    fun getOrientation(): String = "portrait"
    /** Profil kalibrasi terkonfirmasi pengguna untuk package+orientasi, null bila belum ada. */
    fun getProfileCalibration(packageName: String, orientation: String): CalibrationMap? = null
    /** Ketuk titik lalu isi teks (input hex). Default jujur gagal bila host tidak mendukung. */
    suspend fun setTextAtPoint(point: com.example.domain.NormalizedPoint, text: String): Result<String> =
        Result.failure(IllegalStateException("Input teks tidak didukung host ini."))
    /** Simpan template aktif ke koleksi tema Speed Draw (diproses sebelum main). */
    fun saveTemplateToCollection(theme: String): Result<String> =
        Result.failure(IllegalStateException("Koleksi template tidak didukung host ini."))
    fun listTemplateCollection(): List<String> = emptyList()
    fun loadTemplateFromCollection(theme: String): com.example.composition.TemplateGuide? = null
    /** Teks yang terlihat di layar (tema + timer saja yang dipakai); baca saja. */
    fun readScreenTexts(): List<String> = emptyList()
    /** Indikator MCP/Funnel untuk agent/pengguna. */
    fun getMcpIndicator(): String = "MCP:?"
    /** Ukuran layar fisik piksel (width, height) untuk rasio canvas piksel. */
    fun getScreenSizePx(): Pair<Int, Int>? = null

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
                    description = "Mengambil screenshot layar nyata melalui Accessibility (Android 14+ takeScreenshotOfWindow jendela target; Android 11-13 area jendela lain ditutup hitam agar floating window tidak ikut) dalam format PNG base64 agar Vision AI bisa melihat canvas Roblox Speed Draw / Draw Me / Kleki secara langsung tanpa API key di dalam aplikasi.",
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
                    description = "Mengetuk HANYA tombol alat gambar yang aman dan sudah terkalibrasi (pencil, color_panel, black_color, size_slider, opacity_slider, undo, atau canvas_point). Marker null = ditolak jujur, koordinat tidak ditebak. canvas_point HANYA titik di dalam canvas, BUKAN untuk tombol UI di luar canvas (undo/panel) — untuk tombol pakai press {name} atau tool undo/set_brush. Untuk ukuran+opacity sekaligus pakai set_brush; untuk undo berulang pakai tool undo. Memblokir keras Submit, Go Back, Sampah, Toko, tombol berbayar, dan semua zona terlarang.",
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
                                        .put("opacity_slider")
                                        .put("undo")
                                        .put("canvas_point")
                                )
                        )
                        .put(
                            "value",
                            JSONObject()
                                .put("type", "number")
                                .put("description", "Opsional 0..1 khusus untuk size_slider/opacity_slider.")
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
                    description = "AKURASI: smoothing DEFAULT ringan dan MEMPERTAHANKAN sudut tajam (kotak tidak jadi bulat); smoothing=false per stroke/batch berarti TANPA smoothing sama sekali, titik persis apa adanya (zigzag tajam & stroke pendek detail tidak hilang); coordinate_space=normalized memakai desimal 0..1, grid100/grid1000 grid halus, default grid50 tetap didukung; wait_until_done_ms menunggu eksekusi selesai. Menggambar batch stroke tervalidasi pada grid semantik 50x50 di dalam canvas yang sudah dikonfirmasi pengguna. Memblokir otomatis zona terlarang (Submit, Go Back, Sampah, Toko) serta scaffold internal. Respons SELALU memuat submitted, accepted, rejectedCount, dan rejectedStrokes [{index,region,stage,reason}] per stroke yang gugur (stage: validator/safety_guard/template) — bila 50 terkirim 36 diterima, 14 sisanya terdaftar beralasan di sana.",
                    properties = JSONObject()
                        .put(
                            "label",
                            JSONObject()
                                .put("type", "string")
                                .put("description", "Label singkat batch dari AI vision.")
                        )
                        .put(
                            "reply",
                            JSONObject()
                                .put("type", "string")
                                .put("description", "Balasan teks singkat opsional untuk ditampilkan langsung di composer chat pill.")
                        )
                        .put(
                            "agent_name",
                            JSONObject()
                                .put("type", "string")
                                .put("description", "Nama agent pengirim (default: Muse).")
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
                        .put("coordinate_space", JSONObject().put("type", "string").put("enum", JSONArray().put("grid50").put("normalized").put("grid100").put("grid1000")).put("description", "Ruang koordinat titik: grid50 default 0..50, normalized desimal 0..1, grid100 0..100, grid1000 0..1000."))
                        .put("smoothing", JSONObject().put("type", "boolean").put("description", "Default true = smoothing ringan, sudut tajam dipertahankan (kotak tetap kotak). false = TANPA smoothing sama sekali, titik persis apa adanya untuk seluruh batch (per stroke juga bisa)."))
                        .put("wait_until_done_ms", JSONObject().put("type", "integer").put("description", "Tunggu eksekusi selesai sampai sekian ms (maks 120000); respons memuat finishedWithinWait."))
                        .put(
                            "strokes",
                            JSONObject()
                                .put("type", "array")
                                .put("description", "Daftar perintah stroke grid 50x50 (minimal 2 titik per stroke). Wajib berada di dalam allowedDrawRegionGrid bila pembatasan region aktif.")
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
                    name = "hatch_region",
                    description = "ARSIR MATEMATIS RATA: agent cukup kirim area poligon + sudut + jarak/kepadatan, aplikasi membuat garis arsir sejajar berjarak rata dan memotongnya tepat di batas poligon (jangan mengetik koordinat tiap garis). Grid 0..50. angle_deg: 0=mendatar, 90=tegak, 45=diagonal turun, -45=diagonal naik. spacing=jarak antar garis satuan grid (0.35..5, mis. 0.8 rapat rapi untuk brush kecil); atau density 0..1 sebagai alternatif (1=paling rapat). Mode: lines (default sejajar), cross (dua keluarga bersilangan, cross_angle_deg default 90, untuk gelap pekat), curve (garis melengkung sinus mengikuti kontur/flow, curve_amplitude default 0.8 grid, untuk rambut/jubah tidak kaku). Maks 240 garis per panggilan. Melewati StrokeValidator + SafetyGuard + region aktif yang sama dengan draw_strokes. Bila template acuan aktif dan arsir menaikkan error template (area keepWhite), DITOLAK seperti simulate_strokes kecuali force=true. dry_run=true hanya menghitung garis+error tanpa menggambar. Contoh: {\"polygon\":[[15,10],[35,10],[38,30],[20,38],[13,25]],\"angle_deg\":45,\"spacing\":0.8,\"region\":\"rambut\",\"targetValue\":0.9,\"reason\":\"massa gelap rambut mengikuti flow template\"}",
                    properties = JSONObject()
                        .put(
                            "polygon",
                            JSONObject()
                                .put("type", "array")
                                .put("description", "Poligon area arsir, array [x,y] grid 0..50, minimal 3 titik. Garis dipotong tepat di batas poligon.")
                                .put("items", JSONObject().put("type", "array"))
                        )
                        .put(
                            "angle_deg",
                            JSONObject()
                                .put("type", "number")
                                .put("description", "Sudut arah garis arsir derajat: 0 mendatar, 90 tegak, 45 diagonal turun, -45 diagonal naik. Default 45.")
                        )
                        .put("mode", JSONObject().put("type", "string").put("description", "lines|cross|curve. Default lines."))
                        .put("cross_angle_deg", JSONObject().put("type", "number").put("description", "Offset sudut keluarga kedua mode cross (default 90)."))
                        .put("curve_amplitude", JSONObject().put("type", "number").put("description", "Amplitudo lengkung mode curve satuan grid 0..3 (default 0.8)."))
                        .put(
                            "spacing",
                            JSONObject()
                                .put("type", "number")
                                .put("description", "Jarak antar garis satuan grid 0.35..5 (mis. 0.8). Bila diisi, density diabaikan.")
                        )
                        .put(
                            "density",
                            JSONObject()
                                .put("type", "number")
                                .put("description", "Alternatif spacing: kepadatan 0..1 (1=paling rapat spacing 0.4, 0=renggang spacing 2.5).")
                        )
                        .put(
                            "region",
                            JSONObject()
                                .put("type", "string")
                                .put("description", "Nama region keputusan, mis. rambut/jenggot/jubah. Wajib.")
                        )
                        .put(
                            "targetValue",
                            JSONObject()
                                .put("type", "number")
                                .put("description", "Target kegelapan region 0.0..1.0 (default 0.85).")
                        )
                        .put(
                            "reason",
                            JSONObject()
                                .put("type", "string")
                                .put("description", "Alasan keputusan arsir tertulis jelas. Wajib.")
                        )
                        .put(
                            "width_grid",
                            JSONObject()
                                .put("type", "number")
                                .put("description", "Ketebalan garis grid 0.1..2 (default 0.35, tipis untuk arsir rapi).")
                        )
                        .put(
                            "dry_run",
                            JSONObject()
                                .put("type", "boolean")
                                .put("description", "true = hitung garis dan error template saja, tidak menggambar.")
                        )
                        .put(
                            "force",
                            JSONObject()
                                .put("type", "boolean")
                                .put("description", "true = tetap gambar walau error template naik (default false: ditolak).")
                        )
                        .put(
                            "label",
                            JSONObject()
                                .put("type", "string")
                                .put("description", "Label singkat batch.")
                        )
                        .put(
                            "reply",
                            JSONObject()
                                .put("type", "string")
                                .put("description", "Balasan teks singkat opsional untuk composer chat pill.")
                        )
                        .put(
                            "agent_name",
                            JSONObject()
                                .put("type", "string")
                                .put("description", "Nama agent pengirim (default: Muse).")
                        )
                        .put(
                            "replace_plan",
                            JSONObject()
                                .put("type", "boolean")
                                .put("description", "true untuk mengganti rencana preview, false untuk menambahkan.")
                        ),
                    required = listOf("polygon", "region", "reason")
                )
            )
            put(
                tool(
                    name = "trace_template",
                    description = "TRACE ARSIRAN BERTINGKAT dari gambar acuan/template aktif: aplikasi membaca value map + flow get_template_guide, lalu mengarsir otomatis gelap rapat, terang renggang, keepWhite kosong, arah mengikuti flow bentuk (rambut/jenggot/jubah). Ini jalur paling realistis: agent tidak mengetik koordinat. dry_run DEFAULT true = hitung dulu (generatedStrokes, bands per tingkat, error template, rejectedStrokes) tanpa menggambar; panggil lagi dry_run=false untuk menggambar. Rasio gambar dijaga letterbox terhadap canvas fisik (tidak meregang vertikal), segmen arsir digabung jadi stroke panjang searah, kontur siluet digambar pertama (contour default true). Brush kecil diatur otomatis via set_brush bila slider terkalibrasi (auto_brush default true, brush_size default 0.08); bila belum terkalibrasi respons memuat brushWarning eksplisit. Melewati StrokeValidator + SafetyGuard + region aktif; batch yang menaikkan error template ditolak kecuali force=true. Tanpa template aktif ditolak jujur (minta pengguna menempel gambar acuan di Studio). Contoh: {\"dry_run\":true,\"max_strokes\":600} lalu {\"dry_run\":false,\"max_strokes\":600,\"reply\":\"Trace template dijalankan\"}",
                    properties = JSONObject()
                        .put("dry_run", JSONObject().put("type", "boolean").put("description", "Default true: simulasi/hitung saja. false = benar-benar menggambar."))
                        .put("max_strokes", JSONObject().put("type", "integer").put("description", "Batas stroke trace (default 600, maks 1200). Kelebihan membuat spacing diperlebar otomatis dan dilaporkan spacingScaled, bukan memotong diam-diam."))
                        .put("min_value", JSONObject().put("type", "number").put("description", "Sel value di bawah ini dikosongkan/keepWhite (default 0.12). Turunkan untuk arsir area sangat terang."))
                        .put("width_grid", JSONObject().put("type", "number").put("description", "Ketebalan garis grid 0.1..2 (default 0.3)."))
                        .put("levels", JSONObject().put("type", "integer").put("description", "Tingkat kegelapan arsir gradien 4..6 (default 5, mode Garis realistis)."))
                        .put("contour", JSONObject().put("type", "boolean").put("description", "Default true: kontur siluet digambar pertama sebelum arsiran."))
                        .put("auto_brush", JSONObject().put("type", "boolean").put("description", "Default true: atur brush kecil via slider terkalibrasi sebelum menggambar; belum terkalibrasi = brushWarning di respons."))
                        .put("brush_size", JSONObject().put("type", "number").put("description", "Ukuran brush 0..1 untuk auto_brush (default 0.08)."))
                        .put("silhouette_first", JSONObject().put("type", "boolean").put("description", "true = urutan gelap ke terang agar bentuk terbaca duluan."))
                        .put("deadline_s", JSONObject().put("type", "number").put("description", "Batas durasi detik; detail ekor dipotong agar muat, estimasi dilaporkan estimatedSeconds."))
                        .put("force", JSONObject().put("type", "boolean").put("description", "true = tetap gambar walau error template naik (default false)."))
                        .put("replace_plan", JSONObject().put("type", "boolean").put("description", "true untuk mengganti rencana preview."))
                        .put("label", JSONObject().put("type", "string").put("description", "Label singkat batch."))
                        .put("reply", JSONObject().put("type", "string").put("description", "Balasan teks singkat opsional untuk composer chat pill."))
                        .put("agent_name", JSONObject().put("type", "string").put("description", "Nama agent pengirim (default: Muse).")),
                    required = emptyList()
                )
            )
            put(
                tool(
                    name = "set_brush",
                    description = "Mengatur ukuran dan/atau opacity brush aplikasi target lewat slider yang SUDAH terkalibrasi pengguna. size/opacity 0.0..1.0 (arsir rapi: size kecil mis. 0.1). Marker slider null = bagian itu ditolak jujur di notApplied dengan instruksi kalibrasi, koordinat TIDAK ditebak; hasil parsial dilaporkan applied vs notApplied. Cek brushToolsCalibrated di get_calibration dulu. Contoh: {\"size\":0.1,\"opacity\":0.85}",
                    properties = JSONObject()
                        .put("size", JSONObject().put("type", "number").put("description", "Ukuran brush 0.0..1.0 sepanjang track slider ukuran terkalibrasi."))
                        .put("opacity", JSONObject().put("type", "number").put("description", "Opacity brush 0.0..1.0 sepanjang track slider opacity terkalibrasi.")),
                    required = emptyList()
                )
            )
            put(
                tool(
                    name = "undo",
                    description = "Mengetuk tombol undo aplikasi target yang SUDAH terkalibrasi pengguna, count kali (1..10, default 1) — untuk membatalkan stroke salah tanpa menghapus canvas. Marker undo null = ditolak jujur dengan instruksi menandai tombol Undo di tab Kalibrasi; koordinat tidak ditebak. Sesudah undo periksa canvas dengan capture_screen. Contoh: {\"count\":3}",
                    properties = JSONObject()
                        .put("count", JSONObject().put("type", "integer").put("description", "Jumlah ketuk undo 1..10 (default 1).")),
                    required = emptyList()
                )
            )

            put(
                tool(
                    name = "list_controls",
                    description = "Daftar kontrol generik aplikasi target (pencil/color_panel/black_color/size_slider/opacity_slider/undo/color_palette/hue_slider/sv_box/hex_input/color_indicator) beserta status calibrated/not_calibrated untuk package foreground + orientasi saat ini. Kalibrasi HANYA oleh pengguna; deteksi otomatis hanya saran, konfirmasi pengguna wajib. Kontrol not_calibrated tidak ditebak koordinatnya.",
                    properties = JSONObject(),
                    required = emptyList()
                )
            )
            put(
                tool(
                    name = "press",
                    description = "Tekan kontrol generik terkalibrasi berdasarkan nama (lihat list_controls). Slider menerima value 0..1. Nama terlarang (submit/go_back/trash/shop/paid) selalu diblokir keras. Belum terkalibrasi = status not_calibrated, koordinat tidak ditebak. Contoh: {\"name\":\"pencil\"} atau {\"name\":\"size_slider\",\"value\":0.1}",
                    properties = JSONObject()
                        .put("name", JSONObject().put("type", "string").put("description", "Nama kontrol, mis. pencil, undo, color_panel, size_slider"))
                        .put("value", JSONObject().put("type", "number").put("description", "Nilai slider 0..1 (hanya kontrol slider)")),
                    required = listOf("name")
                )
            )
            put(
                tool(
                    name = "set_color",
                    description = "Atur warna brush dari hex; agent cukup memanggil set_color {\"hex\":\"#8B5A2B\"}. Aplikasi mencari sendiri dari area TERKALIBRASI pengguna: palet kotak warna siap pakai (baca pixel tiap kotak, pilih terdekat), atau slider hue + kotak gelap-terang SV (hitung titik ketuk HSV), atau input hex bila ada. Alur: buka panel, pilih, tutup, verifikasi pixel indikator warna aktif; meleset jauh = status failed dan JANGAN lanjut menggambar. Belum terkalibrasi = not_calibrated, tidak ada tebakan koordinat.",
                    properties = JSONObject()
                        .put("hex", JSONObject().put("type", "string").put("description", "Warna hex, mis. #8B5A2B")),
                    required = listOf("hex")
                )
            )

            put(
                tool(
                    name = "erase_region",
                    description = "Hapus area poligon grid 0..50 dengan penghapus aplikasi target yang SUDAH terkalibrasi pengguna: aplikasi mengetuk tombol penghapus, mengarsir area itu untuk menghapus, menunggu selesai, lalu kembali ke pensil bila terkalibrasi. Marker penghapus null = status not_calibrated jujur, koordinat tidak ditebak. dry_run=true hanya menghitung. Untuk membatalkan stroke terakhir pakai undo {\"count\":3} (batch 1..10). Contoh: {\"polygon\":[[10,10],[20,10],[20,20],[10,20]],\"spacing\":1.2,\"region\":\"coretan salah\"}",
                    properties = JSONObject()
                        .put("polygon", JSONObject().put("type", "array").put("description", "Poligon area hapus [x,y] grid 0..50, minimal 3 titik."))
                        .put("spacing", JSONObject().put("type", "number").put("description", "Jarak garis hapus satuan grid (default 1.2)."))
                        .put("region", JSONObject().put("type", "string").put("description", "Nama area yang dihapus."))
                        .put("dry_run", JSONObject().put("type", "boolean").put("description", "true = hitung saja tanpa menghapus."))
                        .put("wait_until_done_ms", JSONObject().put("type", "integer").put("description", "Tunggu eksekusi selesai maks ms (default 60000) sebelum kembali ke pensil.")),
                    required = listOf("polygon")
                )
            )

            put(
                tool(
                    name = "save_template_to_collection",
                    description = "Simpan template acuan aktif ke koleksi tema Speed Draw dengan nama tema. Lakukan SEBELUM main untuk tema yang sering muncul: template diproses jadi stroke duluan, saat ronde jalan draw_theme langsung menggambar tanpa AI mikir/mengarang koordinat.",
                    properties = JSONObject()
                        .put("theme", JSONObject().put("type", "string").put("description", "Nama tema, mis. Monster")),
                    required = listOf("theme")
                )
            )
            put(
                tool(
                    name = "list_template_collection",
                    description = "Daftar tema di koleksi template Speed Draw yang sudah diproses sebelum main.",
                    properties = JSONObject(),
                    required = emptyList()
                )
            )
            put(
                tool(
                    name = "draw_theme",
                    description = "SPEED DRAW tanpa AI mikir saat ronde jalan: tema dari argumen atau dibaca dari teks layar (tema+timer), dicocokkan ke koleksi template, langsung digambar urutan siluet/kontur -> fitur utama -> detail dan dipotong deadline_s (default 45, bisa diatur, tidak dikunci 120s) agar waktu habis tetap terbaca. Timer layar dibaca, reserve_s detik (default 5) disisakan untuk Submit yang ditekan PENGGUNA sendiri; Submit TIDAK PERNAH diketuk aplikasi. Tema tidak ada di koleksi: template paling mirip dipilih + dilaporkan matchSimilarity, koordinat tidak dikarang. dry_run=true hanya menghitung. Risiko ban Roblox ada: private server/akun tes disarankan.",
                    properties = JSONObject()
                        .put("theme", JSONObject().put("type", "string").put("description", "Tema yang tampil, mis. Monster. Kosong = baca dari teks layar."))
                        .put("deadline_s", JSONObject().put("type", "number").put("description", "Batas durasi gambar detik (default 45)."))
                        .put("reserve_s", JSONObject().put("type", "number").put("description", "Detik disisakan untuk Submit manual pengguna (default 5)."))
                        .put("levels", JSONObject().put("type", "integer").put("description", "Tingkat arsir 4..6 (default 5)."))
                        .put("max_strokes", JSONObject().put("type", "integer").put("description", "Batas stroke (default 900)."))
                        .put("dry_run", JSONObject().put("type", "boolean").put("description", "true = hitung saja."))
                        .put("wait_until_done_ms", JSONObject().put("type", "integer").put("description", "Tunggu selesai maks ms.")),
                    required = emptyList()
                )
            )
            put(
                tool(
                    name = "get_chat_messages",
                    description = "TRIGGER CHAT FLOATING: pengguna mengetik di pill floating tanpa membuka aplikasi; pesan masuk antrean persisten. Agent mana pun (Claude/Goku/AI lain) yang terhubung MCP/funnel dengan token sah memanggil tool ini untuk menerima pesan, lalu membalas dengan reply_chat_message; balasan otomatis tampil di floating pill. Membaca antrean pesan persisten dari composer chat pill floating brush. Broadcast: agent mana pun yang terhubung lewat MCP/funnel dengan token sah bisa membaca; pesan tidak dihapus saat dibaca satu agent, gunakan since_id untuk mengejar pesan yang belum dilihat. WAJIB LONG-POLL: panggil berulang dengan wait_ms=25000 dan since_id terakhir agar pesan pill diterima tanpa pengguna men-trigger di chat lain; MCP tidak bisa push ke model, jadi tanpa long-poll pesan menunggu di antrean dan pill menampilkan 'belum ada agent membaca'. Membaca menandai pesan dibaca (nama+jam tampil di pill pengguna).",
                    properties = JSONObject()
                        .put(
                            "since_id",
                            JSONObject()
                                .put("type", "integer")
                                .put("description", "Opsional: hanya ambil pesan dengan id lebih besar dari since_id.")
                        )
                        .put(
                            "limit",
                            JSONObject()
                                .put("type", "integer")
                                .put("description", "Batas jumlah pesan terbaru (1..50, default 20).")
                        )
                        .put(
                            "mark_read",
                            JSONObject()
                                .put("type", "boolean")
                                .put("description", "Catat agent_name ini sudah membaca (default true). Pesan tetap tersimpan untuk agent lain.")
                        )
                        .put(
                            "agent_name",
                            JSONObject()
                                .put("type", "string")
                                .put("description", "Nama agent pembaca (opsional, default 'agent'); dipakai untuk status belum-dibaca per agent.")
                        )
                        .put(
                            "wait_ms",
                            JSONObject()
                                .put("type", "integer")
                                .put("description", "Long-poll: tunggu sampai sekian ms (maks 25000) untuk pesan pengguna baru yang belum dibaca agent ini. Default 0 = langsung kembali.")
                        ),
                    required = emptyList()
                )
            )
            put(
                tool(
                    name = "reply_chat_message",
                    description = "Membalas pesan pengguna; balasan tampil di composer pill floating brush. Sama dengan send_chat_reply.",
                    properties = JSONObject()
                        .put(
                            "message",
                            JSONObject()
                                .put("type", "string")
                                .put("description", "Isi balasan teks singkat yang jelas untuk pengguna.")
                        )
                        .put(
                            "agent_name",
                            JSONObject()
                                .put("type", "string")
                                .put("description", "Nama agent pengirim (opsional, default 'Muse').")
                        ),
                    required = listOf("message")
                )
            )
            put(
                tool(
                    name = "send_chat_reply",
                    description = "Mengirim balasan chat atau pembaruan status dari Muse/agent MCP langsung ke composer pill floating brush pengguna.",
                    properties = JSONObject()
                        .put(
                            "message",
                            JSONObject()
                                .put("type", "string")
                                .put("description", "Isi balasan teks singkat yang jelas untuk pengguna.")
                        )
                        .put(
                            "agent_name",
                            JSONObject()
                                .put("type", "string")
                                .put("description", "Nama agent pengirim (opsional, default 'Muse').")
                        ),
                    required = listOf("message")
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
                    name = "get_scene_ir",
                    description = "Membaca Scene IR dan Error Grid terkini (daftar region defisit gelap terbesar, status macroFormsReady, dan ROI fokus berikutnya) agar agent MCP dapat merencanakan urutan coarse-to-fine secara presisi.",
                    properties = JSONObject(),
                    required = emptyList()
                )
            )
            put(
                tool(
                    name = "simulate_strokes",
                    description = "Menguji batch stroke pada simulasi grid internal untuk memverifikasi apakah error MSE turun nyata sebelum dikomit ke canvas nyata. Garis biasa tanpa field keputusan lengkap DITERIMA (default region/targetValue/directionDeg/reason diisi aplikasi); coordinate_space sama dengan draw_strokes (grid50 default, normalized, grid100, grid1000); smoothing=false mempertahankan titik. Penolakan selalu memuat rejectedStrokes beralasan. Contoh satu garis: {\"strokes\":[{\"points\":[[10,10],[40,10]]}]}",
                    properties = JSONObject().put(
                        "strokes",
                        JSONObject()
                            .put("type", "array")
                            .put("description", "Daftar perintah stroke yang akan disimulasikan; minimal points per stroke, field keputusan opsional di simulasi.")
                    )
                        .put("coordinate_space", JSONObject().put("type", "string").put("enum", JSONArray().put("grid50").put("normalized").put("grid100").put("grid1000")).put("description", "Ruang koordinat, sama dengan draw_strokes."))
                        .put("smoothing", JSONObject().put("type", "boolean").put("description", "Default true = smoothing ringan sudut tajam dipertahankan. false = TANPA smoothing sama sekali.")),
                    required = listOf("strokes")
                )
            )
            put(
                tool(
                    name = "set_template_from_url",
                    description = "GAMBAR DARI LINK jadi panduan arsir: unduh gambar http/https dari link yang diberikan pengguna/agent, decode, lalu buat template guide yang sama seperti tempel gambar acuan (valueMapAscii + flowMapAscii + regions dark/mid/keepWhite), disimpan persisten. Sesudah ini baca get_template_guide, lalu trace_template/hatch_region/draw_strokes mengikuti arsirnya. Hanya http/https (https disarankan; http bisa diblokir kebijakan cleartext Android); host lokal/private dan redirect ke alamat lokal ditolak; batas 8MB, 4096px/sisi, timeout. Link gagal/bukan gambar/terlalu besar ditolak jujur dan template lama tidak ditimpa. Contoh: {\"url\":\"https://example.com/jesus.png\",\"theme\":\"Jesus profil\"}",
                    properties = JSONObject()
                        .put("url", JSONObject().put("type", "string").put("description", "Link langsung file gambar http/https (PNG/JPEG/WebP/GIF)."))
                        .put("theme", JSONObject().put("type", "string").put("description", "Nama tema/template (opsional).")),
                    required = listOf("url")
                )
            )
            put(
                tool(
                    name = "get_template_guide",
                    description = "Membaca panduan template dari gambar acuan yang ditempel pengguna di Studio (bukan jiplakan garis). Mengembalikan valueMapAscii ringkasan 100x100 dari pembacaan pixel 560x560 digit 0..9 (detail wajah dipertahankan; 0=biarkan putih, 9=hitam pekat; sel internal selebar 50/560; valueMapAsciiCoarse100/50/25 ringkasan kasar agar mudah dibaca, trace internal memakai 560x560 penuh dan hanya area bukan putih), flowMapAscii arah arsir per sel ('-' mendatar, '|' tegak, '/' naik, '\\' turun, '.' jangan diarsir), regions dark/mid/keepWhite berkoordinat grid 0..50, langkah howToDraw, dan exampleStroke. Baca ini SEBELUM menggambar bila templateGuideActive, uji batch dengan simulate_strokes (error dihitung terhadap template ini), lalu draw_strokes mengikuti value+flow.",
                    properties = JSONObject(),
                    required = emptyList()
                )
            )
            put(
                tool(
                    name = "get_execution_status",
                    description = "Status eksekusi gambar nyata (running/paused/percent/stroke selesai). wait_ms>0 = mode tunggu long-poll sampai eksekusi idle/selesai atau timeout (maks 120000), respons finishedWithinWait. Pakai ini sebelum capture_screen agar tidak memotret gambar setengah jadi.",
                    properties = JSONObject()
                        .put("wait_ms", JSONObject().put("type", "integer").put("description", "Tunggu sampai idle maks sekian ms (default 0 = langsung).")),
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
