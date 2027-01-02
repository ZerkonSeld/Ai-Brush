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
import com.example.domain.DrawRegionPreset
import com.example.domain.NormalizedPoint
import com.example.domain.NormalizedRect
import com.example.ui.theme.HonestAmber
import com.example.ui.theme.VerifiedGreen
import kotlin.math.hypot

private enum class EditTarget(val label: String) {
    CANVAS("Canvas"),
    DRAW_REGION("Region Gambar"),
    FORBIDDEN("Zona Terlarang"),
    PENCIL("Pensil"),
    COLOR_PANEL("Panel Warna"),
    BLACK("Hitam"),
    SIZE_SLIDER("Slider Ukuran"),
    OPACITY_SLIDER("Slider Opacity"),
    UNDO("Undo"),
    ERASER("Penghapus"),
    COLOR_PALETTE("Palet Warna"),
    HUE_SLIDER("Slider Hue"),
    SV_BOX("Kotak Gelap-Terang"),
    HEX_INPUT("Input Hex"),
    COLOR_INDICATOR("Indikator Warna")
}

private enum class CanvasCorner { NONE, TL, TR, BL, BR, MOVE }

@Composable
fun CalibrationScreen(
    uiState: AiBrushUiState,
    onPickScreenshot: (android.net.Uri) -> Unit,
    onUpdateCanvas: (NormalizedRect) -> Unit,
    onUpdateMarker: (String, NormalizedPoint?) -> Unit,
    onUpdateSliderRect: (String, NormalizedRect?) -> Unit = { _, _ -> },
    onAddForbiddenZone: (NormalizedRect) -> Unit,
    onClearForbiddenZones: () -> Unit,
    onApplyRobloxPreset: () -> Unit,
    onConfirmSave: () -> Unit,
    onReset: () -> Unit,
    onSelectDrawRegionPreset: (DrawRegionPreset) -> Unit = {},
    onSetCustomDrawRegionScreen: (NormalizedRect) -> Unit = {},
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
    var draftRegionRect by remember { mutableStateOf<NormalizedRect?>(null) }
    var draftSliderRect by remember { mutableStateOf<NormalizedRect?>(null) }

    // Selalu baca nilai terbaru tanpa merestart pointerInput di tengah-tengah gesture drag!
    val latestCanvas by rememberUpdatedState(uiState.calibration.canvas)
    val latestScreenRegion by rememberUpdatedState(uiState.calibration.screenAllowedDrawRect())
    val latestOnUpdateCanvas by rememberUpdatedState(onUpdateCanvas)
    val latestOnUpdateMarker by rememberUpdatedState(onUpdateMarker)
    val latestOnUpdateSliderRect by rememberUpdatedState(onUpdateSliderRect)
    val latestOnAddForbidden by rememberUpdatedState(onAddForbiddenZone)
    val latestOnSetCustomRegion by rememberUpdatedState(onSetCustomDrawRegionScreen)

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
                            draftRegionRect = null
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
                                        EditTarget.DRAW_REGION -> {
                                            val curRegion = latestScreenRegion
                                            startRect = curRegion
                                            dragCorner = if (curRegion != null) {
                                                detectGrabHandle(nx, ny, curRegion)
                                            } else {
                                                CanvasCorner.NONE
                                            }
                                            draftRegionRect = curRegion ?: NormalizedRect(nx, ny, nx, ny)
                                        }
                                        EditTarget.FORBIDDEN -> {
                                            draftForbiddenRect = NormalizedRect(nx, ny, nx, ny)
                                        }
                                        EditTarget.PENCIL -> latestOnUpdateMarker("pencil", NormalizedPoint(nx, ny))
                                        EditTarget.COLOR_PANEL -> latestOnUpdateMarker("colorPanel", NormalizedPoint(nx, ny))
                                        EditTarget.BLACK -> latestOnUpdateMarker("blackColor", NormalizedPoint(nx, ny))
                                        EditTarget.UNDO -> latestOnUpdateMarker("undoButton", NormalizedPoint(nx, ny))
                                        EditTarget.ERASER -> latestOnUpdateMarker("eraserButton", NormalizedPoint(nx, ny))
                                        EditTarget.HEX_INPUT -> latestOnUpdateMarker("hexInput", NormalizedPoint(nx, ny))
                                        EditTarget.COLOR_INDICATOR -> latestOnUpdateMarker("colorIndicator", NormalizedPoint(nx, ny))
                                        EditTarget.SIZE_SLIDER, EditTarget.OPACITY_SLIDER,
                                        EditTarget.COLOR_PALETTE, EditTarget.HUE_SLIDER, EditTarget.SV_BOX ->
                                            draftSliderRect = NormalizedRect(nx, ny, nx, ny)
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
                                        EditTarget.DRAW_REGION -> {
                                            val bounds = latestCanvas ?: NormalizedRect(0f, 0f, 1f, 1f)
                                            val cnx = nx.coerceIn(bounds.left, bounds.right)
                                            val cny = ny.coerceIn(bounds.top, bounds.bottom)
                                            val minW = (bounds.width * 0.08f).coerceAtLeast(0.04f)
                                            val minH = (bounds.height * 0.08f).coerceAtLeast(0.04f)
                                            val sr = startRect
                                            draftRegionRect = when (dragCorner) {
                                                CanvasCorner.TL -> if (sr != null) NormalizedRect(
                                                    left = cnx.coerceIn(bounds.left, sr.right - minW),
                                                    top = cny.coerceIn(bounds.top, sr.bottom - minH),
                                                    right = sr.right,
                                                    bottom = sr.bottom
                                                ) else null
                                                CanvasCorner.TR -> if (sr != null) NormalizedRect(
                                                    left = sr.left,
                                                    top = cny.coerceIn(bounds.top, sr.bottom - minH),
                                                    right = cnx.coerceIn(sr.left + minW, bounds.right),
                                                    bottom = sr.bottom
                                                ) else null
                                                CanvasCorner.BL -> if (sr != null) NormalizedRect(
                                                    left = cnx.coerceIn(bounds.left, sr.right - minW),
                                                    top = sr.top,
                                                    right = sr.right,
                                                    bottom = cny.coerceIn(sr.top + minH, bounds.bottom)
                                                ) else null
                                                CanvasCorner.BR -> if (sr != null) NormalizedRect(
                                                    left = sr.left,
                                                    top = sr.top,
                                                    right = cnx.coerceIn(sr.left + minW, bounds.right),
                                                    bottom = cny.coerceIn(sr.top + minH, bounds.bottom)
                                                ) else null
                                                CanvasCorner.MOVE -> if (sr != null) {
                                                    val dx = cnx - startNorm.x.coerceIn(bounds.left, bounds.right)
                                                    val dy = cny - startNorm.y.coerceIn(bounds.top, bounds.bottom)
                                                    val w = sr.width
                                                    val h = sr.height
                                                    val nl = (sr.left + dx).coerceIn(bounds.left, (bounds.right - w).coerceAtLeast(bounds.left))
                                                    val nt = (sr.top + dy).coerceIn(bounds.top, (bounds.bottom - h).coerceAtLeast(bounds.top))
                                                    NormalizedRect(nl, nt, (nl + w).coerceAtMost(bounds.right), (nt + h).coerceAtMost(bounds.bottom))
                                                } else null
                                                CanvasCorner.NONE -> {
                                                    val sx = startNorm.x.coerceIn(bounds.left, bounds.right)
                                                    val sy = startNorm.y.coerceIn(bounds.top, bounds.bottom)
                                                    NormalizedRect(
                                                        left = minOf(sx, cnx),
                                                        top = minOf(sy, cny),
                                                        right = maxOf(sx, cnx),
                                                        bottom = maxOf(sy, cny)
                                                    )
                                                }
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
                                        EditTarget.UNDO -> latestOnUpdateMarker("undoButton", NormalizedPoint(nx, ny))
                                        EditTarget.ERASER -> latestOnUpdateMarker("eraserButton", NormalizedPoint(nx, ny))
                                        EditTarget.HEX_INPUT -> latestOnUpdateMarker("hexInput", NormalizedPoint(nx, ny))
                                        EditTarget.COLOR_INDICATOR -> latestOnUpdateMarker("colorIndicator", NormalizedPoint(nx, ny))
                                        EditTarget.SIZE_SLIDER, EditTarget.OPACITY_SLIDER, EditTarget.COLOR_PALETTE, EditTarget.HUE_SLIDER, EditTarget.SV_BOX -> {
                                            draftSliderRect = NormalizedRect(
                                                left = minOf(startNorm.x, nx),
                                                top = minOf(startNorm.y, ny),
                                                right = maxOf(startNorm.x, nx),
                                                bottom = maxOf(startNorm.y, ny)
                                            )
                                        }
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
                                        EditTarget.DRAW_REGION -> {
                                            draftRegionRect?.let { r ->
                                                if (r.width >= 0.04f && r.height >= 0.04f) {
                                                    latestOnSetCustomRegion(r)
                                                }
                                            }
                                            draftRegionRect = null
                                        }
                                        EditTarget.FORBIDDEN -> {
                                            draftForbiddenRect?.let { r ->
                                                if (r.width >= 0.04f && r.height >= 0.04f) {
                                                    latestOnAddForbidden(r)
                                                }
                                            }
                                            draftForbiddenRect = null
                                        }
                                        EditTarget.SIZE_SLIDER, EditTarget.OPACITY_SLIDER, EditTarget.COLOR_PALETTE, EditTarget.HUE_SLIDER, EditTarget.SV_BOX -> {
                                            draftSliderRect?.let { r ->
                                                // Track slider boleh tipis di satu sumbu, tapi
                                                // sumbu panjangnya harus cukup untuk nilai 0..1.
                                                if (r.width >= 0.04f || r.height >= 0.04f) {
                                                    latestOnUpdateSliderRect(
                                                        when (activeTarget) {
                                                            EditTarget.SIZE_SLIDER -> "sizeSlider"
                                                            EditTarget.OPACITY_SLIDER -> "opacitySlider"
                                                            EditTarget.COLOR_PALETTE -> "colorPalette"
                                                            EditTarget.HUE_SLIDER -> "hueSlider"
                                                            else -> "svBox"
                                                        },
                                                        r
                                                    )
                                                }
                                            }
                                            draftSliderRect = null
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
                                    draftRegionRect = null
                                    draftSliderRect = null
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
                        val shownRegion = draftRegionRect ?: cal.screenAllowedDrawRect()
                        shownRegion?.let { r ->
                            drawRect(
                                color = Color(0x28F5C36A),
                                topLeft = Offset(r.left * size.width, r.top * size.height),
                                size = Size(r.width * size.width, r.height * size.height)
                            )
                            drawRect(
                                color = Color(0xFFF5C36A),
                                topLeft = Offset(r.left * size.width, r.top * size.height),
                                size = Size(r.width * size.width, r.height * size.height),
                                style = Stroke(width = 4f)
                            )
                            val regionCorners = listOf(
                                Offset(r.left * size.width, r.top * size.height),
                                Offset(r.right * size.width, r.top * size.height),
                                Offset(r.left * size.width, r.bottom * size.height),
                                Offset(r.right * size.width, r.bottom * size.height)
                            )
                            regionCorners.forEach { c ->
                                drawCircle(color = Color(0xFFF5C36A), radius = 11f, center = c)
                                drawCircle(color = Color.White, radius = 5f, center = c)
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
                        // Track slider ukuran (biru) & opacity (ungu) + draft seretan.
                        listOfNotNull(
                            (draftSliderRect?.takeIf { activeTarget == EditTarget.SIZE_SLIDER } ?: cal.sizeSlider)
                                ?.let { it to Color(0xFF2563EB) },
                            (draftSliderRect?.takeIf { activeTarget == EditTarget.OPACITY_SLIDER } ?: cal.opacitySlider)
                                ?.let { it to Color(0xFF7C3AED) },
                            (draftSliderRect?.takeIf { activeTarget == EditTarget.COLOR_PALETTE } ?: cal.colorPalette)
                                ?.let { it to Color(0xFFDB2777) },
                            (draftSliderRect?.takeIf { activeTarget == EditTarget.HUE_SLIDER } ?: cal.hueSlider)
                                ?.let { it to Color(0xFFF59E0B) },
                            (draftSliderRect?.takeIf { activeTarget == EditTarget.SV_BOX } ?: cal.svBox)
                                ?.let { it to Color(0xFF0EA5E9) }
                        ).forEach { (r, color) ->
                            drawRect(
                                color = color,
                                topLeft = Offset(r.left * size.width, r.top * size.height),
                                size = Size(r.width * size.width, r.height * size.height),
                                style = Stroke(width = 4f)
                            )
                        }
                        cal.undoButton?.let { p ->
                            drawCircle(
                                color = Color(0xFFD97706),
                                radius = 14f,
                                center = Offset(p.x * size.width, p.y * size.height)
                            )
                            drawCircle(
                                color = Color.White,
                                radius = 6f,
                                center = Offset(p.x * size.width, p.y * size.height)
                            )
                        }
                        cal.hexInput?.let { p ->
                            drawCircle(color = Color(0xFFDB2777), radius = 14f, center = Offset(p.x * size.width, p.y * size.height))
                        }
                        cal.colorIndicator?.let { p ->
                            drawCircle(color = Color(0xFF16A34A), radius = 14f, center = Offset(p.x * size.width, p.y * size.height))
                            drawCircle(color = Color.White, radius = 6f, center = Offset(p.x * size.width, p.y * size.height))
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

            if (activeTarget == EditTarget.DRAW_REGION) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    DrawRegionPreset.entries.forEach { preset ->
                        val selected = if (preset == DrawRegionPreset.FULL) {
                            !uiState.calibration.drawRegionEnabled
                        } else {
                            uiState.calibration.drawRegionEnabled &&
                                uiState.calibration.regionSummaryLabel() == preset.label
                        }
                        FilterChip(
                            selected = selected,
                            onClick = { onSelectDrawRegionPreset(preset) },
                            label = { Text(preset.label, style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.testTag("draw_region_chip_${preset.name.lowercase()}")
                        )
                    }
                }
                val regionBoundsRect = uiState.calibration.normalizedDrawRegionClamped()
                if (uiState.calibration.canvas != null && regionBoundsRect != null) {
                    val c = uiState.calibration.canvas!!
                    fun relToScreen(rel: NormalizedRect) = NormalizedRect(
                        left = c.left + rel.left * c.width,
                        top = c.top + rel.top * c.height,
                        right = c.left + rel.right * c.width,
                        bottom = c.top + rel.bottom * c.height
                    )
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
                            Text("Region Bebas · Geser 4 Sudut atau Slider", style = MaterialTheme.typography.labelLarge)
                            CanvasEdgeSlider("Kiri", regionBoundsRect.left, 0f..((regionBoundsRect.right - 0.08f).coerceAtLeast(0.01f))) { v ->
                                onSetCustomDrawRegionScreen(relToScreen(regionBoundsRect.copy(left = v)))
                            }
                            CanvasEdgeSlider("Kanan", regionBoundsRect.right, ((regionBoundsRect.left + 0.08f).coerceAtMost(0.99f))..1f) { v ->
                                onSetCustomDrawRegionScreen(relToScreen(regionBoundsRect.copy(right = v)))
                            }
                            CanvasEdgeSlider("Atas", regionBoundsRect.top, 0f..((regionBoundsRect.bottom - 0.08f).coerceAtLeast(0.01f))) { v ->
                                onSetCustomDrawRegionScreen(relToScreen(regionBoundsRect.copy(top = v)))
                            }
                            CanvasEdgeSlider("Bawah", regionBoundsRect.bottom, ((regionBoundsRect.top + 0.08f).coerceAtMost(0.99f))..1f) { v ->
                                onSetCustomDrawRegionScreen(relToScreen(regionBoundsRect.copy(bottom = v)))
                            }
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
                        EditTarget.DRAW_REGION -> if (uiState.calibration.drawRegionEnabled) {
                            "Seret kotak di canvas atau pilih preset. Aktif: ${uiState.calibration.activeGridBounds()?.formatRange().orEmpty()}"
                        } else {
                            "Seret kotak di dalam canvas untuk membatasi area gambar agent (default: seluruh canvas)."
                        }
                        EditTarget.FORBIDDEN -> "Seret untuk mengunci kotak tombol terlarang (${uiState.calibration.forbiddenZones.size})."
                        EditTarget.SIZE_SLIDER -> "Seret kotak mengikuti track slider UKURAN brush (dari nilai terkecil ke terbesar). Agent mengatur ukuran lewat set_brush."
                        EditTarget.OPACITY_SLIDER -> "Seret kotak mengikuti track slider OPACITY brush. Agent mengatur opacity lewat set_brush."
                        EditTarget.UNDO -> "Ketuk/seret untuk menandai tombol UNDO aplikasi target. Agent mengetuknya lewat tool undo."
                        EditTarget.CANVAS -> "Seret 4 sudut hijau, geser dalam kotak, atau pakai slider presisi."
                        else -> "Ketuk/seret untuk menandai '${activeTarget.label}'."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                when (activeTarget) {
                    EditTarget.DRAW_REGION -> if (uiState.calibration.drawRegionEnabled) {
                        OutlinedButton(
                            onClick = { onSelectDrawRegionPreset(DrawRegionPreset.FULL) },
                            modifier = Modifier.testTag("reset_draw_region_button")
                        ) {
                            Text("Matikan")
                        }
                    }
                    EditTarget.FORBIDDEN -> if (uiState.calibration.forbiddenZones.isNotEmpty()) {
                        OutlinedButton(
                            onClick = onClearForbiddenZones,
                            modifier = Modifier.testTag("clear_forbidden_zones_button")
                        ) {
                            Text("Hapus Zona")
                        }
                    }
                    EditTarget.PENCIL, EditTarget.COLOR_PANEL, EditTarget.BLACK, EditTarget.UNDO, EditTarget.ERASER, EditTarget.HEX_INPUT, EditTarget.COLOR_INDICATOR -> {
                        val key = when (activeTarget) {
                            EditTarget.PENCIL -> "pencil"
                            EditTarget.COLOR_PANEL -> "colorPanel"
                            EditTarget.UNDO -> "undoButton"
                            EditTarget.ERASER -> "eraserButton"
                            EditTarget.HEX_INPUT -> "hexInput"
                            EditTarget.COLOR_INDICATOR -> "colorIndicator"
                            else -> "blackColor"
                        }
                        OutlinedButton(
                            onClick = { onUpdateMarker(key, null) },
                            modifier = Modifier.testTag("clear_marker_button")
                        ) {
                            Text("Set null")
                        }
                    }
                    EditTarget.SIZE_SLIDER, EditTarget.OPACITY_SLIDER, EditTarget.COLOR_PALETTE, EditTarget.HUE_SLIDER, EditTarget.SV_BOX -> {
                        OutlinedButton(
                            onClick = {
                                onUpdateSliderRect(
                                    when (activeTarget) {
                                                            EditTarget.SIZE_SLIDER -> "sizeSlider"
                                                            EditTarget.OPACITY_SLIDER -> "opacitySlider"
                                                            EditTarget.COLOR_PALETTE -> "colorPalette"
                                                            EditTarget.HUE_SLIDER -> "hueSlider"
                                                            else -> "svBox"
                                                        },
                                    null
                                )
                            },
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
                    DetectionRow(
                        "Region Gambar",
                        if (cal.drawRegionEnabled) {
                            "${cal.regionSummaryLabel()} ${cal.activeGridBounds()?.formatRange().orEmpty()}"
                        } else {
                            "Penuh (seluruh canvas)"
                        }
                    )
                    DetectionRow("Zona Terlarang", "${cal.forbiddenZones.size} kotak terkunci")
                    DetectionRow("Pensil", cal.pencil?.let { "%.2f, %.2f".format(it.x, it.y) })
                    DetectionRow("Panel Warna", cal.colorPanel?.let { "%.2f, %.2f".format(it.x, it.y) })
                    DetectionRow("Warna Hitam", cal.blackColor?.let { "%.2f, %.2f".format(it.x, it.y) })
                    DetectionRow("Slider Ukuran", cal.sizeSlider?.let { "%.2f..%.2f".format(it.left, it.right) })
                    DetectionRow("Slider Opacity", cal.opacitySlider?.let { "%.2f..%.2f".format(it.left, it.right) })
                    DetectionRow("Tombol Undo", cal.undoButton?.let { "%.2f, %.2f".format(it.x, it.y) })
                    DetectionRow("Penghapus", cal.eraserButton?.let { "%.2f, %.2f".format(it.x, it.y) })
                    DetectionRow("Palet Warna", cal.colorPalette?.let { "${cal.paletteCols}x${cal.paletteRows} kotak" })
                    DetectionRow("Slider Hue", cal.hueSlider?.let { "%.2f..%.2f".format(it.left, it.right) })
                    DetectionRow("Kotak Gelap-Terang", cal.svBox?.let { "%.2f,%.2f → %.2f,%.2f".format(it.left, it.top, it.right, it.bottom) })
                    DetectionRow("Input Hex", cal.hexInput?.let { "%.2f, %.2f".format(it.x, it.y) })
                    DetectionRow("Indikator Warna", cal.colorIndicator?.let { "%.2f, %.2f".format(it.x, it.y) })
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
