package com.opervia.example.serviceCompliance.features.operations.domain.model

import java.util.UUID

enum class OfflineSyncOutcome { SYNCED, RETRYABLE, REQUIRES_ATTENTION }

data class OfflineSyncReceipt(val operationId: UUID, val outcome: OfflineSyncOutcome, val code: String,
    val resourceType: String? = null, val resourceId: Long? = null, val currentVersion: Long? = null,
    val updatedAt: String, val reconciled: Boolean = false)

data class OfflineSyncBatch(val batchId: UUID, val items: List<OfflineOperation>)
data class OfflineSyncResponse(val batchId: UUID, val items: List<OfflineSyncItemResult>)
data class OfflineSyncItemResult(val clientOperationId: UUID, val outcome: OfflineSyncOutcome, val code: String,
    val resourceType: String? = null, val resourceId: Long? = null, val currentVersion: Long? = null)
data class OfflineSyncFile(val fileKey: String, val contentType: String, val bytes: ByteArray)
data class OfflineSyncRun(val retry: Boolean = false, val authenticationRequired: Boolean = false)

data class OfflineSyncSummary(val pending: Int = 0, val retryable: Int = 0, val attention: Int = 0,
    val confirmed: Int = 0, val awaitingReconciliation: Int = 0, val codes: List<String> = emptyList())
