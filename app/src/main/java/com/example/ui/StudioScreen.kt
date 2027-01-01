package com.example.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CropFree
import androidx.compose.material.icons.filled.ImageSearch
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.domain.DrawBudgetMode
import com.example.domain.ExecutionStatus
import com.example.ui.theme.HonestAmber
import com.example.ui.theme.HonestAmberSoft
import com.example.ui.theme.VerifiedGreen

@Composable
fun StudioScreen(
    uiState: AiBrushUiState,
    executionStatus: ExecutionStatus,
    accessibilityConnected: Boolean,
    floatingBrushEnabled: Boolean,
    mcpState: com.example.mcp.McpServerState,
    funnelConfig: com.example.mcp.McpFunnelConfig,
    embeddedTailscaleState: com.example.mcp.EmbeddedTailscaleState,
    onPromptChange: (String) -> Unit,
    onBudgetModeChange: (DrawBudgetMode) -> Unit,
    onImportReference: (Uri) -> Unit,
    onRunAiPlan: () -> Unit,
    onRunFallback: () -> Unit,
    onOpenCalibration: () -> Unit,
    onOpenSettings: () -> Unit,
    onToggleFloatingBrush: (Boolean) -> Unit,
    onToggleMcp: () -> Unit,
    onToggleFunnel: (Boolean) -> Unit,
    onFunnelUrlChange: (String) -> Unit,
    onFunnelHostnameChange: (String) -> Unit,
    onAuthKeyInputChange: (String) -> Unit,
    onStartEmbeddedFunnel: () -> Unit,
    onStopEmbeddedFunnel: () -> Unit,
    onResetEmbeddedState: () -> Unit,
    onRotateMcpToken: () -> Unit,
    onAcceptPendingFunnelUrl: () -> Unit,
    onDismissPendingFunnelUrl: () -> Unit,
    onVerifyFunnel: () -> Unit,
    onPauseResume: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val overlayGranted = Settings.canDrawOverlays(context)
    val refPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) onImportReference(uri)
    }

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
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Pill status aktif (muncul jujur saat menggambar: tahap + persen + Pause/Stop saja)
            if (executionStatus.isRunning || executionStatus.isPaused) {
                ActiveExecutionPill(
                    status = executionStatus,
                    onPauseResume = onPauseResume,
                    onStop = onStop
                )
            }

            // Kontrol cepat Floating Bubble langsung di atas agar mudah ditemukan tanpa scroll
            Surface(
                color = if (floatingBrushEnabled && accessibilityConnected) {
                    VerifiedGreen.copy(alpha = 0.12f)
                } else {
                    MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
                },
                border = BorderStroke(
                    1.dp,
                    if (floatingBrushEnabled && accessibilityConnected) VerifiedGreen else MaterialTheme.colorScheme.outline
                ),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (floatingBrushEnabled) "Floating Bubble: AKTIF" else "Nyalakan Floating Bubble",
                            style = MaterialTheme.typography.titleSmall,
                            color = if (floatingBrushEnabled && accessibilityConnected) {
                                VerifiedGreen
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        )
                        Text(
                            text = when {
                                !accessibilityConnected -> "Aktifkan Accessibility Service dulu agar bubble tampil di atas Roblox."
                                floatingBrushEnabled -> "Bubble kuas muncul di tepi layar (geser & ketuk)."
                                else -> "Bubble melayang untuk Gambar / Scan / MCP (tanpa izin pop-up tambahan)."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    if (!accessibilityConnected) {
                        FilledTonalButton(
                            onClick = {
                                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            },
                            modifier = Modifier.testTag("quick_open_accessibility_button")
                        ) {
                            Text("Aktifkan")
                        }
                    } else {
                        androidx.compose.material3.Switch(
                            checked = floatingBrushEnabled,
                            onCheckedChange = onToggleFloatingBrush,
                            modifier = Modifier.testTag("quick_floating_bubble_switch")
                        )
                    }
                }
            }

            // Hero ringkas
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(
                                Icons.Default.Brush,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier
                                    .padding(10.dp)
                                    .size(22.dp)
                            )
                        }
                        Column {
                            Text(
                                text = "Perintah Tema",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "Roblox Speed Draw · Draw Me · Kleki",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    OutlinedTextField(
                        value = uiState.themePrompt,
                        onValueChange = onPromptChange,
                        label = { Text("Apa yang ingin digambar?") },
                        minLines = 2,
                        maxLines = 3,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("theme_prompt_input")
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        DrawBudgetMode.entries.forEach { mode ->
                            androidx.compose.material3.FilterChip(
                                selected = uiState.budgetMode == mode,
                                onClick = { onBudgetModeChange(mode) },
                                label = { Text(mode.label, style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.testTag("budget_chip_${mode.name.lowercase()}")
                            )
                        }
                    }

                    // Impor gambar target APA SAJA -> Continuous Looping ETF Scribble (Kleki-ready!)
                    Button(
                        onClick = {
                            refPicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        enabled = !uiState.isGeneratingPlan,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("import_reference_button")
                    ) {
                        if (uiState.isGeneratingPlan) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Memproses...")
                        } else {
                            Icon(Icons.Default.ImageSearch, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Impor Gambar Target → Scribble")
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = onRunAiPlan,
                            enabled = !uiState.isGeneratingPlan,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("run_ai_plan_button")
                        ) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Rencana AI")
                        }
                    }

                    // Cadangan prosedural — selalu dilabeli jujur "BUKAN AI"
                    OutlinedButton(
                        onClick = onRunFallback,
                        enabled = !uiState.isGeneratingPlan,
                        border = BorderStroke(1.dp, HonestAmber.copy(alpha = 0.65f)),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = HonestAmberSoft.copy(alpha = 0.45f),
                            contentColor = HonestAmber
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("fallback_preset_button")
                    ) {
                        Text("Cadangan Preset · BUKAN AI")
                    }
                }
            }

            // Status jujur Vision model
            Surface(
                onClick = onOpenSettings,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                VisionStatusCard(uiState.visionStatus)
            }

            // MCP Bridge & Floating Brush (penghubung ke Vision AI eksternal tanpa API key!)
            McpAndFloatingBrushCard(
                floatingBrushEnabled = floatingBrushEnabled,
                mcpState = mcpState,
                funnelConfig = funnelConfig,
                embeddedTailscaleState = embeddedTailscaleState,
                pendingFunnelUrl = uiState.pendingFunnelUrl,
                funnelVerifyState = uiState.funnelVerifyState,
                authKeyInput = uiState.tailscaleAuthKeyInput,
                onToggleFloatingBrush = onToggleFloatingBrush,
                onToggleMcp = onToggleMcp,
                onToggleFunnel = onToggleFunnel,
                onFunnelUrlChange = onFunnelUrlChange,
                onFunnelHostnameChange = onFunnelHostnameChange,
                onAuthKeyInputChange = onAuthKeyInputChange,
                onStartEmbeddedFunnel = onStartEmbeddedFunnel,
                onStopEmbeddedFunnel = onStopEmbeddedFunnel,
                onResetEmbeddedState = onResetEmbeddedState,
                onRotateMcpToken = onRotateMcpToken,
                onAcceptPendingFunnelUrl = onAcceptPendingFunnelUrl,
                onDismissPendingFunnelUrl = onDismissPendingFunnelUrl,
                onVerifyFunnel = onVerifyFunnel
            )

            // Checklist siap eksekusi (Kalibrasi + Accessibility + Overlay)
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Kesiapan Eksekusi", style = MaterialTheme.typography.titleMedium)

                    ReadinessRow(
                        title = if (uiState.calibration.isReadyForExecution) {
                            "Kalibrasi canvas dikonfirmasi"
                        } else {
                            "Kalibrasi canvas belum dikonfirmasi"
                        },
                        ok = uiState.calibration.isReadyForExecution,
                        actionLabel = "Atur",
                        onAction = onOpenCalibration,
                        tag = "open_calibration_button"
                    )

                    ReadinessRow(
                        title = if (accessibilityConnected) {
                            "Accessibility Service aktif"
                        } else {
                            "Accessibility Service mati"
                        },
                        ok = accessibilityConnected,
                        actionLabel = "Buka",
                        onAction = {
                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        },
                        tag = "open_accessibility_button"
                    )

                    ReadinessRow(
                        title = if (overlayGranted) {
                            "Izin Overlay Tambahan aktif"
                        } else {
                            "Overlay Tambahan opsional (Bubble pakai Accessibility)"
                        },
                        ok = overlayGranted || accessibilityConnected,
                        actionLabel = "Izin",
                        onAction = {
                            val intent = Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${context.packageName}")
                            )
                            context.startActivity(intent)
                        },
                        tag = "open_overlay_permission_button"
                    )
                }
            }

            // Ringkasan aturan keamanan singkat
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Layers,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Piksel layar saja · Memblokir Submit, Kembali, Sampah, Toko & tombol berbayar.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun ReadinessRow(
    title: String,
    ok: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
    tag: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            Icon(
                imageVector = if (ok) Icons.Default.CheckCircle else Icons.Default.CropFree,
                contentDescription = null,
                tint = if (ok) VerifiedGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
            Text(title, style = MaterialTheme.typography.bodyMedium)
        }
        FilledTonalButton(
            onClick = onAction,
            modifier = Modifier.testTag(tag)
        ) {
            Text(actionLabel)
        }
    }
}

@Composable
fun ActiveExecutionPill(
    status: ExecutionStatus,
    onPauseResume: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        shape = RoundedCornerShape(24.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${status.phase.displayName} · ${status.percent}%",
                        style = MaterialTheme.typography.labelLarge
                    )
                    Text(
                        text = status.statusMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.8f)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedButton(
                        onClick = onPauseResume,
                        modifier = Modifier.testTag("pill_pause_button"),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        )
                    ) {
                        Icon(
                            if (status.isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                            contentDescription = if (status.isPaused) "Lanjut" else "Jeda",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Button(
                        onClick = onStop,
                        modifier = Modifier.testTag("pill_stop_button"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.secondary,
                            contentColor = MaterialTheme.colorScheme.onSecondary
                        )
                    ) {
                        Icon(Icons.Default.Stop, contentDescription = "Stop", modifier = Modifier.size(18.dp))
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { status.percent / 100f },
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.secondary,
                trackColor = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.25f)
            )
        }
    }
}

@Composable
private fun McpAndFloatingBrushCard(
    floatingBrushEnabled: Boolean,
    mcpState: com.example.mcp.McpServerState,
    funnelConfig: com.example.mcp.McpFunnelConfig,
    embeddedTailscaleState: com.example.mcp.EmbeddedTailscaleState,
    pendingFunnelUrl: String?,
    funnelVerifyState: com.example.mcp.McpFunnelVerifyState,
    authKeyInput: String,
    onToggleFloatingBrush: (Boolean) -> Unit,
    onToggleMcp: () -> Unit,
    onToggleFunnel: (Boolean) -> Unit,
    onFunnelUrlChange: (String) -> Unit,
    onFunnelHostnameChange: (String) -> Unit,
    onAuthKeyInputChange: (String) -> Unit,
    onStartEmbeddedFunnel: () -> Unit,
    onStopEmbeddedFunnel: () -> Unit,
    onResetEmbeddedState: () -> Unit,
    onRotateMcpToken: () -> Unit,
    onAcceptPendingFunnelUrl: () -> Unit,
    onDismissPendingFunnelUrl: () -> Unit,
    onVerifyFunnel: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
    var showToken by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }

    fun copyText(label: String, text: String) {
        val clip = android.content.ClipData.newPlainText(label, text)
        clipboard?.setPrimaryClip(clip)
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Floating Brush & MCP (Tanpa API Key)", style = MaterialTheme.typography.titleMedium)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Floating Brush Overlay", style = MaterialTheme.typography.labelLarge)
                    Text(
                        text = if (floatingBrushEnabled) "Aktif di tepi layar (geser & ketuk)." else "Tampilkan kuas melayang di atas game.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                androidx.compose.material3.Switch(
                    checked = floatingBrushEnabled,
                    onCheckedChange = onToggleFloatingBrush,
                    modifier = Modifier.testTag("floating_brush_switch")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (mcpState.isRunning) {
                            "MCP Server: AKTIF (${mcpState.port})" + if (mcpState.requireToken) " · Token Wajib" else ""
                        } else {
                            "MCP Server: MATI"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        color = if (mcpState.isRunning) VerifiedGreen else MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (mcpState.isRunning) {
                            "${mcpState.endpointUrl} · ${mcpState.requestCount} panggilan" +
                                (mcpState.lastToolName?.let { " · akhir: $it" } ?: "")
                        } else {
                            "Hubungkan Claude/Cursor/9Router agar bisa melihat & menggambar."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                FilledTonalButton(
                    onClick = onToggleMcp,
                    modifier = Modifier.testTag("toggle_mcp_server_button")
                ) {
                    Text(if (mcpState.isRunning) "Stop" else "Mulai")
                }
            }

            if (mcpState.isRunning && !funnelConfig.enabled) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "PC: adb forward tcp:${mcpState.port} tcp:${mcpState.port}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        onClick = { copyText("MCP URL", mcpState.endpointUrl) },
                        modifier = Modifier.testTag("copy_mcp_url_button")
                    ) {
                        Text("Salin URL")
                    }
                }
            }

            // Pemisah Mode Eksternal Tailscale Funnel
            androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Akses Luar · Tailscale Funnel", style = MaterialTheme.typography.labelLarge)
                    Text(
                        text = if (funnelConfig.enabled) {
                            "Aktif: Bearer token wajib, origin dikunci ke *.ts.net."
                        } else {
                            "Aktifkan agar MCP bisa diakses lewat URL HTTPS Tailscale Funnel."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (funnelConfig.enabled) HonestAmber else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                androidx.compose.material3.Switch(
                    checked = funnelConfig.enabled,
                    onCheckedChange = onToggleFunnel,
                    modifier = Modifier.testTag("funnel_mode_switch")
                )
            }

            if (pendingFunnelUrl != null) {
                Surface(
                    color = HonestAmberSoft.copy(alpha = 0.55f),
                    border = BorderStroke(1.dp, HonestAmber),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "URL Funnel diterima dari tautan:",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = pendingFunnelUrl,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "Token luar otomatis diabaikan demi keamanan (tetap pakai token acak HP ini).",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = onAcceptPendingFunnelUrl,
                                modifier = Modifier.testTag("accept_pending_funnel_url_button")
                            ) {
                                Text("Terapkan & Aktifkan")
                            }
                            OutlinedButton(
                                onClick = onDismissPendingFunnelUrl,
                                modifier = Modifier.testTag("dismiss_pending_funnel_url_button")
                            ) {
                                Text("Abaikan")
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        val intent = Intent(
                            Intent.ACTION_VIEW,
                            Uri.parse("https://login.tailscale.com/admin/machines")
                        )
                        context.startActivity(intent)
                    },
                    modifier = Modifier.testTag("open_tailscale_login_button")
                ) {
                    Text("Buka Admin Tailscale")
                }
                if (funnelConfig.enabled) {
                    FilledTonalButton(
                        onClick = onVerifyFunnel,
                        enabled = funnelConfig.isReadyForExternal &&
                            funnelVerifyState !is com.example.mcp.McpFunnelVerifyState.Checking,
                        modifier = Modifier.testTag("verify_funnel_button")
                    ) {
                        if (funnelVerifyState is com.example.mcp.McpFunnelVerifyState.Checking) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Mengecek...")
                        } else {
                            Text("Cek Funnel & Tools")
                        }
                    }
                }
            }

            if (funnelConfig.enabled) {
                val hostValid = funnelConfig.nodeHostname.isBlank() ||
                    com.example.mcp.McpFunnelConfig.sanitizeHostname(funnelConfig.nodeHostname) != null
                OutlinedTextField(
                    value = funnelConfig.nodeHostname,
                    onValueChange = onFunnelHostnameChange,
                    label = { Text("Hostname Node (anonim, tanpa merk HP)") },
                    placeholder = { Text("node-1") },
                    singleLine = true,
                    isError = !hostValid,
                    supportingText = {
                        Text(
                            if (!hostValid) {
                                "Gunakan huruf kecil, angka, atau '-' saja (contoh: node-1, mcp)."
                            } else {
                                "Link terbentuk: https://${funnelConfig.normalizedHostname}.<tailnet>.ts.net/mcp"
                            }
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("funnel_hostname_input")
                )

                // Panel Daemon Tailscale Tertanam (di dalam APK, gaya 9Router)
                val emb = embeddedTailscaleState
                val embBusy = emb.phase == com.example.mcp.EmbeddedTailscalePhase.STARTING ||
                    emb.phase == com.example.mcp.EmbeddedTailscalePhase.CONNECTING
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
                    border = BorderStroke(
                        1.dp,
                        if (emb.funnelActive) VerifiedGreen else MaterialTheme.colorScheme.outline
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Daemon Tailscale di APK · ${emb.phase.label}",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (emb.funnelActive) VerifiedGreen else MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = emb.statusMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        OutlinedTextField(
                            value = authKeyInput,
                            onValueChange = onAuthKeyInputChange,
                            label = {
                                Text(
                                    if (emb.hasSavedState) {
                                        "Tailscale Auth Key (opsional, state login sudah tersimpan)"
                                    } else {
                                        "Tailscale Auth Key (tskey-auth-... · sekali saja)"
                                    }
                                )
                            },
                            placeholder = { Text("tskey-auth-...") },
                            singleLine = true,
                            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("tailscale_authkey_input")
                        )

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (emb.funnelActive || embBusy) {
                                OutlinedButton(
                                    onClick = onStopEmbeddedFunnel,
                                    modifier = Modifier.testTag("stop_embedded_funnel_button")
                                ) {
                                    Text(if (embBusy) "Batalkan" else "Matikan Node")
                                }
                            } else {
                                Button(
                                    onClick = onStartEmbeddedFunnel,
                                    enabled = emb.hasDaemonBinary,
                                    modifier = Modifier.testTag("start_embedded_funnel_button")
                                ) {
                                    Text("Nyalakan Node & Funnel di HP")
                                }
                            }
                            if (emb.hasSavedState) {
                                OutlinedButton(
                                    onClick = onResetEmbeddedState,
                                    modifier = Modifier.testTag("reset_embedded_state_button")
                                ) {
                                    Text("Reset State")
                                }
                            }
                        }

                        if (!emb.lastLogSnippet.isNullOrBlank()) {
                            Text(
                                text = emb.lastLogSnippet,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                val urlValid = funnelConfig.publicBaseUrl.isBlank() || funnelConfig.normalizedOrigin != null
                OutlinedTextField(
                    value = funnelConfig.publicBaseUrl,
                    onValueChange = onFunnelUrlChange,
                    label = { Text("URL Tailscale Funnel (HTTPS)") },
                    placeholder = { Text("https://${funnelConfig.normalizedHostname}.tailxxxx.ts.net") },
                    singleLine = true,
                    isError = !urlValid,
                    supportingText = {
                        Text(
                            if (!urlValid) {
                                "Gunakan HTTPS murni dengan domain *.ts.net (tanpa query/path tambahan)."
                            } else {
                                "Endpoint: ${funnelConfig.publicEndpointUrl ?: "menunggu URL Funnel"}"
                            }
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("funnel_url_input")
                )

                val maskedToken = if (funnelConfig.authToken.isBlank()) {
                    "(belum ada)"
                } else if (showToken) {
                    funnelConfig.authToken
                } else {
                    "•".repeat(12) + funnelConfig.authToken.takeLast(6)
                }
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Bearer Token (wajib): $maskedToken",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            OutlinedButton(
                                onClick = { showToken = !showToken },
                                modifier = Modifier.testTag("toggle_mcp_token_visibility_button")
                            ) {
                                Text(if (showToken) "Sembunyi" else "Lihat")
                            }
                            OutlinedButton(
                                onClick = { copyText("MCP Bearer Token", funnelConfig.authToken) },
                                enabled = funnelConfig.isTokenStrong,
                                modifier = Modifier.testTag("copy_mcp_token_button")
                            ) {
                                Text("Salin Token")
                            }
                            OutlinedButton(
                                onClick = onRotateMcpToken,
                                modifier = Modifier.testTag("rotate_mcp_token_button")
                            ) {
                                Text("Acak Baru")
                            }
                        }
                    }
                }

                when (funnelVerifyState) {
                    is com.example.mcp.McpFunnelVerifyState.Verified -> {
                        Surface(
                            color = VerifiedGreen.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, VerifiedGreen.copy(alpha = 0.6f)),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "Live OK · ${funnelVerifyState.toolNames.size} tool MCP siap",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = VerifiedGreen
                                )
                                Text(
                                    text = funnelVerifyState.toolNames.joinToString(", "),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                    is com.example.mcp.McpFunnelVerifyState.Failed -> {
                        Text(
                            text = "Cek gagal: ${funnelVerifyState.reason}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    else -> Unit
                }

                val funnelCmd = funnelConfig.buildFunnelCommands(mcpState.port)
                val directCmd = funnelConfig.buildDirectAuthKeyCommand(mcpState.port)
                Text(
                    text = "Node otomatis dengan Auth Key (key tetap di env, tidak disimpan di APK/git):\n$funnelCmd\n\nAtau perintah langsung:\n$directCmd",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { copyText("Perintah Tailscale Auth Key", funnelCmd) },
                        modifier = Modifier.testTag("copy_funnel_cmd_button")
                    ) {
                        Text("Salin Skrip")
                    }
                    OutlinedButton(
                        onClick = { copyText("Perintah Direct Auth Key", directCmd) },
                        modifier = Modifier.testTag("copy_funnel_direct_cmd_button")
                    ) {
                        Text("Salin Direct")
                    }
                    OutlinedButton(
                        onClick = { copyText("Matikan Tailscale Funnel", funnelConfig.buildDisableCommand()) },
                        modifier = Modifier.testTag("copy_funnel_off_cmd_button")
                    ) {
                        Text("Cmd Matikan")
                    }
                    FilledTonalButton(
                        onClick = {
                            funnelConfig.buildClientConfigJson()?.let { copyText("MCP Config JSON", it) }
                        },
                        enabled = funnelConfig.isReadyForExternal,
                        modifier = Modifier.testTag("copy_mcp_json_config_button")
                    ) {
                        Text("Salin Config JSON")
                    }
                }

                Text(
                    text = "Checklist Admin Tailscale: (1) Settings → Keys → Generate auth key (Reusable + Pre-approved). (2) ACL nodeAttrs cap 'funnel' + HTTPS Certificates aktif. (3) Machines → ${funnelConfig.normalizedHostname} → matikan Key expiry. (4) Restart berikutnya otomatis konek tanpa auth key lagi.",
                    style = MaterialTheme.typography.bodySmall,
                    color = HonestAmber
                )
            }

            if (!mcpState.lastError.isNullOrBlank()) {
                Text(
                    text = "Error MCP: ${mcpState.lastError}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

