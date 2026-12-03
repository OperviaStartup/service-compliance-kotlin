package com.opervia.example.serviceCompliance.features.operations.data

internal data class AssignedCorrectiveActionPageDto(
    val items: List<CorrectiveActionDto> = emptyList(),
    val nextCursor: String?,
    val hasMore: Boolean = false,
    val asOf: String
)

/** Respuestas de BE-US-21 y BE-US-23; los identificadores de notificación son opacos. */
internal data class CorrectiveActionDto(
    val id: Long,
    val caseId: Long,
    val sourceComplianceResultId: Long?,
    val assigneeId: Long,
    val description: String,
    val targetDate: String,
    val timezone: String,
    val state: String,
    val status: String,
    val version: Long,
    val createdAt: String,
    val updatedAt: String?,
    val closedAt: String?,
    val events: List<CorrectiveActionEventDto> = emptyList()
)

internal data class CorrectiveActionEventDto(
    val id: Long,
    val actionVersion: Long,
    val fromState: String?,
    val toState: String,
    val actorId: Long,
    val reason: String?,
    val occurredAt: String
)

internal data class CorrectiveAttentionSubmissionDto(
    val id: Long,
    val correctiveActionId: Long,
    val submissionNumber: Int,
    val actionVersion: Long,
    val details: String,
    val submittedAt: String,
    val evidence: List<CorrectiveEvidenceDto> = emptyList()
)

internal data class CorrectiveEvidenceDto(
    val id: Long,
    val order: Int,
    val contentType: String,
    val fileSize: Long,
    val checksum: String,
    val capturedAt: String,
    val createdAt: String,
    val contentPath: String
)

internal data class CorrectiveSubmissionCommand(
    val expectedVersion: Long,
    val details: String,
    val capturedAt: List<String>
)

internal data class NotificationPageDto(
    val items: List<NotificationItemDto> = emptyList(),
    val unreadCount: Long = 0,
    val nextCursor: String?,
    val hasMore: Boolean = false,
    val asOf: String
)

internal data class NotificationItemDto(
    val id: String,
    val type: String,
    val reasonCode: String?,
    val title: String,
    val resource: NotificationResourceDto?,
    val synchronization: NotificationSyncDto?,
    val occurredAt: String,
    val createdAt: String,
    val read: Boolean,
    val readAt: String?
)

internal data class NotificationResourceDto(val type: String, val id: Long)

internal data class NotificationSyncDto(val clientOperationId: String, val operationType: String?)

internal data class NotificationReadRequest(val read: Boolean)

internal data class NotificationReadStateDto(val id: String, val read: Boolean, val readAt: String?)
