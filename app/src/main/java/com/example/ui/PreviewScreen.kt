package com.example.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DataObject
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.domain.DrawPhase
import com.example.ui.theme.HonestAmber
import com.example.ui.theme.HonestAmberSoft
import com.example.ui.theme.VerifiedGreen
import com.example.ui.theme.VerifiedGreenSoft

@Composable
fun PreviewScreen(
    uiState: AiBrushUiState,
    onDrawNow: () -> Unit,
    onRetry: () -> Unit,
    onToggleScaffold: () -> Unit,
    onToggleTarget: () -> Unit,
    onPreviewModeChange: (com.example.domain.PreviewDisplayMode) -> Unit,
    modifier: Modifier = Modifier
) {
    val plan = uiState.plan
    val activeBmp = if (uiState.showTargetInPreview && uiState.targetPreviewBitmap != null) {
        uiState.targetPreviewBitmap
    } else {
        uiState.previewBitmap
    }
    val bmp = uiState.previewBitmap
    val context = LocalContext.current

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 600.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (plan == null) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Belum ada rencana gambar. Buat rencana AI atau pilih Cadangan Preset (BUKAN AI).",
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(20.dp)
                    )
                }
                return@Column
            }

            // Badge sumber jujur: AI Vision vs BUKAN AI
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = if (plan.isAiGenerated) VerifiedGreenSoft else HonestAmberSoft,
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(
                        text = plan.sourceLabel,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (plan.isAiGenerated) VerifiedGreen else HonestAmber,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    com.example.domain.PreviewDisplayMode.entries.forEach { mode ->
                        FilterChip(
                            selected = uiState.previewDisplayMode == mode,
                            onClick = { onPreviewModeChange(mode) },
                            label = { Text(mode.label, style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.testTag("preview_mode_chip_${mode.name.lowercase()}")
                        )
                    }
                    if (plan.internalScaffold.isNotEmpty()) {
                        FilterChip(
                            selected = uiState.showInternalScaffoldInPreview,
                            onClick = onToggleScaffold,
                            leadingIcon = { Icon(Icons.Default.Visibility, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            label = { Text("Scaffold", style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.testTag("toggle_scaffold_chip")
                        )
                    }
                }
            }

            if (uiState.showInternalScaffoldInPreview) {
                Text(
                    text = "Garis merah = scaffold internal (dahi-hidung-bibir-janggut). TIDAK PERNAH digambar ke canvas final.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.secondary
                )
            }

            // Canvas Preview dari rencana EKSEKUSI yang sama persis
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f),
                    contentAlignment = Alignment.Center
                ) {
                    if (activeBmp != null) {
                        Image(
                            bitmap = activeBmp.asImageBitmap(),
                            contentDescription = "Preview rencana eksekusi scribble art",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    if (uiState.isGeneratingPlan) {
                        CircularProgressIndicator()
                    }
                }
            }

            // Aksi utama: Gambar atau Ulang
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onDrawNow,
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp)
                        .testTag("preview_draw_button")
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Gambar")
                }
                OutlinedButton(
                    onClick = onRetry,
                    enabled = !uiState.isGeneratingPlan,
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp)
                        .testTag("preview_retry_button")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Ulang")
                }
            }

            // Ekspor bukti render PNG & log keputusan JSON (via FileProvider, tanpa izin storage luas)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        if (bmp != null) ExportHelper.exportAndSharePng(context, bmp)
                    },
                    enabled = bmp != null,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("export_png_button")
                ) {
                    Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Ekspor PNG")
                }
                OutlinedButton(
                    onClick = {
                        ExportHelper.exportAndShareJson(context, plan)
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("export_json_button")
                ) {
                    Icon(Icons.Default.DataObject, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Ekspor JSON")
                }
            }

            // Metrik error & tahap
            val breakdown = plan.phaseBreakdown()
            val errorDropPct = if (plan.errorBefore > 0f) {
                (((plan.errorBefore - plan.errorAfter) / plan.errorBefore) * 100f).toInt().coerceIn(-100, 100)
            } else 0

            Surface(
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("Ringkasan Rencana Eksekusi", style = MaterialTheme.typography.titleMedium)
                    MetricRow("Mode timer", plan.budgetMode.label)
                    MetricRow("Stroke final", "${plan.executableStrokes.size} (tanpa scaffold internal)")
                    MetricRow("Scaffold internal", "${plan.internalScaffold.size} (diblokir dari final)")
                    MetricRow(
                        "Error MSE",
                        "${"%.4f".format(plan.errorBefore)} → ${"%.4f".format(plan.errorAfter)} (-$errorDropPct%)"
                    )
                    MetricRow("Macro forms ready", if (plan.macroFormsReady) "Ya (detail diizinkan)" else "Belum")
                    MetricRow(
                        "Urutan tahap",
                        listOf(DrawPhase.GESTURE, DrawPhase.CONTOUR, DrawPhase.SHADING, DrawPhase.DETAIL)
                            .joinToString(" · ") { "${it.name.take(3)}:${breakdown[it] ?: 0}" }
                    )
                }
            }

            // Sampel log keputusan tertulis (region, target, arah, alasan)
            val recentLogs = plan.decisionLogs.take(6)
            if (recentLogs.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("Log Keputusan Tertulis (6 pertama)", style = MaterialTheme.typography.titleMedium)
                        recentLogs.forEach { log ->
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "#${log.stepIndex} ${log.phase.name} · ${log.focusRegion.id} · ${if (log.accepted) "KOMIT" else "TOLAK"}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (log.accepted) VerifiedGreen else MaterialTheme.colorScheme.secondary
                                )
                                Text(
                                    text = "target=${"%.2f".format(log.targetValue)} arah=${log.directionDeg.toInt()}° · ${log.reason}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.labelSmall)
    }
}
