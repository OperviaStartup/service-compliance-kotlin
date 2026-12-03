package com.opervia.example.serviceCompliance.features.operations.domain.repository

import com.opervia.example.serviceCompliance.features.operations.domain.model.CapturedPhoto
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveAttentionDraft
import com.opervia.example.serviceCompliance.features.operations.domain.model.PendingCorrectiveAttention
import java.io.File

/** Archivos privados de la atención correctiva, aislados por cuenta y acción. */
interface CorrectiveEvidenceFiles {
    fun create(userId: Long, actionId: Long): String
    fun file(userId: Long, actionId: Long, fileName: String): File
    fun inspect(userId: Long, actionId: Long, fileName: String): CapturedPhoto
    fun discard(userId: Long, actionId: Long, fileName: String)
}

/** Borrador y envío incierto de una acción correctiva, separados por cuenta y acción. */
interface CorrectiveAttentionStore {
    suspend fun draft(userId: Long, actionId: Long): CorrectiveAttentionDraft?
    suspend fun saveDraft(userId: Long, actionId: Long, draft: CorrectiveAttentionDraft)
    suspend fun clearDraft(userId: Long, actionId: Long)

    suspend fun pending(userId: Long, actionId: Long): PendingCorrectiveAttention?
    suspend fun savePending(userId: Long, actionId: Long, pending: PendingCorrectiveAttention)
    suspend fun clearPending(userId: Long, actionId: Long)
}
