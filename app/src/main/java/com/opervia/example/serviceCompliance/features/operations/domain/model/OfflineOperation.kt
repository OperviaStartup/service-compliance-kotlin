package com.opervia.example.serviceCompliance.features.operations.domain.model

import java.time.Instant
import java.util.UUID

enum class OfflineOperationType { START_EXECUTION, UPDATE_STEP, ATTACH_EVIDENCE, REPORT_EXCEPTION, SUBMIT_EXECUTION }

/** Contenido inmutable que se reutilizará al enviar el mismo clientOperationId al backend. */
data class OfflineOperation(
    val type: OfflineOperationType,
    val clientOperationId: UUID = UUID.randomUUID(),
    val dependsOn: List<UUID> = emptyList(),
    val obligationId: Long? = null,
    val executionId: Long? = null,
    val executionRef: UUID? = null,
    val stepId: Long? = null,
    val completed: Boolean? = null,
    val evidenceRequirementId: Long? = null,
    val photoRequirementId: Long? = null,
    val fileKey: String? = null,
    val textValue: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val accuracyMeters: Double? = null,
    val capturedAt: String? = null,
    val reason: ExceptionReason? = null,
    val description: String? = null,
    val evidenceIds: List<Long> = emptyList(),
    val evidenceRefs: List<UUID> = emptyList(),
    val expectedVersion: Long? = null,
    val notes: String? = null
) {
    fun dependencies(): Set<UUID> = (dependsOn + listOfNotNull(executionRef) + evidenceRefs).toSet()

    fun validate() {
        require(clientOperationId !in dependencies()) { "Una operación no puede depender de sí misma." }
        require(obligationId == null || obligationId > 0)
        require(stepId == null || stepId > 0)
        require(evidenceIds.all { it > 0 })
        require((notes?.length ?: 0) <= 2000 && (description?.length ?: 0) <= 2000)
        require((textValue?.length ?: 0) <= 512)
        if (type == OfflineOperationType.START_EXECUTION) {
            require(obligationId != null && obligationId > 0)
        } else {
            require((executionId == null) != (executionRef == null)) { "Indica una ejecución o una referencia local, no ambas." }
            require(executionId == null || executionId > 0)
            require(expectedVersion != null && expectedVersion >= 0) { "La operación debe conservar su versión." }
        }
        when (type) {
            OfflineOperationType.UPDATE_STEP -> require(stepId != null && completed != null)
            OfflineOperationType.ATTACH_EVIDENCE -> {
                require((evidenceRequirementId == null) != (photoRequirementId == null))
                require(evidenceRequirementId == null || evidenceRequirementId > 0)
                require(photoRequirementId == null || photoRequirementId > 0)
                require(capturedAt != null)
                Instant.parse(capturedAt)
                require(fileKey == null || (fileKey.isNotBlank() && fileKey.length <= 255 && '/' !in fileKey && '\\' !in fileKey))
                if (photoRequirementId != null) {
                    require(fileKey != null && textValue == null && latitude == null && longitude == null && accuracyMeters == null)
                } else {
                    require(fileKey != null || !textValue.isNullOrBlank() || (latitude != null && longitude != null))
                }
                require(latitude == null || (latitude.isFinite() && latitude in -90.0..90.0))
                require(longitude == null || (longitude.isFinite() && longitude in -180.0..180.0))
                require(accuracyMeters == null || (accuracyMeters.isFinite() && accuracyMeters >= 0))
            }
            OfflineOperationType.REPORT_EXCEPTION -> require(reason != null && !description.isNullOrBlank())
            else -> Unit
        }
    }
}

/** Referencia relativa al espacio privado de fotografías; los bytes no se guardan en SQLite. */
data class OfflineFileReference(
    val relativePath: String,
    val type: EvidenceType,
    val contentType: String,
    val checksum: String,
    val byteCount: Long
) {
    fun validate(userId: Long) {
        val parts = relativePath.split('/')
        require(parts.size >= 3 && parts.first() == "user-$userId") { "El archivo debe pertenecer a la cuenta." }
        require(parts.all { it != "." && it != ".." && it.matches(Regex("[A-Za-z0-9_.-]+")) })
        require(type == EvidenceType.PHOTO || type == EvidenceType.SIGNATURE)
        require(contentType == "image/jpeg" || contentType == "image/png")
        require(checksum.matches(Regex("[0-9a-f]{64}")))
        require(byteCount in 1..MAX_PHOTO_BYTES.toLong())
        if (type == EvidenceType.SIGNATURE) require(contentType == "image/png" && byteCount <= MAX_SIGNATURE_BYTES)
    }
}

/** Trabajo local pendiente; nunca equivale a una ejecución o evidencia confirmada. */
data class QueuedOfflineOperation(
    val sequence: Long,
    val userId: Long,
    val obligationId: Long,
    val operation: OfflineOperation,
    val queuedAt: String,
    val file: OfflineFileReference?,
    val sync: OfflineSyncReceipt? = null
)
