package com.opervia.example.serviceCompliance.features.operations.data.offline

import com.opervia.example.serviceCompliance.features.operations.domain.model.*
import java.util.UUID

/** Conserva el contenido original. Las referencias a otros lotes ya confirmados siguen siendo UUID del cliente. */
internal object OfflineBatchPlanner {
    fun select(rows: List<QueuedOfflineOperation>, receipts: List<OfflineSyncReceipt>): List<QueuedOfflineOperation> {
        val known = receipts.associateBy { it.operationId }
        val selected = mutableListOf<QueuedOfflineOperation>()
        var bytes = 0L
        var files = 0
        for (row in rows.sortedBy { it.sequence }) {
            val result = known[row.operation.clientOperationId]
            if (result?.outcome == OfflineSyncOutcome.SYNCED) continue
            if (result?.outcome == OfflineSyncOutcome.REQUIRES_ATTENTION) break
            val dependencies = row.operation.dependencies()
            if (dependencies.any { id -> known[id]?.outcome != OfflineSyncOutcome.SYNCED && selected.none { it.operation.clientOperationId == id } }) break
            val nextFiles = files + if (row.file == null) 0 else 1
            val nextBytes = bytes + (row.file?.byteCount ?: 0)
            if (selected.size == 50 || nextFiles > 10 || nextBytes > 25L * 1024 * 1024) break
            selected.add(row); files = nextFiles; bytes = nextBytes
        }
        return selected
    }

    fun batch(userId: Long, rows: List<QueuedOfflineOperation>): OfflineSyncBatch {
        require(rows.isNotEmpty() && rows.all { it.userId == userId && it.obligationId == rows.first().obligationId })
        val stable = "$userId:" + rows.joinToString(",") { it.operation.clientOperationId.toString() }
        return OfflineSyncBatch(UUID.nameUUIDFromBytes(stable.toByteArray(Charsets.UTF_8)), rows.map { it.operation })
    }

    fun validate(batch: OfflineSyncBatch, response: OfflineSyncResponse) {
        require(response.batchId == batch.batchId && response.items.size == batch.items.size)
        require(response.items.map { it.clientOperationId }.toSet() == batch.items.map { it.clientOperationId }.toSet())
        response.items.forEach { result ->
            require(result.outcome in OfflineSyncOutcome.entries)
            require(result.code.isNotBlank())
            if (result.outcome == OfflineSyncOutcome.SYNCED) {
                val item = batch.items.single { it.clientOperationId == result.clientOperationId }
                val expected = when (item.type) {
                    OfflineOperationType.ATTACH_EVIDENCE -> "EVIDENCE"
                    OfflineOperationType.REPORT_EXCEPTION -> "EXCEPTION"
                    else -> "EXECUTION"
                }
                require(result.code == "SYNCED" && result.resourceType == expected && (result.resourceId ?: 0) > 0 &&
                    result.currentVersion != null && result.currentVersion >= 0)
            }
        }
    }
}
