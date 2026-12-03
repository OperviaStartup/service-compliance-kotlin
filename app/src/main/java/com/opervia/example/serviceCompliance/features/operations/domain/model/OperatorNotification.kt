package com.opervia.example.serviceCompliance.features.operations.domain.model

/** Identificadores de tipo compartidos con BE-US-23. Se conservan como texto para tolerar ampliaciones. */
object NotificationTypes {
    const val OBLIGATION_ASSIGNED = "OBLIGATION_ASSIGNED"
    const val OBLIGATION_REASSIGNED = "OBLIGATION_REASSIGNED"
    const val CORRECTIVE_ACTION_ASSIGNED = "CORRECTIVE_ACTION_ASSIGNED"
    const val CORRECTIVE_ACTION_RETURNED = "CORRECTIVE_ACTION_RETURNED"
    const val SYNC_REQUIRES_ATTENTION = "SYNC_REQUIRES_ATTENTION"

    val corrective = setOf(CORRECTIVE_ACTION_ASSIGNED, CORRECTIVE_ACTION_RETURNED)
    val obligation = setOf(OBLIGATION_ASSIGNED, OBLIGATION_REASSIGNED)
}

object NotificationResourceTypes {
    const val OBLIGATION = "OBLIGATION"
    const val CORRECTIVE_ACTION = "CORRECTIVE_ACTION"
}

data class NotificationResource(val type: String, val id: Long)

data class NotificationSyncReference(val clientOperationId: String, val operationType: String?)

data class OperatorNotification(
    val id: String,
    val type: String,
    val reasonCode: String?,
    val title: String,
    val resource: NotificationResource?,
    val synchronization: NotificationSyncReference?,
    val occurredAt: String,
    val createdAt: String,
    val read: Boolean,
    val readAt: String?
) {
    val opensObligation: Boolean get() = resource?.type == NotificationResourceTypes.OBLIGATION
    val opensCorrectiveAction: Boolean get() = resource?.type == NotificationResourceTypes.CORRECTIVE_ACTION
    val opensSynchronization: Boolean get() = type == NotificationTypes.SYNC_REQUIRES_ATTENTION
}

data class OperatorNotificationPage(
    val items: List<OperatorNotification>,
    val unreadCount: Long,
    val nextCursor: String?,
    val hasMore: Boolean,
    val asOf: String
)

data class NotificationReadState(val id: String, val read: Boolean, val readAt: String?)
