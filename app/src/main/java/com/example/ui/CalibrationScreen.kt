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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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

@Composable
fun CalibrationScreen(
    uiState: AiBrushUiState,
    onPickScreenshot: (android.net.Uri) -> Unit,
    onUpdateCanvas: (NormalizedRect) -> Unit,
    onUpdateMarker: (String, NormalizedPoint?) -> Unit,
    onAddForbiddenZone: (NormalizedRect) -> Unit,
    onClearForbiddenZones: () -> Unit,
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
    var dragStartNorm by remember { mutableStateOf<Offset?>(null) }
    var draftForbiddenRect by remember { mutableStateOf<NormalizedRect?>(null) }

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
                        },
                        leadingIcon = if (target == EditTarget.FORBIDDEN) {
                            { Icon(Icons.Default.Block, contentDescription = null, modifier = Modifier.size(14.dp)) }
                        } else null,
                        label = { Text(target.label, style = MaterialTheme.typography.labelSmall) },
                        modifier = Modifier.testTag("marker_chip_${target.name.lowercase()}")
                    )
                }
            }

            // Area gambar screenshot + marker + kotak zona terlarang interaktif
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
                            if (bmp != null && bmp.height > 0) (bmp.width.toFloat() / bmp.height).coerceIn(0.6f, 1.8f)
                            else 1f
                        )
                        .pointerInput(activeTarget, uiState.calibration.canvas) {
                            detectDragGestures(
                                onDragStart = { offset ->
                                    val nx = (offset.x / size.width).coerceIn(0f, 1f)
                                    val ny = (offset.y / size.height).coerceIn(0f, 1f)
                                    dragStartNorm = Offset(nx, ny)
                                    when (activeTarget) {
                                        EditTarget.PENCIL -> onUpdateMarker("pencil", NormalizedPoint(nx, ny))
                                        EditTarget.COLOR_PANEL -> onUpdateMarker("colorPanel", NormalizedPoint(nx, ny))
                                        EditTarget.BLACK -> onUpdateMarker("blackColor", NormalizedPoint(nx, ny))
                                        EditTarget.CANVAS, EditTarget.FORBIDDEN -> Unit
                                    }
                                },
                                onDrag = { change, _ ->
                                    change.consume()
                                    val nx = (change.position.x / size.width).coerceIn(0f, 1f)
                                    val ny = (change.position.y / size.height).coerceIn(0f, 1f)
                                    val start = dragStartNorm ?: Offset(nx, ny)
                                    when (activeTarget) {
                                        EditTarget.CANVAS -> {
                                            if (hypot(nx - start.x, ny - start.y) > 0.04f) {
                                                onUpdateCanvas(
                                                    NormalizedRect(
                                                        left = minOf(start.x, nx),
                                                        top = minOf(start.y, ny),
                                                        right = maxOf(start.x, nx),
                                                        bottom = maxOf(start.y, ny)
                                                    )
                                                )
                                            }
                                        }
                                        EditTarget.FORBIDDEN -> {
                                            draftForbiddenRect = NormalizedRect(
                                                left = minOf(start.x, nx),
                                                top = minOf(start.y, ny),
                                                right = maxOf(start.x, nx),
                                                bottom = maxOf(start.y, ny)
                                            )
                                        }
                                        EditTarget.PENCIL -> onUpdateMarker("pencil", NormalizedPoint(nx, ny))
                                        EditTarget.COLOR_PANEL -> onUpdateMarker("colorPanel", NormalizedPoint(nx, ny))
                                        EditTarget.BLACK -> onUpdateMarker("blackColor", NormalizedPoint(nx, ny))
                                    }
                                },
                                onDragEnd = {
                                    if (activeTarget == EditTarget.FORBIDDEN) {
                                        draftForbiddenRect?.let { r ->
                                            if (r.width >= 0.04f && r.height >= 0.04f) {
                                                onAddForbiddenZone(r)
                                            }
                                        }
                                        draftForbiddenRect = null
                                    }
                                    dragStartNorm = null
                                },
                                onDragCancel = {
                                    draftForbiddenRect = null
                                    dragStartNorm = null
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
                                text = "Pilih screenshot Roblox Speed Draw / Draw Me / Kleki",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "Deteksi hanya dari piksel layar. Alat yang tidak terlihat diset null. Gambar kotak Zona Terlarang untuk tombol Submit/Sampah/Toko.",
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
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val dash = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f)
                        cal.canvas?.let { r ->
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
                        // Preview kotak zona terlarang yang sedang ditarik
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

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (activeTarget == EditTarget.FORBIDDEN) {
                        "Seret untuk mengunci kotak tombol terlarang (${uiState.calibration.forbiddenZones.size})."
                    } else {
                        "Seret jari pada gambar untuk mengatur '${activeTarget.label}'."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                if (uiState.calibration.forbiddenZones.isNotEmpty()) {
                    OutlinedButton(
                        onClick = onClearForbiddenZones,
                        modifier = Modifier.testTag("clear_forbidden_zones_button")
                    ) {
                        Text("Hapus Zona (${uiState.calibration.forbiddenZones.size})")
                    }
                }
            }

            val cal = uiState.calibration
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
                    DetectionRow("Canvas", cal.canvas?.let { "%.2f,%.2f → %.2f,%.2f".format(it.left, it.top, it.right, it.bottom) })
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
