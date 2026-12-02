package com.opervia.example.serviceCompliance.features.operations

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opervia.example.serviceCompliance.features.operations.domain.model.*
import com.opervia.example.serviceCompliance.features.operations.presentation.screens.DetailScreen
import com.opervia.example.serviceCompliance.features.operations.presentation.screens.ExecutionProgressScreen
import com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel.FieldState
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfflineExecutionScreenInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    private fun snapshot() = CachedObligationDetail(42,
        ObligationDetail(AssignedObligation(120, "Recepción", "Limpiar la recepción", "Centro local",
            "ASSIGNED", "2026-12-02T04:00:00Z"), "2026-12-01T13:00:00Z", "America/Lima",
            listOf(ObligationStep(701, "Preparar el área", "Señalizar", 1)),
            listOf(ObligationPhotoRequirement(801, "Piso limpio", "Mostrar el piso seco", 1))), null,
        "2026-12-01T15:00:00Z")

    private fun state() = FieldState(detail = snapshot().detail, showingCachedDetail = true,
        offlineQueueAvailable = true, queueReady = true, offlineWindowOpen = true)

    @Test
    fun downloadedDetailUsesTheExistingStartButtonOffline() {
        var starts = 0
        compose.setContent {
            MaterialTheme { DetailScreen(state(), { starts++ }, { fail("Todavía no existe ejecución") }) }
        }
        compose.onNodeWithText("Iniciar actividad").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, starts) }
        compose.onNodeWithText("Pasos de la actividad").assertExists()
        compose.onNodeWithText("Requisitos fotográficos").assertExists()
    }

    @Test
    fun localStartEnablesStepsPhotosAndReportsWhileSubmissionRemainsDisabled() {
        val start = OfflineOperation(OfflineOperationType.START_EXECUTION, obligationId = 120)
        val queued = QueuedOfflineOperation(1, 42, 120, start, "2026-12-01T15:00:00Z", null)
        val state = state().copy(localProgress = LocalExecutionProgress.from(snapshot(), listOf(queued)))
        var change: Pair<Long, Boolean>? = null
        compose.setContent {
            MaterialTheme {
                ExecutionProgressScreen(state, { id, completed -> change = id to completed },
                    { fail("No debe enviar") }, { _, _, _, _ -> },
                    { fail("No debe reportar") }, { fail("No debe abrir evidencia") },
                    { _, _, _ -> }, {})
            }
        }
        compose.onNodeWithText("Actividad en ejecución").assertExists()
        compose.onNode(isToggleable()).assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(701L to true, change) }
        compose.onNodeWithText("Enviar ejecución").assertIsNotEnabled()
        compose.onNodeWithText("Reportar impedimento").assertIsEnabled()
        compose.onNodeWithText("Tomar fotografía").assertIsEnabled()
    }

    @Test fun pendingPhotoOpensItsLocalOperationAndNeverLooksServerConfirmed() {
        val start = OfflineOperation(OfflineOperationType.START_EXECUTION, obligationId = 120)
        val photo = OfflineOperation(OfflineOperationType.ATTACH_EVIDENCE, executionRef = start.clientOperationId,
            photoRequirementId = 801, capturedAt = "2026-12-01T15:00:00Z", expectedVersion = 0, fileKey = "capture.png")
        val rows = listOf(QueuedOfflineOperation(1, 42, 120, start, "2026-12-01T15:00:00Z", null),
            QueuedOfflineOperation(2, 42, 120, photo, "2026-12-01T15:01:00Z", OfflineFileReference(
                "user-42/obligation-120/capture.jpg", EvidenceType.PHOTO, "image/png", "a".repeat(64), 100)))
        var opened: java.util.UUID? = null
        compose.setContent { MaterialTheme {
            ExecutionProgressScreen(state().copy(localProgress = LocalExecutionProgress.from(snapshot(), rows)),
                { _, _ -> }, {}, { _, _, serverId, localId -> assertNull(serverId); opened = localId }, {}, {}, { _, _, _ -> }, {})
        } }
        compose.onNodeWithText("Guardada en dispositivo · Pendiente de sincronización").assertExists()
        compose.onNodeWithText("Adjuntada").assertDoesNotExist()
        compose.onNodeWithText("Ver fotografía").performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(photo.clientOperationId, opened) }
        compose.onNodeWithText("Enviar ejecución").assertIsNotEnabled()
    }
}
