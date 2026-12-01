package com.opervia.example.serviceCompliance.features.operations.domain.model

/** Copia de lectura del último detalle y avance confirmados; no representa cambios pendientes. */
data class CachedObligationDetail(
    val userId: Long,
    val detail: ObligationDetail,
    val flow: ExecutionFlow?,
    val savedAt: String
) {
    fun belongsTo(userId: Long, obligationId: Long): Boolean =
        this.userId == userId && detail.obligation.id == obligationId &&
            (flow == null || (flow.operatorId == userId && flow.obligationId == obligationId))
}
