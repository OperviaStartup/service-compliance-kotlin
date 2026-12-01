package com.opervia.example.serviceCompliance.features.operations.presentation.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.UUID
import com.opervia.example.serviceCompliance.features.operations.domain.model.ExceptionReason
import com.opervia.example.serviceCompliance.features.operations.domain.model.ExecutionState
import com.opervia.example.serviceCompliance.features.operations.domain.model.EvidenceType
import com.opervia.example.serviceCompliance.features.operations.presentation.components.*
import com.opervia.example.serviceCompliance.features.operations.presentation.theme.FieldMuted
import com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel.FieldState

@Composable
internal fun ExceptionReportScreen(
    state: FieldState,
    onReport: (ExceptionReason, String, Long?, List<Long>, List<UUID>) -> Unit,
    onDone: () -> Unit
) {
    val flow = state.flow
    val local = state.localProgress
    if (!state.hasExecution || state.detail == null) {
        Page { InfoNote("Actualiza para recuperar la actividad antes de reportar un impedimento.") }
        return
    }
    val executionKey = state.detail.obligation.id
    val steps = local?.steps ?: flow?.steps.orEmpty()
    val usingLocal = state.showingCachedDetail || local != null
    var reasonName by rememberSaveable(executionKey) { mutableStateOf(ExceptionReason.AREA_CLOSED.name) }
    var description by rememberSaveable(executionKey) { mutableStateOf("") }
    var stepId by rememberSaveable(executionKey) { mutableLongStateOf(-1L) }
    var selectedEvidence by rememberSaveable(executionKey) { mutableStateOf(emptyList<Long>()) }
    var selectedLocalEvidence by rememberSaveable(executionKey) { mutableStateOf(emptyList<String>()) }
    var showSteps by remember { mutableStateOf(false) }
    val pending = state.pendingException
    val recorded = state.reportedException
    val localRecorded = state.localReportedException
    LaunchedEffect(pending?.operationId) {
        pending?.let {
            reasonName = it.reason.name
            description = it.description
            stepId = it.stepId ?: -1L
            selectedEvidence = it.evidenceIds
        }
    }
    val reason = pending?.reason ?: ExceptionReason.valueOf(reasonName)
    val text = pending?.description ?: description
    val selectedStep = pending?.let { it.stepId ?: -1L } ?: stepId
    val acceptedSelection = selectedLocalEvidence.mapNotNull { state.confirmedLocalEvidence[UUID.fromString(it)] }
    val pendingReferences = selectedLocalEvidence.filter { reference -> local?.evidence.orEmpty().any { it.operation.clientOperationId.toString() == reference } }
    val evidenceIds = pending?.evidenceIds ?: (selectedEvidence + acceptedSelection).distinct()
    val selectionAvailable = selectedLocalEvidence.all { it in pendingReferences || UUID.fromString(it) in state.confirmedLocalEvidence }
    val editable = state.canEditSteps && recorded == null && localRecorded == null
    val canSend = !state.busy && !state.sessionExpired && recorded == null && localRecorded == null &&
        ((pending != null && !usingLocal) || (editable && selectionAvailable && text.isNotBlank() && text.length <= 2000))
    Page(footer = {
        if (recorded == null && localRecorded == null) {
            PrimaryAction(if (pending != null) "Reintentar reporte" else if (usingLocal) "Guardar impedimento en dispositivo" else "Enviar para revisión", {
                onReport(reason, text, selectedStep.takeIf { it > 0 }, evidenceIds, pendingReferences.map(UUID::fromString))
            }, enabled = canSend)
        }
        TextButton(onClick = onDone, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
            Text("Volver a la actividad")
        }
    }) {
        Text(if (localRecorded != null) "Impedimento guardado" else if (recorded != null) "Impedimento registrado" else "Reportar impedimento",
            style = MaterialTheme.typography.headlineMedium)
        ObligationSummary(state.detail.obligation, flow?.startsAt ?: state.detail.startsAt)
        if (recorded != null || localRecorded != null) {
            val operation = localRecorded?.operation
            Section(if (localRecorded != null) "Registro pendiente de sincronización" else "Registro confirmado", icon = FieldSymbol.Check) {
                StatusPill(if (localRecorded != null) "Guardado en dispositivo" else "Impedimento registrado", warning = true)
                Text(reasonLabel((recorded?.reason ?: requireNotNull(operation?.reason)).name), fontWeight = FontWeight.SemiBold)
                Text(recorded?.description ?: requireNotNull(operation?.description))
                (recorded?.stepId ?: operation?.stepId)?.let { id ->
                    steps.firstOrNull { it.id == id }?.let { Text("Paso: ${it.title}") }
                }
                Text(if (localRecorded != null) "Guardado ${dateLabel(localRecorded.queuedAt)}" else "Registrado ${dateLabel(requireNotNull(recorded).reportedAt)}", color = FieldMuted)
                Text("Evidencias vinculadas: ${recorded?.evidenceIds?.size ?: ((operation?.evidenceIds?.size ?: 0) + (operation?.evidenceRefs?.size ?: 0))}", color = FieldMuted)
            }
            InfoNote(if (localRecorded != null) "El impedimento está guardado en este dispositivo, pendiente de sincronización. La actividad sigue incompleta y puedes continuar antes de la hora límite."
                else if (flow?.state == ExecutionState.IN_PROGRESS)
                "La actividad sigue en curso e incompleta. Se conservan el avance y los requisitos pendientes; este reporte no envía la ejecución."
                else "El reporte está guardado por separado. No modifica el resultado ni la revisión de la ejecución.")
        } else {
            if (pending != null) {
                InfoNote("Este reporte aún no está confirmado. Actualiza el avance o reintenta los mismos datos para evitar duplicados.", warning = true)
            } else if (!editable) {
                InfoNote("Solo puedes registrar un impedimento mientras la actividad esté en curso y dentro del plazo.", warning = true)
            }
            Text("Selecciona el motivo principal", style = MaterialTheme.typography.titleMedium)
            ExceptionReason.entries.forEach { value ->
                val selected = reason == value
                Surface(color = if (selected) Color(0xFFEAF4FF) else Color.White, shape = RoundedCornerShape(12.dp)) {
                    Row(Modifier.fillMaxWidth().selectable(selected, enabled = editable, role = Role.RadioButton,
                        onClick = { reasonName = value.name }).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        FieldIcon(if (value == ExceptionReason.SAFETY_RISK) FieldSymbol.Warning else FieldSymbol.Document)
                        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                            Text(reasonLabel(value.name), fontWeight = FontWeight.SemiBold)
                            Text(when (value) {
                                ExceptionReason.AREA_CLOSED -> "Sin acceso físico o llave requerida."
                                ExceptionReason.MISSING_SUPPLIES -> "Faltan materiales para continuar."
                                ExceptionReason.SAFETY_RISK -> "Una condición impide trabajar de forma segura."
                                ExceptionReason.OTHER -> "Describe otra situación que afecta la actividad."
                            }, style = MaterialTheme.typography.bodySmall, color = FieldMuted)
                        }
                        RadioButton(selected, onClick = null, enabled = editable)
                    }
                }
            }
            OutlinedTextField(value = text, onValueChange = { if (it.length <= 2000) description = it },
                enabled = editable, label = { Text("Detalle del impedimento") }, minLines = 3,
                supportingText = { Text("${text.length}/2000 · Obligatorio") }, modifier = Modifier.fillMaxWidth())
            Section("Paso afectado", icon = FieldSymbol.Steps) {
                Box {
                    OutlinedButton(onClick = { showSteps = true }, enabled = editable, modifier = Modifier.fillMaxWidth()) {
                        Text(steps.firstOrNull { it.id == selectedStep }?.title ?: "Toda la actividad")
                    }
                    DropdownMenu(expanded = showSteps, onDismissRequest = { showSteps = false }) {
                        DropdownMenuItem(text = { Text("Toda la actividad") }, onClick = { stepId = -1; showSteps = false })
                        steps.forEach { step ->
                            DropdownMenuItem(text = { Text(step.title) }, onClick = { stepId = step.id; showSteps = false })
                        }
                    }
                }
            }
            val attachments = flow?.photoRequirements.orEmpty().mapNotNull { photo ->
                photo.evidenceId?.let { it to photo.title }
            } + flow?.evidenceRequirements.orEmpty().flatMap { requirement ->
                requirement.evidence.mapIndexed { index, evidence ->
                    evidence.id to "${when (requirement.type) {
                        EvidenceType.PHOTO -> "Fotografía"
                        EvidenceType.QR_CODE -> "Código QR"
                        EvidenceType.LOCATION -> "Ubicación"
                        EvidenceType.SIGNATURE -> "Firma"
                    }} · requisito ${requirement.position} · ${index + 1}"
                }
            }
            Section("Evidencias del reporte", icon = FieldSymbol.Photo, trailing = "Opcional") {
                Text(if (usingLocal) "Puedes vincular evidencias registradas o guardadas en este dispositivo para esta actividad." else "Puedes vincular evidencias que ya estén registradas en esta ejecución.",
                    style = MaterialTheme.typography.bodySmall, color = FieldMuted)
                attachments.distinctBy { it.first }.forEach { (id, title) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = id in evidenceIds, enabled = editable, onCheckedChange = { checked ->
                            selectedEvidence = if (checked) selectedEvidence + id else selectedEvidence - id
                            if (!checked) selectedLocalEvidence = selectedLocalEvidence.filter { state.confirmedLocalEvidence[UUID.fromString(it)] != id }
                        })
                        Text(title, modifier = Modifier.weight(1f))
                    }
                }
                local?.evidence.orEmpty().forEachIndexed { index, capture ->
                    val reference = capture.operation.clientOperationId.toString()
                    val title = state.detail.photoRequirements.firstOrNull { it.id == capture.operation.photoRequirementId }?.title
                        ?: "Evidencia local ${index + 1}"
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = reference in selectedLocalEvidence, enabled = editable, onCheckedChange = { checked ->
                            selectedLocalEvidence = if (checked) selectedLocalEvidence + reference else selectedLocalEvidence - reference
                        })
                        Text("$title · Pendiente de sincronización", modifier = Modifier.weight(1f))
                    }
                }
                if (attachments.isEmpty() && local?.evidence.isNullOrEmpty()) Text("Todavía no hay evidencias registradas.", color = FieldMuted)
            }
            InfoNote("Registrar el impedimento conserva la actividad incompleta. Los pasos y las fotos exigidas siguen siendo obligatorios para enviarla.")
        }
    }
}
