package com.example.composition

import com.example.domain.DrawBudgetMode
import com.example.domain.ExecutionPlan
import com.example.domain.GridRegionBounds
import com.example.validation.StrokeValidator

/**
 * Auto draw automation TANPA AI/agent/MCP: template yang sudah ter-decode
 * 560x560 langsung di-auto-trace aplikasi jadi satu ExecutionPlan.
 * Plan yang sama persis dipakai Preview dan tombol Gambar, jadi yang
 * dilihat pengguna = yang digambar ke canvas target.
 */
object AutoTemplate {

    data class Built(
        val plan: ExecutionPlan,
        val trace: TemplateTrace.Result,
        val rejectedCount: Int
    )

    fun buildPlan(
        guide: TemplateGuide,
        canvasAspect: Float? = null,
        bounds: GridRegionBounds? = null,
        budgetMode: DrawBudgetMode = DrawBudgetMode.BALANCED_120S
    ): Built {
        val trace = TemplateTrace.generate(
            guide = guide,
            maxStrokes = 900,
            levels = 6,
            includeContour = true,
            bounds = bounds,
            canvasAspect = canvasAspect
        )
        val strokes = mutableListOf<com.example.domain.ValidatedStroke>()
        var rejected = 0
        trace.commands.chunked(StrokeValidator.MAX_BATCH_STROKES).forEachIndexed { i, chunk ->
            val res = StrokeValidator.validateBatch(
                commands = chunk,
                macroFormsReady = true,
                idPrefix = "auto$i-",
                allowedGridBounds = bounds
            )
            strokes += res.validStrokes
            rejected += chunk.size - res.validStrokes.size
        }
        val plan = ExecutionPlan(
            theme = guide.name,
            strokes = strokes,
            internalScaffold = emptyList(),
            decisionLogs = emptyList(),
            errorBefore = 0f,
            errorAfter = 0f,
            isAiGenerated = false,
            sourceLabel = "Template Automation (tanpa AI) · decode 560x560",
            macroFormsReady = true,
            budgetMode = budgetMode
        )
        return Built(plan, trace, rejected)
    }
}
