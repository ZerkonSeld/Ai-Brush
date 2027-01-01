package com.example.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.core.content.FileProvider
import com.example.domain.ExecutionPlan
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/**
 * Ekspor bukti render PNG dan log keputusan JSON melalui FileProvider + Share Sheet Android
 * (tanpa meminta izin penyimpanan luas).
 */
object ExportHelper {

    fun buildDecisionLogJson(plan: ExecutionPlan): String {
        val root = JSONObject().apply {
            put("theme", plan.theme)
            put("sourceLabel", plan.sourceLabel)
            put("isAiGenerated", plan.isAiGenerated)
            put("budgetMode", plan.budgetMode.name)
            put("macroFormsReady", plan.macroFormsReady)
            put("errorBefore", plan.errorBefore.toDouble())
            put("errorAfter", plan.errorAfter.toDouble())
            put("executableStrokeCount", plan.executableStrokes.size)
            put("internalScaffoldCount", plan.internalScaffold.size)

            val phases = JSONObject()
            plan.phaseBreakdown().forEach { (phase, count) ->
                phases.put(phase.name, count)
            }
            put("phaseBreakdown", phases)

            val logsArr = JSONArray()
            for (entry in plan.decisionLogs) {
                logsArr.put(JSONObject().apply {
                    put("stepIndex", entry.stepIndex)
                    put("phase", entry.phase.name)
                    put("diagnosis", entry.diagnosis)
                    put("focusRegion", JSONObject().apply {
                        put("id", entry.focusRegion.id)
                        put("minX", entry.focusRegion.minX)
                        put("minY", entry.focusRegion.minY)
                        put("maxX", entry.focusRegion.maxX)
                        put("maxY", entry.focusRegion.maxY)
                    })
                    put("targetValue", entry.targetValue.toDouble())
                    put("directionDeg", entry.directionDeg.toDouble())
                    put("reason", entry.reason)
                    put("accepted", entry.accepted)
                    put("errorBefore", entry.errorBefore.toDouble())
                    put("errorAfter", entry.errorAfter.toDouble())
                    put("strokeCount", entry.strokeCount)
                    put("repairAttempts", entry.repairAttempts)
                })
            }
            put("decisions", logsArr)
        }
        return root.toString(2)
    }

    fun exportAndSharePng(context: Context, bitmap: Bitmap): File {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "ai-brush-render-${System.currentTimeMillis()}.png")
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        shareFile(context, file, "image/png", "Bagikan Render PNG AI Brush")
        return file
    }

    fun exportAndShareJson(context: Context, plan: ExecutionPlan): File {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "ai-brush-log-${System.currentTimeMillis()}.json")
        file.writeText(buildDecisionLogJson(plan), Charsets.UTF_8)
        shareFile(context, file, "application/json", "Bagikan Log Keputusan JSON AI Brush")
        return file
    }

    private fun shareFile(context: Context, file: File, mimeType: String, title: String) {
        val authority = "${context.packageName}.fileprovider"
        val uri = FileProvider.getUriForFile(context, authority, file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, title))
    }
}
