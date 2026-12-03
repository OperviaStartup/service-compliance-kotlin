package com.opervia.example.serviceCompliance.features.operations.data.offline

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
internal interface OfflineOperationDao {
    @Insert
    suspend fun insert(operation: OfflineOperationEntity): Long

    @Insert
    suspend fun insertDependencies(dependencies: List<OfflineDependencyEntity>)

    @Query("SELECT * FROM offline_operations WHERE userId = :userId AND clientOperationId = :id")
    suspend fun find(userId: Long, id: String): OfflineOperationEntity?

    @Query("SELECT o.* FROM offline_operations o LEFT JOIN offline_sync_receipts r ON r.userId=o.userId AND r.operationId=o.clientOperationId WHERE o.userId = :userId AND (r.reconciled IS NULL OR r.reconciled=0) ORDER BY o.sequence")
    suspend fun operations(userId: Long): List<OfflineOperationEntity>

    @Query("SELECT o.* FROM offline_operations o LEFT JOIN offline_sync_receipts r ON r.userId=o.userId AND r.operationId=o.clientOperationId WHERE o.userId = :userId AND o.obligationId = :obligationId AND (r.reconciled IS NULL OR r.reconciled=0) ORDER BY o.sequence")
    suspend fun operations(userId: Long, obligationId: Long): List<OfflineOperationEntity>

    @Query("SELECT * FROM offline_sync_receipts WHERE userId=:userId")
    suspend fun receipts(userId: Long): List<OfflineSyncReceiptEntity>

    @Query("SELECT * FROM offline_sync_receipts WHERE userId=:userId AND operationId=:id")
    suspend fun receipt(userId: Long, id: String): OfflineSyncReceiptEntity?

    @Query("SELECT r.operationId, r.resourceId FROM offline_operations o JOIN offline_sync_receipts r ON r.userId=o.userId AND r.operationId=o.clientOperationId WHERE o.userId=:userId AND o.obligationId=:obligationId AND r.outcome='SYNCED' AND r.resourceType='EVIDENCE' AND r.resourceId IS NOT NULL")
    suspend fun confirmedEvidence(userId: Long, obligationId: Long): List<OfflineEvidenceAlias>

    @Query("SELECT * FROM offline_sync_receipts WHERE userId=:userId")
    fun observeReceipts(userId: Long): Flow<List<OfflineSyncReceiptEntity>>

    @Query("SELECT o.userId, MAX(o.sequence) AS lastSequence FROM offline_operations o LEFT JOIN offline_sync_receipts r ON r.userId=o.userId AND r.operationId=o.clientOperationId WHERE r.reconciled IS NULL OR r.reconciled=0 GROUP BY o.userId")
    fun observeQueuedAccounts(): Flow<List<OfflineQueueSignal>>

    @Upsert suspend fun saveReceipts(receipts: List<OfflineSyncReceiptEntity>)

    @Query("UPDATE offline_sync_receipts SET reconciled=1 WHERE userId=:userId AND operationId IN (:ids)")
    suspend fun reconcile(userId: Long, ids: List<String>)
}
