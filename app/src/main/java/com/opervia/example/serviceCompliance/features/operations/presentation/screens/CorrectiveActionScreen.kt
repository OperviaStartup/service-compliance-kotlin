package com.opervia.example.serviceCompliance.features.operations.presentation.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveAction
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveActionState
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveActionStatus
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveAttentionPhoto
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveAttentionSubmission
import com.opervia.example.serviceCompliance.features.operations.presentation.components.FieldCard
import com.opervia.example.serviceCompliance.features.operations.presentation.components.IconTile
import com.opervia.example.serviceCompliance.features.operations.presentation.components.InfoNote
import com.opervia.example.serviceCompliance.features.operations.presentation.components.Page
import com.opervia.example.serviceCompliance.features.operations.presentation.components.PrimaryAction
import com.opervia.example.serviceCompliance.features.operations.presentation.components.Section
import com.opervia.example.serviceCompliance.features.operations.presentation.components.StatusPill
import com.opervia.example.serviceCompliance.features.operations.presentation.components.FieldSymbol
import com.opervia.example.serviceCompliance.features.operations.presentation.theme.FieldBlue
import com.opervia.example.serviceCompliance.features.operations.presentation.theme.FieldMuted
import com.opervia.example.serviceCompliance.features.operations.presentation.theme.FieldTheme
import com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel.CorrectiveActionUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun CorrectiveActionScreen(
    state: CorrectiveActionUiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onDetailsChange: (String) -> Unit,
    onPreviewPhoto: (CorrectiveAttentionPhoto) -> Unit,
    onCapture: () -> Unit,
    onRemovePhoto: (CorrectiveAttentionPhoto) -> Unit,
    onSubmit: () -> Unit,
    onRetryPending: () -> Unit,
    onDiscardPendingAsDraft: () -> Unit,
    onDismissInfo: () -> Unit,
    onPreviewEvidence: (Int, Long) -> Unit,
    onDismissEvidencePreview: () -> Unit,
    onSessionExpired: () -> Unit
) {
    FieldTheme {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Scaffold(
                modifier = Modifier.widthIn(max = 600.dp).fillMaxSize(),
                containerColor = Color.Transparent,
                topBar = {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Volver a la bandeja")
                        }
                        Column(Modifier.weight(1f)) {
                            Text("Acción correctiva", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            Text(
                                state.action?.let { "#${it.id} · v${it.version}" } ?: "Detalle y atención",
                                style = MaterialTheme.typography.bodySmall,
                                color = FieldMuted
                            )
                        }
                        IconButton(onClick = onRefresh, enabled = !state.loading && !state.submitting) {
                            Icon(Icons.Filled.Refresh, contentDescription = "Actualizar acción", tint = FieldBlue)
                        }
                    }
                }
            ) { padding ->
                Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 18.dp)) {
                    Page(footer = {
                        if (state.pending != null) {
                            PrimaryAction(
                                text = "Reintentar envío",
                                onClick = onRetryPending,
                                enabled = !state.submitting && !state.loading && !state.pendingFilesMissing &&
                                    !state.sessionExpired && !state.accessDenied
                            )
                        } else if (state.action?.canSubmitAttention == true) {
                            PrimaryAction(
                                text = "Enviar atención",
                                onClick = onSubmit,
                                enabled = state.canSubmit
                            )
                        }
                        TextButton(
                            onClick = onBack,
                            enabled = !state.submitting,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Volver a la bandeja") }
                    }) {
                        if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                        state.info?.let { message ->
                            InfoNote(message)
                            TextButton(onClick = onDismissInfo) { Text("Entendido") }
                        }
                        state.error?.let { message ->
                            InfoNote(message, warning = true)
                            if (!state.sessionExpired && !state.accessDenied) {
                                TextButton(onClick = onRefresh) { Text("Reintentar consulta") }
                            }
                        }
                        if (state.sessionExpired) {
                            Button(onClick = onSessionExpired, modifier = Modifier.fillMaxWidth()) {
                                Text("Iniciar sesión nuevamente")
                            }
                        }
                        val action = state.action
                        if (action != null) {
                            ActionSummary(action)
                        } else if (!state.loading && state.error == null) {
                            InfoNote("La acción correctiva no está disponible.", warning = true)
                        }
                        state.pending?.let { pending ->
                            FieldCard {
                                Text("Envío sin confirmar", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Text(
                                    "Guardamos este intento con su clave para reintentarlo sin duplicarlo. " +
                                        "Si la acción cambió, puedes conservar el detalle y las fotografías como borrador.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = FieldMuted
                                )
                                Text(
                                    "Versión enviada: ${pending.expectedVersion} · ${pending.photos.size} fotografía(s)",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                if (state.pendingFilesMissing) {
                                    InfoNote(
                                        "Faltan archivos locales de este intento. Vuelve a capturar las fotografías antes de reintentar.",
                                        warning = true
                                    )
                                }
                                if (state.submitting) LinearProgressIndicator(Modifier.fillMaxWidth())
                                OutlinedButton(
                                    onClick = onDiscardPendingAsDraft,
                                    enabled = !state.submitting,
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("Conservar como borrador editable") }
                            }
                        }
                        state.submitError?.let { InfoNote(it, warning = true) }
                        if (state.pending == null && action?.canSubmitAttention == true) {
                            AttentionForm(state, onDetailsChange, onCapture, onRemovePhoto, onPreviewPhoto)
                        } else if (action != null && !action.canSubmitAttention) {
                            InfoNote(
                                if (action.state == CorrectiveActionState.ATTENTION_SUBMITTED)
                                    "Tu atención fue enviada y está pendiente de revisión."
                                else "Esta acción ya está cerrada. Su historial se conserva debajo.",
                                warning = action.state == CorrectiveActionState.CLOSED
                            )
                        }
                        if (state.submissions.isNotEmpty()) {
                            Section("Atenciones anteriores", FieldSymbol.Document,
                                trailing = state.submissions.size.toString()) {
                                state.submissions.sortedByDescending { it.submissionNumber }.forEachIndexed { index, submission ->
                                    if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                    SubmissionRow(submission, onPreviewEvidence)
                                }
                            }
                        }
                        action?.events?.takeIf { it.isNotEmpty() }?.let { events ->
                            Section("Historial de la acción", FieldSymbol.Steps) {
                                events.sortedByDescending { it.actionVersion }.forEachIndexed { index, event ->
                                    if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            StatusPill(correctiveStateLabel(event.toState), positive = event.toState == CorrectiveActionState.CLOSED)
                                            Text("v${event.actionVersion}", style = MaterialTheme.typography.labelSmall, color = FieldMuted)
                                        }
                                        Text(
                                            listOfNotNull(
                                                event.fromState?.let { correctiveStateLabel(it) },
                                                correctiveStateLabel(event.toState)
                                            ).joinToString(" → "),
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                        event.reason?.takeIf { it.isNotBlank() }?.let {
                                            Text("Motivo: $it", style = MaterialTheme.typography.bodySmall, color = FieldMuted)
                                        }
                                        Text(dateLabel(event.occurredAt), style = MaterialTheme.typography.labelSmall, color = FieldMuted)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    state.evidencePreview?.let { bytes ->
        EvidencePreviewDialog(
            label = state.evidencePreviewLabel ?: "Evidencia",
            bytes = bytes,
            loading = state.evidencePreviewLoading,
            onDismiss = onDismissEvidencePreview
        )
    }
}

@Composable
private fun ActionSummary(action: CorrectiveAction) {
    FieldCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusPill(
                correctiveStatusLabel(action.status),
                positive = action.status == CorrectiveActionStatus.CLOSED,
                warning = action.status == CorrectiveActionStatus.OVERDUE ||
                    action.state == CorrectiveActionState.RETURNED
            )
            Spacer(Modifier.weight(1f))
            Text("v${action.version}", style = MaterialTheme.typography.labelSmall, color = FieldMuted)
        }
        Text(action.description, style = MaterialTheme.typography.bodyLarge)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IconTile(FieldSymbol.Clock)
            Column {
                Text("Fecha límite", style = MaterialTheme.typography.labelSmall, color = FieldMuted)
                Text(targetDateLabel(action.targetDate), style = MaterialTheme.typography.bodyMedium)
            }
        }
        Text("Actualizada: ${dateLabel(action.updatedAt ?: action.createdAt)}",
            style = MaterialTheme.typography.labelSmall, color = FieldMuted)
    }
}

@Composable
private fun AttentionForm(
    state: CorrectiveActionUiState,
    onDetailsChange: (String) -> Unit,
    onCapture: () -> Unit,
    onRemovePhoto: (CorrectiveAttentionPhoto) -> Unit,
    onPreviewPhoto: (CorrectiveAttentionPhoto) -> Unit
) {
    FieldCard {
        Text("Tu atención", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(
            "Describe el trabajo realizado y adjunta entre 1 y 5 fotografías del resultado.",
            style = MaterialTheme.typography.bodySmall,
            color = FieldMuted
        )
        OutlinedTextField(
            value = state.details,
            onValueChange = onDetailsChange,
            modifier = Modifier.fillMaxWidth(),
            enabled = state.canEdit,
            label = { Text("Detalle de la atención") },
            minLines = 4,
            supportingText = { Text("${state.details.length}/2000") }
        )
        if (state.photos.isEmpty()) {
            InfoNote("Aún no has adjuntado fotografías.")
        } else {
            state.photos.forEachIndexed { index, photo ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Foto ${index + 1}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    Text(formatFileSize(photo.fileSize), style = MaterialTheme.typography.labelSmall, color = FieldMuted)
                    TextButton(onClick = { onPreviewPhoto(photo) }, enabled = state.canEdit) { Text("Ver") }
                    TextButton(onClick = { onRemovePhoto(photo) }, enabled = state.canEdit) { Text("Quitar") }
                }
            }
        }
        val preview = state.preview
        if (preview != null) {
            val selected = state.photos.indexOfFirst { it.fileName == state.previewName }
            PhotoPreview(preview, if (selected >= 0) "Foto ${selected + 1}" else null)
        }
        if (state.captureFileName != null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Preparando la cámara…", style = MaterialTheme.typography.bodySmall, color = FieldMuted)
        }
        OutlinedButton(
            onClick = onCapture,
            enabled = state.canEdit && state.photos.size < 5 && state.captureFileName == null,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (state.photos.isEmpty()) "Tomar primera fotografía" else "Añadir otra fotografía")
        }
        Text(
            "El borrador se guarda en este dispositivo y se conserva si sales de la pantalla.",
            style = MaterialTheme.typography.labelSmall,
            color = FieldMuted
        )
    }
}

@Composable
private fun SubmissionRow(
    submission: CorrectiveAttentionSubmission,
    onPreviewEvidence: (Int, Long) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Atención ${submission.submissionNumber}", fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            Text(dateLabel(submission.submittedAt), style = MaterialTheme.typography.labelSmall, color = FieldMuted)
        }
        Text(submission.details, style = MaterialTheme.typography.bodySmall)
        if (submission.evidence.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                submission.evidence.sortedBy { it.order }.forEach { evidence ->
                    TextButton(onClick = { onPreviewEvidence(submission.submissionNumber, evidence.id) }) {
                        Text("Foto ${evidence.order}")
                    }
                }
            }
        }
        Text("Versión atendida: ${submission.actionVersion}", style = MaterialTheme.typography.labelSmall, color = FieldMuted)
    }
}

@Composable
private fun PhotoPreview(bytes: ByteArray, name: String?) {
    val preview by produceState<android.graphics.Bitmap?>(initialValue = null, key1 = bytes) {
        value = withContext(Dispatchers.IO) { decodePhotoPreview(bytes) }
    }
    FieldCard {
        Text(name ?: "Vista previa", style = MaterialTheme.typography.labelSmall, color = FieldMuted)
        preview?.let {
            Image(
                it.asImageBitmap(),
                contentDescription = "Vista previa de la fotografía",
                modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 320.dp),
                contentScale = ContentScale.Fit
            )
        } ?: Text("Preparando vista previa…", color = FieldMuted)
    }
}

@Composable
private fun EvidencePreviewDialog(label: String, bytes: ByteArray, loading: Boolean, onDismiss: () -> Unit) {
    val preview by produceState<android.graphics.Bitmap?>(initialValue = null, key1 = bytes) {
        value = withContext(Dispatchers.IO) { decodePhotoPreview(bytes) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(label) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                preview?.let {
                    Image(
                        it.asImageBitmap(),
                        contentDescription = "Evidencia de la atención",
                        modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 360.dp),
                        contentScale = ContentScale.Fit
                    )
                } ?: Text("Preparando vista previa…", color = FieldMuted)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cerrar") } }
    )
}

private fun formatFileSize(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024 -> "${bytes / 1024} KB"
    else -> "$bytes B"
}
