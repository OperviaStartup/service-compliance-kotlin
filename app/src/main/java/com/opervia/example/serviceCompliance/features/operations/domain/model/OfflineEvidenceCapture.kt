package com.opervia.example.serviceCompliance.features.operations.domain.model

import java.time.Duration
import java.time.Instant
import java.util.UUID

data class OfflineEvidenceCapture(
    val operationId: UUID,
    val kind: PhotoKind,
    val requirementId: Long,
    val type: EvidenceType,
    val capturedAt: String,
    val textValue: String? = null,
    val location: PhotoLocation? = null,
    val file: OfflineFileReference? = null
) {
    fun matches(operation: OfflineOperation): Boolean =
        operation.type == OfflineOperationType.ATTACH_EVIDENCE &&
            (if (kind == PhotoKind.PHOTO_REQUIREMENT) operation.photoRequirementId else operation.evidenceRequirementId) == requirementId &&
            operation.capturedAt == capturedAt && operation.textValue == textValue &&
            operation.latitude == location?.latitude && operation.longitude == location?.longitude && operation.accuracyMeters == location?.accuracyMeters

    fun validate(snapshot: CachedObligationDetail, queued: List<QueuedOfflineOperation>, now: Instant) {
        val time = Instant.parse(capturedAt)
        require(!time.isAfter(now)) { "La fecha de captura no puede ser futura." }
        val previous = queued.count { matchesTarget(it.operation) }
        val constraints: Map<String, String>
        if (kind == PhotoKind.PHOTO_REQUIREMENT) {
            require(type == EvidenceType.PHOTO && file != null && location == null && textValue == null)
            val target = snapshot.flow?.photoRequirements?.firstOrNull { it.id == requirementId }
            require(target != null || snapshot.detail.photoRequirements.any { it.id == requirementId }) { "El requisito no pertenece a la actividad." }
            require(target?.evidenceId == null && previous == 0) { "La fotografía ya está registrada o pendiente; no puede reemplazarse." }
            constraints = emptyMap()
        } else {
            val target = (snapshot.flow?.evidenceRequirements ?: snapshot.detail.evidenceRequirements.orEmpty())
                .firstOrNull { it.id == requirementId && it.type == type }
            require(target != null) { "Descarga los requisitos de evidencia antes de capturar sin conexión." }
            require(target.evidence.size + previous < target.maximumCount) { "El requisito alcanzó su cantidad máxima de evidencias." }
            constraints = target.constraints
        }
        when (type) {
            EvidenceType.PHOTO, EvidenceType.SIGNATURE -> require(file != null && file.type == type && textValue == null)
            EvidenceType.QR_CODE -> {
                require(file == null && location == null && !textValue.isNullOrBlank() && textValue.length <= 512)
                constraints["expectedPrefix"]?.let { require(textValue.startsWith(it)) { "El código QR no corresponde al prefijo exigido." } }
            }
            EvidenceType.LOCATION -> require(file == null && textValue == null && location != null)
        }
        file?.validate(snapshot.userId)
        if (type == EvidenceType.LOCATION || constraints["requireGeolocation"].toBoolean() || location != null) {
            val point = requireNotNull(location) { "Este requisito exige la ubicación del dispositivo." }
            require(point.latitude.isFinite() && point.latitude in -90.0..90.0 && point.longitude.isFinite() && point.longitude in -180.0..180.0 &&
                point.accuracyMeters.isFinite() && point.accuracyMeters > 0) { "La ubicación del dispositivo no es válida." }
            if (type == EvidenceType.LOCATION) require(point.accuracyMeters <= (constraints["maxAccuracyMeters"]?.toDoubleOrNull() ?: 1000.0)) {
                "La precisión obtenida supera el máximo permitido."
            }
        }
        constraints["maxAgeMinutes"]?.toLongOrNull()?.let {
            require(!time.isBefore(now.minus(Duration.ofMinutes(it)))) { "La captura supera la antigüedad máxima permitida." }
        }
    }

    fun matchesTarget(operation: OfflineOperation): Boolean = operation.type == OfflineOperationType.ATTACH_EVIDENCE &&
        (if (kind == PhotoKind.PHOTO_REQUIREMENT) operation.photoRequirementId else operation.evidenceRequirementId) == requirementId
}
