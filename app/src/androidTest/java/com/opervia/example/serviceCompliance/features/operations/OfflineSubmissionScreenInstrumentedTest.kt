package com.opervia.example.serviceCompliance.features.operations

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opervia.example.serviceCompliance.features.operations.domain.model.*
import com.opervia.example.serviceCompliance.features.operations.presentation.screens.ExecutionProgressScreen
import com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel.FieldState
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfflineSubmissionScreenInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private val detail = ObligationDetail(AssignedObligation(120, "Recepción", "Limpiar", "Centro", "ASSIGNED", "2026-12-02T04:00:00Z"),
        "2026-12-01T13:00:00Z", "America/Lima", listOf(ObligationStep(701, "Limpiar", null, 1)), emptyList(), emptyList())
    private val snapshot = CachedObligationDetail(42, detail, null, "2026-12-01T15:00:00Z")
    private val start = OfflineOperation(OfflineOperationType.START_EXECUTION, obligationId = 120)
    private val step = OfflineOperation(OfflineOperationType.UPDATE_STEP, executionRef = start.clientOperationId,
        stepId = 701, completed = true, expectedVersion = 0)
    private val rows = listOf(QueuedOfflineOperation(1, 42, 120, start, "2026-12-01T15:00:00Z", null),
        QueuedOfflineOperation(2, 42, 120, step, "2026-12-01T15:01:00Z", null))
    private fun state(rows: List<QueuedOfflineOperation> = this.rows): FieldState {
        val local = LocalExecutionProgress.from(snapshot, rows)
        return FieldState(detail = detail, showingCachedDetail = true, offlineQueueAvailable = true, offlineWindowOpen = true,
            offlineRequirementsComplete = snapshot.localRequirementsComplete(local), localProgress = local)
    }

    @Test fun finalSubmissionRequiresTheExistingConfirmationAndSendsTheReviewedNotes() {
        var submissions = 0
        var submittedNotes: String? = null
        compose.setContent { MaterialTheme { ExecutionProgressScreen(state(), { _, _ -> }, {
            submissions++; submittedNotes = it
        }, { _, _, _, _ -> }, {}, {}, { _, _, _ -> }, {}) } }
        compose.onNodeWithText("Notas de la ejecución").performScrollTo().assertIsEnabled().performTextInput("Notas locales")
        compose.onNodeWithText("Enviar ejecución").assertIsEnabled().performClick()
        compose.onNodeWithText("Se guardará el envío en este dispositivo", substring = true).assertExists()
        compose.runOnIdle { assertEquals(0, submissions) }
        compose.onNodeWithText("Seguir revisando").performClick()
        compose.runOnIdle { assertEquals(0, submissions) }
        compose.onNodeWithText("Enviar ejecución").performClick()
        compose.onNodeWithText("Enviar", substring = false).performClick()
        compose.runOnIdle { assertEquals(1, submissions); assertEquals("Notas locales", submittedNotes) }
    }

    @Test fun savedSubmissionIsClearlyPendingAndDisablesStepsReportsNotesAndResubmission() {
        val submit = QueuedOfflineOperation(3, 42, 120, OfflineOperation(OfflineOperationType.SUBMIT_EXECUTION,
            executionRef = start.clientOperationId, expectedVersion = 1, notes = "Revisado"), "2026-12-01T15:02:00Z", null)
        compose.setContent { MaterialTheme { ExecutionProgressScreen(state(rows + submit), { _, _ -> fail("No editar") },
            { fail("No reenviar") }, { _, _, _, _ -> }, { fail("No agregar reporte") }, {}, { _, _, _ -> }, {}) } }
        compose.onAllNodesWithText("Envío pendiente de sincronización").assertCountEquals(2)
        compose.onNode(hasText("Envío pendiente de sincronización") and hasClickAction()).assertIsNotEnabled()
        compose.onNodeWithText("Resultado enviado").assertDoesNotExist()
        compose.onNode(isToggleable()).assertIsNotEnabled()
        compose.onNodeWithText("Reportar impedimento").assertIsNotEnabled()
        compose.onNodeWithText("Notas de la ejecución").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("Revisado").assertExists()
    }

    @Test fun incompleteOrExpiredWorkNeverEnablesTheFinalButton() {
        compose.setContent { MaterialTheme { ExecutionProgressScreen(state().copy(offlineWindowOpen = false),
            { _, _ -> }, { fail("Fuera de plazo") }, { _, _, _, _ -> }, {}, {}, { _, _, _ -> }, {}) } }
        compose.onNodeWithText("Enviar ejecución").assertIsNotEnabled()
    }

    @Test fun oldCacheExplainsThatRequirementsMustBeUpdatedWithoutRemovingLocalProgress() {
        val old = state().copy(detail = detail.copy(evidenceRequirements = null), offlineRequirementsComplete = false)
        compose.setContent { MaterialTheme { ExecutionProgressScreen(old, { _, _ -> }, { fail("Faltan metadatos") },
            { _, _, _, _ -> }, {}, {}, { _, _, _ -> }, {}) } }
        compose.onNodeWithText("Enviar ejecución").assertIsNotEnabled()
        compose.onNodeWithText("Conéctate y actualiza el detalle", substring = true).assertExists()
        compose.onNode(isToggleable()).assertIsOn().assertIsEnabled()
    }

    @Test fun notesAreNotResetWhenTheLocalExecutionReceivesItsConfirmedId() {
        val current=mutableStateOf(state())
        var reviewed:String?=null
        compose.setContent { MaterialTheme { ExecutionProgressScreen(current.value,{ _,_ -> },{reviewed=it},
            { _,_,_,_ -> },{},{},{ _,_,_ -> },{}) } }
        compose.onNodeWithText("Notas de la ejecución").performScrollTo().performTextInput("Notas conservadas")
        compose.runOnIdle {
            current.value=current.value.copy(flow=ExecutionFlow(310,120,42,ExecutionState.IN_PROGRESS,"IN_PROGRESS",null,
                "2026-12-01T15:00:00Z",null,detail.startsAt,detail.obligation.dueAt,"America/Lima",1,true,null,
                listOf(ExecutionStep(701,"Limpiar",null,1,true)),emptyList(),emptyList()),localProgress=null)
        }
        compose.onNodeWithText("Notas conservadas").assertExists()
        compose.onNodeWithText("Enviar ejecución").performClick()
        compose.onNodeWithText("Enviar",substring=false).performClick()
        compose.runOnIdle { assertEquals("Notas conservadas",reviewed) }
    }
}
