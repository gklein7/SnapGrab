package com.github.gklein7.snapgrab

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage

/**
 * Popup aberto pelo menu Compartilhar. Aparece sobre o app de origem, pede formato e qualidade e
 * se fecha assim que o download entra na fila.
 */
class ShareActivity : ComponentActivity() {
    private val viewModel: SnapGrabViewModel by viewModels()

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        enqueueAndClose()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // O link só fica preenchido se a activity foi recriada, por exemplo ao girar a tela.
        if (viewModel.uiState.url.isBlank()) {
            val url = MediaUrl.extract(sharedText(intent))
            if (url == null) {
                Toast.makeText(this, "Não encontrei um link para baixar.", Toast.LENGTH_LONG).show()
                finish()
                return
            }
            viewModel.setSharedText(url)
            viewModel.lookup()
        }

        setContent {
            SnapGrabTheme {
                ShareSheet(
                    state = viewModel.uiState,
                    onMediaType = viewModel::setMediaType,
                    onQuality = viewModel::selectQuality,
                    onDownload = ::startDownload,
                    onDismiss = ::finish,
                )
            }
        }
    }

    private fun startDownload() {
        if (
            Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            enqueueAndClose()
        }
    }

    private fun enqueueAndClose() {
        // Se não entrou na fila, o popup continua aberto mostrando o erro.
        if (!viewModel.startDownload()) return
        Toast.makeText(this, "Baixando em Downloads/SnapGrab…", Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun sharedText(intent: Intent): String? =
        intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
            ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShareSheet(
    state: SnapGrabUiState,
    onMediaType: (String) -> Unit,
    onQuality: (String) -> Unit,
    onDownload: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        ShareSheetContent(state, onMediaType, onQuality, onDownload)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ShareSheetContent(
    state: SnapGrabUiState,
    onMediaType: (String) -> Unit,
    onQuality: (String) -> Unit,
    onDownload: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Só as opções rolam: o botão Baixar fica sempre visível, no mesmo lugar.
        Column(
            modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            ShareHeader(state)

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = state.mediaType == "video",
                    onClick = { onMediaType("video") },
                    label = { Text("Vídeo") },
                )
                FilterChip(
                    selected = state.mediaType == "audio",
                    onClick = { onMediaType("audio") },
                    label = { Text("Áudio MP3") },
                )
            }

            if (state.mediaType == "video") {
                Column {
                    Text("Qualidade", style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        state.qualityOptions.forEach { option ->
                            FilterChip(
                                selected = option.value == state.selectedQuality,
                                onClick = { onQuality(option.value) },
                                label = { Text(option.label) },
                            )
                        }
                    }
                }
            }
        }

        Button(
            onClick = onDownload,
            enabled = !state.isStartingDownload,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Baixar")
        }
    }
}

@Composable
private fun ShareHeader(state: SnapGrabUiState) {
    val preview = state.preview
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (state.isLookingUp) {
            CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
        } else if (preview?.thumbnail != null) {
            AsyncImage(
                model = preview.thumbnail,
                contentDescription = null,
                modifier = Modifier.size(64.dp).clip(RoundedCornerShape(12.dp)),
                contentScale = ContentScale.Crop,
            )
        }
        Column {
            Text(
                text = preview?.title ?: if (state.isLookingUp) "Buscando detalhes…" else "Baixar com SnapGrab",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = state.errorMessage ?: preview?.uploader?.takeIf(String::isNotBlank) ?: state.url,
                style = MaterialTheme.typography.bodySmall,
                color = if (state.errorMessage != null) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = if (state.errorMessage != null) 3 else 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
