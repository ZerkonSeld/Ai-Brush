package com.example.validation

import com.example.domain.DrawPhase
import com.example.domain.GridRegionBounds
import com.example.domain.RawStrokeCommand
import com.example.domain.StrokeDecision
import com.example.domain.ValidatedStroke
import com.example.execution.StrokeStabilizer
import java.util.Locale

data class ValidationIssue(
    val index: Int,
    val message: String
)

data class ValidationBatchResult(
    val validStrokes: List<ValidatedStroke>,
    val internalScaffold: List<ValidatedStroke>,
    val issues: List<ValidationIssue>
) {
    val isFullyValid: Boolean get() = issues.isEmpty()
}

/**
 * Validator ketat untuk perintah stroke grid 50x50 berlabel semantik.
 * Aturan keras:
 * - Koordinat wajib 0..50 (tidak boleh keluar batas).
 * - Wajib punya keputusan tertulis: region, targetValue, directionDeg, reason.
 * - Detail dilarang sebelum bentuk besar benar (macroFormsReady == true).
 * - Garis konstruksi internalOnly dipisahkan dan dilarang masuk stroke final.
 * - Repair maksimal 2 kali.
 */
object StrokeValidator {

    const val GRID_SIZE = 50f
    const val MAX_REPAIR_ATTEMPTS = 2
    const val MIN_STROKE_LENGTH = 0.35f
    /** Stroke pendek disengaja (detail mata/titik) tetap dipertahankan. */
    const val MIN_SHORT_STROKE_LENGTH = 0.15f
    const val MAX_BATCH_STROKES = 40

    fun validateBatch(
        commands: List<RawStrokeCommand>,
        macroFormsReady: Boolean,
        allowInternalScaffold: Boolean = false,
        idPrefix: String = "s",
        allowedGridBounds: GridRegionBounds? = null
    ): ValidationBatchResult {
        val valid = mutableListOf<ValidatedStroke>()
        val internal = mutableListOf<ValidatedStroke>()
        val issues = mutableListOf<ValidationIssue>()

        if (commands.isEmpty()) {
            issues.add(ValidationIssue(-1, "Daftar stroke kosong."))
            return ValidationBatchResult(valid, internal, issues)
        }
        if (commands.size > MAX_BATCH_STROKES) {
            issues.add(ValidationIssue(-1, "Terlalu banyak stroke sekaligus (${commands.size} > $MAX_BATCH_STROKES)."))
        }

        commands.take(MAX_BATCH_STROKES).forEachIndexed { idx, cmd ->
            val issuePrefix = "Stroke[$idx]"
            val phase = parsePhase(cmd.phase)
            if (phase == null) {
                issues.add(ValidationIssue(idx, "$issuePrefix: tahap '${cmd.phase}' tidak dikenali."))
                return@forEachIndexed
            }

            if (phase == DrawPhase.DETAIL && !macroFormsReady) {
                issues.add(
                    ValidationIssue(
                        idx,
                        "$issuePrefix: DETAIL dilarang sebelum bentuk besar benar (macroFormsReady=false)."
                    )
                )
                return@forEachIndexed
            }

            // Wajib keputusan tertulis lengkap
            val region = cmd.region?.trim().orEmpty()
            val reason = cmd.reason?.trim().orEmpty()
            val targetValue = cmd.targetValue
            val directionDeg = cmd.directionDeg

            if (region.isEmpty()) {
                issues.add(ValidationIssue(idx, "$issuePrefix: wajib menyertakan 'region'."))
                return@forEachIndexed
            }
            if (targetValue == null || targetValue.isNaN() || targetValue !in 0f..1f) {
                issues.add(ValidationIssue(idx, "$issuePrefix: 'targetValue' harus 0.0..1.0."))
                return@forEachIndexed
            }
            if (directionDeg == null || directionDeg.isNaN() || directionDeg !in -360f..360f) {
                issues.add(ValidationIssue(idx, "$issuePrefix: 'directionDeg' harus -360..360."))
                return@forEachIndexed
            }
            if (reason.length < 4) {
                issues.add(ValidationIssue(idx, "$issuePrefix: 'reason' wajib tertulis jelas (>= 4 karakter)."))
                return@forEachIndexed
            }

            // Validasi koordinat ketat 0..50
            if (cmd.points.size < 2) {
                issues.add(ValidationIssue(idx, "$issuePrefix: minimal 2 titik."))
                return@forEachIndexed
            }
            val outOfBounds = cmd.points.any {
                it.x.isNaN() || it.y.isNaN() || it.x < 0f || it.x > GRID_SIZE || it.y < 0f || it.y > GRID_SIZE
            }
            if (outOfBounds) {
                issues.add(ValidationIssue(idx, "$issuePrefix: koordinat keluar dari grid 0..50."))
                return@forEachIndexed
            }

            if (allowedGridBounds != null) {
                val outsideRegion = cmd.points.firstOrNull { !allowedGridBounds.contains(it.x, it.y) }
                if (outsideRegion != null) {
                    issues.add(
                        ValidationIssue(
                            idx,
                            "$issuePrefix: titik (${String.format(Locale.US, "%.1f", outsideRegion.x)}, ${String.format(Locale.US, "%.1f", outsideRegion.y)}) di luar region gambar aktif ${allowedGridBounds.formatRange()}."
                        )
                    )
                    return@forEachIndexed
                }
            }

            val smoothed = if (cmd.smoothing == false) {
                // smoothing:false — titik dipertahankan apa adanya agar zigzag
                // tajam dan garis pendek detail tidak hilang/dimuluskan.
                val deduped = cmd.points.filterIndexed { i, pt ->
                    i == 0 || kotlin.math.hypot(pt.x - cmd.points[i - 1].x, pt.y - cmd.points[i - 1].y) > 0.01f
                }
                if (deduped.size <= 128) deduped else {
                    val stride = (deduped.size + 127) / 128
                    deduped.filterIndexed { i, _ -> i % stride == 0 || i == deduped.lastIndex }
                }
            } else {
                StrokeStabilizer.smooth(
                    points = cmd.points,
                    iterations = 1,
                    minSpacingGrid = 0.45f,
                    maxPoints = 24
                )
            }
            if (allowedGridBounds != null) {
                val outsideSmoothed = smoothed.firstOrNull { !allowedGridBounds.contains(it.x, it.y) }
                if (outsideSmoothed != null) {
                    issues.add(
                        ValidationIssue(
                            idx,
                            "$issuePrefix: jalur stroke (${String.format(Locale.US, "%.1f", outsideSmoothed.x)}, ${String.format(Locale.US, "%.1f", outsideSmoothed.y)}) keluar dari region gambar aktif ${allowedGridBounds.formatRange()}."
                        )
                    )
                    return@forEachIndexed
                }
            }
            val length = StrokeStabilizer.pathLength(smoothed)
            val minLength = if (cmd.smoothing == false) MIN_SHORT_STROKE_LENGTH else MIN_STROKE_LENGTH
            if (length < minLength) {
                issues.add(
                    ValidationIssue(
                        idx,
                        "$issuePrefix: terlalu pendek (${String.format(Locale.US, "%.2f", length)} < $minLength) — hindari coretan titik acak."
                    )
                )
                return@forEachIndexed
            }

            val isInternal = cmd.internalOnly || phase.isInternalOnly
            val validated = ValidatedStroke(
                id = "${idPrefix}_$idx",
                points = smoothed,
                phase = phase,
                decision = StrokeDecision(
                    region = region,
                    targetValue = targetValue,
                    directionDeg = directionDeg,
                    reason = reason
                ),
                internalOnly = isInternal,
                widthGrid = cmd.widthGrid.coerceIn(0.2f, 2.2f),
                pressure = cmd.pressure.coerceIn(0.15f, 1.0f)
            )

            if (isInternal) {
                if (allowInternalScaffold) {
                    internal.add(validated)
                } else {
                    issues.add(
                        ValidationIssue(
                            idx,
                            "$issuePrefix: stroke konstruksi/internalOnly dilarang masuk canvas final."
                        )
                    )
                }
            } else {
                valid.add(validated)
            }
        }

        return ValidationBatchResult(valid, internal, issues)
    }

    /**
     * Eksekusi parse -> validasi -> loop repair maksimal 2x.
     */
    suspend fun parseValidateWithRepair(
        initialRaw: String,
        macroFormsReady: Boolean,
        repairCallback: suspend (errors: List<String>, attempt: Int) -> String?
    ): Pair<ValidationBatchResult, Int> {
        var currentRaw = initialRaw
        var attempts = 0
        while (true) {
            when (val parsed = TolerantStrokeParser.parse(currentRaw)) {
                is ParseResult.Success -> {
                    val result = validateBatch(
                        commands = parsed.envelope.strokes,
                        macroFormsReady = macroFormsReady,
                        allowInternalScaffold = false
                    )
                    if (result.issues.isEmpty() || attempts >= MAX_REPAIR_ATTEMPTS) {
                        return result to attempts
                    }
                    attempts++
                    val errorTexts = result.issues.map { it.message }
                    currentRaw = repairCallback(errorTexts, attempts) ?: return result to attempts
                }
                is ParseResult.Failure -> {
                    if (attempts >= MAX_REPAIR_ATTEMPTS) {
                        return ValidationBatchResult(
                            validStrokes = emptyList(),
                            internalScaffold = emptyList(),
                            issues = listOf(ValidationIssue(-1, parsed.error))
                        ) to attempts
                    }
                    attempts++
                    currentRaw = repairCallback(listOf(parsed.error), attempts)
                        ?: return ValidationBatchResult(
                            validStrokes = emptyList(),
                            internalScaffold = emptyList(),
                            issues = listOf(ValidationIssue(-1, parsed.error))
                        ) to attempts
                }
            }
        }
    }

    fun parsePhase(raw: String?): DrawPhase? {
        if (raw.isNullOrBlank()) return null
        return when (raw.trim().uppercase(Locale.ROOT)) {
            "GESTURE", "GESTUR" -> DrawPhase.GESTURE
            "CONSTRUCTION", "KONSTRUKSI", "SCAFFOLD" -> DrawPhase.CONSTRUCTION
            "PROPORTION", "PROPORSI" -> DrawPhase.PROPORTION
            "CONTOUR", "OUTLINE", "KONTUR" -> DrawPhase.CONTOUR
            "SHADING", "ARSIRAN", "HATCH", "HATCHING" -> DrawPhase.SHADING
            "DETAIL", "DETAILS" -> DrawPhase.DETAIL
            else -> null
        }
    }
}
