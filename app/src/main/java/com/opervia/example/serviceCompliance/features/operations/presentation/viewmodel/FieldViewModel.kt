package com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opervia.example.serviceCompliance.features.operations.domain.repository.FieldOperationsStore
import com.opervia.example.serviceCompliance.features.operations.domain.repository.OperationsRepository
import com.opervia.example.serviceCompliance.features.operations.domain.repository.OfflineOperationStore
import com.opervia.example.serviceCompliance.features.operations.domain.model.LocalExecutionProgress
import com.opervia.example.serviceCompliance.features.operations.domain.model.offlineWindowOpen
import com.opervia.example.serviceCompliance.features.operations.domain.model.AssignedObligation
import com.opervia.example.serviceCompliance.features.operations.domain.model.EvidenceRecord
import com.opervia.example.serviceCompliance.features.operations.domain.model.EvidenceType
import com.opervia.example.serviceCompliance.features.operations.domain.model.ExecutionRecord
import com.opervia.example.serviceCompliance.features.operations.domain.model.ExecutionResult
import com.opervia.example.serviceCompliance.features.operations.domain.model.OperationsFailure
import com.opervia.example.serviceCompliance.features.operations.domain.model.OperationsFailureKind
import com.opervia.example.serviceCompliance.features.operations.domain.model.ObligationDetail
import com.opervia.example.serviceCompliance.features.operations.domain.model.ExecutionFlow
import com.opervia.example.serviceCompliance.features.operations.domain.model.ExecutionState
import com.opervia.example.serviceCompliance.features.operations.domain.model.PendingExecutionSubmission
import com.opervia.example.serviceCompliance.features.operations.domain.model.ExceptionReason
import com.opervia.example.serviceCompliance.features.operations.domain.model.ExecutionException
import com.opervia.example.serviceCompliance.features.operations.domain.model.PendingExceptionReport
import com.opervia.example.serviceCompliance.features.operations.domain.model.CachedObligationDetail
import com.opervia.example.serviceCompliance.features.operations.domain.model.OfflineExceptionReport
import com.opervia.example.serviceCompliance.features.operations.domain.model.QueuedOfflineOperation
import com.opervia.example.serviceCompliance.features.operations.domain.model.OfflineExecutionSubmission
import com.opervia.example.serviceCompliance.features.operations.domain.model.localRequirementsComplete
import com.opervia.example.serviceCompliance.features.operations.domain.model.PhotoDraft
import com.opervia.example.serviceCompliance.features.operations.domain.model.PhotoKind
import com.opervia.example.serviceCompliance.features.operations.domain.repository.PhotoFiles
import java.io.IOException
import java.time.Clock
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class FieldState(
    val detail: ObligationDetail? = null,
    val flow: ExecutionFlow? = null,
    val flowConfirmed: Boolean = false,
    val pendingSubmission: PendingExecutionSubmission? = null,
    val pendingException: PendingExceptionReport? = null,
    val reportedException: ExecutionException? = null,
    val execution: ExecutionRecord? = null,
    val evidence: List<EvidenceRecord> = emptyList(),
    val busy: Boolean = false,
    val error: String? = null,
    val sessionExpired: Boolean = false,
    val submissionUncertain: Boolean = false,
    val localPersistenceWarning: String? = null,
    val showingCachedDetail: Boolean = false,
    val detailSavedAt: String? = null,
    val detailCacheWarning: String? = null,
    val localProgress: LocalExecutionProgress? = null,
    val offlineQueueAvailable: Boolean = false,
    val queueReady: Boolean = true,
    val offlineWindowOpen: Boolean = false,
    val localReportedException: QueuedOfflineOperation? = null,
    val offlineRequirementsComplete: Boolean = false,
    val confirmedLocalEvidence: Map<UUID, Long> = emptyMap()
) {
    val obligation: AssignedObligation? get() = detail?.obligation
    val canUseOnlineActions: Boolean get() = !showingCachedDetail && localProgress == null && flowConfirmed &&
        queueReady && flow?.canEdit == true && flow.state == ExecutionState.IN_PROGRESS &&
        !busy && !sessionExpired && pendingSubmission == null && pendingException == null
    val hasExecution: Boolean get() = flow != null || execution != null || localProgress?.startOperationId != null
    val canStartOffline: Boolean get() = showingCachedDetail && offlineQueueAvailable && queueReady && offlineWindowOpen &&
        !hasExecution && obligation?.status == "ASSIGNED" && detail?.steps?.isNotEmpty() == true &&
        pendingSubmission == null && pendingException == null && !sessionExpired
    val canSubmitOffline: Boolean get() = offlineQueueAvailable && queueReady && offlineWindowOpen && offlineRequirementsComplete &&
        (showingCachedDetail || localProgress != null) && hasExecution && localProgress?.blockedReason == null && localProgress?.submission == null &&
        !busy && !sessionExpired && pendingSubmission == null && pendingException == null
    val canEditSteps: Boolean get() = localProgress?.submission == null && (canUseOnlineActions || (offlineQueueAvailable && queueReady && offlineWindowOpen &&
        (showingCachedDetail || localProgress != null) && (flow != null || localProgress?.startOperationId != null) &&
        localProgress?.blockedReason == null && !busy && !sessionExpired && pendingSubmission == null && pendingException == null))
}

class FieldViewModel(
    private val repository: OperationsRepository,
    private val obligationId: Long,
    initialExecution: ExecutionRecord?,
    private val localStore: FieldOperationsStore,
    private val userId: Long,
    private val offlineMode: Boolean = false,
    private val offlineStore: OfflineOperationStore? = null,
    private val clock: Clock = Clock.systemUTC(),
    private val photoFiles: PhotoFiles? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : ViewModel() {
    private val mutable = MutableStateFlow(FieldState(execution = initialExecution, queueReady = offlineStore == null))
    val state = mutable.asStateFlow()
    private var offlineReportAttempt: OfflineExceptionReport? = null
    private var offlineSubmitAttempt: OfflineExecutionSubmission? = null

    init {
        refresh()
        viewModelScope.launch {
            state.first { !it.busy }
            offlineStore?.syncChanges(userId)?.catch { error ->
                if (error is CancellationException) throw error
                mutable.value = mutable.value.copy(queueReady = false, detailCacheWarning = "No se pudo consultar el estado de sincronización.")
            }?.collect {
                state.first { !it.busy }
                try {
                    val latest = localStore.cachedDetail(userId, obligationId)
                    val pending = offlineStore.operations(userId, obligationId)
                    if ((mutable.value.detailSavedAt != null && latest?.savedAt != mutable.value.detailSavedAt) ||
                        pending.any { it.sync != null } || (mutable.value.localProgress != null && pending.isEmpty())) restoreCachedDetail()
                }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) {
                    mutable.value = mutable.value.copy(queueReady = false,
                        detailCacheWarning = "Actualiza el avance para recuperar el resultado de la sincronización.")
                }
            }
        }
    }

    fun refreshAfterEvidence() {
        viewModelScope.launch {
            state.first { !it.busy }
            refresh()
        }
    }

    fun refresh() = runOperation(requiresConnection = false) {
        mutable.value = mutable.value.copy(flowConfirmed = false)
        if (offlineMode) {
            restoreCachedDetail()
            return@runOperation
        }
        try {
            val detail = repository.obligationDetail(obligationId)
            check(detail.obligation.id == obligationId) { "El detalle no corresponde a la actividad solicitada." }
            mutable.value = mutable.value.copy(detail = detail, sessionExpired = false, showingCachedDetail = false)
            if (detail.startsAt != null) {
                val pending = localStore.pendingSubmission(userId, obligationId)
                mutable.value = mutable.value.copy(pendingSubmission = pending,
                    pendingException = localStore.pendingException(userId, obligationId))
                val current = repository.currentExecution(obligationId)
                if (current != null) applyFlow(current)
                else {
                    mutable.value = mutable.value.copy(flow = null, execution = null, flowConfirmed = true)
                    persistDetail(detail, null)
                }
            } else {
                mutable.value = mutable.value.copy(flow = null, flowConfirmed = true)
                persistDetail(detail, null)
            }
        } catch (failure: OperationsFailure) {
            mutable.value = mutable.value.copy(flowConfirmed = false)
            if (failure.cause is IOException && restoreCachedDetail()) return@runOperation
            if (failure.kind in setOf(
                    OperationsFailureKind.UNAUTHENTICATED,
                    OperationsFailureKind.FORBIDDEN,
                    OperationsFailureKind.NOT_FOUND
                )) {
                clearUnavailableDetail()
                removeCachedDetail()
            }
            throw failure
        }
    }

    private suspend fun restoreCachedDetail(): Boolean {
        val snapshot = try {
            localStore.cachedDetail(userId, obligationId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            mutable.value = mutable.value.copy(detailCacheWarning = "No se pudo leer el detalle guardado en este dispositivo.")
            null
        }
        if (snapshot == null || !snapshot.belongsTo(userId, obligationId)) {
            if (offlineMode) {
                clearUnavailableDetail()
                mutable.value = mutable.value.copy(error = "Esta actividad aún no tiene un detalle descargado. Ábrela con conexión para guardarlo.")
            }
            return false
        }
        mutable.value = mutable.value.copy(detail = snapshot.detail, flow = snapshot.flow,
            execution = snapshot.flow?.confirmedRecord(), flowConfirmed = false, showingCachedDetail = true,
            detailSavedAt = snapshot.savedAt, sessionExpired = false,
            pendingSubmission = localStore.pendingSubmission(userId, obligationId),
            pendingException = localStore.pendingException(userId, obligationId))
        refreshLocalProgress(snapshot)
        return true
    }

    private suspend fun refreshLocalProgress(snapshot: CachedObligationDetail) {
        val queue = offlineStore ?: return
        mutable.value = mutable.value.copy(queueReady = false, offlineQueueAvailable = false)
        val pending = queue.operations(userId, obligationId)
        val progress = LocalExecutionProgress.from(snapshot, pending)
        val confirmedReport = mutable.value.localReportedException?.let { local ->
            snapshot.flow?.exceptions?.firstOrNull { it.operationId == local.operation.clientOperationId.toString() }
        }
        mutable.value = mutable.value.copy(localProgress = progress, offlineRequirementsComplete = snapshot.localRequirementsComplete(progress),
            confirmedLocalEvidence = queue.confirmedEvidence(userId, obligationId),
            localReportedException = if (confirmedReport != null) null else mutable.value.localReportedException,
            reportedException = confirmedReport ?: mutable.value.reportedException,
            queueReady = true, offlineQueueAvailable = true, offlineWindowOpen = snapshot.offlineWindowOpen(clock.instant()))
    }

    private suspend fun inspectQueuedWork() {
        val queue = offlineStore ?: return
        mutable.value = mutable.value.copy(queueReady = false, offlineQueueAvailable = false)
        val snapshot = localStore.cachedDetail(userId, obligationId)
        if (snapshot != null) {
            check(snapshot.belongsTo(userId, obligationId))
            refreshLocalProgress(snapshot)
        } else {
            check(queue.operations(userId, obligationId).isEmpty()) { "Recupera el detalle antes de continuar con el trabajo pendiente." }
            mutable.value = mutable.value.copy(queueReady = true)
        }
    }

    private suspend fun persistDetail(detail: ObligationDetail, flow: ExecutionFlow?) {
        val snapshot = CachedObligationDetail(userId, detail, flow, clock.instant().toString())
        try {
            localStore.saveDetail(userId, snapshot)
            mutable.value = mutable.value.copy(detailSavedAt = snapshot.savedAt, detailCacheWarning = null)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            mutable.value = mutable.value.copy(detailCacheWarning = "El detalle se consultó, pero no se pudo guardar su copia local.")
        }
        refreshLocalProgress(snapshot)
    }

    private suspend fun removeCachedDetail() {
        try {
            localStore.removeDetail(userId, obligationId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            mutable.value = mutable.value.copy(detailCacheWarning = "No se pudo retirar la copia local de esta actividad.")
        }
    }

    fun start(onStarted: () -> Unit) = runOperation(requiresConnection = false) {
        val detail = mutable.value.detail ?: return@runOperation
        if (!mutable.value.queueReady) throw OperationsFailure(OperationsFailureKind.INVALID_REQUEST,
            "Recupera la cola local antes de iniciar o continuar la actividad.")
        inspectQueuedWork()
        if (offlineMode || mutable.value.showingCachedDetail || mutable.value.localProgress != null) {
            if (offlineStore == null) return@runOperation
            if (!mutable.value.hasExecution) recordOfflineStart()
            onStarted()
            return@runOperation
        }
        if (detail.startsAt == null) {
            onStarted()
            return@runOperation
        }
        try {
            val existing = repository.currentExecution(obligationId)
            if (existing != null) {
                applyFlow(existing)
                onStarted()
                return@runOperation
            }
            val key = localStore.startKey(userId, obligationId)
            val started = try {
                repository.startExecution(obligationId, key)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // La misma clave offline-UUID permite recuperar después un inicio de respuesta perdida.
                recoverCurrent() ?: throw error
            }
            applyFlow(started)
        } catch (failure: OperationsFailure) {
            if (failure.cause !is IOException || !restoreCachedDetail() || offlineStore == null) throw failure
            recordOfflineStart()
        }
        onStarted()
    }

    private suspend fun offlineSnapshot(): CachedObligationDetail {
        val snapshot = localStore.cachedDetail(userId, obligationId)
            ?: throw OperationsFailure(OperationsFailureKind.INVALID_REQUEST, "Descarga primero el detalle de esta actividad con conexión.")
        if (!snapshot.belongsTo(userId, obligationId) || mutable.value.pendingSubmission != null || mutable.value.pendingException != null ||
            !snapshot.offlineWindowOpen(clock.instant())) {
            throw OperationsFailure(OperationsFailureKind.INVALID_REQUEST,
                "La actividad debe seguir dentro de su horario y sin solicitudes inciertas para guardar nuevos avances.")
        }
        return snapshot
    }

    private suspend fun recordOfflineStart() {
        val queue = offlineStore ?: throw OperationsFailure(OperationsFailureKind.INVALID_REQUEST, "Este detalle solo está disponible en lectura.")
        val snapshot = offlineSnapshot()
        val key = localStore.startKey(userId, obligationId)
        if (!key.startsWith("offline-")) throw OperationsFailure(OperationsFailureKind.CONFLICT,
            "Hay una clave de inicio anterior. Conéctate para confirmar ese inicio antes de continuar offline.")
        queue.recordStart(userId, snapshot, UUID.fromString(key.removePrefix("offline-")))
        mutable.value = mutable.value.copy(showingCachedDetail = true, flowConfirmed = false)
        refreshLocalProgress(snapshot)
    }

    private suspend fun recordOfflineStep(stepId: Long, completed: Boolean) {
        val queue = requireNotNull(offlineStore)
        val snapshot = offlineSnapshot()
        queue.recordStep(userId, snapshot, stepId, completed)
        mutable.value = mutable.value.copy(showingCachedDetail = true, flowConfirmed = false)
        refreshLocalProgress(snapshot)
    }

    fun updateStep(stepId: Long, completed: Boolean) {
        if (!mutable.value.canEditSteps) return
        val flow = mutable.value.flow
        runOperation(requiresConnection = false) {
            inspectQueuedWork()
            if (offlineMode || mutable.value.showingCachedDetail || mutable.value.localProgress != null) {
                recordOfflineStep(stepId, completed)
                return@runOperation
            }
            if (flow == null) return@runOperation
            val updated = try {
                repository.updateStep(flow.id, stepId, completed, flow.version)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val recovered = recoverCurrent()
                if (recovered?.steps?.firstOrNull { it.id == stepId }?.completed == completed) recovered
                else {
                    if ((error as? OperationsFailure)?.cause is IOException && offlineStore != null && restoreCachedDetail()) {
                        recordOfflineStep(stepId, completed)
                        return@runOperation
                    }
                    throw error
                }
            }
            applyFlow(updated)
        }
    }

    fun submitFlow(notes: String?) = runOperation(requiresConnection = false) {
        inspectQueuedWork()
        if (mutable.value.localProgress?.submission != null) return@runOperation
        if (offlineMode || mutable.value.showingCachedDetail || mutable.value.localProgress != null) {
            if (offlineStore != null) recordOfflineSubmission(notes)
            return@runOperation
        }
        if (mutable.value.pendingSubmission == null) {
            try {
                val flow = repository.currentExecution(obligationId)
                    ?: throw OperationsFailure(OperationsFailureKind.NOT_FOUND, "Primero inicia la actividad.")
                applyFlow(flow)
            } catch (failure: OperationsFailure) {
                if (failure.cause is IOException && offlineStore != null && restoreCachedDetail()) {
                    recordOfflineSubmission(notes)
                    return@runOperation
                }
                throw failure
            }
        }
        submitOnlineFlow(notes)
    }

    private suspend fun recordOfflineSubmission(notes: String?) {
        require((notes?.length ?: 0) <= 2000) { "Las notas admiten hasta 2000 caracteres." }
        val queue = requireNotNull(offlineStore)
        val snapshot = offlineSnapshot()
        val pending = queue.operations(userId, obligationId)
        val progress = LocalExecutionProgress.from(snapshot, pending)
        require(progress?.blockedReason == null && snapshot.localRequirementsComplete(progress)) {
            "Completa todos los pasos y las evidencias obligatorias antes de guardar el envío."
        }
        verifyOfflineAttachments(snapshot, pending)
        val request = offlineSubmitAttempt ?: OfflineExecutionSubmission(UUID.randomUUID(), notes).also { offlineSubmitAttempt = it }
        try { queue.recordSubmission(userId, snapshot, request) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            try { refreshLocalProgress(snapshot) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { mutable.value = mutable.value.copy(queueReady = false) }
            throw error
        }
        mutable.value = mutable.value.copy(showingCachedDetail = true, flowConfirmed = false)
        refreshLocalProgress(snapshot)
    }

    private suspend fun verifyOfflineAttachments(snapshot: CachedObligationDetail, pending: List<QueuedOfflineOperation>) = withContext(ioDispatcher) {
        pending.filter { it.file != null }.forEach { capture ->
            val reference = requireNotNull(capture.file)
            val name = reference.relativePath.substringAfterLast('/')
            require(reference.relativePath == "user-$userId/obligation-$obligationId/$name") { "El archivo no pertenece a esta actividad." }
            reference.validate(userId)
            val operation = capture.operation
            val image = requireNotNull(photoFiles) { "No se pudo verificar el archivo local antes del envío." }.inspect(userId,
                PhotoDraft(snapshot.flow?.id, requireNotNull(operation.photoRequirementId ?: operation.evidenceRequirementId),
                    if (operation.photoRequirementId != null) PhotoKind.PHOTO_REQUIREMENT else PhotoKind.EVIDENCE_REQUIREMENT,
                    name, "offline-${operation.clientOperationId}", capturedAt = operation.capturedAt, obligationId = obligationId))
            require(image.checksum == reference.checksum && image.contentType == reference.contentType && image.bytes.size.toLong() == reference.byteCount) {
                "Una evidencia local falta o cambió. Conservamos el trabajo pendiente; revisa sus archivos antes de enviar."
            }
        }
    }

    private suspend fun submitOnlineFlow(notes: String?) {
        val flow = mutable.value.flow ?: return
        if (mutable.value.pendingException != null) {
            throw OperationsFailure(OperationsFailureKind.INVALID_REQUEST,
                "Confirma el impedimento pendiente antes de enviar la ejecución.")
        }
        val saved = mutable.value.pendingSubmission
        if (saved == null && (!mutable.value.flowConfirmed || !flow.canSubmit)) {
            throw OperationsFailure(OperationsFailureKind.INVALID_REQUEST,
                "Completa todos los pasos y las evidencias obligatorias antes de enviar.")
        }
        val submission = saved ?: PendingExecutionSubmission(
            executionId = flow.id,
            idempotencyKey = "submit-${UUID.randomUUID()}",
            expectedVersion = flow.version,
            notes = notes?.trim()?.takeIf(String::isNotEmpty)
        ).also {
            localStore.saveSubmission(userId, obligationId, it)
            mutable.value = mutable.value.copy(pendingSubmission = it)
        }
        try {
            applyFlow(repository.submitExecution(submission))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val recovered = recoverCurrent()
            if (recovered?.state == ExecutionState.SUBMITTED) return
            val failure = error as? OperationsFailure
            if (failure != null && failure.kind !in setOf(OperationsFailureKind.SERVER, OperationsFailureKind.UNKNOWN)) {
                localStore.clearSubmission(userId, obligationId)
                mutable.value = mutable.value.copy(pendingSubmission = null)
                throw error
            }
            throw OperationsFailure(OperationsFailureKind.SERVER,
                "No se pudo confirmar el envío. Actualiza el avance o reintenta el mismo envío.")
        }
    }

    fun openException() {
        mutable.value = mutable.value.copy(reportedException = null, localReportedException = null)
        offlineReportAttempt = null
    }

    fun reportException(reason: ExceptionReason, description: String, stepId: Long?, evidenceIds: List<Long>,
                        evidenceRefs: List<UUID> = emptyList()) = runOperation(requiresConnection = false) {
        if (mutable.value.localReportedException != null) return@runOperation
        inspectQueuedWork()
        if (mutable.value.localProgress?.submission != null) throw OperationsFailure(OperationsFailureKind.INVALID_REQUEST,
            "El envío ya está guardado; no admite nuevos impedimentos.")
        if (offlineMode || mutable.value.showingCachedDetail || mutable.value.localProgress != null) {
            if (offlineStore != null) recordOfflineException(reason, description, stepId, evidenceIds, evidenceRefs)
            return@runOperation
        }
        if (evidenceRefs.isNotEmpty()) throw OperationsFailure(OperationsFailureKind.INVALID_REQUEST,
            "Actualiza el avance para recuperar las evidencias locales del reporte.")
        try { reportOnlineException(reason, description, stepId, evidenceIds) }
        catch (failure: OperationsFailure) {
            // Solo cambia al recorrido local si todavía no se creó una solicitud online incierta.
            if (failure.cause is IOException && mutable.value.pendingException == null && offlineStore != null && restoreCachedDetail()) {
                recordOfflineException(reason, description, stepId, evidenceIds, evidenceRefs)
            } else throw failure
        }
    }

    private suspend fun recordOfflineException(reason: ExceptionReason, description: String, stepId: Long?,
                                               evidenceIds: List<Long>, evidenceRefs: List<UUID>) {
        val queue = requireNotNull(offlineStore)
        val snapshot = offlineSnapshot()
        val candidate = OfflineExceptionReport(UUID.randomUUID(), reason, description, stepId,
            evidenceIds.toList(), evidenceRefs.toList()).normalized()
        val previous = offlineReportAttempt
        val alreadySaved = previous?.let { attempt -> queue.operations(userId, obligationId)
            .firstOrNull { it.operation.clientOperationId == attempt.operationId } }
        val request = if (previous != null && (alreadySaved != null || candidate.copy(operationId = previous.operationId) == previous)) previous else candidate
        offlineReportAttempt = request
        val saved = queue.recordException(userId, snapshot, request)
        mutable.value = mutable.value.copy(localReportedException = saved, showingCachedDetail = true, flowConfirmed = false)
        refreshLocalProgress(snapshot)
    }

    private suspend fun reportOnlineException(reason: ExceptionReason, description: String, stepId: Long?, evidenceIds: List<Long>) {
        if (mutable.value.pendingSubmission != null || mutable.value.sessionExpired) {
            throw OperationsFailure(OperationsFailureKind.INVALID_REQUEST,
                "Confirma el envío pendiente antes de registrar un impedimento.")
        }
        var pending = mutable.value.pendingException
        if (pending == null) {
            // La versión, los pasos y las evidencias siempre se toman del servidor.
            val flow = repository.currentExecution(obligationId)
                ?: throw OperationsFailure(OperationsFailureKind.NOT_FOUND, "Primero inicia la actividad.")
            applyFlow(flow)
            val text = description.trim()
            val availableEvidence = flow.photoRequirements.mapNotNull { it.evidenceId } +
                flow.evidenceRequirements.flatMap { it.evidence }.map { it.id }
            if (!flow.canEdit || flow.state != ExecutionState.IN_PROGRESS || text.isBlank() || text.length > 2000 ||
                (stepId != null && flow.steps.none { it.id == stepId }) || evidenceIds.any { it !in availableEvidence }) {
                throw OperationsFailure(OperationsFailureKind.INVALID_REQUEST,
                    "Revisa el detalle, el paso y las evidencias. La actividad debe seguir en curso.")
            }
            pending = PendingExceptionReport(flow.id, "exception-${UUID.randomUUID()}", UUID.randomUUID().toString(),
                reason, text, stepId, evidenceIds.distinct().sorted(), flow.version)
            localStore.saveException(userId, obligationId, pending)
            mutable.value = mutable.value.copy(pendingException = pending, reportedException = null)
        }
        val report = pending
        if (report.executionId != mutable.value.flow?.id) {
            throw OperationsFailure(OperationsFailureKind.CONFLICT,
                "Actualiza el avance antes de confirmar el impedimento pendiente.")
        }
        try {
            applyFlow(repository.reportException(report))
            if (mutable.value.pendingException != null) {
                throw OperationsFailure(OperationsFailureKind.SERVER, "El servidor no confirmó el impedimento.")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            recoverCurrent()
            if (mutable.value.reportedException?.let(report::matches) == true) return
            val failure = error as? OperationsFailure
            if (failure != null && failure.kind !in setOf(OperationsFailureKind.SERVER, OperationsFailureKind.UNKNOWN)) {
                localStore.clearException(userId, obligationId)
                mutable.value = mutable.value.copy(pendingException = null)
                throw error
            }
            throw OperationsFailure(OperationsFailureKind.SERVER,
                "No se pudo confirmar el impedimento. Actualiza o reintenta el mismo reporte.")
        }
    }

    private suspend fun recoverCurrent(): ExecutionFlow? = try {
        repository.currentExecution(obligationId).also { flow ->
            if (flow != null) applyFlow(flow)
            else {
                mutable.value = mutable.value.copy(flow = null, execution = null, flowConfirmed = true)
                mutable.value.detail?.let { persistDetail(it, null) }
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        mutable.value = mutable.value.copy(flowConfirmed = false)
        if ((error as? OperationsFailure)?.kind in setOf(
                OperationsFailureKind.UNAUTHENTICATED, OperationsFailureKind.FORBIDDEN
            )) throw error
        null
    }

    private suspend fun applyFlow(flow: ExecutionFlow) {
        if (flow.obligationId != obligationId || flow.operatorId != userId) {
            throw OperationsFailure(OperationsFailureKind.FORBIDDEN, "La ejecución no corresponde a tu asignación.")
        }
        val previous = mutable.value
        val detail = previous.detail?.let {
            it.copy(obligation = it.obligation.copy(status = flow.obligationStatus, dueAt = flow.dueAt))
        }
        val record = flow.confirmedRecord()
        mutable.value = previous.copy(detail = detail, flow = flow, flowConfirmed = true,
            execution = record, submissionUncertain = false, sessionExpired = false)
        val pendingReport = previous.pendingException
        val confirmedReport = pendingReport?.let { pending -> flow.exceptions.firstOrNull(pending::matches) }
        if (confirmedReport != null) {
            localStore.clearException(userId, obligationId)
            mutable.value = mutable.value.copy(pendingException = null, reportedException = confirmedReport, error = null)
        }
        if (record != null) {
            if (previous.execution != record || previous.localPersistenceWarning != null) persistRecord(record)
            localStore.clearSubmission(userId, obligationId)
            mutable.value = mutable.value.copy(pendingSubmission = null)
        }
        if (detail != null) persistDetail(detail, flow)
    }

    private fun clearUnavailableDetail() {
        mutable.value = mutable.value.copy(detail = null, flow = null, flowConfirmed = false,
            execution = null, evidence = emptyList(), pendingException = null, reportedException = null, localReportedException = null,
            showingCachedDetail = false, detailSavedAt = null)
        mutable.value = mutable.value.copy(localProgress = null, offlineQueueAvailable = false, offlineWindowOpen = false, offlineRequirementsComplete = false, confirmedLocalEvidence = emptyMap())
    }

    fun submit(result: ExecutionResult, notes: String?) = runOperation(mutation = true) {
        val detail = mutable.value.detail ?: return@runOperation
        if (detail.startsAt != null) {
            throw OperationsFailure(OperationsFailureKind.INVALID_REQUEST,
                "Esta actividad requiere iniciar y completar su ejecución.")
        }
        val record = repository.registerExecution(obligationId, result, notes)
        mutable.value = mutable.value.copy(execution = record, submissionUncertain = false)
        persistRecord(record)
    }

    private suspend fun persistRecord(record: ExecutionRecord) {
        try {
            withContext(NonCancellable) {
                localStore.saveExecution(userId, record, mutable.value.obligation)
            }
            mutable.value = mutable.value.copy(localPersistenceWarning = null)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            mutable.value = mutable.value.copy(
                localPersistenceWarning = "La ejecución se confirmó en el servidor, pero no se pudo guardar su copia local."
            )
        }
    }

    fun refreshEvidence() {
        val execution = mutable.value.execution ?: return
        runOperation { mutable.value = mutable.value.copy(evidence = repository.evidence(execution.id)) }
    }

    fun addEvidence(type: EvidenceType, url: String, description: String?) = runOperation(mutation = true) {
        val execution = mutable.value.execution ?: return@runOperation
        val item = repository.addEvidence(execution.id, type, url, description)
        mutable.value = mutable.value.copy(evidence = mutable.value.evidence + item)
    }

    private fun runOperation(mutation: Boolean = false, requiresConnection: Boolean = true, operation: suspend () -> Unit) {
        if (mutable.value.busy || (mutation && mutable.value.submissionUncertain)) return
        if (requiresConnection && (offlineMode || mutable.value.showingCachedDetail || mutable.value.localProgress != null || !mutable.value.queueReady)) return
        mutable.value = mutable.value.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                if (requiresConnection) {
                    inspectQueuedWork()
                    if (mutable.value.localProgress != null) throw OperationsFailure(OperationsFailureKind.INVALID_REQUEST,
                        "Hay avance local pendiente de sincronización. Confírmalo antes de registrar otros cambios online.")
                }
                operation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val failure = error as? OperationsFailure
                val uncertain = mutation && (failure == null || failure.kind in setOf(OperationsFailureKind.UNKNOWN, OperationsFailureKind.SERVER))
                if (failure?.kind in setOf(OperationsFailureKind.UNAUTHENTICATED, OperationsFailureKind.FORBIDDEN)) {
                    clearUnavailableDetail()
                    removeCachedDetail()
                }
                val message = when (failure?.kind) {
                    OperationsFailureKind.INVALID_REQUEST -> failure?.message ?: "Revisa la información enviada."
                    OperationsFailureKind.UNAUTHENTICATED -> "La sesión venció. Inicia sesión nuevamente."
                    OperationsFailureKind.FORBIDDEN -> "No tienes permiso para acceder a esta obligación."
                    OperationsFailureKind.NOT_FOUND -> "La obligación o el recurso ya no está disponible."
                    OperationsFailureKind.CONFLICT -> failure.message ?: "El avance cambió. Actualiza para volver a intentarlo."
                    else -> if (uncertain) "No se pudo confirmar la respuesta del servidor. Evita reenviar hasta verificar el registro con supervisión." else
                        error.message ?: "No se pudo conectar con el servidor. Inténtalo nuevamente."
                }
                mutable.value = mutable.value.copy(
                    error = message,
                    sessionExpired = failure?.kind == OperationsFailureKind.UNAUTHENTICATED,
                    submissionUncertain = mutable.value.submissionUncertain || uncertain
                )
            } finally {
                mutable.value = mutable.value.copy(busy = false)
            }
        }
    }
}
