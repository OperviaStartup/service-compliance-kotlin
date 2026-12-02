package com.opervia.example.serviceCompliance.features.operations.domain.model

import java.time.Instant
import java.util.UUID

/** Proyección de la cola; nunca sustituye la versión ni el resultado confirmado del servidor. */
data class LocalExecutionProgress(
    val startOperationId: UUID?,
    val steps: List<ExecutionStep>,
    val projectedVersion: Long,
    val pendingCount: Int,
    val blockedReason: String?,
    val evidence: List<QueuedOfflineOperation> = emptyList(),
    val exceptions: List<QueuedOfflineOperation> = emptyList(),
    val submission: QueuedOfflineOperation? = null
) {
    companion object {
        fun from(snapshot: CachedObligationDetail, queued: List<QueuedOfflineOperation>): LocalExecutionProgress? {
            if (queued.isEmpty()) return null
            require(queued.all { it.userId == snapshot.userId && it.obligationId == snapshot.detail.obligation.id })
            val operations = queued.sortedBy { it.sequence }.map { it.operation }
            require(operations.count { it.type == OfflineOperationType.START_EXECUTION } <= 1)
            require(operations.count { it.type == OfflineOperationType.SUBMIT_EXECUTION } <= 1)
            val start = operations.singleOrNull { it.type == OfflineOperationType.START_EXECUTION }
            val flow = snapshot.flow
            var steps = flow?.steps ?: snapshot.detail.steps.map { ExecutionStep(it.id, it.title, it.instructions, it.position, false) }
            var version = flow?.version ?: 0
            var blocked: String? = when {
                queued.any { it.sync?.outcome == OfflineSyncOutcome.REQUIRES_ATTENTION } ->
                    "Hay operaciones que requieren revisión. El trabajo local se conserva en el centro de sincronización."
                queued.any { it.sync != null } -> "La sincronización está pendiente de confirmación. El trabajo local se conserva."
                flow != null && start != null -> "El servidor ya muestra una ejecución. Conservamos el avance local; sincroniza para confirmarlo."
                flow != null && (flow.state != ExecutionState.IN_PROGRESS || !flow.canEdit) ->
                    "La ejecución ya no admite cambios. El trabajo local pendiente se conserva."
                flow == null && start == null -> "Falta confirmar la ejecución asociada al avance local."
                else -> null
            }
            for (operation in operations) {
                if (operation.type == OfflineOperationType.START_EXECUTION) continue
                if (operation.expectedVersion != version ||
                    (start != null && operation.executionRef != start.clientOperationId) ||
                    (start == null && operation.executionId != flow?.id)) {
                    blocked = blocked ?: "El avance del servidor cambió. El trabajo local se conserva y requiere sincronización."
                }
                if (operation.type == OfflineOperationType.UPDATE_STEP) {
                    if (steps.none { it.id == operation.stepId }) blocked = "Los pasos cambiaron. El trabajo local pendiente se conserva."
                    steps = steps.map { if (it.id == operation.stepId) it.copy(completed = operation.completed == true) else it }
                }
                version = (operation.expectedVersion ?: version) + 1
            }
            return LocalExecutionProgress(start?.clientOperationId, steps, version, queued.size, blocked,
                queued.filter { it.operation.type == OfflineOperationType.ATTACH_EVIDENCE },
                queued.filter { it.operation.type == OfflineOperationType.REPORT_EXCEPTION },
                queued.singleOrNull { it.operation.type == OfflineOperationType.SUBMIT_EXECUTION })
        }
    }
}

fun CachedObligationDetail.offlineWindowOpen(now: Instant): Boolean {
    val startsAt = detail.startsAt?.let(Instant::parse) ?: return false
    return !now.isBefore(startsAt) && now.isBefore(Instant.parse(detail.obligation.dueAt)) &&
        detail.obligation.status !in setOf("OVERDUE", "SUBMITTED", "COMPLETED") &&
        (flow == null || (flow.state == ExecutionState.IN_PROGRESS && flow.canEdit))
}
