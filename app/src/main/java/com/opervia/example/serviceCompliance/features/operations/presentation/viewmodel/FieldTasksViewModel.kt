package com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opervia.example.serviceCompliance.features.operations.data.LocalFieldOperationsStore
import com.opervia.example.serviceCompliance.features.operations.domain.repository.OperationsRepository
import com.opervia.example.serviceCompliance.features.operations.domain.model.AssignedObligation
import com.opervia.example.serviceCompliance.features.operations.domain.model.OperationsFailure
import com.opervia.example.serviceCompliance.features.operations.domain.model.OperationsFailureKind
import com.opervia.example.serviceCompliance.features.operations.domain.model.ExecutionRecord
import com.opervia.example.serviceCompliance.features.operations.domain.model.OfflineSyncSummary
import com.opervia.example.serviceCompliance.features.operations.domain.model.OfflineSyncOutcome
import com.opervia.example.serviceCompliance.features.operations.domain.repository.OfflineOperationStore
import com.opervia.example.serviceCompliance.features.operations.domain.repository.OfflineSyncStore
import com.opervia.example.serviceCompliance.features.operations.domain.repository.OperatorSynchronizer
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.Instant

data class FieldTasksState(
    val obligations: List<AssignedObligation> = emptyList(),
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val error: String? = null,
    val sessionExpired: Boolean = false,
    val showingStaleData: Boolean = false,
    val synchronizing: Boolean = false,
    val lastSyncAt: Instant? = null,
    val syncError: String? = null,
    val cacheError: String? = null,
    val syncQueueReady: Boolean = false,
    val syncSummary: OfflineSyncSummary = OfflineSyncSummary(),
    val syncConfirmedRecords: List<ExecutionRecord>? = null
)

class FieldTasksViewModel(
    private val repository: OperationsRepository,
    private val localStore: LocalFieldOperationsStore,
    private val userId: Long,
    private val offlineStore: OfflineOperationStore? = null,
    private val syncStore: OfflineSyncStore? = null,
    private val synchronizer: OperatorSynchronizer? = null
) : ViewModel() {
    private val mutable = MutableStateFlow(FieldTasksState(loading = true))
    val state = mutable.asStateFlow()
    private var cacheReady = false

    init {
        viewModelScope.launch {
            offlineStore?.syncChanges(userId)?.catch { error ->
                if (error is CancellationException) throw error
                mutable.value = mutable.value.copy(syncQueueReady = false, syncError = "No se pudo consultar el estado de sincronización.")
            }?.collect {
                try { loadSyncSummary() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { mutable.value = mutable.value.copy(syncQueueReady = false, syncError = "No se pudo consultar la cola guardada.") }
            }
        }
        viewModelScope.launch {
            try {
                val cachedObligations = localStore.loadObligations(userId)
                mutable.value = mutable.value.copy(
                    obligations = cachedObligations,
                    loaded = cachedObligations.isNotEmpty(),
                    showingStaleData = cachedObligations.isNotEmpty(),
                    loading = false
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutable.value = mutable.value.copy(
                    loading = false,
                    cacheError = "No se pudieron recuperar las tareas guardadas en este dispositivo."
                )
            }
            cacheReady = true
            refresh()
        }
    }

    fun refresh() {
        if (!cacheReady || mutable.value.loading || mutable.value.synchronizing) return
        viewModelScope.launch {
            mutable.value = mutable.value.copy(loading = true, error = null)
            try {
                val cachedObligations = cacheObligations(repository.assignedObligations())
                mutable.value = mutable.value.copy(
                    obligations = cachedObligations,
                    loaded = true,
                    error = null,
                    sessionExpired = false,
                    showingStaleData = false
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val failure = error as? OperationsFailure
                val message = when (failure?.kind) {
                    OperationsFailureKind.UNAUTHENTICATED -> "La sesión venció. Inicia sesión nuevamente."
                    OperationsFailureKind.FORBIDDEN -> "Tu cuenta no tiene acceso a las obligaciones del operario."
                    else -> error.message ?: "No se pudieron consultar tus obligaciones. Comprueba la conexión e inténtalo de nuevo."
                }
                mutable.value = mutable.value.copy(
                    error = message,
                    sessionExpired = failure?.kind == OperationsFailureKind.UNAUTHENTICATED,
                    showingStaleData = mutable.value.loaded &&
                        (failure == null || failure.kind == OperationsFailureKind.SERVER)
                )
            } finally {
                mutable.value = mutable.value.copy(loading = false)
            }
        }
    }

    /** Envía la cola propia antes de actualizar los registros confirmados. */
    fun synchronize(records: List<ExecutionRecord>) {
        if (mutable.value.loading || mutable.value.synchronizing) return
        viewModelScope.launch {
            mutable.value = mutable.value.copy(synchronizing = true, syncError = null)
            try {
                synchronizer?.synchronize(userId)?.let { result ->
                    if (result.authenticationRequired) throw OperationsFailure(OperationsFailureKind.UNAUTHENTICATED, "Inicia sesión con la cuenta propietaria para sincronizar. El trabajo local se conserva.")
                    if (result.retry) throw OperationsFailure(OperationsFailureKind.SERVER, "Quedan operaciones sin confirmar. Se reintentará con conexión; el trabajo local se conserva.")
                }
                val obligations = cacheObligations(repository.assignedObligations())
                records.forEach { record ->
                    repository.execution(record.id)
                    repository.evidence(record.id)
                }
                mutable.value = mutable.value.copy(
                    obligations = obligations,
                    loaded = true,
                    lastSyncAt = Instant.now()
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutable.value = mutable.value.copy(syncError = error.message ?: "No se pudo verificar la sincronización.")
            } finally {
                if (offlineStore != null && syncStore != null) {
                    try { loadSyncSummary() }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { mutable.value = mutable.value.copy(syncQueueReady = false) }
                }
                mutable.value = mutable.value.copy(synchronizing = false)
            }
        }
    }

    private suspend fun loadSyncSummary() {
        val operations = offlineStore?.operations(userId).orEmpty()
        val receipts = syncStore?.receipts(userId).orEmpty()
        val activeReceipts = operations.mapNotNull { it.sync }
        val summary = OfflineSyncSummary(
            pending = operations.count { it.sync?.outcome != OfflineSyncOutcome.SYNCED },
            retryable = activeReceipts.count { it.outcome == OfflineSyncOutcome.RETRYABLE && it.code != "LOCAL_REQUEST_PENDING" },
            attention = activeReceipts.count { it.outcome == OfflineSyncOutcome.REQUIRES_ATTENTION },
            confirmed = receipts.count { it.outcome == OfflineSyncOutcome.SYNCED },
            awaitingReconciliation = operations.count { it.sync?.outcome == OfflineSyncOutcome.SYNCED },
            codes = activeReceipts.filter { it.outcome != OfflineSyncOutcome.SYNCED }.map { it.code }.distinct())
        mutable.value = mutable.value.copy(syncQueueReady = true, syncSummary = summary,
            syncConfirmedRecords = localStore.loadExecutions(userId))
        if (receipts.any { it.reconciled }) {
            mutable.value = mutable.value.copy(obligations = localStore.loadObligations(userId))
        }
    }

    private suspend fun cacheObligations(obligations: List<AssignedObligation>): List<AssignedObligation> = try {
        localStore.saveObligations(userId, obligations).also {
            mutable.value = mutable.value.copy(cacheError = null)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        mutable.value = mutable.value.copy(
            cacheError = "Las tareas se cargaron, pero no se pudieron guardar localmente."
        )
        obligations
    }
}
