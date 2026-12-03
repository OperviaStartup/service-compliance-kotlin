package com.opervia.example.serviceCompliance.features.operations.domain.repository

import com.opervia.example.serviceCompliance.features.operations.domain.model.*
import java.util.UUID
import kotlinx.coroutines.flow.Flow

interface OfflineSyncStore {
    suspend fun receipts(userId: Long): List<OfflineSyncReceipt>
    suspend fun beginAttempt(userId: Long, operationIds: List<UUID>)
    suspend fun recordResults(userId: Long, results: List<OfflineSyncItemResult>)
    suspend fun reconcile(userId: Long, obligationId: Long, operationIds: List<UUID>)
    fun queuedAccounts(): Flow<List<Pair<Long, Long>>>
}

interface OfflineSyncTransport {
    suspend fun send(batch: OfflineSyncBatch, files: List<OfflineSyncFile>): OfflineSyncResponse
}

interface OperatorSynchronizer {
    suspend fun synchronize(userId: Long): OfflineSyncRun
}
