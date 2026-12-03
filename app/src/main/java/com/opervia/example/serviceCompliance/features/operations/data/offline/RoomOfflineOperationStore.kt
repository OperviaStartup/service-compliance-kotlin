package com.opervia.example.serviceCompliance.features.operations.data.offline

import androidx.room.withTransaction
import com.google.gson.Gson
import com.opervia.example.serviceCompliance.features.operations.domain.model.*
import com.opervia.example.serviceCompliance.features.operations.domain.repository.OfflineOperationStore
import com.opervia.example.serviceCompliance.features.operations.domain.repository.OfflineSyncStore
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.time.Clock
import java.util.UUID

/** Inserta la solicitud y sus dependencias en una única transacción, sin reemplazar trabajo anterior. */
internal class RoomOfflineOperationStore(private val database: OfflineQueueDatabase,
                                         private val clock: Clock = Clock.systemUTC()) : OfflineOperationStore, OfflineSyncStore {
    private val dao = database.operations()
    private val gson = Gson()

    override suspend fun confirmedEvidence(userId: Long, obligationId: Long): Map<UUID, Long> {
        return dao.confirmedEvidence(userId, obligationId).associate { UUID.fromString(it.operationId) to it.resourceId }
    }

    override suspend fun resolvedOperation(userId: Long, obligationId: Long, operationId: UUID): QueuedOfflineOperation? {
        val row = dao.find(userId, operationId.toString())?.takeIf { it.obligationId == obligationId } ?: return null
        return row.toDomain().copy(sync = dao.receipt(userId, operationId.toString())?.toDomain())
    }

    override fun syncChanges(userId: Long) = dao.observeReceipts(userId).map { Unit }
    override fun queuedAccounts() = dao.observeQueuedAccounts().map { rows -> rows.map { it.userId to it.lastSequence } }
    override suspend fun receipts(userId: Long) = dao.receipts(userId).map { it.toDomain() }

    override suspend fun beginAttempt(userId: Long, operationIds: List<UUID>) = database.withTransaction {
        val previous = dao.receipts(userId).associateBy { it.operationId }
        val now = clock.instant().toString()
        val receipts = operationIds.map { id ->
            requireNotNull(dao.find(userId, id.toString()))
            val stored = previous[id.toString()]
            require(stored == null || (stored.outcome == OfflineSyncOutcome.RETRYABLE.name && !stored.reconciled))
            OfflineSyncReceiptEntity(userId, id.toString(), OfflineSyncOutcome.RETRYABLE.name, "LOCAL_REQUEST_PENDING", null, null, null, now)
        }
        dao.saveReceipts(receipts)
    }

    override suspend fun recordResults(userId: Long, results: List<OfflineSyncItemResult>) = database.withTransaction {
        val previous = dao.receipts(userId).associateBy { it.operationId }
        val now = clock.instant().toString()
        val rows = results.map { result ->
            requireNotNull(dao.find(userId, result.clientOperationId.toString()))
            val stored = previous[result.clientOperationId.toString()]
            if (stored != null && stored.outcome != OfflineSyncOutcome.RETRYABLE.name) {
                require(stored.outcome == result.outcome.name && stored.code == result.code && stored.resourceType == result.resourceType &&
                    stored.resourceId == result.resourceId && stored.currentVersion == result.currentVersion)
                stored
            } else OfflineSyncReceiptEntity(userId, result.clientOperationId.toString(), result.outcome.name, result.code,
                result.resourceType, result.resourceId, result.currentVersion, now)
        }
        dao.saveReceipts(rows)
    }

    override suspend fun reconcile(userId: Long, obligationId: Long, operationIds: List<UUID>) = database.withTransaction {
        val active = operations(userId, obligationId)
        require(active.map { it.operation.clientOperationId }.toSet() == operationIds.toSet() &&
            active.isNotEmpty() && active.all { it.sync?.outcome == OfflineSyncOutcome.SYNCED })
        dao.reconcile(userId, operationIds.map(UUID::toString))
    }

    private fun OfflineSyncReceiptEntity.toDomain() = OfflineSyncReceipt(UUID.fromString(operationId), OfflineSyncOutcome.valueOf(outcome),
        code, resourceType, resourceId, currentVersion, updatedAt, reconciled)

    override suspend fun recordSubmission(userId: Long, snapshot: CachedObligationDetail, submission: OfflineExecutionSubmission): QueuedOfflineOperation =
        database.withTransaction {
            val obligationId = snapshot.detail.obligation.id
            require(snapshot.belongsTo(userId, obligationId) && (submission.notes?.length ?: 0) <= 2000)
            val request = submission.normalized()
            val queued = operations(userId, obligationId)
            queued.firstOrNull { it.operation.clientOperationId == request.operationId || it.operation.type == OfflineOperationType.SUBMIT_EXECUTION }?.let { previous ->
                require(previous.operation.type == OfflineOperationType.SUBMIT_EXECUTION && previous.operation.notes == request.notes) {
                    "El envío pendiente no puede reemplazarse ni cambiar sus notas."
                }
                return@withTransaction previous
            }
            val local = LocalExecutionProgress.from(snapshot, queued)
            require(snapshot.offlineWindowOpen(clock.instant()) && local?.blockedReason == null &&
                (snapshot.flow != null || local?.startOperationId != null) && snapshot.localRequirementsComplete(local)) {
                "Completa los pasos y las evidencias obligatorias dentro del plazo antes de guardar el envío."
            }
            enqueue(userId, obligationId, OfflineOperation(OfflineOperationType.SUBMIT_EXECUTION,
                clientOperationId = request.operationId, dependsOn = queued.map { it.operation.clientOperationId },
                executionRef = local?.startOperationId, executionId = if (local?.startOperationId == null) snapshot.flow?.id else null,
                expectedVersion = local?.projectedVersion ?: requireNotNull(snapshot.flow).version, notes = request.notes))
        }

    override suspend fun recordException(userId: Long, snapshot: CachedObligationDetail, report: OfflineExceptionReport): QueuedOfflineOperation =
        database.withTransaction {
            val obligationId = snapshot.detail.obligation.id
            require(snapshot.belongsTo(userId, obligationId))
            val request = report.normalized()
            val queued = operations(userId, obligationId)
            queued.firstOrNull { it.operation.clientOperationId == request.operationId }?.let { previous ->
                require(request.matches(previous.operation)) { "El reporte pendiente no puede reemplazarse." }
                return@withTransaction previous
            }
            val local = LocalExecutionProgress.from(snapshot, queued)
            require(snapshot.offlineWindowOpen(clock.instant()) && local?.blockedReason == null &&
                (snapshot.flow != null || local?.startOperationId != null) &&
                queued.none { it.operation.type == OfflineOperationType.SUBMIT_EXECUTION }) {
                "La actividad ya no admite nuevos impedimentos; el trabajo pendiente se conserva."
            }
            val steps = local?.steps ?: requireNotNull(snapshot.flow).steps
            val evidenceIds = snapshot.flow?.let { flow -> flow.photoRequirements.mapNotNull { it.evidenceId } +
                flow.evidenceRequirements.flatMap { it.evidence }.map { it.id } }.orEmpty()
            require(request.description.isNotBlank() && request.description.length <= 2000 &&
                (request.stepId == null || steps.any { it.id == request.stepId }) && request.evidenceIds.all { it in evidenceIds } &&
                request.evidenceRefs.all { ref -> queued.any { it.operation.clientOperationId == ref && it.operation.type == OfflineOperationType.ATTACH_EVIDENCE } }) {
                "Revisa el detalle, el paso y las evidencias del impedimento."
            }
            enqueue(userId, obligationId, OfflineOperation(OfflineOperationType.REPORT_EXCEPTION,
                clientOperationId = request.operationId,
                dependsOn = queued.lastOrNull()?.let { listOf(it.operation.clientOperationId) }.orEmpty(),
                executionRef = local?.startOperationId, executionId = if (local?.startOperationId == null) snapshot.flow?.id else null,
                expectedVersion = local?.projectedVersion ?: requireNotNull(snapshot.flow).version,
                reason = request.reason, description = request.description, stepId = request.stepId,
                evidenceIds = request.evidenceIds, evidenceRefs = request.evidenceRefs))
        }

    override suspend fun recordEvidence(userId: Long, snapshot: CachedObligationDetail, capture: OfflineEvidenceCapture): QueuedOfflineOperation =
        database.withTransaction {
            val obligationId = snapshot.detail.obligation.id
            require(snapshot.belongsTo(userId, obligationId))
            val queued = operations(userId, obligationId)
            queued.firstOrNull { it.operation.clientOperationId == capture.operationId }?.let { previous ->
                require(capture.matches(previous.operation) && previous.file == capture.file) { "La captura pendiente no puede reemplazarse." }
                return@withTransaction previous
            }
            val local = LocalExecutionProgress.from(snapshot, queued)
            require(snapshot.offlineWindowOpen(clock.instant()) && local?.blockedReason == null &&
                (snapshot.flow != null || local?.startOperationId != null) && queued.none { it.operation.type == OfflineOperationType.SUBMIT_EXECUTION }) {
                "La actividad ya no admite nuevas evidencias; los registros pendientes se conservan."
            }
            capture.validate(snapshot, queued, clock.instant())
            require(capture.file == null || capture.file.relativePath.startsWith("user-$userId/obligation-$obligationId/")) {
                "El archivo no pertenece a esta actividad."
            }
            val fileKey = capture.file?.let { "${capture.operationId}.${if (it.contentType == "image/png") "png" else "jpg"}" }
            enqueue(userId, obligationId, OfflineOperation(OfflineOperationType.ATTACH_EVIDENCE,
                clientOperationId = capture.operationId,
                dependsOn = queued.lastOrNull()?.let { listOf(it.operation.clientOperationId) }.orEmpty(),
                executionRef = local?.startOperationId, executionId = if (local?.startOperationId == null) snapshot.flow?.id else null,
                expectedVersion = local?.projectedVersion ?: requireNotNull(snapshot.flow).version,
                photoRequirementId = capture.requirementId.takeIf { capture.kind == PhotoKind.PHOTO_REQUIREMENT },
                evidenceRequirementId = capture.requirementId.takeIf { capture.kind == PhotoKind.EVIDENCE_REQUIREMENT },
                capturedAt = capture.capturedAt, textValue = capture.textValue, latitude = capture.location?.latitude,
                longitude = capture.location?.longitude, accuracyMeters = capture.location?.accuracyMeters, fileKey = fileKey), capture.file)
        }

    override suspend fun recordStart(userId: Long, snapshot: CachedObligationDetail, operationId: UUID): QueuedOfflineOperation =
        database.withTransaction {
            val obligationId = snapshot.detail.obligation.id
            require(snapshot.belongsTo(userId, obligationId))
            val queued = operations(userId, obligationId)
            val existing = queued.firstOrNull { it.operation.type == OfflineOperationType.START_EXECUTION }
            if (existing != null) return@withTransaction existing
            require(snapshot.offlineWindowOpen(clock.instant()) && snapshot.flow == null &&
                snapshot.detail.obligation.status == "ASSIGNED" && snapshot.detail.steps.isNotEmpty() && queued.isEmpty()) {
                "La actividad no puede iniciarse offline con el detalle disponible."
            }
            enqueue(userId, obligationId, OfflineOperation(OfflineOperationType.START_EXECUTION,
                clientOperationId = operationId, obligationId = obligationId))
        }

    override suspend fun recordStep(userId: Long, snapshot: CachedObligationDetail, stepId: Long,
                                    completed: Boolean): QueuedOfflineOperation? = database.withTransaction {
        val obligationId = snapshot.detail.obligation.id
        require(snapshot.belongsTo(userId, obligationId) && snapshot.offlineWindowOpen(clock.instant())) {
            "La actividad debe seguir dentro de su horario para guardar nuevos pasos."
        }
        val queued = operations(userId, obligationId)
        val local = LocalExecutionProgress.from(snapshot, queued)
        require(local?.blockedReason == null && (snapshot.flow != null || local?.startOperationId != null)) {
            "Confirma la ejecución antes de guardar otro paso."
        }
        require(queued.none { it.operation.type == OfflineOperationType.SUBMIT_EXECUTION })
        val steps = local?.steps ?: requireNotNull(snapshot.flow).steps
        val step = requireNotNull(steps.firstOrNull { it.id == stepId }) { "El paso no pertenece a esta actividad." }
        if (step.completed == completed) return@withTransaction null
        val version = local?.projectedVersion ?: requireNotNull(snapshot.flow).version
        enqueue(userId, obligationId, OfflineOperation(OfflineOperationType.UPDATE_STEP,
            dependsOn = queued.lastOrNull()?.let { listOf(it.operation.clientOperationId) }.orEmpty(),
            executionRef = local?.startOperationId,
            executionId = if (local?.startOperationId == null) snapshot.flow?.id else null,
            stepId = stepId, completed = completed, expectedVersion = version))
    }

    override suspend fun enqueue(userId: Long, obligationId: Long, operation: OfflineOperation,
                                 file: OfflineFileReference?): QueuedOfflineOperation {
        require(userId > 0 && obligationId > 0)
        // Desvincular las listas del formulario antes de suspender o guardar la solicitud.
        val savedOperation = operation.copy(dependsOn = operation.dependsOn.toList(),
            evidenceIds = operation.evidenceIds.toList(), evidenceRefs = operation.evidenceRefs.toList())
        savedOperation.validate()
        require(savedOperation.obligationId == null || savedOperation.obligationId == obligationId)
        require((savedOperation.fileKey != null) == (file != null))
        require(file == null || savedOperation.type == OfflineOperationType.ATTACH_EVIDENCE)
        file?.validate(userId)
        return database.withTransaction {
            val previous = dao.find(userId, savedOperation.clientOperationId.toString())
            if (previous != null) {
                val queued = previous.toDomain()
                require(queued.obligationId == obligationId && queued.operation == savedOperation && queued.file == file) {
                    "El identificador ya pertenece a una operación con contenido distinto."
                }
                return@withTransaction queued
            }
            val dependencies = savedOperation.dependencies().map { id ->
                val parent = dao.find(userId, id.toString())
                require(parent != null && parent.obligationId == obligationId) {
                    "La dependencia debe existir en la cola de esta cuenta y actividad."
                }
                if (id == savedOperation.executionRef) require(parent.type == OfflineOperationType.START_EXECUTION.name)
                if (id in savedOperation.evidenceRefs) require(parent.type == OfflineOperationType.ATTACH_EVIDENCE.name)
                OfflineDependencyEntity(userId, savedOperation.clientOperationId.toString(), id.toString())
            }
            val row = OfflineOperationEntity(userId = userId, obligationId = obligationId,
                clientOperationId = savedOperation.clientOperationId.toString(), type = savedOperation.type.name,
                payloadJson = gson.toJson(savedOperation), fileJson = file?.let(gson::toJson),
                queuedAt = Instant.now().toString())
            val sequence = dao.insert(row)
            dao.insertDependencies(dependencies)
            row.copy(sequence = sequence).toDomain()
        }
    }

    override suspend fun operations(userId: Long, obligationId: Long?): List<QueuedOfflineOperation> {
        require(userId > 0 && (obligationId == null || obligationId > 0))
        return database.withTransaction {
            val receipts = dao.receipts(userId).associateBy { it.operationId }
            (if (obligationId == null) dao.operations(userId) else dao.operations(userId, obligationId)).map {
                it.toDomain().copy(sync = receipts[it.clientOperationId]?.toDomain())
            }
        }
    }

    private fun OfflineOperationEntity.toDomain(): QueuedOfflineOperation {
        val operation = checkNotNull(gson.fromJson(payloadJson, OfflineOperation::class.java))
        val file = fileJson?.let { checkNotNull(gson.fromJson(it, OfflineFileReference::class.java)) }
        check(operation.clientOperationId.toString() == clientOperationId && operation.type.name == type)
        check(userId > 0 && obligationId > 0 && (operation.obligationId == null || operation.obligationId == obligationId))
        check((operation.fileKey != null) == (file != null))
        operation.validate()
        file?.validate(userId)
        Instant.parse(queuedAt)
        return QueuedOfflineOperation(sequence, userId, obligationId, operation, queuedAt, file)
    }
}
