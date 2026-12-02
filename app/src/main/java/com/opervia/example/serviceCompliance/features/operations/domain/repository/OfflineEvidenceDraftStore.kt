package com.opervia.example.serviceCompliance.features.operations.domain.repository

import com.opervia.example.serviceCompliance.features.operations.domain.model.*

interface OfflineEvidenceDraftStore {
    suspend fun offlinePhotoDraft(userId: Long, obligationId: Long, kind: PhotoKind, requirementId: Long): PhotoDraft?
    suspend fun saveOfflinePhotoDraft(userId: Long, obligationId: Long, draft: PhotoDraft)
    suspend fun removeOfflinePhotoDraft(userId: Long, obligationId: Long, kind: PhotoKind, requirementId: Long)
    suspend fun offlineStructuredDraft(userId: Long, obligationId: Long, requirementId: Long): StructuredEvidenceDraft?
    suspend fun saveOfflineStructuredDraft(userId: Long, obligationId: Long, draft: StructuredEvidenceDraft)
    suspend fun removeOfflineStructuredDraft(userId: Long, obligationId: Long, requirementId: Long)
}
