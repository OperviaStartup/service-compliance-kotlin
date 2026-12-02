package com.opervia.example.serviceCompliance.features.operations.data.offline

import com.opervia.example.serviceCompliance.features.operations.domain.model.*
import com.opervia.example.serviceCompliance.features.operations.domain.repository.*
import java.time.Clock
import java.util.UUID

data class OfflineEvidenceContext(val snapshot: CachedObligationDetail, val queued: List<QueuedOfflineOperation>,
                                  val editable: Boolean, val reason: String?) {
    fun evidence(kind: PhotoKind, requirementId: Long) = queued.filter {
        it.operation.type == OfflineOperationType.ATTACH_EVIDENCE &&
            (if (kind == PhotoKind.PHOTO_REQUIREMENT) it.operation.photoRequirementId else it.operation.evidenceRequirementId) == requirementId
    }
    fun requirement(id: Long, type: EvidenceType): ExecutionEvidenceRequirement =
        (snapshot.flow?.evidenceRequirements ?: snapshot.detail.evidenceRequirements.orEmpty())
            .firstOrNull { it.id == id && it.type == type }
            ?: throw OperationsFailure(OperationsFailureKind.INVALID_REQUEST, "Descarga este requisito con conexión antes de capturarlo offline.")
}

/** Acceso al snapshot y los borradores locales; no realiza solicitudes HTTP. */
class OfflineEvidenceAccess(
    private val cache: FieldOperationsStore,
    private val queue: OfflineOperationStore,
    val drafts: OfflineEvidenceDraftStore,
    val userId: Long,
    val obligationId: Long,
    private val forceOffline: Boolean = false,
    private val clock: Clock = Clock.systemUTC()
) {
    suspend fun confirmedCapture(operationId: UUID): QueuedOfflineOperation? =
        queue.resolvedOperation(userId, obligationId, operationId)?.takeIf {
            it.sync?.reconciled == true && it.sync.outcome == OfflineSyncOutcome.SYNCED &&
                it.sync.resourceType == "EVIDENCE" && it.operation.type == OfflineOperationType.ATTACH_EVIDENCE
        }
    suspend fun preferLocal(): Boolean = forceOffline || queue.operations(userId, obligationId).isNotEmpty()
    suspend fun invalidateAccess() { cache.removeDetail(userId, obligationId) }

    suspend fun load(): OfflineEvidenceContext {
        val snapshot = cache.cachedDetail(userId, obligationId)
            ?: throw OperationsFailure(OperationsFailureKind.INVALID_REQUEST, "Descarga primero el detalle de la actividad.")
        if (!snapshot.belongsTo(userId, obligationId)) throw OperationsFailure(OperationsFailureKind.FORBIDDEN, "La evidencia no corresponde a tu cuenta.")
        val pending = queue.operations(userId, obligationId)
        val progress = LocalExecutionProgress.from(snapshot, pending)
        val reason = when {
            cache.pendingSubmission(userId, obligationId) != null || cache.pendingException(userId, obligationId) != null ->
                "Confirma el envío o impedimento incierto antes de guardar otra evidencia."
            snapshot.flow == null && progress?.startOperationId == null -> "Primero inicia la actividad."
            progress?.blockedReason != null -> progress.blockedReason
            snapshot.flow?.state == ExecutionState.SUBMITTED -> "La ejecución ya fue enviada. Puedes consultar sus evidencias."
            !snapshot.offlineWindowOpen(clock.instant()) -> "La actividad está fuera de su horario; las capturas guardadas se conservan."
            pending.any { it.operation.type == OfflineOperationType.SUBMIT_EXECUTION } -> "La ejecución ya tiene un envío pendiente."
            else -> null
        }
        return OfflineEvidenceContext(snapshot, pending, reason == null, reason)
    }

    suspend fun confirmFlow(flow: ExecutionFlow) {
        val snapshot = cache.cachedDetail(userId, obligationId) ?: return
        require(flow.operatorId == userId && flow.obligationId == obligationId && snapshot.belongsTo(userId, obligationId))
        // No se rebasa una cola existente con una lectura obtenida desde otra pantalla.
        if (queue.operations(userId, obligationId).isNotEmpty()) throw OperationsFailure(
            OperationsFailureKind.CONFLICT, "Hay avances locales pendientes. Vuelve a abrir la evidencia para continuar offline.")
        cache.saveDetail(userId, snapshot.copy(flow = flow,
            detail = snapshot.detail.copy(obligation = snapshot.detail.obligation.copy(status = flow.obligationStatus, dueAt = flow.dueAt)),
            savedAt = clock.instant().toString()))
    }

    suspend fun save(capture: OfflineEvidenceCapture): QueuedOfflineOperation {
        val context = load()
        if (!context.editable && context.queued.none { it.operation.clientOperationId == capture.operationId }) {
            throw OperationsFailure(OperationsFailureKind.INVALID_REQUEST, context.reason ?: "La evidencia no puede guardarse.")
        }
        return queue.recordEvidence(userId, context.snapshot, capture)
    }

    fun operationId(key: String): UUID {
        require(key.startsWith("offline-")) { "La captura anterior requiere confirmación online antes de incorporarse a la cola." }
        return UUID.fromString(key.removePrefix("offline-"))
    }
}
