package com.opervia.example.serviceCompliance.features.operations

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opervia.example.serviceCompliance.features.operations.domain.model.*
import com.opervia.example.serviceCompliance.features.operations.presentation.screens.ExceptionReportScreen
import com.opervia.example.serviceCompliance.features.operations.presentation.screens.ExecutionProgressScreen
import com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel.FieldState
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfflineExceptionScreenInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private val detail = ObligationDetail(AssignedObligation(120, "Recepción", "Limpiar", "Centro local", "ASSIGNED",
        "2026-12-02T04:00:00Z"), "2026-12-01T13:00:00Z", "America/Lima",
        listOf(ObligationStep(701, "Preparar el área", null, 1)), listOf(ObligationPhotoRequirement(801, "Piso limpio", null, 1)))
    private val snapshot = CachedObligationDetail(42, detail, null, "2026-12-01T15:00:00Z")
    private val start = OfflineOperation(OfflineOperationType.START_EXECUTION, obligationId = 120)
    private val photo = OfflineOperation(OfflineOperationType.ATTACH_EVIDENCE, executionRef = start.clientOperationId,
        photoRequirementId = 801, capturedAt = "2026-12-01T15:00:00Z", expectedVersion = 0, fileKey = "photo.png")
    private val rows = listOf(QueuedOfflineOperation(1, 42, 120, start, "2026-12-01T15:00:00Z", null),
        QueuedOfflineOperation(2, 42, 120, photo, "2026-12-01T15:01:00Z", OfflineFileReference(
            "user-42/obligation-120/photo.jpg", EvidenceType.PHOTO, "image/png", "a".repeat(64), 100)))
    private fun state() = FieldState(detail = detail, showingCachedDetail = true, offlineQueueAvailable = true,
        offlineWindowOpen = true, localProgress = LocalExecutionProgress.from(snapshot, rows))

    @Test fun existingFormUsesTheLocalPhotoUuidWithoutInventingAnEvidenceOrExecutionId() {
        var submittedRefs: List<UUID>? = null
        compose.setContent { MaterialTheme { ExceptionReportScreen(state(), { reason, text, step, ids, refs ->
            assertEquals(ExceptionReason.AREA_CLOSED, reason)
            assertEquals("Puerta cerrada", text)
            assertNull(step)
            assertTrue(ids.isEmpty())
            submittedRefs = refs
        }, {}) } }
        compose.onNodeWithText("Guardar impedimento en dispositivo").assertIsNotEnabled()
        compose.onNodeWithText("Detalle del impedimento").performScrollTo().performTextInput("Puerta cerrada")
        compose.onNodeWithText("Piso limpio · Pendiente de sincronización").performScrollTo()
        compose.onNode(isToggleable()).performClick()
        compose.onNodeWithText("Guardar impedimento en dispositivo").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(listOf(photo.clientOperationId), submittedRefs) }
    }

    private fun saved() = QueuedOfflineOperation(3, 42, 120, OfflineOperation(OfflineOperationType.REPORT_EXCEPTION,
        executionRef = start.clientOperationId, expectedVersion = 1, reason = ExceptionReason.MISSING_SUPPLIES,
        description = "Faltan paños", evidenceRefs = listOf(photo.clientOperationId)), "2026-12-01T15:02:00Z", null)

    @Test fun localConfirmationExplicitlyRemainsPendingAndDoesNotOfferASecondSubmission() {
        compose.setContent { MaterialTheme {
            ExceptionReportScreen(state().copy(localReportedException = saved()), { _, _, _, _, _ -> fail("No reenviar") }, {})
        } }
        compose.onNodeWithText("Impedimento guardado").assertExists()
        compose.onNodeWithText("Registro pendiente de sincronización").assertExists()
        compose.onNodeWithText("Registro confirmado").assertDoesNotExist()
        compose.onNodeWithText("Guardar impedimento en dispositivo").assertDoesNotExist()
        compose.onNodeWithText("Faltan paños").assertExists()
    }

    @Test fun savedReportAppearsInActivityWhileStepsRemainEditableAndFinalSubmissionDisabled() {
        val state = state().copy(localProgress = LocalExecutionProgress.from(snapshot, rows + saved()))
        compose.setContent { MaterialTheme {
            ExecutionProgressScreen(state, { _, _ -> }, {}, { _, _, _, _ -> }, {}, {}, { _, _, _ -> }, {})
        } }
        compose.onNodeWithText("Faltan paños").assertExists()
        compose.onAllNodesWithText("Pendiente de sincronización", substring = true).onFirst().assertExists()
        compose.onNode(isToggleable()).assertIsEnabled()
        compose.onNodeWithText("Reportar impedimento").assertIsEnabled()
        compose.onNodeWithText("Enviar ejecución").assertIsNotEnabled()
    }

    @Test fun expiredWindowKeepsTheReportFormReadOnly() {
        compose.setContent { MaterialTheme {
            ExceptionReportScreen(state().copy(offlineWindowOpen = false), { _, _, _, _, _ -> fail("Fuera de plazo") }, {})
        } }
        compose.onNodeWithText("Guardar impedimento en dispositivo").assertIsNotEnabled()
        compose.onNodeWithText("Detalle del impedimento").assertIsNotEnabled()
    }

    @Test fun selectedLocalPhotoAndDescriptionSurviveTheAssignmentOfTheServerExecutionId() {
        val current=mutableStateOf(state())
        var ids:List<Long>?=null;var refs:List<UUID>?=null
        compose.setContent { MaterialTheme { ExceptionReportScreen(current.value,{ _,text,_,confirmed,pending ->
            assertEquals("Falta acceso",text);ids=confirmed;refs=pending
        },{}) } }
        compose.onNodeWithText("Detalle del impedimento").performScrollTo().performTextInput("Falta acceso")
        compose.onNodeWithText("Piso limpio · Pendiente de sincronización").performScrollTo()
        compose.onNode(isToggleable()).performClick()
        compose.runOnIdle {
            val flow=ExecutionFlow(310,120,42,ExecutionState.IN_PROGRESS,"IN_PROGRESS",null,"2026-12-01T15:00:00Z",null,
                detail.startsAt,detail.obligation.dueAt,"America/Lima",1,true,null,
                listOf(ExecutionStep(701,"Preparar el área",null,1,false)),
                listOf(ExecutionPhotoRequirement(801,"Piso limpio",null,1,901,"/api/v1/evidence/901/content")),emptyList())
            current.value=current.value.copy(flow=flow,localProgress=null,confirmedLocalEvidence=mapOf(photo.clientOperationId to 901L))
        }
        compose.onNodeWithText("Guardar impedimento en dispositivo").assertIsEnabled().performClick()
        compose.runOnIdle { org.junit.Assert.assertEquals(listOf(901L),ids);org.junit.Assert.assertEquals(emptyList<UUID>(),refs) }
    }
}
