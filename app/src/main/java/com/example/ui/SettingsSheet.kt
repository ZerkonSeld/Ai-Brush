package com.example.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.domain.ProviderConfig
import com.example.domain.VisionCheckResult
import com.example.ui.theme.HonestAmber
import com.example.ui.theme.HonestAmberSoft
import com.example.ui.theme.VerifiedGreen
import com.example.ui.theme.VerifiedGreenSoft

/**
 * Panel pengaturan ringkas: tepat 3 setting terlihat (Base URL, API Key, Model).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProviderSettingsSheet(
    provider: ProviderConfig,
    visionStatus: VisionCheckResult,
    onUpdateProvider: (baseUrl: String, apiKey: String, model: String) -> Unit,
    onApply9Router: () -> Unit,
    onTestConnection: () -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Provider AI (3 Pengaturan)",
                    style = MaterialTheme.typography.titleLarge
                )
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("settings_close_button")
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Tutup pengaturan")
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(
                    onClick = onApply9Router,
                    modifier = Modifier.testTag("preset_9router_chip"),
                    leadingIcon = {
                        Icon(
                            Icons.Default.Lan,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    label = { Text("9Router Lokal") }
                )
            }

            // Setting 1: Base URL
            OutlinedTextField(
                value = provider.baseUrl,
                onValueChange = { onUpdateProvider(it, provider.apiKey, provider.model) },
                label = { Text("Base URL") },
                placeholder = { Text(ProviderConfig.DEFAULT_9ROUTER_URL) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("provider_base_url_input")
            )

            // Setting 2: API Key (boleh kosong lokal)
            OutlinedTextField(
                value = provider.apiKey,
                onValueChange = { onUpdateProvider(provider.baseUrl, it, provider.model) },
                label = { Text("API Key (boleh kosong lokal)") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("provider_api_key_input")
            )

            // Setting 3: Model
            OutlinedTextField(
                value = provider.model,
                onValueChange = { onUpdateProvider(provider.baseUrl, provider.apiKey, it) },
                label = { Text("Model (harus vision)") },
                placeholder = { Text("contoh: gpt-4o-mini / qwen-vl") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("provider_model_input")
            )

            Text(
                text = "Cleartext HTTP hanya diizinkan untuk loopback (127.0.0.1/localhost) dan .local.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Button(
                onClick = onTestConnection,
                enabled = visionStatus !is VisionCheckResult.Checking,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .testTag("test_connection_button")
            ) {
                if (visionStatus is VisionCheckResult.Checking) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Menguji...")
                } else {
                    Text("Test Koneksi & Vision Asli")
                }
            }

            VisionStatusCard(visionStatus)
        }
    }
}

@Composable
fun VisionStatusCard(status: VisionCheckResult, modifier: Modifier = Modifier) {
    val (bg, fg, title, body, icon) = when (status) {
        VisionCheckResult.Unknown -> Quint(
            MaterialTheme.colorScheme.surfaceVariant,
            MaterialTheme.colorScheme.onSurfaceVariant,
            "Status Vision: Belum diuji",
            "Tekan Test Koneksi untuk panggilan chat & uji gambar asli.",
            Icons.Default.VisibilityOff
        )
        is VisionCheckResult.Checking -> Quint(
            MaterialTheme.colorScheme.surfaceVariant,
            MaterialTheme.colorScheme.onSurface,
            "Menguji Koneksi...",
            status.message,
            Icons.Default.Lan
        )
        is VisionCheckResult.VisionCapable -> Quint(
            VerifiedGreenSoft,
            VerifiedGreen,
            "Vision Aktif · ${status.model} (${status.latencyMs}ms)",
            status.replySummary,
            Icons.Default.CheckCircle
        )
        is VisionCheckResult.TextOnlyHonest -> Quint(
            HonestAmberSoft,
            HonestAmber,
            "Model Teks Saja — Tidak Bisa Melihat",
            status.reason,
            Icons.Default.VisibilityOff
        )
        is VisionCheckResult.Failed -> Quint(
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer,
            "Koneksi Gagal",
            status.reason,
            Icons.Default.ErrorOutline
        )
    }

    Surface(
        color = bg,
        shape = RoundedCornerShape(14.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top
        ) {
            Icon(icon, contentDescription = title, tint = fg, modifier = Modifier.size(20.dp))
            Column {
                Text(title, style = MaterialTheme.typography.labelLarge, color = fg)
                Text(body, style = MaterialTheme.typography.bodyMedium, color = fg.copy(alpha = 0.9f))
            }
        }
    }
}

private data class Quint<A, B, C, D, E>(
    val first: A,
    val second: B,
    val third: C,
    val fourth: D,
    val fifth: E
)
