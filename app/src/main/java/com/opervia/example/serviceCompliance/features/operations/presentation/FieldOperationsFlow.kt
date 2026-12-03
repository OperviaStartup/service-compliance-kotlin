package com.opervia.example.serviceCompliance.features.operations.presentation

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.delay
import com.opervia.example.serviceCompliance.features.operations.presentation.navigation.FieldNavigation
import com.opervia.example.serviceCompliance.features.operations.presentation.theme.FieldTheme
import com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel.FieldViewModel
import com.opervia.example.serviceCompliance.features.operations.domain.model.ExecutionRecord
import com.opervia.example.serviceCompliance.features.operations.domain.model.ExecutionState
import com.opervia.example.serviceCompliance.features.operations.presentation.components.*
import com.opervia.example.serviceCompliance.features.operations.data.LocalFieldOperationsStore
import com.opervia.example.serviceCompliance.features.operations.domain.repository.OperationsRepository
import com.opervia.example.serviceCompliance.features.operations.domain.repository.OfflineOperationStore
import com.opervia.example.serviceCompliance.features.operations.presentation.screens.dateLabel

@Composable
fun FieldOperationsFlow(model: FieldViewModel, onExit: () -> Unit, onExecutionRegistered: (ExecutionRecord) -> Unit,
    repository: OperationsRepository, localStore: LocalFieldOperationsStore, userId: Long, obligationId: Long,
    onRefresh: () -> Unit = model::refresh, offlineStore: OfflineOperationStore? = null) {
    val state by model.state.collectAsStateWithLifecycle()
    LaunchedEffect(state.execution?.id) { state.execution?.let(onExecutionRegistered) }
    val nav = rememberNavController()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                delay(30_000)
                if (!model.state.value.busy) {
                    model.refresh()
                }
            }
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { model.refresh() }
    FieldTheme {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Scaffold(
                modifier = Modifier.widthIn(max = 600.dp).fillMaxSize(),
                containerColor = Color.Transparent
            ) { padding ->
                Column(
                    Modifier.fillMaxSize()
                        .padding(padding)
                        .consumeWindowInsets(padding)
                        .imePadding()
                        .padding(horizontal = 16.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { if (!nav.popBackStack()) onExit() }, modifier = Modifier.semantics { contentDescription = "Volver" }) {
                            FieldIcon(FieldSymbol.Back, tint = MaterialTheme.colorScheme.onSurface)
                        }
                        Column(Modifier.weight(1f)) {
                            Text("SERVICE COMPLIANCE", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            Text("Mi trabajo", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        }
                        IconButton(onClick = onRefresh, enabled = !state.busy, modifier = Modifier.semantics { contentDescription = "Actualizar avance" }) {
                            FieldIcon(FieldSymbol.Refresh)
                        }
                    }
                    if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (state.showingCachedDetail || state.localProgress != null) {
                        InfoNote("Copia guardada${state.detailSavedAt?.let { " · ${dateLabel(it)}" }.orEmpty()}. " +
                            when {
                                state.localProgress == null && state.flow?.state == ExecutionState.SUBMITTED -> "Envío confirmado por el servidor; disponible para consulta."
                                state.localProgress?.blockedReason != null -> state.localProgress!!.blockedReason!!
                                state.localProgress != null -> "Avance local: ${state.localProgress!!.pendingCount} operaciones pendientes de sincronización."
                                state.canEditSteps || state.canStartOffline -> "Puedes guardar el inicio y los pasos en este dispositivo; quedan pendientes de sincronización."
                                else -> "Solo lectura; conéctate y actualiza para registrar avances."
                            })
                    }
                    state.detailCacheWarning?.let { InfoNote(it, warning = true) }
                    state.error?.let { error ->
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                            Column(Modifier.padding(14.dp)) {
                                Text(error, color = MaterialTheme.colorScheme.error)
                                if (state.sessionExpired) TextButton(onClick = onExit) { Text("Regresar") }
                            }
                        }
                    }
                    FieldNavigation(model, state, nav, onExit, repository, localStore, userId, obligationId, Modifier.weight(1f), offlineStore)
                }
            }
        }
    }
}
