package com.opervia.example.serviceCompliance.features.operations.domain.model

import java.util.UUID

/** Datos del reporte local; las evidencias pendientes se identifican por UUID, nunca por un ID ficticio. */
data class OfflineExceptionReport(
    val operationId: UUID,
    val reason: ExceptionReason,
    val description: String,
    val stepId: Long?,
    val evidenceIds: List<Long>,
    val evidenceRefs: List<UUID>
) {
    fun normalized() = copy(description = description.trim(), evidenceIds = evidenceIds.distinct().sorted(),
        evidenceRefs = evidenceRefs.distinct().sortedBy(UUID::toString))

    fun matches(operation: OfflineOperation): Boolean = operation.type == OfflineOperationType.REPORT_EXCEPTION &&
        reason == operation.reason && description == operation.description && stepId == operation.stepId &&
        evidenceIds == operation.evidenceIds && evidenceRefs == operation.evidenceRefs
}
