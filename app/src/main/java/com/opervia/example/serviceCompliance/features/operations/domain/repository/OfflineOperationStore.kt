package com.opervia.example.serviceCompliance.features.operations.domain.repository

import com.opervia.example.serviceCompliance.features.operations.domain.model.OfflineFileReference
import com.opervia.example.serviceCompliance.features.operations.domain.model.OfflineOperation
import com.opervia.example.serviceCompliance.features.operations.domain.model.QueuedOfflineOperation
import com.opervia.example.serviceCompliance.features.operations.domain.model.CachedObligationDetail
import java.util.UUID
import com.opervia.example.serviceCompliance.features.operations.domain.model.OfflineEvidenceCapture
import com.opervia.example.serviceCompliance.features.operations.domain.model.OfflineExceptionReport
import com.opervia.example.serviceCompliance.features.operations.domain.model.OfflineExecutionSubmission
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

interface OfflineOperationStore {
    suspend fun confirmedEvidence(userId: Long, obligationId: Long): Map<UUID, Long> = emptyMap()
    suspend fun resolvedOperation(userId: Long, obligationId: Long, operationId: UUID): QueuedOfflineOperation? =
        operations(userId, obligationId).firstOrNull { it.operation.clientOperationId == operationId }
    fun syncChanges(userId: Long): Flow<Unit> = emptyFlow()
    suspend fun enqueue(userId: Long, obligationId: Long, operation: OfflineOperation,
                        file: OfflineFileReference? = null): QueuedOfflineOperation
    suspend fun operations(userId: Long, obligationId: Long? = null): List<QueuedOfflineOperation>
    suspend fun recordStart(userId: Long, snapshot: CachedObligationDetail, operationId: UUID): QueuedOfflineOperation
    suspend fun recordStep(userId: Long, snapshot: CachedObligationDetail, stepId: Long, completed: Boolean): QueuedOfflineOperation?
    suspend fun recordEvidence(userId: Long, snapshot: CachedObligationDetail, capture: OfflineEvidenceCapture): QueuedOfflineOperation
    suspend fun recordException(userId: Long, snapshot: CachedObligationDetail, report: OfflineExceptionReport): QueuedOfflineOperation
    suspend fun recordSubmission(userId: Long, snapshot: CachedObligationDetail, submission: OfflineExecutionSubmission): QueuedOfflineOperation
}
