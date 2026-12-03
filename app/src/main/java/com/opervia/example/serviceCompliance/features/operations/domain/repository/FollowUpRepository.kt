package com.opervia.example.serviceCompliance.features.operations.domain.repository

import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveAction
import com.opervia.example.serviceCompliance.features.operations.domain.model.AssignedCorrectiveActionPage
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveAttentionSubmission
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveAttentionUpload
import com.opervia.example.serviceCompliance.features.operations.domain.model.NotificationReadState
import com.opervia.example.serviceCompliance.features.operations.domain.model.OperatorNotificationPage
import com.opervia.example.serviceCompliance.features.operations.domain.model.PrivatePhoto

/**
 * Contrato de seguimiento del operario: bandeja BE-US-23 y atención correctiva BE-US-21.
 * No administra obligaciones ni reemplaza la cola offline existente.
 */
interface FollowUpRepository {
    suspend fun notifications(
        types: Set<String> = emptySet(),
        read: Boolean? = null,
        cursor: String? = null,
        limit: Int = 20
    ): OperatorNotificationPage

    suspend fun setNotificationRead(id: String, read: Boolean): NotificationReadState

    suspend fun correctiveAction(id: Long): CorrectiveAction

    suspend fun assignedCorrectiveActions(cursor: String? = null, limit: Int = 20): AssignedCorrectiveActionPage

    suspend fun correctiveSubmissions(actionId: Long): List<CorrectiveAttentionSubmission>

    suspend fun submitCorrectiveAttention(actionId: Long, upload: CorrectiveAttentionUpload): CorrectiveAttentionSubmission

    suspend fun correctiveEvidenceContent(actionId: Long, evidenceId: Long): PrivatePhoto
}
