package com.opervia.example.serviceCompliance.features.operations.presentation

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opervia.example.serviceCompliance.features.operations.domain.model.NotificationResourceTypes
import com.opervia.example.serviceCompliance.features.operations.domain.repository.CorrectiveAttentionStore
import com.opervia.example.serviceCompliance.features.operations.domain.repository.CorrectiveEvidenceFiles
import com.opervia.example.serviceCompliance.features.operations.domain.repository.FollowUpRepository
import com.opervia.example.serviceCompliance.features.operations.presentation.screens.FollowUpScreen
import com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel.FollowUpSection
import com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel.FollowUpViewModel

/**
 * Capa de seguimiento del operario. Mantiene la bandeja y el detalle correctivo dentro de la
 * sesión actual sin añadir pestañas ni modificar la navegación de obligaciones existente.
 */
@Composable
internal fun FollowUpRoute(
    model: FollowUpViewModel,
    repository: FollowUpRepository,
    correctiveStore: CorrectiveAttentionStore,
    correctiveFiles: CorrectiveEvidenceFiles,
    userId: Long,
    onBack: () -> Unit,
    onSessionExpired: () -> Unit,
    onOpenObligation: (Long) -> Unit,
    onOpenSynchronization: () -> Unit
) {
    var selectedActionId by rememberSaveable { mutableStateOf<Long?>(null) }
    val state by model.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { model.refreshInbox() }
    BackHandler {
        if (selectedActionId != null) selectedActionId = null else onBack()
    }
    val actionId = selectedActionId
    if (actionId == null) {
        FollowUpScreen(
            state = state,
            onBack = onBack,
            onSection = model::selectSection,
            onFilter = model::setFilter,
            onRefresh = model::refreshInbox,
            onLoadMore = model::loadMoreInbox,
            onMarkRead = model::markRead,
            onOpenNotification = { notification ->
                model.markRead(notification)
                when (notification.resource?.type) {
                    NotificationResourceTypes.CORRECTIVE_ACTION ->
                        notification.resource?.id?.let { selectedActionId = it }
                    NotificationResourceTypes.OBLIGATION ->
                        notification.resource?.id?.let { obligationId ->
                            onOpenObligation(obligationId)
                            onBack()
                        }
                    else -> if (notification.opensSynchronization) onOpenSynchronization()
                }
            },
            onOpenCorrective = { selectedActionId = it },
            onRefreshCorrective = model::refreshCorrectiveActions,
            onSessionExpired = onSessionExpired
        )
    } else {
        CorrectiveActionRoute(
            repository = repository,
            store = correctiveStore,
            files = correctiveFiles,
            userId = userId,
            actionId = actionId,
            onBack = {
                selectedActionId = null
                model.refreshInbox()
                model.refreshCorrectiveActions()
            },
            onSessionExpired = onSessionExpired
        )
    }
}
