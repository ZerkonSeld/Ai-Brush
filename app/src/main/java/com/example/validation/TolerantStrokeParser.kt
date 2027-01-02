package com.example.validation

import com.example.domain.GridPoint
import com.example.domain.RawStrokeCommand
import com.example.domain.RegionBox
import org.json.JSONArray
import org.json.JSONObject

data class DecisionEnvelope(
    val diagnosis: String,
    val phase: String?,
    val focusRegion: RegionBox?,
    val strokes: List<RawStrokeCommand>,
    val rawJson: String
)

sealed class ParseResult {
    data class Success(val envelope: DecisionEnvelope) : ParseResult()
    data class Failure(val error: String, val cleanedAttempt: String) : ParseResult()
}

/**
 * Parser toleran untuk output JSON model AI vision.
 * Membersihkan markdown fence, komentar singkat, trailing comma, dan alias kunci umum.
 */
object TolerantStrokeParser {

    fun parse(rawOutput: String): ParseResult {
        val cleaned = sanitizeJson(rawOutput)
        if (cleaned.isBlank()) {
            return ParseResult.Failure("Output AI kosong atau tidak mengandung JSON.", cleaned)
        }

        return try {
            val root = JSONObject(cleaned)
            val diagnosis = root.optString("diagnosis")
                .ifBlank { root.optString("analysis") }
                .trim()

            val topPhase = root.optString("phase").trim().ifBlank { null }
            val topRegionObj = root.optJSONObject("focusRegion")
                ?: root.optJSONObject("focus_region")
            val topRegion = parseRegionBox(topRegionObj)

            val topReason = root.optString("reason").trim().ifBlank { null }
            val topTarget = optNullableFloat(root, "targetValue", "target_value")
            val topDir = optNullableFloat(root, "directionDeg", "direction_deg", "direction", "angle")
            val topSmoothing = if (root.has("smoothing") && !root.isNull("smoothing")) root.optBoolean("smoothing", true) else null

            val strokesArray = root.optJSONArray("strokes") ?: JSONArray()
            val strokes = mutableListOf<RawStrokeCommand>()
            for (i in 0 until strokesArray.length()) {
                val obj = strokesArray.optJSONObject(i) ?: continue
                val pts = parsePoints(obj)
                strokes.add(
                    RawStrokeCommand(
                        points = pts,
                        phase = obj.optString("phase").trim().ifBlank { topPhase },
                        region = obj.optString("region").trim().ifBlank { topRegion?.id },
                        targetValue = optNullableFloat(obj, "targetValue", "target_value") ?: topTarget,
                        directionDeg = optNullableFloat(obj, "directionDeg", "direction_deg", "direction", "angle") ?: topDir,
                        reason = obj.optString("reason").trim().ifBlank { topReason },
                        internalOnly = obj.optBoolean("internalOnly", obj.optBoolean("internal_only", false)),
                        widthGrid = optNullableFloat(obj, "widthGrid", "width", "size") ?: 0.55f,
                        pressure = optNullableFloat(obj, "pressure", "opacity") ?: 0.8f,
                        smoothing = if (obj.has("smoothing") && !obj.isNull("smoothing")) obj.optBoolean("smoothing", true) else topSmoothing
                    )
                )
            }

            ParseResult.Success(
                DecisionEnvelope(
                    diagnosis = diagnosis,
                    phase = topPhase,
                    focusRegion = topRegion,
                    strokes = strokes,
                    rawJson = cleaned
                )
            )
        } catch (e: Exception) {
            ParseResult.Failure("JSON tidak valid: ${e.message}", cleaned)
        }
    }

    internal fun sanitizeJson(raw: String): String {
        var text = raw.trim()
        // Strip ```json ... ``` fences
        val fenceRegex = Regex("```(?:json)?\\s*([\\s\\S]*?)\\s*```", RegexOption.IGNORE_CASE)
        val match = fenceRegex.find(text)
        if (match != null) {
            text = match.groupValues[1].trim()
        }
        // Extract outermost { ... }
        val firstBrace = text.indexOf('{')
        val lastBrace = text.lastIndexOf('}')
        if (firstBrace >= 0 && lastBrace > firstBrace) {
            text = text.substring(firstBrace, lastBrace + 1)
        } else {
            return ""
        }
        // Remove trailing commas before } or ]
        text = text.replace(Regex(",\\s*([}\\]])"), "$1")
        return text.trim()
    }

    private fun parseRegionBox(obj: JSONObject?): RegionBox? {
        if (obj == null) return null
        val id = obj.optString("id").ifBlank { obj.optString("label") }.ifBlank { "region" }
        val minX = obj.optInt("minX", obj.optInt("x0", -1))
        val minY = obj.optInt("minY", obj.optInt("y0", -1))
        val maxX = obj.optInt("maxX", obj.optInt("x1", -1))
        val maxY = obj.optInt("maxY", obj.optInt("y1", -1))
        if (minX < 0 || minY < 0 || maxX <= minX || maxY <= minY) return null
        return RegionBox(id, minX, minY, maxX, maxY)
    }

    private fun parsePoints(obj: JSONObject): List<GridPoint> {
        val arr = obj.optJSONArray("points")
        if (arr != null && arr.length() > 0) {
            val pts = mutableListOf<GridPoint>()
            for (i in 0 until arr.length()) {
                val entry = arr.opt(i)
                when (entry) {
                    is JSONArray -> if (entry.length() >= 2) {
                        pts.add(GridPoint(entry.optDouble(0).toFloat(), entry.optDouble(1).toFloat()))
                    }
                    is JSONObject -> {
                        if (entry.has("x") && entry.has("y")) {
                            pts.add(GridPoint(entry.optDouble("x").toFloat(), entry.optDouble("y").toFloat()))
                        }
                    }
                }
            }
            return pts
        }
        // Fallback alias x1,y1,x2,y2
        if (obj.has("x1") && obj.has("y1") && obj.has("x2") && obj.has("y2")) {
            return listOf(
                GridPoint(obj.optDouble("x1").toFloat(), obj.optDouble("y1").toFloat()),
                GridPoint(obj.optDouble("x2").toFloat(), obj.optDouble("y2").toFloat())
            )
        }
        return emptyList()
    }

    private fun optNullableFloat(obj: JSONObject, vararg keys: String): Float? {
        for (key in keys) {
            if (obj.has(key) && !obj.isNull(key)) {
                val v = obj.optDouble(key, Double.NaN)
                if (!v.isNaN() && !v.isInfinite()) return v.toFloat()
            }
        }
        return null
    }
}
