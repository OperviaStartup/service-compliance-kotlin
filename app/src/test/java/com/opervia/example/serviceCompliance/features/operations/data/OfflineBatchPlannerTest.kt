package com.opervia.example.serviceCompliance.features.operations.data

import com.opervia.example.serviceCompliance.features.operations.data.offline.OfflineBatchPlanner
import com.opervia.example.serviceCompliance.features.operations.domain.model.*
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class OfflineBatchPlannerTest {
    private fun rows(count: Int, fileSize: Long? = null): List<QueuedOfflineOperation> {
        val start = OfflineOperation(OfflineOperationType.START_EXECUTION, obligationId = 120)
        val rows = mutableListOf(QueuedOfflineOperation(1, 42, 120, start, "2026-12-01T15:00:00Z", null))
        repeat(count) { index ->
            val file = fileSize?.let { OfflineFileReference("user-42/obligation-120/${UUID.randomUUID()}.jpg", EvidenceType.PHOTO,
                "image/png", "a".repeat(64), it) }
            val operation = OfflineOperation(if (file == null) OfflineOperationType.UPDATE_STEP else OfflineOperationType.ATTACH_EVIDENCE,
                executionRef = start.clientOperationId, dependsOn = listOf(rows.last().operation.clientOperationId),
                expectedVersion = index.toLong(), stepId = 701.takeIf { file == null }?.toLong(), completed = true.takeIf { file == null },
                evidenceRequirementId = 801.takeIf { file != null }?.toLong(), fileKey = file?.let { "photo-$index.png" }, capturedAt = file?.let { "2026-12-01T15:00:00Z" })
            rows.add(QueuedOfflineOperation(index + 2L, 42, 120, operation, "2026-12-01T15:00:00Z", file))
        }
        return rows
    }

    private fun confirmed(row: QueuedOfflineOperation) = OfflineSyncReceipt(row.operation.clientOperationId,
        OfflineSyncOutcome.SYNCED, "SYNCED", "EXECUTION", 310, 0, "2026-12-01T15:00:00Z")

    @Test fun splittingAtFiftyKeepsTheOriginalReferencesVersionsAndStableBatchForARetry() {
        val rows = rows(55)
        val first = OfflineBatchPlanner.select(rows, emptyList())
        assertEquals(50, first.size)
        val batch = OfflineBatchPlanner.batch(42, first)
        assertEquals(batch, OfflineBatchPlanner.batch(42, OfflineBatchPlanner.select(rows, emptyList())))
        val rest = OfflineBatchPlanner.select(rows, first.map(::confirmed))
        assertEquals(rows.drop(50), rest)
        assertEquals(rows[49].operation.clientOperationId, rest.first().operation.dependsOn.single())
        assertEquals(rows.first().operation.clientOperationId, rest.first().operation.executionRef)
        assertEquals(49L, rest.first().operation.expectedVersion)
        assertNotEquals(batch.batchId, OfflineBatchPlanner.batch(42, rest).batchId)
    }

    @Test fun tenFileLimitIsIndependentFromTheOperationLimit() {
        val selected = OfflineBatchPlanner.select(rows(12, 100), emptyList())
        assertEquals(11, selected.size)
        assertEquals(10, selected.count { it.file != null })
    }

    @Test fun totalFileBytesNeverExceedTwentyFiveMiB() {
        val selected = OfflineBatchPlanner.select(rows(8, 5L * 1024 * 1024), emptyList())
        assertEquals(6, selected.size)
        assertEquals(25L * 1024 * 1024, selected.sumOf { it.file?.byteCount ?: 0 })
    }

    @Test fun attentionStopsDependentWorkWhileRetryPreservesTheOriginalPayload() {
        val rows = rows(3)
        val attention = confirmed(rows[1]).copy(outcome = OfflineSyncOutcome.REQUIRES_ATTENTION, code = "VERSION_CONFLICT")
        assertEquals(listOf(rows.first()), OfflineBatchPlanner.select(rows, listOf(attention)))
        assertEquals(emptyList<QueuedOfflineOperation>(), OfflineBatchPlanner.select(rows, listOf(confirmed(rows.first()), attention)))
        assertEquals(rows, OfflineBatchPlanner.select(rows, listOf(attention.copy(outcome = OfflineSyncOutcome.RETRYABLE))))
    }

    @Test fun unknownDependenciesDoNotProduceAnInvalidEnvelope() {
        val rows = rows(2)
        val wrong = rows[1].copy(operation = rows[1].operation.copy(dependsOn = listOf(UUID.randomUUID())))
        assertEquals(listOf(rows.first()), OfflineBatchPlanner.select(listOf(rows.first(), wrong), emptyList()))
    }

    @Test fun httpSuccessWithMissingDuplicateOrWrongResourcesIsNeverTreatedAsConfirmation() {
        val rows = rows(1); val batch = OfflineBatchPlanner.batch(42, rows)
        val results = rows.map { OfflineSyncItemResult(it.operation.clientOperationId, OfflineSyncOutcome.SYNCED, "SYNCED", "EXECUTION", 310, 0) }
        OfflineBatchPlanner.validate(batch, OfflineSyncResponse(batch.batchId, results))
        for (response in listOf(OfflineSyncResponse(UUID.randomUUID(), results), OfflineSyncResponse(batch.batchId, results.take(1)),
                OfflineSyncResponse(batch.batchId, listOf(results[0], results[0])),
                OfflineSyncResponse(batch.batchId, results.map { it.copy(resourceType = "EVIDENCE") }))) {
            try { OfflineBatchPlanner.validate(batch, response); fail("No aceptar una respuesta que no corresponde al lote") }
            catch (_: IllegalArgumentException) { }
        }
    }
}
