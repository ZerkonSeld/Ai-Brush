package com.example.data

import android.content.Context
import com.example.domain.CalibrationMap
import com.example.domain.NormalizedPoint
import com.example.domain.NormalizedRect
import com.example.domain.ProviderConfig
import com.example.mcp.McpFunnelConfig

/**
 * Penyimpanan lokal sederhana untuk 3 setting provider & kalibrasi (termasuk zona terlarang)
 * yang sudah dikonfirmasi pengguna.
 */
class LocalPreferences(context: Context) {

    private val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun loadProvider(): ProviderConfig = ProviderConfig(
        baseUrl = prefs.getString(KEY_BASE_URL, ProviderConfig.DEFAULT_9ROUTER_URL)
            ?: ProviderConfig.DEFAULT_9ROUTER_URL,
        apiKey = prefs.getString(KEY_API_KEY, "") ?: "",
        model = prefs.getString(KEY_MODEL, "") ?: ""
    )

    fun saveProvider(config: ProviderConfig) {
        prefs.edit()
            .putString(KEY_BASE_URL, config.baseUrl.trim())
            .putString(KEY_API_KEY, config.apiKey.trim())
            .putString(KEY_MODEL, config.model.trim())
            .apply()
    }

    fun loadMcpFunnelConfig(): McpFunnelConfig {
        val loaded = McpFunnelConfig(
            enabled = prefs.getBoolean(KEY_MCP_FUNNEL_ENABLED, false),
            publicBaseUrl = prefs.getString(KEY_MCP_FUNNEL_URL, "") ?: "",
            authToken = prefs.getString(KEY_MCP_AUTH_TOKEN, "") ?: "",
            nodeHostname = prefs.getString(KEY_MCP_NODE_HOSTNAME, McpFunnelConfig.DEFAULT_NODE_HOSTNAME)
                ?: McpFunnelConfig.DEFAULT_NODE_HOSTNAME
        )
        // Migrasi hostname/origin mati (node-1, node-brush-1) sekali saat load
        // dan simpan hasil migrasinya agar endpoint lama tidak hidup lagi.
        val migrated = loaded.copy(
            nodeHostname = loaded.normalizedHostname,
            publicBaseUrl = loaded.normalizedOrigin ?: loaded.publicBaseUrl
        )
        if (migrated != loaded) saveMcpFunnelConfig(migrated)
        return migrated
    }

    fun saveMcpFunnelConfig(config: McpFunnelConfig) {
        prefs.edit()
            .putBoolean(KEY_MCP_FUNNEL_ENABLED, config.enabled)
            .putString(KEY_MCP_FUNNEL_URL, config.publicBaseUrl.trim())
            .putString(KEY_MCP_AUTH_TOKEN, config.authToken.trim())
            .putString(KEY_MCP_NODE_HOSTNAME, config.normalizedHostname)
            .apply()
    }

    fun loadCalibration(): CalibrationMap? {
        if (!prefs.getBoolean(KEY_CAL_CONFIRMED, false)) return null
        val canvas = readRect(KEY_CANVAS) ?: return null
        return CalibrationMap(
            canvas = canvas,
            pencil = readPoint(KEY_PENCIL),
            colorPanel = readPoint(KEY_COLOR_PANEL),
            blackColor = readPoint(KEY_BLACK_COLOR),
            sizeSlider = readRect(KEY_SIZE_SLIDER),
            opacitySlider = readRect(KEY_OPACITY_SLIDER),
            undoButton = readPoint(KEY_UNDO_BUTTON),
            eraserButton = readPoint(KEY_ERASER_BUTTON),
            colorPalette = readRect(KEY_COLOR_PALETTE),
            paletteCols = prefs.getInt(KEY_PALETTE_COLS, 8),
            paletteRows = prefs.getInt(KEY_PALETTE_ROWS, 4),
            hueSlider = readRect(KEY_HUE_SLIDER),
            svBox = readRect(KEY_SV_BOX),
            hexInput = readPoint(KEY_HEX_INPUT),
            colorIndicator = readPoint(KEY_COLOR_INDICATOR),
            profilePackage = prefs.getString(KEY_PROFILE_PACKAGE, null),
            profileOrientation = prefs.getString(KEY_PROFILE_ORIENTATION, null),
            forbiddenZones = readRectList(KEY_FORBIDDEN_ZONES),
            confirmedByUser = true,
            drawRegionEnabled = prefs.getBoolean(KEY_DRAW_REGION_ENABLED, false),
            allowedDrawRegion = readRect(KEY_DRAW_REGION_RECT)
        )
    }

    fun saveConfirmedCalibration(map: CalibrationMap) {
        require(map.confirmedByUser) { "Kalibrasi hanya boleh disimpan setelah konfirmasi pengguna." }
        val editor = prefs.edit()
        editor.putBoolean(KEY_CAL_CONFIRMED, true)
        writeRect(editor, KEY_CANVAS, map.canvas)
        writePoint(editor, KEY_PENCIL, map.pencil)
        writePoint(editor, KEY_COLOR_PANEL, map.colorPanel)
        writePoint(editor, KEY_BLACK_COLOR, map.blackColor)
        writeRect(editor, KEY_SIZE_SLIDER, map.sizeSlider)
        writeRect(editor, KEY_OPACITY_SLIDER, map.opacitySlider)
        writePoint(editor, KEY_UNDO_BUTTON, map.undoButton)
        writePoint(editor, KEY_ERASER_BUTTON, map.eraserButton)
        writeRect(editor, KEY_COLOR_PALETTE, map.colorPalette)
        editor.putInt(KEY_PALETTE_COLS, map.paletteCols.coerceIn(1, 32))
        editor.putInt(KEY_PALETTE_ROWS, map.paletteRows.coerceIn(1, 32))
        writeRect(editor, KEY_HUE_SLIDER, map.hueSlider)
        writeRect(editor, KEY_SV_BOX, map.svBox)
        writePoint(editor, KEY_HEX_INPUT, map.hexInput)
        writePoint(editor, KEY_COLOR_INDICATOR, map.colorIndicator)
        if (map.profilePackage == null) editor.remove(KEY_PROFILE_PACKAGE) else editor.putString(KEY_PROFILE_PACKAGE, map.profilePackage)
        if (map.profileOrientation == null) editor.remove(KEY_PROFILE_ORIENTATION) else editor.putString(KEY_PROFILE_ORIENTATION, map.profileOrientation)
        writeRectList(editor, KEY_FORBIDDEN_ZONES, map.forbiddenZones)
        editor.putBoolean(KEY_DRAW_REGION_ENABLED, map.drawRegionEnabled)
        writeRect(editor, KEY_DRAW_REGION_RECT, map.allowedDrawRegion)
        editor.apply()
    }

    /** Simpan profil kalibrasi terkonfirmasi untuk package+orientasi tertentu (hanya dari pengguna). */
    fun saveCalibrationProfile(map: CalibrationMap, packageName: String, orientation: String) {
        require(map.confirmedByUser) { "Profil hanya dari kalibrasi terkonfirmasi pengguna." }
        val profile = map.copy(profilePackage = packageName, profileOrientation = orientation)
        prefs.edit().putString(profileKey(packageName, orientation), encodeCalibration(profile)).apply()
    }

    fun loadCalibrationProfile(packageName: String, orientation: String): CalibrationMap? {
        val raw = prefs.getString(profileKey(packageName, orientation), null) ?: return null
        return decodeCalibration(raw)
    }

    private fun profileKey(packageName: String, orientation: String) =
        "cal_profile_" + packageName.replace(Regex("[^A-Za-z0-9_.]"), "_") + "_" + orientation

    private fun encodeCalibration(map: CalibrationMap): String {
        fun rect(r: NormalizedRect?) = if (r == null) org.json.JSONObject.NULL else
            org.json.JSONArray(listOf(r.left.toDouble(), r.top.toDouble(), r.right.toDouble(), r.bottom.toDouble()))
        fun point(pt: NormalizedPoint?) = if (pt == null) org.json.JSONObject.NULL else
            org.json.JSONArray(listOf(pt.x.toDouble(), pt.y.toDouble()))
        return org.json.JSONObject()
            .put("canvas", rect(map.canvas)).put("pencil", point(map.pencil))
            .put("colorPanel", point(map.colorPanel)).put("blackColor", point(map.blackColor))
            .put("sizeSlider", rect(map.sizeSlider)).put("opacitySlider", rect(map.opacitySlider))
            .put("undoButton", point(map.undoButton)).put("eraserButton", point(map.eraserButton)).put("colorPalette", rect(map.colorPalette))
            .put("paletteCols", map.paletteCols).put("paletteRows", map.paletteRows)
            .put("hueSlider", rect(map.hueSlider)).put("svBox", rect(map.svBox))
            .put("hexInput", point(map.hexInput)).put("colorIndicator", point(map.colorIndicator))
            .put("profilePackage", map.profilePackage ?: org.json.JSONObject.NULL)
            .put("profileOrientation", map.profileOrientation ?: org.json.JSONObject.NULL)
            .put("forbiddenZones", org.json.JSONArray(map.forbiddenZones.map { rect(it) }))
            .put("drawRegionEnabled", map.drawRegionEnabled)
            .put("allowedDrawRegion", rect(map.allowedDrawRegion))
            .toString()
    }

    private fun decodeCalibration(raw: String): CalibrationMap? = try {
        val o = org.json.JSONObject(raw)
        fun rect(key: String): NormalizedRect? {
            val a = o.optJSONArray(key) ?: return null
            if (a.length() < 4) return null
            return NormalizedRect(a.optDouble(0).toFloat(), a.optDouble(1).toFloat(), a.optDouble(2).toFloat(), a.optDouble(3).toFloat())
        }
        fun point(key: String): NormalizedPoint? {
            val a = o.optJSONArray(key) ?: return null
            if (a.length() < 2) return null
            return NormalizedPoint(a.optDouble(0).toFloat(), a.optDouble(1).toFloat())
        }
        val zones = mutableListOf<NormalizedRect>()
        val zArr = o.optJSONArray("forbiddenZones")
        if (zArr != null) for (i in 0 until zArr.length()) {
            val a = zArr.optJSONArray(i) ?: continue
            if (a.length() >= 4) zones += NormalizedRect(
                a.optDouble(0).toFloat(), a.optDouble(1).toFloat(), a.optDouble(2).toFloat(), a.optDouble(3).toFloat()
            )
        }
        CalibrationMap(
            canvas = rect("canvas"), pencil = point("pencil"), colorPanel = point("colorPanel"),
            blackColor = point("blackColor"), sizeSlider = rect("sizeSlider"),
            opacitySlider = rect("opacitySlider"), undoButton = point("undoButton"),
            eraserButton = point("eraserButton"),
            colorPalette = rect("colorPalette"), paletteCols = o.optInt("paletteCols", 8),
            paletteRows = o.optInt("paletteRows", 4), hueSlider = rect("hueSlider"),
            svBox = rect("svBox"), hexInput = point("hexInput"), colorIndicator = point("colorIndicator"),
            profilePackage = o.optString("profilePackage").ifBlank { null },
            profileOrientation = o.optString("profileOrientation").ifBlank { null },
            forbiddenZones = zones, confirmedByUser = true,
            drawRegionEnabled = o.optBoolean("drawRegionEnabled", false),
            allowedDrawRegion = rect("allowedDrawRegion")
        )
    } catch (_: Exception) { null }

    fun clearCalibration() {
        prefs.edit()
            .remove(KEY_CAL_CONFIRMED)
            .remove(KEY_CANVAS)
            .remove(KEY_PENCIL)
            .remove(KEY_COLOR_PANEL)
            .remove(KEY_BLACK_COLOR)
            .remove(KEY_SIZE_SLIDER)
            .remove(KEY_OPACITY_SLIDER)
            .remove(KEY_UNDO_BUTTON).remove(KEY_ERASER_BUTTON)
            .remove(KEY_COLOR_PALETTE).remove(KEY_PALETTE_COLS).remove(KEY_PALETTE_ROWS)
            .remove(KEY_HUE_SLIDER).remove(KEY_SV_BOX).remove(KEY_HEX_INPUT).remove(KEY_COLOR_INDICATOR)
            .remove(KEY_PROFILE_PACKAGE).remove(KEY_PROFILE_ORIENTATION)
            .remove(KEY_FORBIDDEN_ZONES)
            .remove(KEY_DRAW_REGION_ENABLED)
            .remove(KEY_DRAW_REGION_RECT)
            .apply()
    }

    private fun writePoint(editor: android.content.SharedPreferences.Editor, key: String, p: NormalizedPoint?) {
        if (p == null) editor.remove(key) else editor.putString(key, "${p.x},${p.y}")
    }

    private fun readPoint(key: String): NormalizedPoint? {
        val raw = prefs.getString(key, null) ?: return null
        val parts = raw.split(",")
        if (parts.size != 2) return null
        val x = parts[0].toFloatOrNull() ?: return null
        val y = parts[1].toFloatOrNull() ?: return null
        return NormalizedPoint(x, y)
    }

    private fun writeRect(editor: android.content.SharedPreferences.Editor, key: String, r: NormalizedRect?) {
        if (r == null) editor.remove(key) else editor.putString(key, "${r.left},${r.top},${r.right},${r.bottom}")
    }

    private fun readRect(key: String): NormalizedRect? {
        val raw = prefs.getString(key, null) ?: return null
        return parseRect(raw)
    }

    private fun writeRectList(editor: android.content.SharedPreferences.Editor, key: String, list: List<NormalizedRect>) {
        if (list.isEmpty()) {
            editor.remove(key)
        } else {
            val serialized = list.joinToString(";") { "${it.left},${it.top},${it.right},${it.bottom}" }
            editor.putString(key, serialized)
        }
    }

    private fun readRectList(key: String): List<NormalizedRect> {
        val raw = prefs.getString(key, null) ?: return emptyList()
        return raw.split(";").mapNotNull { parseRect(it) }
    }

    private fun parseRect(raw: String): NormalizedRect? {
        val parts = raw.split(",")
        if (parts.size != 4) return null
        val l = parts[0].toFloatOrNull() ?: return null
        val t = parts[1].toFloatOrNull() ?: return null
        val r = parts[2].toFloatOrNull() ?: return null
        val b = parts[3].toFloatOrNull() ?: return null
        return NormalizedRect(l, t, r, b)
    }

    companion object {
        private const val PREF_NAME = "ai_brush_prefs"
        private const val KEY_BASE_URL = "provider_base_url"
        private const val KEY_API_KEY = "provider_api_key"
        private const val KEY_MODEL = "provider_model"
        private const val KEY_CAL_CONFIRMED = "cal_confirmed"
        private const val KEY_CANVAS = "cal_canvas"
        private const val KEY_PENCIL = "cal_pencil"
        private const val KEY_COLOR_PANEL = "cal_color_panel"
        private const val KEY_BLACK_COLOR = "cal_black_color"
        private const val KEY_SIZE_SLIDER = "cal_size_slider"
        private const val KEY_OPACITY_SLIDER = "cal_opacity_slider"
        private const val KEY_UNDO_BUTTON = "cal_undo_button"
        private const val KEY_ERASER_BUTTON = "cal_eraser_button"
        private const val KEY_COLOR_PALETTE = "cal_color_palette"
        private const val KEY_PALETTE_COLS = "cal_palette_cols"
        private const val KEY_PALETTE_ROWS = "cal_palette_rows"
        private const val KEY_HUE_SLIDER = "cal_hue_slider"
        private const val KEY_SV_BOX = "cal_sv_box"
        private const val KEY_HEX_INPUT = "cal_hex_input"
        private const val KEY_COLOR_INDICATOR = "cal_color_indicator"
        private const val KEY_PROFILE_PACKAGE = "cal_profile_package"
        private const val KEY_PROFILE_ORIENTATION = "cal_profile_orientation"
        private const val KEY_FORBIDDEN_ZONES = "cal_forbidden_zones"
        private const val KEY_DRAW_REGION_ENABLED = "cal_draw_region_enabled"
        private const val KEY_DRAW_REGION_RECT = "cal_draw_region_rect"
        private const val KEY_MCP_FUNNEL_ENABLED = "mcp_funnel_enabled"
        private const val KEY_MCP_FUNNEL_URL = "mcp_funnel_url"
        private const val KEY_MCP_AUTH_TOKEN = "mcp_auth_token"
        private const val KEY_MCP_NODE_HOSTNAME = "mcp_node_hostname"
    }
}
