package com.example.network

import android.util.Base64
import com.example.domain.ProviderConfig
import com.example.domain.SceneIR
import com.example.domain.VisionCheckResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Klien provider OpenAI-compatible (termasuk preset 9Router lokal http://127.0.0.1:20128/v1).
 * - Test connection melakukan panggilan chat ASLI.
 * - Verifikasi kemampuan vision dilakukan jujur dengan payload gambar kecil.
 *   Model teks saja TIDAK pernah dianggap vision.
 */
class OpenAiCompatibleProvider(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()
) {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun testConnectionAndVision(config: ProviderConfig): VisionCheckResult =
        withContext(Dispatchers.IO) {
            val urlCheck = NetworkPolicyGuard.validateBaseUrl(config.baseUrl)
            if (urlCheck is UrlPolicyResult.Rejected) {
                return@withContext VisionCheckResult.Failed(urlCheck.reason)
            }
            val allowed = urlCheck as UrlPolicyResult.Allowed
            val model = config.model.trim()
            if (model.isEmpty()) {
                return@withContext VisionCheckResult.Failed("Nama model wajib diisi.")
            }
            if (!allowed.isLocal && config.apiKey.isBlank()) {
                return@withContext VisionCheckResult.Failed("API key wajib untuk endpoint non-lokal.")
            }

            val endpoint = "${allowed.normalizedBaseUrl}/chat/completions"

            // 1. Panggilan chat asli untuk memastikan konektivitas + model hidup
            val startMs = System.currentTimeMillis()
            val pingBody = JSONObject().apply {
                put("model", model)
                put("max_tokens", 16)
                put("messages", JSONArray().apply {
                    put(JSONObject().apply {
                        put("role", "user")
                        put("content", "Balas singkat: OK")
                    })
                })
            }

            val pingResp = executePost(endpoint, config.apiKey, pingBody.toString())
            if (pingResp.isFailure) {
                return@withContext VisionCheckResult.Failed(
                    "Koneksi gagal: ${pingResp.exceptionOrNull()?.message ?: "unknown error"}"
                )
            }
            val pingText = pingResp.getOrNull().orEmpty()
            val pingReply = extractMessageContent(pingText)
            if (pingReply == null) {
                return@withContext VisionCheckResult.Failed(
                    "Respons server tidak sesuai format OpenAI chat/completions."
                )
            }

            // 2. Uji jujur apakah model benar-benar mendukung input gambar (vision)
            val probeBody = JSONObject().apply {
                put("model", model)
                put("max_tokens", 32)
                put("messages", JSONArray().apply {
                    put(JSONObject().apply {
                        put("role", "user")
                        put("content", JSONArray().apply {
                            put(JSONObject().apply {
                                put("type", "text")
                                put("text", "Sebutkan apakah Anda bisa melihat gambar ini dalam satu kalimat pendek.")
                            })
                            put(JSONObject().apply {
                                put("type", "image_url")
                                put("image_url", JSONObject().apply {
                                    put("url", "data:image/png;base64,$TINY_RED_PNG_BASE64")
                                })
                            })
                        })
                    })
                })
            }

            val visionResp = executePost(endpoint, config.apiKey, probeBody.toString())
            val latency = System.currentTimeMillis() - startMs

            if (visionResp.isFailure) {
                val errMsg = visionResp.exceptionOrNull()?.message.orEmpty()
                return@withContext VisionCheckResult.TextOnlyHonest(
                    model = model,
                    reason = "Model teks saja atau menolak input gambar ($errMsg). Loop vision tidak dijalankan."
                )
            }

            val rawVision = visionResp.getOrNull().orEmpty()
            val reply = extractMessageContent(rawVision).orEmpty()
            return@withContext classifyVisionReply(model, latency, reply)
        }

    suspend fun requestVisionDecisionJson(
        config: ProviderConfig,
        sceneIr: SceneIR,
        canvasPngBytes: ByteArray,
        repairErrors: List<String> = emptyList()
    ): Result<String> = withContext(Dispatchers.IO) {
        val urlCheck = NetworkPolicyGuard.validateBaseUrl(config.baseUrl)
        if (urlCheck is UrlPolicyResult.Rejected) {
            return@withContext Result.failure(IllegalArgumentException(urlCheck.reason))
        }
        val allowed = urlCheck as UrlPolicyResult.Allowed
        if (config.model.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Model belum diisi."))
        }

        val imageB64 = Base64.encodeToString(canvasPngBytes, Base64.NO_WRAP)
        val focus = sceneIr.maxDeficitRegion
        val prompt = buildString {
            appendLine("Anda adalah AI Brush (Compositional Neural Painter + Hydrogen Brush).")
            appendLine("Koordinat stroke pada grid 50x50 (0..50). Urutan wajib: GESTURE -> CONTOUR -> SHADING -> DETAIL.")
            appendLine("DETAIL DILARANG jika macroFormsReady=false. Garis konstruksi internalOnly dilarang masuk stroke final.")
            appendLine("Tema: ${sceneIr.theme}")
            appendLine("Tahap saat ini: ${sceneIr.phase.name}, macroFormsReady=${sceneIr.macroFormsReady}, meanError=${"%.4f".format(sceneIr.meanError)}")
            if (focus != null) {
                appendLine("Fokus SATU region defisit terbesar: id=${focus.box.id} box=[${focus.box.minX},${focus.box.minY},${focus.box.maxX},${focus.box.maxY}] current=${"%.2f".format(focus.currentDarkness)} target=${"%.2f".format(focus.targetDarkness)} preferredAngle=${focus.preferredAngleDeg.toInt()}deg")
            }
            if (repairErrors.isNotEmpty()) {
                appendLine("PERBAIKI error validasi sebelumnya:")
                repairErrors.forEach { appendLine("- $it") }
            }
            appendLine("Balas HANYA JSON murni:")
            appendLine("""{"diagnosis":"...","phase":"${sceneIr.phase.name}","focusRegion":{"id":"...","minX":0,"minY":0,"maxX":10,"maxY":10},"strokes":[{"points":[[10,10],[15,14],[20,19]],"phase":"${sceneIr.phase.name}","region":"...","targetValue":0.7,"directionDeg":45,"reason":"...","widthGrid":0.6,"pressure":0.85}]}""")
        }

        val body = JSONObject().apply {
            put("model", config.model.trim())
            put("temperature", 0.3)
            put("max_tokens", 900)
            put("messages", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", JSONArray().apply {
                        put(JSONObject().apply {
                            put("type", "text")
                            put("text", prompt)
                        })
                        put(JSONObject().apply {
                            put("type", "image_url")
                            put("image_url", JSONObject().apply {
                                put("url", "data:image/png;base64,$imageB64")
                            })
                        })
                    })
                })
            })
        }

        val endpoint = "${allowed.normalizedBaseUrl}/chat/completions"
        val resp = executePost(endpoint, config.apiKey, body.toString())
        resp.mapCatching { raw ->
            extractMessageContent(raw)
                ?: throw IllegalStateException("Respons AI kosong atau tidak mengandung choices[0].message.content")
        }
    }

    private fun executePost(endpoint: String, apiKey: String, jsonBody: String): Result<String> {
        return try {
            val builder = Request.Builder()
                .url(endpoint)
                .post(jsonBody.toRequestBody(jsonMediaType))
                .header("Content-Type", "application/json")
            if (apiKey.isNotBlank()) {
                builder.header("Authorization", "Bearer ${apiKey.trim()}")
            }
            client.newCall(builder.build()).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val snippet = text.take(240).replace('\n', ' ')
                    Result.failure(IllegalStateException("HTTP ${response.code}: $snippet"))
                } else {
                    Result.success(text)
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    companion object {
        /** PNG 1x1 merah valid (base64) untuk uji kemampuan vision secara nyata. */
        const val TINY_RED_PNG_BASE64 =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="

        fun extractMessageContent(rawJson: String): String? {
            return try {
                val root = JSONObject(rawJson)
                val choices = root.optJSONArray("choices") ?: return null
                if (choices.length() == 0) return null
                val msg = choices.optJSONObject(0)?.optJSONObject("message") ?: return null
                val content = msg.opt("content")
                when (content) {
                    is String -> content.trim()
                    is JSONArray -> (0 until content.length())
                        .mapNotNull { content.optJSONObject(it)?.optString("text") }
                        .joinToString(" ")
                        .trim()
                    else -> null
                }
            } catch (_: Exception) {
                null
            }
        }

        /** Klasifikasi jujur apakah balasan model menandakan teks-saja atau benar-benar vision. */
        fun classifyVisionReply(model: String, latencyMs: Long, reply: String): VisionCheckResult {
            val lower = reply.lowercase()
            val textOnlySignals = listOf(
                "cannot see images",
                "can't see images",
                "unable to view images",
                "text-only",
                "do not support image",
                "don't support image",
                "tidak bisa melihat gambar",
                "tidak dapat melihat gambar",
                "hanya teks",
                "not a vision model",
                "no vision"
            )
            if (reply.isBlank() || textOnlySignals.any { lower.contains(it) }) {
                return VisionCheckResult.TextOnlyHonest(
                    model = model,
                    reason = "Model '$model' menjawab tidak dapat melihat gambar (teks saja). AI Brush tidak akan berpura-pura memiliki vision."
                )
            }
            return VisionCheckResult.VisionCapable(
                model = model,
                latencyMs = latencyMs,
                replySummary = reply.take(120)
            )
        }
    }
}
