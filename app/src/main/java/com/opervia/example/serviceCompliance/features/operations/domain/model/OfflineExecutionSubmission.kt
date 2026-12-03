package com.opervia.example.serviceCompliance.features.operations.domain.model

import java.util.UUID

/** Confirmación final local; no implica aceptación del servidor ni revisión de supervisión. */
data class OfflineExecutionSubmission(val operationId: UUID, val notes: String?) {
    fun normalized() = copy(notes = notes?.trim()?.takeIf(String::isNotEmpty))
}

/** La misma cobertura exigida al enviar online, usando el avance confirmado y el trabajo local por separado. */
fun CachedObligationDetail.localRequirementsComplete(progress: LocalExecutionProgress?): Boolean {
    val requirements = flow?.evidenceRequirements ?: detail.evidenceRequirements ?: return false
    val steps = progress?.steps ?: flow?.steps ?: return false
    if (!steps.all { it.completed }) return false
    val pending = progress?.evidence.orEmpty()
    val photos = flow?.photoRequirements ?: detail.photoRequirements.map {
        ExecutionPhotoRequirement(it.id, it.title, it.description, it.position, null, null)
    }
    if (!photos.all { photo -> (if (photo.evidenceId != null) 1 else 0) +
            pending.count { it.operation.photoRequirementId == photo.id } == 1 }) return false
    if (pending.any { capture ->
            val operation = capture.operation
            if (operation.photoRequirementId != null) photos.none { it.id == operation.photoRequirementId } ||
                capture.file?.type != EvidenceType.PHOTO || operation.fileKey == null
            else requirements.none { requirement -> requirement.id == operation.evidenceRequirementId && when (requirement.type) {
                EvidenceType.PHOTO, EvidenceType.SIGNATURE -> capture.file?.type == requirement.type && operation.fileKey != null
                EvidenceType.QR_CODE -> capture.file == null && !operation.textValue.isNullOrBlank()
                EvidenceType.LOCATION -> capture.file == null && operation.latitude != null && operation.longitude != null && operation.accuracyMeters != null
            } }
        }) return false
    return requirements.all { requirement ->
        val count = requirement.evidence.size + pending.count { it.operation.evidenceRequirementId == requirement.id }
        count <= requirement.maximumCount && (!requirement.required || count >= requirement.minimumCount)
    }
}
