package com.opervia.example.serviceCompliance.features.operations.presentation.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import java.util.UUID
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.opervia.example.serviceCompliance.features.operations.domain.model.EvidenceType
import com.opervia.example.serviceCompliance.features.operations.domain.model.ExecutionState
import com.opervia.example.serviceCompliance.features.operations.domain.model.PhotoKind
import com.opervia.example.serviceCompliance.features.operations.domain.model.ExecutionPhotoRequirement
import com.opervia.example.serviceCompliance.features.operations.presentation.components.InfoNote
import com.opervia.example.serviceCompliance.features.operations.presentation.components.Page
import com.opervia.example.serviceCompliance.features.operations.presentation.components.PrimaryAction
import com.opervia.example.serviceCompliance.features.operations.presentation.components.Section
import com.opervia.example.serviceCompliance.features.operations.presentation.components.FieldSymbol
import com.opervia.example.serviceCompliance.features.operations.presentation.theme.FieldMuted
import com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel.FieldState

@Composable
internal fun ExecutionProgressScreen(
    state: FieldState,
    onStepChanged: (Long, Boolean) -> Unit,
    onSubmit: (String?) -> Unit,
    onPhoto: (PhotoKind, Long, Long?, UUID?) -> Unit,
    onReport: () -> Unit,
    onStructuredEvidence: (Long) -> Unit,
    onSignature: (Long, Long?, UUID?) -> Unit,
    onExit: () -> Unit
) {
    val flow = state.flow
    val local = state.localProgress
    if (flow == null && local == null) {
        Page {
            InfoNote("Actualiza el avance o vuelve al detalle para iniciar la actividad.")
        }
        return
    }
    val submitted = flow?.state == ExecutionState.SUBMITTED
    val steps = local?.steps ?: flow?.steps.orEmpty()
    val photos = flow?.photoRequirements ?: state.detail?.photoRequirements.orEmpty().map {
        ExecutionPhotoRequirement(
            it.id, it.title, it.description, it.position, null, null)
    }
    val requirements = flow?.evidenceRequirements ?: state.detail?.evidenceRequirements.orEmpty()
    val pendingEvidence = local?.evidence.orEmpty()
    val reports = flow?.exceptions.orEmpty()
    val localReports = local?.exceptions.orEmpty()
    val executionKey = state.obligation?.id
    val pending = state.pendingSubmission
    val localSubmission = local?.submission
    val usingLocal = state.showingCachedDetail || local != null
    var notes by rememberSaveable(executionKey) { mutableStateOf(flow?.notes.orEmpty()) }
    var confirm by rememberSaveable(executionKey) { mutableStateOf(false) }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Enviar ejecución") },
            text = { Text(if (usingLocal) "Se guardará el envío en este dispositivo, pendiente de sincronización. Después no podrás modificar los pasos, evidencias o notas."
                else "Se enviarán los pasos y evidencias registrados para revisión de supervisión.") },
            confirmButton = { TextButton(onClick = { confirm = false; onSubmit(notes) }) { Text("Enviar") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Seguir revisando") } }
        )
    }
    Page(footer = {
        if (!submitted) {
            PrimaryAction(
                text = if (localSubmission != null) "Envío pendiente de sincronización" else if (pending != null) "Reintentar envío" else "Enviar ejecución",
                onClick = { if (pending != null) onSubmit(pending.notes) else confirm = true },
                enabled = localSubmission == null && (state.canSubmitOffline || (local == null && !state.showingCachedDetail && !state.busy && !state.sessionExpired && state.pendingException == null &&
                    (pending != null || (state.flowConfirmed && flow?.canSubmit == true))))
            )
        }
        if (state.pendingException != null || (!submitted && (flow?.canEdit == true || local != null))) {
            TextButton(onClick = onReport,
                enabled = !state.busy && !state.sessionExpired && state.pendingSubmission == null &&
                    ((state.pendingException != null && local == null && !state.showingCachedDetail) || state.canEditSteps), modifier = Modifier.fillMaxWidth()) {
                Text(if (state.pendingException != null) "Revisar impedimento pendiente" else "Reportar impedimento")
            }
        }
        TextButton(onClick = onExit, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
            Text("Volver a mis tareas")
        }
    }) {
        Text(if (localSubmission != null) "Envío pendiente de sincronización" else if (submitted) "Resultado enviado" else "Actividad en ejecución",
            style = MaterialTheme.typography.headlineMedium)
        state.obligation?.let { ObligationSummary(it, flow?.startsAt ?: state.detail?.startsAt) }
        if (state.showingCachedDetail && (photos.isNotEmpty() || requirements.isNotEmpty())) {
            InfoNote("Las capturas guardadas en este dispositivo quedan pendientes de sincronización; las imágenes del servidor requieren conexión para consultarse.")
        }
        if (localSubmission != null) {
            InfoNote("El envío final está guardado en este dispositivo y pendiente de sincronización. El servidor todavía no lo ha aceptado. Los pasos, evidencias y notas ya no pueden modificarse.")
        } else if (submitted) {
            InfoNote("Enviado a supervisión · Pendiente de revisión.")
            flow?.submittedAt?.let { Text("Enviada ${dateLabel(it)}", color = FieldMuted) }
            flow?.notes?.let { Text("Notas: $it") }
        } else if (pending != null) {
            InfoNote("El envío aún no está confirmado. Puedes actualizar el avance o reintentar el mismo envío.", warning = true)
        } else if (local != null) {
            InfoNote(local.blockedReason ?: "Los pasos se guardan en este dispositivo y están pendientes de sincronización.", warning = local.blockedReason != null)
        } else if (flow?.canEdit != true) {
            InfoNote(if (flow?.obligationStatus == "OVERDUE") "La actividad está vencida. El avance guardado se conserva."
                else "Esta ejecución ya no admite modificaciones.", warning = true)
        } else if (!state.flowConfirmed) {
            InfoNote("Actualiza el avance para confirmar los últimos cambios antes de continuar.", warning = true)
        } else {
            InfoNote("Cada paso se guarda cuando el servidor confirma el cambio.")
        }
        if (state.pendingException != null) {
            InfoNote("Confirma el impedimento pendiente para continuar modificando o enviar la actividad.", warning = true)
        }
        if (reports.isNotEmpty() || localReports.isNotEmpty()) {
            Section("Impedimentos registrados", icon = FieldSymbol.Warning, trailing = (reports.size + localReports.size).toString()) {
                reports.forEach { report ->
                    Text(reasonLabel(report.reason.name), fontWeight = FontWeight.SemiBold)
                    Text(report.description)
                    report.stepId?.let { id -> steps.firstOrNull { it.id == id }?.let { Text("Paso: ${it.title}", color = FieldMuted) } }
                    Text("${dateLabel(report.reportedAt)} · ${report.evidenceIds.size} evidencias vinculadas",
                        style = MaterialTheme.typography.bodySmall, color = FieldMuted)
                }
                localReports.forEach { report ->
                    val operation = report.operation
                    Text(reasonLabel(requireNotNull(operation.reason).name), fontWeight = FontWeight.SemiBold)
                    Text(requireNotNull(operation.description))
                    operation.stepId?.let { id -> steps.firstOrNull { it.id == id }?.let { Text("Paso: ${it.title}", color = FieldMuted) } }
                    Text("Guardado ${dateLabel(report.queuedAt)} · ${operation.evidenceIds.size + operation.evidenceRefs.size} evidencias vinculadas · Pendiente de sincronización",
                        style = MaterialTheme.typography.bodySmall, color = FieldMuted)
                }
                InfoNote("Estos reportes se guardan por separado y no sustituyen los pasos ni las evidencias exigidas.")
            }
        }
        Section("Pasos de la actividad", trailing = "${steps.count { it.completed }}/${steps.size}") {
            steps.forEach { step ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Checkbox(checked = step.completed, enabled = state.canEditSteps,
                        onCheckedChange = { onStepChanged(step.id, it) })
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(step.title, fontWeight = FontWeight.SemiBold)
                        step.instructions?.takeIf(String::isNotBlank)?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = FieldMuted)
                        }
                    }
                }
            }
        }
        if (photos.isNotEmpty()) {
            Section("Fotografías requeridas", icon = FieldSymbol.Photo,
                trailing = "${photos.count { photo -> photo.evidenceId != null || pendingEvidence.any { it.operation.photoRequirementId == photo.id } }}/${photos.size}") {
                photos.forEach { photo ->
                    Text(photo.title, fontWeight = FontWeight.SemiBold)
                    photo.description?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = FieldMuted) }
                    val queuedPhoto = pendingEvidence.firstOrNull { it.operation.photoRequirementId == photo.id }
                    Text(if (queuedPhoto != null) "Guardada en dispositivo · Pendiente de sincronización" else if (photo.evidenceId != null) "Adjuntada" else "Pendiente", color = FieldMuted)
                    TextButton(onClick = { onPhoto(PhotoKind.PHOTO_REQUIREMENT, photo.id, photo.evidenceId.takeIf { queuedPhoto == null }, queuedPhoto?.operation?.clientOperationId) },
                        enabled = !state.busy && (queuedPhoto != null || photo.evidenceId != null || state.canEditSteps)) {
                        Text(if (photo.evidenceId != null || queuedPhoto != null) "Ver fotografía" else "Tomar fotografía")
                    }
                }
            }
        }
        if (requirements.isNotEmpty()) {
            Section("Evidencias de la actividad", icon = FieldSymbol.Photo) {
                requirements.forEach { requirement ->
                    val queued = pendingEvidence.filter { it.operation.evidenceRequirementId == requirement.id }
                    Text(when (requirement.type) {
                        EvidenceType.PHOTO -> "Fotografía"
                        EvidenceType.QR_CODE -> "Código QR"
                        EvidenceType.LOCATION -> "Ubicación"
                        EvidenceType.SIGNATURE -> "Firma"
                    }, fontWeight = FontWeight.SemiBold)
                    Text("${requirement.evidence.size} registradas · mínimo ${requirement.minimumCount}" +
                        (if (requirement.required) " · Obligatoria" else " · Opcional") + if (queued.isNotEmpty()) " · ${queued.size} pendientes" else "",
                        style = MaterialTheme.typography.bodySmall, color = FieldMuted)
                    if (requirement.type == EvidenceType.QR_CODE || requirement.type == EvidenceType.LOCATION) {
                        TextButton(onClick = { onStructuredEvidence(requirement.id) }, enabled = !state.busy) {
                            Text(if (requirement.type == EvidenceType.QR_CODE) "Abrir requisito QR" else "Abrir requisito de ubicación")
                        }
                    }
                    if (requirement.type == EvidenceType.SIGNATURE) {
                        requirement.evidence.forEachIndexed { index, evidence ->
                            TextButton(onClick = { onSignature(requirement.id, evidence.id, null) }, enabled = !state.busy) {
                                Text("Ver firma ${index + 1}")
                            }
                        }
                        queued.forEachIndexed { index, evidence ->
                            TextButton(onClick = { onSignature(requirement.id, null, evidence.operation.clientOperationId) }, enabled = !state.busy) {
                                Text("Ver firma local ${index + 1}")
                            }
                        }
                        TextButton(onClick = { onSignature(requirement.id, null, null) }, enabled = !state.busy) { Text("Abrir requisito de firma") }
                    }
                    if (requirement.type == EvidenceType.PHOTO) {
                        requirement.evidence.forEachIndexed { index, evidence ->
                            TextButton(onClick = { onPhoto(PhotoKind.EVIDENCE_REQUIREMENT, requirement.id, evidence.id, null) }, enabled = !state.busy) {
                                Text("Ver fotografía ${index + 1}")
                            }
                        }
                        queued.forEachIndexed { index, evidence ->
                            TextButton(onClick = { onPhoto(PhotoKind.EVIDENCE_REQUIREMENT, requirement.id, null, evidence.operation.clientOperationId) }, enabled = !state.busy) {
                                Text("Ver fotografía local ${index + 1}")
                            }
                        }
                        if (requirement.evidence.size + queued.size < requirement.maximumCount) {
                            TextButton(onClick = { onPhoto(PhotoKind.EVIDENCE_REQUIREMENT, requirement.id, null, null) }, enabled = state.canEditSteps) {
                                Text("Tomar fotografía")
                            }
                        }
                    }
                }
            }
        }
        if (!submitted) {
            OutlinedTextField(
                value = if (localSubmission != null) localSubmission.operation.notes.orEmpty() else pending?.notes ?: notes,
                onValueChange = { if (it.length <= 2000) notes = it },
                label = { Text("Notas de la ejecución") }, supportingText = { Text("${(if (localSubmission != null) localSubmission.operation.notes.orEmpty() else pending?.notes ?: notes).length}/2000") },
                enabled = state.canEditSteps,
                modifier = Modifier.fillMaxWidth(), minLines = 3, shape = RoundedCornerShape(12.dp)
            )
            if (localSubmission == null && (if (usingLocal) !state.offlineRequirementsComplete else flow?.requirementsComplete != true)) {
                InfoNote(if (usingLocal && flow == null && state.detail?.evidenceRequirements == null)
                    "Conéctate y actualiza el detalle para descargar todos los requisitos antes de guardar el envío final. El avance local se conserva."
                    else "Completa todos los pasos y adjunta las evidencias obligatorias para habilitar el envío.")
            }
        }
        state.localPersistenceWarning?.let { InfoNote(it, warning = true) }
    }
}
