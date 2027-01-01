package com.example.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.domain.NormalizedPoint
import com.example.domain.NormalizedRect
import com.example.ui.theme.HonestAmber
import com.example.ui.theme.VerifiedGreen
import kotlin.math.hypot

private enum class EditTarget(val label: String) {
    CANVAS("Canvas"),
    FORBIDDEN("Zona Terlarang"),
    PENCIL("Pensil"),
    COLOR_PANEL("Panel Warna"),
    BLACK("Hitam")
}

private enum class CanvasCorner { NONE, TL, TR, BL, BR, MOVE }

@Composable
fun CalibrationScreen(
    uiState: AiBrushUiState,
    onPickScreenshot: (android.net.Uri) -> Unit,
    onUpdateCanvas: (NormalizedRect) -> Unit,
    onUpdateMarker: (String, NormalizedPoint?) -> Unit,
    onAddForbiddenZone: (NormalizedRect) -> Unit,
    onClearForbiddenZones: () -> Unit,
    onApplyRobloxPreset: () -> Unit,
    onConfirmSave: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier
) {
    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) onPickScreenshot(uri)
    }

    var activeTarget by remember { mutableStateOf(EditTarget.CANVAS) }
    var isDraggingOnOverlay by remember { mutableStateOf(false) }
    var draftCanvasRect by remember { mutableStateOf<NormalizedRect?>(null) }
    var draftForbiddenRect by remember { mutableStateOf<NormalizedRect?>(null) }

    // Selalu baca nilai terbaru tanpa merestart pointerInput di tengah-tengah gesture drag!
    val latestCanvas by rememberUpdatedState(uiState.calibration.canvas)
    val latestOnUpdateCanvas by rememberUpdatedState(onUpdateCanvas)
    val latestOnUpdateMarker by rememberUpdatedState(onUpdateMarker)
    val latestOnAddForbidden by rememberUpdatedState(onAddForbiddenZone)

    val scrollState = rememberScrollState()

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(scrollState, enabled = !isDraggingOnOverlay)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 600.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        photoPicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("pick_screenshot_button")
                ) {
                    Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Pilih Screenshot")
                }
                OutlinedButton(
                    onClick = onReset,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("reset_calibration_button")
                ) {
                    Icon(Icons.Default.DeleteOutline, contentDescription = "Hapus kalibrasi")
                }
            }

            // Preset tata letak game (tetap wajib konfirmasi manual sebelum eksekusi!)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onApplyRobloxPreset,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("apply_roblox_preset_button")
                ) {
                    Text("Preset Roblox Speed Draw (6 Zona Aman)")
                }
            }

            // Pilih marker atau mode gambar kotak zona terlarang
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                EditTarget.entries.forEach { target ->
                    FilterChip(
                        selected = activeTarget == target,
                        onClick = {
                            activeTarget = target
                            draftForbiddenRect = null
                            draftCanvasRect = null
                        },
                        leadingIcon = if (target == EditTarget.FORBIDDEN) {
                            { Icon(Icons.Default.Block, contentDescription = null, modifier = Modifier.size(14.dp)) }
                        } else null,
                        label = { Text(target.label, style = MaterialTheme.typography.labelSmall) },
                        modifier = Modifier.testTag("marker_chip_${target.name.lowercase()}")
                    )
                }
            }

            // Area gambar screenshot + marker + kotak canvas/zona terlarang interaktif
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                val bmp = uiState.screenshotBitmap
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(
                            if (bmp != null && bmp.height > 0) (bmp.width.toFloat() / bmp.height).coerceIn(0.55f, 2.2f)
                            else 1.4f
                        )
                        // Key HANYA activeTarget agar gesture tidak pernah terputus saat kotak berubah ukuran!
                        .pointerInput(activeTarget) {
                            var startNorm = Offset.Zero
                            var startRect: NormalizedRect? = null
                            var dragCorner = CanvasCorner.NONE

                            detectDragGestures(
                                onDragStart = { offset ->
                                    isDraggingOnOverlay = true
                                    val nx = (offset.x / size.width).coerceIn(0f, 1f)
                                    val ny = (offset.y / size.height).coerceIn(0f, 1f)
                                    startNorm = Offset(nx, ny)
                                    when (activeTarget) {
                                        EditTarget.CANVAS -> {
                                            val cur = latestCanvas
                                            startRect = cur
                                            dragCorner = if (cur != null) {
                                                detectGrabHandle(nx, ny, cur)
                                            } else {
                                                CanvasCorner.NONE
                                            }
                                            draftCanvasRect = cur
                                        }
                                        EditTarget.FORBIDDEN -> {
                                            draftForbiddenRect = NormalizedRect(nx, ny, nx, ny)
                                        }
                                        EditTarget.PENCIL -> latestOnUpdateMarker("pencil", NormalizedPoint(nx, ny))
                                        EditTarget.COLOR_PANEL -> latestOnUpdateMarker("colorPanel", NormalizedPoint(nx, ny))
                                        EditTarget.BLACK -> latestOnUpdateMarker("blackColor", NormalizedPoint(nx, ny))
                                    }
                                },
                                onDrag = { change, _ ->
                                    change.consume()
                                    val nx = (change.position.x / size.width).coerceIn(0f, 1f)
                                    val ny = (change.position.y / size.height).coerceIn(0f, 1f)
                                    when (activeTarget) {
                                        EditTarget.CANVAS -> {
                                            val sr = startRect
                                            val nextRect = when (dragCorner) {
                                                CanvasCorner.TL -> if (sr != null) NormalizedRect(
                                                    left = nx.coerceIn(0f, sr.right - 0.08f),
                                                    top = ny.coerceIn(0f, sr.bottom - 0.08f),
                                                    right = sr.right,
                                                    bottom = sr.bottom
                                                ) else null
                                                CanvasCorner.TR -> if (sr != null) NormalizedRect(
                                                    left = sr.left,
                                                    top = ny.coerceIn(0f, sr.bottom - 0.08f),
                                                    right = nx.coerceIn(sr.left + 0.08f, 1f),
                                                    bottom = sr.bottom
                                                ) else null
                                                CanvasCorner.BL -> if (sr != null) NormalizedRect(
                                                    left = nx.coerceIn(0f, sr.right - 0.08f),
                                                    top = sr.top,
                                                    right = sr.right,
                                                    bottom = ny.coerceIn(sr.top + 0.08f, 1f)
                                                ) else null
                                                CanvasCorner.BR -> if (sr != null) NormalizedRect(
                                                    left = sr.left,
                                                    top = sr.top,
                                                    right = nx.coerceIn(sr.left + 0.08f, 1f),
                                                    bottom = ny.coerceIn(sr.top + 0.08f, 1f)
                                                ) else null
                                                CanvasCorner.MOVE -> if (sr != null) {
                                                    val dx = nx - startNorm.x
                                                    val dy = ny - startNorm.y
                                                    val w = sr.width
                                                    val h = sr.height
                                                    val nl = (sr.left + dx).coerceIn(0f, (1f - w).coerceAtLeast(0f))
                                                    val nt = (sr.top + dy).coerceIn(0f, (1f - h).coerceAtLeast(0f))
                                                    NormalizedRect(nl, nt, (nl + w).coerceAtMost(1f), (nt + h).coerceAtMost(1f))
                                                } else null
                                                CanvasCorner.NONE -> {
                                                    NormalizedRect(
                                                        left = minOf(startNorm.x, nx),
                                                        top = minOf(startNorm.y, ny),
                                                        right = maxOf(startNorm.x, nx),
                                                        bottom = maxOf(startNorm.y, ny)
                                                    )
                                                }
                                            }
                                            if (nextRect != null) {
                                                draftCanvasRect = nextRect
                                            }
                                        }
                                        EditTarget.FORBIDDEN -> {
                                            draftForbiddenRect = NormalizedRect(
                                                left = minOf(startNorm.x, nx),
                                                top = minOf(startNorm.y, ny),
                                                right = maxOf(startNorm.x, nx),
                                                bottom = maxOf(startNorm.y, ny)
                                            )
                                        }
                                        EditTarget.PENCIL -> latestOnUpdateMarker("pencil", NormalizedPoint(nx, ny))
                                        EditTarget.COLOR_PANEL -> latestOnUpdateMarker("colorPanel", NormalizedPoint(nx, ny))
                                        EditTarget.BLACK -> latestOnUpdateMarker("blackColor", NormalizedPoint(nx, ny))
                                    }
                                },
                                onDragEnd = {
                                    isDraggingOnOverlay = false
                                    when (activeTarget) {
                                        EditTarget.CANVAS -> {
                                            draftCanvasRect?.let { r ->
                                                if (r.width >= 0.08f && r.height >= 0.08f) {
                                                    latestOnUpdateCanvas(r)
                                                }
                                            }
                                            draftCanvasRect = null
                                        }
                                        EditTarget.FORBIDDEN -> {
                                            draftForbiddenRect?.let { r ->
                                                if (r.width >= 0.04f && r.height >= 0.04f) {
                                                    latestOnAddForbidden(r)
                                                }
                                            }
                                            draftForbiddenRect = null
                                        }
                                        else -> Unit
                                    }
                                    startRect = null
                                    dragCorner = CanvasCorner.NONE
                                },
                                onDragCancel = {
                                    isDraggingOnOverlay = false
                                    draftCanvasRect = null
                                    draftForbiddenRect = null
                                    startRect = null
                                    dragCorner = CanvasCorner.NONE
                                }
                            )
                        }
                ) {
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Screenshot untuk kalibrasi piksel",
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(20.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "Pilih screenshot atau tekan Preset Roblox Speed Draw",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "Seret sudut kotak Canvas atau gunakan slider Kiri/Atas/Kanan/Bawah untuk ukuran presisi.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    if (uiState.isAnalyzingScreenshot) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator()
                        }
                    }

                    val cal = uiState.calibration
                    val shownCanvas = draftCanvasRect ?: cal.canvas
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val dash = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f)
                        shownCanvas?.let { r ->
                            drawRect(
                                color = Color(0x222D6A4F),
                                topLeft = Offset(r.left * size.width, r.top * size.height),
                                size = Size(r.width * size.width, r.height * size.height)
                            )
                            drawRect(
                                color = Color(0xFF2D6A4F),
                                topLeft = Offset(r.left * size.width, r.top * size.height),
                                size = Size(r.width * size.width, r.height * size.height),
                                style = Stroke(width = 4f)
                            )
                            // 4 pegangan sudut agar jelas bisa ditarik untuk resize!
                            val corners = listOf(
                                Offset(r.left * size.width, r.top * size.height),
                                Offset(r.right * size.width, r.top * size.height),
                                Offset(r.left * size.width, r.bottom * size.height),
                                Offset(r.right * size.width, r.bottom * size.height)
                            )
                            corners.forEach { c ->
                                drawCircle(color = Color(0xFF2D6A4F), radius = 12f, center = c)
                                drawCircle(color = Color.White, radius = 6f, center = c)
                            }
                        }
                        // Zona terlarang tersimpan (merah putus-putus)
                        cal.forbiddenZones.forEach { r ->
                            drawRect(
                                color = Color(0x44C84331),
                                topLeft = Offset(r.left * size.width, r.top * size.height),
                                size = Size(r.width * size.width, r.height * size.height)
                            )
                            drawRect(
                                color = Color(0xFFC84331),
                                topLeft = Offset(r.left * size.width, r.top * size.height),
                                size = Size(r.width * size.width, r.height * size.height),
                                style = Stroke(width = 4f, pathEffect = dash)
                            )
                        }
                        draftForbiddenRect?.let { r ->
                            drawRect(
                                color = Color(0x33D94E3B),
                                topLeft = Offset(r.left * size.width, r.top * size.height),
                                size = Size(r.width * size.width, r.height * size.height)
                            )
                            drawRect(
                                color = Color(0xFFD94E3B),
                                topLeft = Offset(r.left * size.width, r.top * size.height),
                                size = Size(r.width * size.width, r.height * size.height),
                                style = Stroke(width = 3f, pathEffect = dash)
                            )
                        }
                        cal.pencil?.let { p ->
                            drawCircle(
                                color = Color(0xFF1D4ED8),
                                radius = 14f,
                                center = Offset(p.x * size.width, p.y * size.height)
                            )
                        }
                        cal.colorPanel?.let { p ->
                            drawCircle(
                                color = Color(0xFF2D6A4F),
                                radius = 14f,
                                center = Offset(p.x * size.width, p.y * size.height)
                            )
                        }
                        cal.blackColor?.let { p ->
                            drawCircle(
                                color = Color(0xFF17171C),
                                radius = 12f,
                                center = Offset(p.x * size.width, p.y * size.height)
                            )
                            drawCircle(
                                color = Color.White,
                                radius = 14f,
                                center = Offset(p.x * size.width, p.y * size.height),
                                style = Stroke(width = 3f)
                            )
                        }
                    }
                }
            }

            // Kontrol cepat + slider presisi ukuran Canvas (solusi pasti untuk layar HP kecil!)
            val activeCanvas = draftCanvasRect ?: uiState.calibration.canvas
            if (activeTarget == EditTarget.CANVAS && activeCanvas != null) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text("Atur Presisi Ukuran Canvas", style = MaterialTheme.typography.labelLarge)
                        CanvasEdgeSlider("Kiri", activeCanvas.left, 0f..((activeCanvas.right - 0.08f).coerceAtLeast(0.01f))) { v ->
                            onUpdateCanvas(activeCanvas.copy(left = v))
                        }
                        CanvasEdgeSlider("Kanan", activeCanvas.right, ((activeCanvas.left + 0.08f).coerceAtMost(0.99f))..1f) { v ->
                            onUpdateCanvas(activeCanvas.copy(right = v))
                        }
                        CanvasEdgeSlider("Atas", activeCanvas.top, 0f..((activeCanvas.bottom - 0.08f).coerceAtLeast(0.01f))) { v ->
                            onUpdateCanvas(activeCanvas.copy(top = v))
                        }
                        CanvasEdgeSlider("Bawah", activeCanvas.bottom, ((activeCanvas.top + 0.08f).coerceAtMost(0.99f))..1f) { v ->
                            onUpdateCanvas(activeCanvas.copy(bottom = v))
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = when (activeTarget) {
                        EditTarget.FORBIDDEN -> "Seret untuk mengunci kotak tombol terlarang (${uiState.calibration.forbiddenZones.size})."
                        EditTarget.CANVAS -> "Seret 4 sudut hijau, geser dalam kotak, atau pakai slider presisi."
                        else -> "Ketuk/seret untuk menandai '${activeTarget.label}'."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                when (activeTarget) {
                    EditTarget.FORBIDDEN -> if (uiState.calibration.forbiddenZones.isNotEmpty()) {
                        OutlinedButton(
                            onClick = onClearForbiddenZones,
                            modifier = Modifier.testTag("clear_forbidden_zones_button")
                        ) {
                            Text("Hapus Zona")
                        }
                    }
                    EditTarget.PENCIL, EditTarget.COLOR_PANEL, EditTarget.BLACK -> {
                        val key = when (activeTarget) {
                            EditTarget.PENCIL -> "pencil"
                            EditTarget.COLOR_PANEL -> "colorPanel"
                            else -> "blackColor"
                        }
                        OutlinedButton(
                            onClick = { onUpdateMarker(key, null) },
                            modifier = Modifier.testTag("clear_marker_button")
                        ) {
                            Text("Set null")
                        }
                    }
                    EditTarget.CANVAS -> Unit
                }
            }

            val cal = uiState.calibration
            val shownSummaryCanvas = draftCanvasRect ?: cal.canvas
            Surface(
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    DetectionRow("Canvas", shownSummaryCanvas?.let { "%.2f,%.2f → %.2f,%.2f".format(it.left, it.top, it.right, it.bottom) })
                    DetectionRow("Zona Terlarang", "${cal.forbiddenZones.size} kotak terkunci")
                    DetectionRow("Pensil", cal.pencil?.let { "%.2f, %.2f".format(it.x, it.y) })
                    DetectionRow("Panel Warna", cal.colorPanel?.let { "%.2f, %.2f".format(it.x, it.y) })
                    DetectionRow("Warna Hitam", cal.blackColor?.let { "%.2f, %.2f".format(it.x, it.y) })
                    DetectionRow("Slider Ukuran", cal.sizeSlider?.let { "%.2f..%.2f".format(it.left, it.right) })
                    DetectionRow(
                        label = "Konfirmasi",
                        value = if (cal.confirmedByUser) "Tersimpan & dikonfirmasi" else "Belum dikonfirmasi"
                    )
                }
            }

            Button(
                onClick = onConfirmSave,
                enabled = cal.canvas != null,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .testTag("confirm_save_calibration_button")
            ) {
                Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Konfirmasi & Simpan Kalibrasi")
            }
        }
    }
}

private fun detectGrabHandle(nx: Float, ny: Float, r: NormalizedRect): CanvasCorner {
    val tol = 0.08f
    return when {
        hypot(nx - r.left, ny - r.top) <= tol -> CanvasCorner.TL
        hypot(nx - r.right, ny - r.top) <= tol -> CanvasCorner.TR
        hypot(nx - r.left, ny - r.bottom) <= tol -> CanvasCorner.BL
        hypot(nx - r.right, ny - r.bottom) <= tol -> CanvasCorner.BR
        r.contains(nx, ny) -> CanvasCorner.MOVE
        else -> CanvasCorner.NONE
    }
}

@Composable
private fun CanvasEdgeSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "$label ${"%.2f".format(value)}",
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.width(66.dp)
        )
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            modifier = Modifier
                .weight(1f)
                .testTag("canvas_slider_${label.lowercase()}")
        )
    }
}

@Composable
private fun DetectionRow(label: String, value: String?) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Text(
            text = value ?: "null (tidak terdeteksi)",
            style = MaterialTheme.typography.labelSmall,
            color = if (value != null && !value.startsWith("Belum")) VerifiedGreen else HonestAmber
        )
    }
}
