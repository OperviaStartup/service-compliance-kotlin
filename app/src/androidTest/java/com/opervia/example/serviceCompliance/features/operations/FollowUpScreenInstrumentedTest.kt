package com.opervia.example.serviceCompliance.features.operations

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveAction
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveActionState
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveActionStatus
import com.opervia.example.serviceCompliance.features.operations.domain.model.NotificationResource
import com.opervia.example.serviceCompliance.features.operations.domain.model.NotificationResourceTypes
import com.opervia.example.serviceCompliance.features.operations.domain.model.NotificationTypes
import com.opervia.example.serviceCompliance.features.operations.domain.model.OperatorNotification
import com.opervia.example.serviceCompliance.features.operations.presentation.screens.FollowUpScreen
import com.opervia.example.serviceCompliance.features.operations.presentation.screens.CorrectiveActionScreen
import com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel.CorrectiveActionUiState
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveAttentionPhoto
import com.opervia.example.serviceCompliance.features.operations.domain.model.PendingCorrectiveAttention
import com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel.FollowUpSection
import com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel.FollowUpState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FollowUpScreenInstrumentedTest {
    @get:Rule val rule = createComposeRule()

    @Test fun expiredSessionOffersLoginAndBlocksAnUncertainAttentionRetry() {
        var login = false
        val pending = PendingCorrectiveAttention("ca-expired-attempt", 2, "Trabajo realizado",
            listOf(CorrectiveAttentionPhoto("capture.jpg", "image/jpeg", "a".repeat(64),
                "2026-12-03T12:00:00Z", 120)))
        rule.setContent {
            CorrectiveActionScreen(
                state = CorrectiveActionUiState(pending = pending, sessionExpired = true,
                    submitError = "La sesión venció. El envío se conserva."),
                onBack = {}, onRefresh = {}, onDetailsChange = {}, onPreviewPhoto = {},
                onCapture = {}, onRemovePhoto = {}, onSubmit = {}, onRetryPending = {},
                onDiscardPendingAsDraft = {}, onDismissInfo = {}, onPreviewEvidence = { _, _ -> },
                onDismissEvidencePreview = {}, onSessionExpired = { login = true }
            )
        }
        rule.onNodeWithText("Reintentar envío").assertIsNotEnabled()
        rule.onNodeWithText("Iniciar sesión nuevamente").assertIsDisplayed().performClick()
        rule.runOnIdle { assertEquals(true, login) }
    }

    @Test fun inboxShowsUnreadNotificationAndMarksItRead() {
        var marked: String? = null
        val notification = OperatorNotification(
            id = "operator:31",
            type = NotificationTypes.CORRECTIVE_ACTION_ASSIGNED,
            reasonCode = null,
            title = "Acción correctiva asignada",
            resource = NotificationResource(NotificationResourceTypes.CORRECTIVE_ACTION, 77),
            synchronization = null,
            occurredAt = "2026-12-01T12:00:00Z",
            createdAt = "2026-12-01T12:00:01Z",
            read = false,
            readAt = null
        )
        rule.setContent {
            FollowUpScreen(
                state = FollowUpState(
                    notifications = listOf(notification),
                    unreadCount = 1,
                    notificationLoaded = true
                ),
                onBack = {},
                onSection = {},
                onFilter = {},
                onRefresh = {},
                onLoadMore = {},
                onMarkRead = { marked = it.id },
                onOpenNotification = {},
                onOpenCorrective = {},
                onRefreshCorrective = {},
                onSessionExpired = {}
            )
        }

        rule.onNodeWithText("Avisos").assertIsDisplayed()
        rule.onNodeWithText("1 sin leer").assertIsDisplayed()
        rule.onNodeWithText("Acción correctiva asignada").assertIsDisplayed()
        rule.onNodeWithText("Abrir acción correctiva").assertIsDisplayed()
        rule.onNodeWithText("Marcar leída").performClick()
        rule.runOnIdle { assertEquals("operator:31", marked) }
    }

    @Test fun correctiveSectionShowsAssignedActionAndReturnNote() {
        val action = CorrectiveAction(
            id = 77,
            caseId = 10,
            sourceComplianceResultId = 5,
            assigneeId = 8,
            description = "Corregir señalización del almacén",
            targetDate = "2026-12-10",
            timezone = "America/Lima",
            state = CorrectiveActionState.RETURNED,
            status = CorrectiveActionStatus.OVERDUE,
            version = 3,
            createdAt = "2026-12-01T12:00:00Z",
            updatedAt = "2026-12-02T12:00:00Z",
            closedAt = null,
            events = emptyList()
        )
        rule.setContent {
            FollowUpScreen(
                state = FollowUpState(
                    section = FollowUpSection.CORRECTIVE_ACTIONS,
                    correctiveLoaded = true,
                    correctiveActions = listOf(action)
                ),
                onBack = {},
                onSection = {},
                onFilter = {},
                onRefresh = {},
                onLoadMore = {},
                onMarkRead = {},
                onOpenNotification = {},
                onOpenCorrective = {},
                onRefreshCorrective = {},
                onSessionExpired = {}
            )
        }

        rule.onNodeWithText("Corregir señalización del almacén").assertIsDisplayed()
        rule.onNodeWithText("Vencida").assertIsDisplayed()
        rule.onNodeWithText("Ver detalle").assertIsDisplayed()
        rule.onNodeWithText("El supervisor devolvió esta acción. Revisa el motivo y vuelve a enviar tu atención.")
            .assertIsDisplayed()
    }
}
