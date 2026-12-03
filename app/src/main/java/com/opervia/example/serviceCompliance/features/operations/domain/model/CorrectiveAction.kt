package com.opervia.example.serviceCompliance.features.operations.domain.model

data class AssignedCorrectiveActionPage(
    val items: List<CorrectiveAction>,
    val nextCursor: String?,
    val hasMore: Boolean,
    val asOf: String
)

/** Estados persistidos de una acción correctiva. */
enum class CorrectiveActionState { ASSIGNED, ATTENTION_SUBMITTED, RETURNED, CLOSED }

/** Estado operativo derivado por el servidor, incluido el vencimiento. */
enum class CorrectiveActionStatus { ASSIGNED, ATTENTION_SUBMITTED, RETURNED, CLOSED, OVERDUE }

data class CorrectiveAction(
    val id: Long,
    val caseId: Long,
    val sourceComplianceResultId: Long?,
    val assigneeId: Long,
    val description: String,
    val targetDate: String,
    val timezone: String,
    val state: CorrectiveActionState,
    val status: CorrectiveActionStatus,
    val version: Long,
    val createdAt: String,
    val updatedAt: String?,
    val closedAt: String?,
    val events: List<CorrectiveActionEvent>
) {
    val canSubmitAttention: Boolean
        get() = state == CorrectiveActionState.ASSIGNED || state == CorrectiveActionState.RETURNED
}

data class CorrectiveActionEvent(
    val id: Long,
    val actionVersion: Long,
    val fromState: CorrectiveActionState?,
    val toState: CorrectiveActionState,
    val actorId: Long,
    val reason: String?,
    val occurredAt: String
)

data class CorrectiveEvidence(
    val id: Long,
    val order: Int,
    val contentType: String,
    val fileSize: Long,
    val checksum: String,
    val capturedAt: String,
    val createdAt: String,
    val contentPath: String
)

data class CorrectiveAttentionSubmission(
    val id: Long,
    val correctiveActionId: Long,
    val submissionNumber: Int,
    val actionVersion: Long,
    val details: String,
    val submittedAt: String,
    val evidence: List<CorrectiveEvidence>
)

/** Fotografía privada ya capturada y validada, lista para el envío multipart. */
data class CorrectiveAttentionPhoto(
    val fileName: String,
    val contentType: String,
    val checksum: String,
    val capturedAt: String,
    val fileSize: Long
)

/** Borrador local editable antes de confirmar el envío. */
data class CorrectiveAttentionDraft(
    val details: String = "",
    val photos: List<CorrectiveAttentionPhoto> = emptyList()
)

/**
 * Instantánea inmutable de un envío en curso. La misma clave y el mismo contenido se
 * reutilizan si la respuesta se pierde, de modo que el backend pueda repetirla sin duplicar.
 */
data class PendingCorrectiveAttention(
    val idempotencyKey: String,
    val expectedVersion: Long,
    val details: String,
    val photos: List<CorrectiveAttentionPhoto>
) {
    init {
        require(idempotencyKey.matches(Regex("[A-Za-z0-9._:-]{8,100}"))) { "Clave de envío inválida." }
        require(expectedVersion >= 0) { "Versión esperada inválida." }
        require(details.isNotBlank() && details.length <= 2000) { "El detalle debe tener entre 1 y 2000 caracteres." }
        require(photos.size in 1..5) { "Debes adjuntar entre 1 y 5 fotografías." }
    }
}

/** Fotografía leída del almacenamiento privado para construir el multipart. */
data class CorrectiveAttentionUpload(
    val idempotencyKey: String,
    val expectedVersion: Long,
    val details: String,
    val files: List<CorrectiveAttentionFile>
)

data class CorrectiveAttentionFile(val bytes: ByteArray, val contentType: String, val capturedAt: String)
