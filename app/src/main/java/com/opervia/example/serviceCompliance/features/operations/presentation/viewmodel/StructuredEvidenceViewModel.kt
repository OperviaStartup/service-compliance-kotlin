package com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opervia.example.serviceCompliance.features.operations.domain.model.*
import com.opervia.example.serviceCompliance.features.operations.domain.repository.*
import com.opervia.example.serviceCompliance.features.operations.data.offline.OfflineEvidenceAccess
import java.io.IOException
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class StructuredEvidenceState(
    val flow: ExecutionFlow? = null,
    val requirement: ExecutionEvidenceRequirement? = null,
    val flowConfirmed: Boolean = false,
    val draft: StructuredEvidenceDraft? = null,
    val submissionPending: Boolean = false,
    val busy: Boolean = false,
    val sessionExpired: Boolean = false,
    val error: String? = null,
    val localMode: Boolean = false,
    val localCanEdit: Boolean = false,
    val localEvidence: List<QueuedOfflineOperation> = emptyList()
) {
    val canCapture: Boolean get() = (if (localMode) localCanEdit else flowConfirmed && flow?.canEdit == true &&
        flow.state == ExecutionState.IN_PROGRESS) && !busy && !sessionExpired && !submissionPending &&
        draft?.uploadPending != true && requirement?.let { it.evidence.size + localEvidence.size < it.maximumCount } == true
    val canUpload: Boolean get() = !busy && !sessionExpired && draft != null &&
        (draft.uploadPending || canCapture)
}

/** QR y ubicación comparten el contrato JSON; las capturas se revisan antes del envío. */
class StructuredEvidenceViewModel(
    private val repository: OperationsRepository,
    private val store: StructuredEvidenceStore,
    private val location: PhotoLocationProvider,
    private val userId: Long,
    private val obligationId: Long,
    private val requirementId: Long,
    private val now: () -> Instant = Instant::now,
    private val qrImages: QrImageReader? = null,
    private val offline: OfflineEvidenceAccess? = null
) : ViewModel() {
    private val mutable = MutableStateFlow(StructuredEvidenceState())
    val state = mutable.asStateFlow()
    private val operations = Mutex()

    init { refresh() }

    fun refresh() = perform {
        mutable.value = mutable.value.copy(flowConfirmed = false)
        val requirement = loadRequirement()
        if (mutable.value.localMode) return@perform
        val flow = requireNotNull(mutable.value.flow)
        val draft = store.structuredDraft(userId, flow.id, requirementId)
        mutable.value = mutable.value.copy(draft = draft)
        if (draft?.uploadPending == true) {
            requirement.evidence.firstOrNull { matches(draft, it) }?.let { accept(draft, it) }
        }
    }

    // Los resultados externos pueden llegar mientras se recupera la actividad.
    fun captureQr(value: String) = perform(queue = true) {
        val requirement = prepareQrCapture()
        saveQrValue(requirement, value)
    }

    fun captureQrImage(uri: String) = perform(queue = true) {
        val requirement = prepareQrCapture()
        val reader = qrImages ?: throw invalid("No se pudo preparar el lector de imágenes.")
        val value = reader.read(uri)
        saveQrValue(requirement, value)
    }

    private suspend fun prepareQrCapture(): ExecutionEvidenceRequirement {
        val requirement = loadRequirement()
        ensureCaptureAllowed(requirement)
        if (requirement.type != EvidenceType.QR_CODE) throw invalid("El requisito no admite códigos QR.")
        return requirement
    }

    private suspend fun saveQrValue(requirement: ExecutionEvidenceRequirement, value: String) {
        val text = value.trim()
        if (text.isBlank() || text.length > 512) throw invalid("El código QR debe contener entre 1 y 512 caracteres.")
        requirement.constraints["expectedPrefix"]?.let { prefix ->
            if (!text.startsWith(prefix)) throw invalid("El código QR no corresponde al prefijo exigido para esta actividad.")
        }
        saveCapture(StructuredEvidenceDraft(mutable.value.flow?.id, requirementId, EvidenceType.QR_CODE,
            "${if (mutable.value.localMode) "offline" else "evidence"}-${UUID.randomUUID()}",
            now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString(), textValue = text,
            obligationId = obligationId.takeIf { mutable.value.localMode }))
    }

    fun captureLocation() = perform {
        val requirement = loadRequirement()
        ensureCaptureAllowed(requirement)
        if (requirement.type != EvidenceType.LOCATION) throw invalid("El requisito no admite una ubicación independiente.")
        val point = location.current()
        if (!point.latitude.isFinite() || point.latitude !in -90.0..90.0 ||
            !point.longitude.isFinite() || point.longitude !in -180.0..180.0 ||
            !point.accuracyMeters.isFinite() || point.accuracyMeters <= 0) {
            throw invalid("El dispositivo no devolvió una ubicación válida.")
        }
        val maximum = requirement.constraints["maxAccuracyMeters"]?.toDoubleOrNull() ?: 1000.0
        if (point.accuracyMeters > maximum) {
            throw invalid("La precisión obtenida supera el máximo de $maximum m. Vuelve a obtener la ubicación.")
        }
        saveCapture(StructuredEvidenceDraft(mutable.value.flow?.id, requirementId, EvidenceType.LOCATION,
            "${if (mutable.value.localMode) "offline" else "evidence"}-${UUID.randomUUID()}",
            (point.capturedAt?.let(Instant::parse) ?: now()).truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString(), location = point,
            obligationId = obligationId.takeIf { mutable.value.localMode }))
    }

    private suspend fun ensureCaptureAllowed(requirement: ExecutionEvidenceRequirement) {
        if (mutable.value.localMode) {
            val context = requireNotNull(offline).load()
            val existing = offline.drafts.offlineStructuredDraft(userId, obligationId, requirementId)
            mutable.value = mutable.value.copy(draft = existing)
            if (!context.editable || existing?.uploadPending == true ||
                requirement.evidence.size + context.evidence(PhotoKind.EVIDENCE_REQUIREMENT, requirementId).size >= requirement.maximumCount) {
                throw invalid(context.reason ?: "El requisito no admite otra captura local.")
            }
            return
        }
        val flow = requireNotNull(mutable.value.flow)
        val existing = store.structuredDraft(userId, flow.id, requirementId)
        mutable.value = mutable.value.copy(draft = existing)
        if (!flow.canEdit || flow.state != ExecutionState.IN_PROGRESS || mutable.value.submissionPending ||
            existing?.uploadPending == true || requirement.evidence.size >= requirement.maximumCount) {
            throw invalid("El requisito no admite otra captura. Confirma el registro pendiente o actualiza la actividad.")
        }
    }

    private suspend fun saveCapture(draft: StructuredEvidenceDraft) {
        if (draft.obligationId != null) requireNotNull(offline).drafts.saveOfflineStructuredDraft(userId, obligationId, draft)
        else store.saveStructuredDraft(userId, draft)
        mutable.value = mutable.value.copy(draft = draft)
    }

    fun upload() {
        if (!mutable.value.canUpload) return
        perform {
            var draft = mutable.value.draft ?: return@perform
            val requirement = loadRequirement()
            if (mutable.value.localMode) {
                val access = requireNotNull(offline)
                draft = mutable.value.draft ?: return@perform
                if (!draft.uploadPending) ensureCaptureAllowed(requirement)
                val capture = OfflineEvidenceCapture(access.operationId(draft.idempotencyKey), PhotoKind.EVIDENCE_REQUIREMENT,
                    requirementId, draft.type, draft.capturedAt, draft.textValue, draft.location)
                val pending = draft.copy(uploadPending = true)
                saveCapture(pending)
                try {
                    access.save(capture)
                } catch (failure: IllegalArgumentException) {
                    saveCapture(draft.copy(uploadPending = false))
                    throw invalid(failure.message ?: "Revisa la captura local.")
                }
                access.drafts.removeOfflineStructuredDraft(userId, obligationId, requirementId)
                mutable.value = mutable.value.copy(draft = null)
                loadLocalRequirement()
                return@perform
            }
            if (draft.executionId != mutable.value.flow?.id || draft.type != requirement.type) {
                throw invalid("La captura no corresponde al requisito de esta actividad.")
            }
            if (draft.uploadPending) {
                requirement.evidence.firstOrNull { matches(draft, it) }?.let {
                    accept(draft, it)
                    return@perform
                }
            } else {
                ensureCaptureAllowed(requirement)
                draft = draft.copy(uploadPending = true, expectedVersion = requireNotNull(mutable.value.flow).version)
                saveCapture(draft)
            }
            try {
                val registered = repository.uploadStructuredEvidence(draft)
                if (registered.id <= 0 || !matches(draft, registered)) {
                    throw OperationsFailure(OperationsFailureKind.SERVER, "El servidor no confirmó la captura enviada.")
                }
                accept(draft, registered)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val recovered = try {
                    loadRequirement().evidence.firstOrNull { matches(draft, it) }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) {
                    if ((failure as? OperationsFailure)?.kind in setOf(
                            OperationsFailureKind.FORBIDDEN, OperationsFailureKind.UNAUTHENTICATED)) throw failure
                    null
                }
                if (recovered != null) {
                    accept(draft, recovered)
                    return@perform
                }
                val failure = error as? OperationsFailure
                if (failure != null && failure.kind !in setOf(OperationsFailureKind.SERVER, OperationsFailureKind.UNKNOWN)) {
                    saveCapture(draft.copy(uploadPending = false, expectedVersion = null))
                    throw error
                }
                throw OperationsFailure(OperationsFailureKind.SERVER,
                    "No se confirmó el registro. Conservamos la misma captura: actualiza o reintenta sin cambiar sus datos.")
            }
        }
    }

    private suspend fun accept(draft: StructuredEvidenceDraft, evidence: RequiredEvidence) {
        store.removeStructuredDraft(userId, draft)
        val requirement = requireNotNull(mutable.value.requirement)
        mutable.value = mutable.value.copy(draft = null, flowConfirmed = false, error = null,
            requirement = requirement.copy(evidence = (requirement.evidence + evidence).distinctBy { it.id }))
    }

    private suspend fun loadRequirement(): ExecutionEvidenceRequirement {
        if (useLocal()) return loadLocalRequirement()
        try {
        val flow = repository.currentExecution(obligationId)
            ?: throw invalid("Primero inicia la actividad.")
        if (flow.operatorId != userId || flow.obligationId != obligationId) {
            throw OperationsFailure(OperationsFailureKind.FORBIDDEN, "La evidencia no corresponde a tu asignación.")
        }
        offline?.confirmFlow(flow)
        val requirement = flow.evidenceRequirements.firstOrNull { it.id == requirementId &&
            it.type in setOf(EvidenceType.QR_CODE, EvidenceType.LOCATION) }
            ?: throw invalid("El requisito de evidencia ya no está disponible.")
        mutable.value = mutable.value.copy(flow = flow, requirement = requirement, flowConfirmed = true,
            submissionPending = store.hasPendingSubmission(userId, obligationId), sessionExpired = false)
        return requirement
        } catch (failure: OperationsFailure) {
            if (failure.cause !is IOException || offline == null) throw failure
            return loadLocalRequirement()
        }
    }

    private suspend fun useLocal(): Boolean = offline?.let {
        mutable.value.localMode || it.preferLocal() || it.drafts.offlineStructuredDraft(userId, obligationId, requirementId) != null
    } ?: false

    private suspend fun loadLocalRequirement(): ExecutionEvidenceRequirement {
        val access = requireNotNull(offline)
        val context = access.load()
        val requirement = (context.snapshot.flow?.evidenceRequirements ?: context.snapshot.detail.evidenceRequirements.orEmpty())
            .firstOrNull { it.id == requirementId && it.type in setOf(EvidenceType.QR_CODE, EvidenceType.LOCATION) }
            ?: throw invalid("Descarga este requisito con conexión antes de capturarlo offline.")
        val queued = context.evidence(PhotoKind.EVIDENCE_REQUIREMENT, requirementId)
        var draft = access.drafts.offlineStructuredDraft(userId, obligationId, requirementId)
        if (draft?.uploadPending == true && queued.any { "offline-${it.operation.clientOperationId}" == draft!!.idempotencyKey }) {
            access.drafts.removeOfflineStructuredDraft(userId, obligationId, requirementId)
            draft = null
        }
        var original = context.snapshot.flow?.let { store.structuredDraft(userId, it.id, requirementId) }
        val previous = original
        if (previous != null && !previous.uploadPending &&
            ((draft?.capturedAt == previous.capturedAt && draft.textValue == previous.textValue && draft.location == previous.location) ||
                queued.any { it.operation.capturedAt == previous.capturedAt && it.operation.textValue == previous.textValue &&
                    it.operation.latitude == previous.location?.latitude && it.operation.longitude == previous.location?.longitude &&
                    it.operation.accuracyMeters == previous.location?.accuracyMeters })) {
            store.removeStructuredDraft(userId, previous)
            original = null
        }
        if (draft == null && original != null) {
            if (original.uploadPending) throw invalid("Hay un registro anterior sin confirmar. Conéctate para recuperarlo.")
            draft = original.copy(obligationId = obligationId, idempotencyKey = "offline-${UUID.randomUUID()}")
            access.drafts.saveOfflineStructuredDraft(userId, obligationId, draft)
            store.removeStructuredDraft(userId, original)
        }
        mutable.value = mutable.value.copy(flow = context.snapshot.flow, requirement = requirement, flowConfirmed = false,
            localMode = true, localCanEdit = context.editable, localEvidence = queued, draft = draft,
            submissionPending = !context.editable, sessionExpired = false, error = context.reason)
        return requirement
    }

    private fun matches(draft: StructuredEvidenceDraft, evidence: RequiredEvidence): Boolean {
        if (draft.type != evidence.type || evidence.capturedAt == null ||
            runCatching { Instant.parse(draft.capturedAt) == Instant.parse(evidence.capturedAt) }.getOrDefault(false).not()) return false
        return when (draft.type) {
            EvidenceType.QR_CODE -> draft.textValue == evidence.textValue
            EvidenceType.LOCATION -> draft.location?.let { point ->
                point.latitude == evidence.latitude && point.longitude == evidence.longitude &&
                    point.accuracyMeters == evidence.accuracyMeters
            } == true
            else -> false
        }
    }

    fun discard() {
        if (mutable.value.busy || mutable.value.draft?.uploadPending == true) return
        perform {
            mutable.value.draft?.let {
                if (it.obligationId != null) requireNotNull(offline).drafts.removeOfflineStructuredDraft(userId, obligationId, requirementId)
                else store.removeStructuredDraft(userId, it)
            }
            mutable.value = mutable.value.copy(draft = null)
        }
    }

    fun showError(message: String) { mutable.value = mutable.value.copy(error = message) }

    private fun perform(queue: Boolean = false, block: suspend () -> Unit) {
        if (!queue && mutable.value.busy) return
        mutable.value = mutable.value.copy(busy = true)
        viewModelScope.launch {
            operations.withLock {
                mutable.value = mutable.value.copy(busy = true, error = null)
                try { block() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) {
                    val failure = error as? OperationsFailure
                    if (failure?.cause is IOException && offline != null) {
                        try {
                            loadLocalRequirement()
                            mutable.value = mutable.value.copy(error = "Sin conexión. La captura se conserva; puedes guardarla en este dispositivo.")
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) {
                            mutable.value = mutable.value.copy(localCanEdit = false, flowConfirmed = false,
                                error = "No se pudo recuperar la captura local. Los registros pendientes se conservan; vuelve a intentarlo.")
                        }
                        return@withLock
                    }
                    val denied = failure?.kind in setOf(OperationsFailureKind.FORBIDDEN, OperationsFailureKind.UNAUTHENTICATED,
                        OperationsFailureKind.NOT_FOUND)
                    if (failure?.kind in setOf(OperationsFailureKind.FORBIDDEN, OperationsFailureKind.UNAUTHENTICATED)) {
                        try { offline?.invalidateAccess() }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { /* Se bloquea el acceso aunque falle el almacenamiento. */ }
                    }
                    mutable.value = mutable.value.copy(error = failure?.message ?: "No se pudo consultar o preparar la evidencia.",
                        sessionExpired = failure?.kind == OperationsFailureKind.UNAUTHENTICATED,
                        localCanEdit = if (denied) false else mutable.value.localCanEdit,
                        flowConfirmed = if (denied || failure == null || failure.kind in setOf(
                            OperationsFailureKind.SERVER, OperationsFailureKind.UNKNOWN)) false else mutable.value.flowConfirmed,
                        flow = if (denied) null else mutable.value.flow,
                        requirement = if (denied) null else mutable.value.requirement,
                        draft = if (denied) null else mutable.value.draft)
                } finally { mutable.value = mutable.value.copy(busy = false) }
            }
        }
    }

    private fun invalid(message: String) = OperationsFailure(OperationsFailureKind.INVALID_REQUEST, message)
}
