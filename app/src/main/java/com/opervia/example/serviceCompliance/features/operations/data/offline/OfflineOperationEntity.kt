package com.opervia.example.serviceCompliance.features.operations.data.offline

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "offline_operations", indices = [
    Index(value = ["userId", "clientOperationId"], unique = true),
    Index(value = ["userId", "obligationId", "sequence"])
])
internal data class OfflineOperationEntity(
    @PrimaryKey(autoGenerate = true) val sequence: Long = 0,
    val userId: Long,
    val obligationId: Long,
    val clientOperationId: String,
    val type: String,
    val payloadJson: String,
    val fileJson: String?,
    val queuedAt: String
)

@Entity(tableName = "offline_operation_dependencies", primaryKeys = ["userId", "operationId", "dependencyId"],
    foreignKeys = [
        ForeignKey(entity = OfflineOperationEntity::class, parentColumns = ["userId", "clientOperationId"],
            childColumns = ["userId", "operationId"]),
        ForeignKey(entity = OfflineOperationEntity::class, parentColumns = ["userId", "clientOperationId"],
            childColumns = ["userId", "dependencyId"])
    ], indices = [Index(value = ["userId", "dependencyId"])])
internal data class OfflineDependencyEntity(val userId: Long, val operationId: String, val dependencyId: String)
