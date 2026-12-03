package com.opervia.example.serviceCompliance.features.operations

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opervia.example.serviceCompliance.features.operations.domain.model.AssignedObligation
import com.opervia.example.serviceCompliance.features.operations.presentation.screens.FieldTasksContent
import com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel.FieldTasksState
import java.time.Instant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TaskAvailabilityScreenTest {
    @get:Rule val compose = createComposeRule()
    private val now = Instant.parse("2026-12-03T15:00:00Z")
    private fun task(id: Long, title: String, status: String, dueAt: String) =
        AssignedObligation(id, title, "Seguir las instrucciones", "Centro local", status, dueAt)

    private fun show(tasks: List<AssignedObligation>, cached: Boolean = false) {
        compose.setContent {
            FieldTasksContent(
                state = FieldTasksState(obligations = tasks, loaded = true, showingStaleData = cached),
                fullName = "Operario", executionHistory = emptyList(), localHistoryWarning = null,
                onOpenObligation = {}, onLogout = {}, onSynchronize = {}, onRefresh = {},
                historyContent = {}, now = now
            )
        }
    }

    @Test fun homeShowsTodaysWorkAndWorkSeparatesExpiredFromPending() {
        show(listOf(
            task(1, "Recepción de hoy", "ASSIGNED", "2026-12-04T04:55:00Z"),
            task(2, "Pasillo de hoy", "ASSIGNED", "2026-12-04T04:55:00Z"),
            task(3, "Actividad vencida", "OVERDUE", "2026-12-02T04:55:00Z"),
            task(4, "Actividad enviada", "SUBMITTED", "2026-12-02T04:55:00Z")
        ))
        compose.onNodeWithText("Recepción de hoy").assertExists()
        compose.onNodeWithText("Después").assertExists()
        compose.onNodeWithText("Pasillo de hoy").assertExists()
        compose.onNodeWithText("Actividad vencida").assertDoesNotExist()

        compose.onNodeWithText("Trabajo").performClick()
        compose.onNodeWithText("Pendientes 2").performClick()
        compose.onNodeWithText("Actividad vencida").assertDoesNotExist()
        compose.onNodeWithText("Vencidas 1").performScrollTo().performClick()
        compose.onNodeWithText("Actividad vencida").assertExists()
        compose.onNodeWithText("Vencida").assertExists()
        compose.onNodeWithText("Recepción de hoy").assertDoesNotExist()
        compose.onNodeWithText("Completadas 1").performScrollTo().performClick()
        compose.onNodeWithText("Actividad enviada").assertExists()
        compose.onNodeWithText("Vencida").assertDoesNotExist()
    }

    @Test fun anExpiredCachedExecutionIsNotOfferedOnHomeAsCurrentWork() {
        show(listOf(task(1, "Avance guardado vencido", "IN_PROGRESS", "2026-12-02T04:55:00Z")), cached = true)
        compose.onNodeWithText("No hay actividades para hoy").assertExists()
        compose.onNodeWithText("Avance guardado vencido").assertDoesNotExist()
        compose.onNodeWithText("Trabajo").performClick()
        compose.onNodeWithText("Pendientes 0").assertExists()
        compose.onNodeWithText("Vencidas 1").performScrollTo().performClick()
        compose.onNodeWithText("Avance guardado vencido").assertExists()
        compose.onNodeWithText("Inicio").performClick()
        compose.onNodeWithText("No hay actividades para hoy").assertExists()
    }
}
