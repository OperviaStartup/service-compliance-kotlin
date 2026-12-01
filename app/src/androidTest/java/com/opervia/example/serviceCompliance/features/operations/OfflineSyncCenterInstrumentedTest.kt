package com.opervia.example.serviceCompliance.features.operations

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opervia.example.serviceCompliance.features.operations.domain.model.OfflineSyncSummary
import com.opervia.example.serviceCompliance.features.operations.presentation.components.Page
import com.opervia.example.serviceCompliance.features.operations.presentation.screens.SyncCenterScreen
import com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel.FieldTasksState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfflineSyncCenterInstrumentedTest {
    @get:Rule val compose=createComposeRule()
    @Test fun summaryUsesRealCountsAndSeparatesRetryFromAttention() {
        val state=FieldTasksState(syncQueueReady=true,syncSummary=OfflineSyncSummary(3,1,1,2,1,listOf("VERSION_CONFLICT")))
        compose.setContent { MaterialTheme { Page { SyncCenterScreen(state,emptyList(),emptyList(),{}) } } }
        compose.onNodeWithText("Pendientes por enviar: 3").assertExists()
        compose.onNodeWithText("1 pendientes de reintento · 1 requieren revisión · 2 operaciones confirmadas").assertExists()
        compose.onNodeWithText("El avance del servidor cambió.",substring=true).assertExists()
        compose.onNodeWithText("Pendientes por enviar: 0").assertDoesNotExist()
        compose.onNodeWithText("No hay cola sin conexión",substring=true).assertDoesNotExist()
    }
    @Test fun unknownQueueIsNeverPresentedAsZeroPendingOperations() {
        compose.setContent { MaterialTheme { Page { SyncCenterScreen(FieldTasksState(),emptyList(),emptyList(),{}) } } }
        compose.onNodeWithText("Consultando cola guardada…").assertExists()
        compose.onNodeWithText("Pendientes por enviar: 0").assertDoesNotExist()
    }
}
