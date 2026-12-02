package com.opervia.example.serviceCompliance.features.operations.data.offline

import androidx.room.Entity
import androidx.room.ForeignKey

@Entity(tableName = "offline_sync_receipts", primaryKeys = ["userId", "operationId"], foreignKeys = [
    ForeignKey(entity = OfflineOperationEntity::class, parentColumns = ["userId", "clientOperationId"],
        childColumns = ["userId", "operationId"])
])
internal data class OfflineSyncReceiptEntity(val userId: Long, val operationId: String, val outcome: String, val code: String,
    val resourceType: String?, val resourceId: Long?, val currentVersion: Long?, val updatedAt: String, val reconciled: Boolean = false)

internal data class OfflineQueueSignal(val userId: Long, val lastSequence: Long)
internal data class OfflineEvidenceAlias(val operationId: String, val resourceId: Long)
