package com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opervia.example.serviceCompliance.features.operations.data.photoChecksum
import com.opervia.example.serviceCompliance.features.operations.data.offline.OfflineEvidenceAccess
import java.io.IOException
import com.opervia.example.serviceCompliance.features.operations.domain.model.*
import com.opervia.example.serviceCompliance.features.operations.domain.repository.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

data class PhotoState(
    val flow: ExecutionFlow? = null,
    val flowConfirmed: Boolean = false,
    val title: String = "Fotografía de la actividad",
    val description: String? = null,
    val requiresLocation: Boolean = false,
    val submissionPending: Boolean = false,
    val draft: PhotoDraft? = null,
    val evidenceId: Long? = null,
    val preview: ByteArray? = null,
    val busy: Boolean = false,
    val sessionExpired: Boolean = false,
    val accessDenied: Boolean = false,
    val error: String? = null,
    val localMode: Boolean = false,
    val localCanEdit: Boolean = false,
    val localQueuedOperationId: UUID? = null
) {
    val canCapture: Boolean get() = (if (localMode) localCanEdit else flowConfirmed && flow?.canEdit == true) && localQueuedOperationId == null &&
        evidenceId == null && !busy && !sessionExpired && !accessDenied && !submissionPending && draft?.uploadPending != true
    val canUpload: Boolean get() = !busy && !sessionExpired && !accessDenied && evidenceId == null && localQueuedOperationId == null &&
        (draft?.uploadPending == true || (canCapture && draft?.checksum != null &&
            (!requiresLocation || draft.location != null)))
}

class PhotoViewModel(
    private val repository: OperationsRepository,
    private val store: PhotoDraftStore,
    private val files: PhotoFiles,
    private val location: PhotoLocationProvider,
    private val userId: Long,
    private val obligationId: Long,
    private val kind: PhotoKind,
    private val requirementId: Long,
    private val requestedEvidenceId: Long? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val evidenceType: EvidenceType = EvidenceType.PHOTO,
    private val offline: OfflineEvidenceAccess? = null,
    private val requestedLocalOperationId: UUID? = null
) : ViewModel() {
    private val mutable = MutableStateFlow(PhotoState())
    val state = mutable.asStateFlow()
    private val operations = Mutex()
    private var acceptedEvidenceId: Long? = null

    init {
        require(evidenceType in setOf(EvidenceType.PHOTO, EvidenceType.SIGNATURE))
        require(evidenceType != EvidenceType.SIGNATURE || kind == PhotoKind.EVIDENCE_REQUIREMENT)
        refresh()
    }

    fun refresh() = perform {
        mutable.value = mutable.value.copy(flowConfirmed = false)
        if (useLocal()) { loadLocal(); return@perform }
        try {
        val flow = currentFlow()
        val draft = store.photoDraft(userId, flow.id, kind, requirementId)
        mutable.value = mutable.value.copy(draft = draft)
        if (draft?.uploadPending == true) {
            val confirmed = findUploadedDraft(flow, draft)
            if (confirmed != null) {
                accept(confirmed, draft)
                return@perform
            }
            if (mutable.value.evidenceId != null) {
                val rejected = draft.copy(uploadPending = false, expectedVersion = null)
                store.savePhotoDraft(userId, rejected)
                mutable.value = mutable.value.copy(draft = rejected,
                    error = "El requisito ya tiene una fotografía registrada. Puedes consultar esa foto y descartar el borrador local.")
            }
        }
        val evidenceId = mutable.value.evidenceId
        if (evidenceId != null) loadRegistered(evidenceId)
        else if (draft != null) {
            val file = withContext(ioDispatcher) { files.file(userId, draft) }
            if (file.isFile && file.length() > 0) inspectDraft(draft)
        }
        } catch (failure: OperationsFailure) {
            if (failure.cause !is IOException || offline == null) throw failure
            loadLocal()
        }
    }

    private suspend fun useLocal(): Boolean = offline?.let {
        mutable.value.localMode || requestedLocalOperationId != null || it.preferLocal() ||
            it.drafts.offlinePhotoDraft(userId, obligationId, kind, requirementId) != null
    } ?: false

    private suspend fun loadLocal() {
        val access = requireNotNull(offline)
        val context = access.load()
        val flow = context.snapshot.flow
        var draft = access.drafts.offlinePhotoDraft(userId, obligationId, kind, requirementId)
        val queued = context.evidence(kind, requirementId)
        val archived = requestedLocalOperationId?.let { access.confirmedCapture(it) }?.also { capture ->
            require((if (kind == PhotoKind.PHOTO_REQUIREMENT) capture.operation.photoRequirementId else capture.operation.evidenceRequirementId) == requirementId)
        }
        val target = if (kind == PhotoKind.EVIDENCE_REQUIREMENT) context.requirement(requirementId, evidenceType) else null
        val photo = if (kind == PhotoKind.PHOTO_REQUIREMENT) {
            context.snapshot.detail.photoRequirements.firstOrNull { it.id == requirementId }
                ?: throw unavailable("El requisito no pertenece a esta actividad.")
        } else null
        val confirmedId = archived?.sync?.resourceId ?: if (kind == PhotoKind.PHOTO_REQUIREMENT) flow?.photoRequirements?.firstOrNull { it.id == requirementId }?.evidenceId
            else requestedEvidenceId ?: if (target != null && target.evidence.size >= target.maximumCount) target.evidence.firstOrNull()?.id else null
        if (requestedEvidenceId != null && (if (kind == PhotoKind.PHOTO_REQUIREMENT) confirmedId != requestedEvidenceId
                else target?.evidence?.none { it.id == requestedEvidenceId } != false)) throw unavailable("La evidencia no pertenece a este requisito.")
        if (archived != null) require(if (kind == PhotoKind.PHOTO_REQUIREMENT) flow?.photoRequirements?.any { it.id == requirementId && it.evidenceId == confirmedId } == true
            else target?.evidence?.any { it.id == confirmedId } == true)
        val selected = archived ?: requestedLocalOperationId?.let { id -> queued.firstOrNull { it.operation.clientOperationId == id }
            ?: throw unavailable("La captura local no pertenece a esta actividad y requisito.") }
            ?: draft?.takeIf { it.uploadPending }?.let { value ->
                queued.firstOrNull { "offline-${it.operation.clientOperationId}" == value.idempotencyKey }
            } ?: queued.firstOrNull()?.takeIf { kind == PhotoKind.PHOTO_REQUIREMENT || (target != null && target.evidence.size + queued.size >= target.maximumCount) }
        var onlineDraft = flow?.let { store.photoDraft(userId, it.id, kind, requirementId) }
        val original = onlineDraft
        if (original != null && !original.uploadPending && original.checksum != null &&
            ((draft?.checksum == original.checksum && draft.capturedAt == original.capturedAt) ||
                queued.any { it.file?.checksum == original.checksum && it.operation.capturedAt == original.capturedAt })) {
            // Recupera una conversión interrumpida sin volver a encolar los mismos bytes.
            store.removePhotoDraft(userId, original)
            withContext(ioDispatcher) { files.discard(userId, original) }
            onlineDraft = null
        }
        if (onlineDraft?.uploadPending == true && draft == null && selected == null) {
            throw unavailable("Hay una subida anterior sin confirmar. Conéctate para recuperar esa misma solicitud.")
        }
        if (draft == null && selected == null && onlineDraft != null && confirmedId == null) {
            val image = withContext(ioDispatcher) { files.inspect(userId, onlineDraft) }
            val name = withContext(ioDispatcher) { files.createOffline(userId, obligationId) }
            val copied = onlineDraft.copy(fileName = name, obligationId = obligationId, idempotencyKey = "offline-${UUID.randomUUID()}")
            withContext(ioDispatcher) { files.file(userId, copied).writeBytes(image.bytes) }
            access.drafts.saveOfflinePhotoDraft(userId, obligationId, copied)
            store.removePhotoDraft(userId, onlineDraft)
            withContext(ioDispatcher) { files.discard(userId, onlineDraft) }
            draft = copied
        }
        if (selected != null) {
            if (draft?.idempotencyKey == "offline-${selected.operation.clientOperationId}") {
                access.drafts.removeOfflinePhotoDraft(userId, obligationId, kind, requirementId)
            }
            val file = requireNotNull(selected.file)
            require(file.relativePath == "user-$userId/obligation-$obligationId/${file.relativePath.substringAfterLast('/')}" )
            draft = PhotoDraft(flow?.id, requirementId, kind, file.relativePath.substringAfterLast('/'),
                "offline-${selected.operation.clientOperationId}", selected.operation.capturedAt, file.contentType,
                file.checksum, selected.operation.latitude?.let { lat -> PhotoLocation(lat, requireNotNull(selected.operation.longitude),
                    requireNotNull(selected.operation.accuracyMeters)) }, selected.operation.expectedVersion, true, obligationId)
        }
        val maximum = target?.maximumCount ?: 1
        val confirmedCount = target?.evidence?.size ?: if (confirmedId == null) 0 else 1
        mutable.value = mutable.value.copy(flow = flow, flowConfirmed = false, localMode = true,
            localCanEdit = context.editable && confirmedCount + queued.size < maximum && requestedLocalOperationId == null,
            localQueuedOperationId = selected?.takeUnless { it.sync?.reconciled == true }?.operation?.clientOperationId, draft = draft, evidenceId = confirmedId,
            title = photo?.title ?: if (evidenceType == EvidenceType.SIGNATURE) "Firma de la actividad" else "Fotografía de la actividad",
            description = photo?.description, requiresLocation = target?.constraints?.get("requireGeolocation").toBoolean(),
            submissionPending = !context.editable, preview = null, sessionExpired = false, accessDenied = false,
            error = if (confirmedId != null && selected != null) null else context.reason ?:
                if (confirmedId != null) "La imagen está registrada en el servidor; conéctate para consultarla." else null)
        val restored = draft
        if (restored?.checksum != null) {
            val image = withContext(ioDispatcher) { files.inspect(userId, restored) }
            if (image.checksum != restored.checksum) throw unavailable("El archivo guardado cambió. Conservamos el registro para revisión.")
            validateImage(image)
            mutable.value = mutable.value.copy(preview = image.bytes)
        } else if (restored != null && !restored.uploadPending) {
            val imageFile = withContext(ioDispatcher) { files.file(userId, restored) }
            if (imageFile.isFile && imageFile.length() > 0) inspectDraft(restored)
        }
    }

    private suspend fun currentFlow(): ExecutionFlow {
        val flow = repository.currentExecution(obligationId)
            ?: throw unavailable("La actividad todavía no tiene una ejecución iniciada.")
        if (flow.operatorId != userId || flow.obligationId != obligationId) {
            throw OperationsFailure(OperationsFailureKind.FORBIDDEN, "La fotografía no corresponde a tu asignación.")
        }
        offline?.confirmFlow(flow)
        val pending = store.hasPendingSubmission(userId, obligationId)
        if (kind == PhotoKind.PHOTO_REQUIREMENT) {
            val target = flow.photoRequirements.firstOrNull { it.id == requirementId }
                ?: throw unavailable("El requisito fotográfico ya no está disponible.")
            if (requestedEvidenceId != null && target.evidenceId != requestedEvidenceId) throw unavailable("La fotografía no pertenece a este requisito.")
            mutable.value = mutable.value.copy(flow = flow, flowConfirmed = true, sessionExpired = false, accessDenied = false,
                title = target.title, description = target.description, evidenceId = target.evidenceId,
                preview = if (mutable.value.evidenceId == target.evidenceId) mutable.value.preview else null,
                requiresLocation = false, submissionPending = pending)
        } else {
            val target = flow.evidenceRequirements.firstOrNull { it.id == requirementId && it.type == evidenceType }
                ?: throw unavailable("El requisito no admite fotografías.")
            val requested = requestedEvidenceId ?: acceptedEvidenceId
            if (requested != null && target.evidence.none { it.id == requested }) throw unavailable("La fotografía no pertenece a este requisito.")
            val selected = requested ?: if (target.evidence.size >= target.maximumCount) target.evidence.firstOrNull()?.id else null
            mutable.value = mutable.value.copy(flow = flow, flowConfirmed = true, sessionExpired = false, accessDenied = false,
                title = if (evidenceType == EvidenceType.SIGNATURE) "Firma de la actividad" else "Fotografía de la actividad", evidenceId = selected,
                preview = if (mutable.value.evidenceId == selected) mutable.value.preview else null,
                requiresLocation = target.constraints["requireGeolocation"].toBoolean(), submissionPending = pending)
        }
        return flow
    }

    fun prepareCapture(onReady: (File) -> Unit) {
        if (!mutable.value.canCapture) return
        perform {
            if (useLocal()) {
                loadLocal()
                if (!mutable.value.localCanEdit || mutable.value.draft?.uploadPending == true) throw unavailable("La actividad no admite otra captura local.")
                val previous = mutable.value.draft
                val name = withContext(ioDispatcher) { files.createOffline(userId, obligationId) }
                val draft = PhotoDraft(mutable.value.flow?.id, requirementId, kind, name, "offline-${UUID.randomUUID()}", obligationId = obligationId)
                requireNotNull(offline).drafts.saveOfflinePhotoDraft(userId, obligationId, draft)
                mutable.value = mutable.value.copy(draft = draft, preview = null)
                previous?.let { withContext(ioDispatcher) { files.discard(userId, it) } }
                onReady(withContext(ioDispatcher) { files.file(userId, draft) })
                return@perform
            }
            val flow = currentFlow()
            if (!flow.canEdit || mutable.value.evidenceId != null || mutable.value.submissionPending) throw unavailable("La actividad no admite otra fotografía.")
            val previous = mutable.value.draft
            if (previous?.uploadPending == true) throw unavailable("Primero confirma o reintenta la subida pendiente.")
            val fileName = withContext(ioDispatcher) { files.create(userId, flow.id) }
            val draft = PhotoDraft(flow.id, requirementId, kind, fileName, "photo-${UUID.randomUUID()}")
            store.savePhotoDraft(userId, draft)
            mutable.value = mutable.value.copy(draft = draft, preview = null)
            if (previous != null) withContext(ioDispatcher) { files.discard(userId, previous) }
            onReady(withContext(ioDispatcher) { files.file(userId, draft) })
        }
    }

    fun captureReturned(success: Boolean, failureMessage: String? = null) = perform(queue = true) {
        if (mutable.value.localMode) {
            val access = requireNotNull(offline)
            val draft = access.drafts.offlinePhotoDraft(userId, obligationId, kind, requirementId) ?: return@perform
            if (draft.uploadPending) return@perform
            if (success) inspectDraft(draft) else {
                access.drafts.removeOfflinePhotoDraft(userId, obligationId, kind, requirementId)
                withContext(ioDispatcher) { files.discard(userId, draft) }
                mutable.value = mutable.value.copy(draft = null, preview = null, error = failureMessage)
            }
            return@perform
        }
        val flow = mutable.value.flow ?: currentFlow()
        val draft = store.photoDraft(userId, flow.id, kind, requirementId) ?: return@perform
        if (draft.uploadPending) return@perform
        if (success) inspectDraft(draft)
        else {
            store.removePhotoDraft(userId, draft)
            withContext(ioDispatcher) { files.discard(userId, draft) }
            mutable.value = mutable.value.copy(draft = null, preview = null)
            if (failureMessage != null) mutable.value = mutable.value.copy(error = failureMessage)
        }
    }

    private suspend fun inspectDraft(draft: PhotoDraft) {
        val photo = withContext(ioDispatcher) { files.inspect(userId, draft) }
        if (draft.checksum != null && draft.checksum != photo.checksum) throw unavailable("El archivo de la foto cambió. No se puede reintentar con otros bytes.")
        validateImage(photo)
        val inspected = draft.copy(contentType = photo.contentType, checksum = photo.checksum,
            capturedAt = draft.capturedAt ?: photo.capturedAt)
        if (inspected.obligationId != null) requireNotNull(offline).drafts.saveOfflinePhotoDraft(userId, obligationId, inspected)
        else store.savePhotoDraft(userId, inspected)
        mutable.value = mutable.value.copy(draft = inspected, preview = photo.bytes)
    }

    fun saveSignature(bytes: ByteArray) {
        if (!mutable.value.canCapture || evidenceType != EvidenceType.SIGNATURE) return
        perform {
            if (useLocal()) {
                loadLocal()
                if (!mutable.value.localCanEdit || mutable.value.draft?.uploadPending == true) throw unavailable("La actividad no admite otra firma local.")
                if (bytes.isEmpty() || bytes.size > MAX_SIGNATURE_BYTES) throw unavailable("La firma debe ser PNG de hasta 1 MB.")
                val previous = mutable.value.draft
                val name = withContext(ioDispatcher) { files.createOffline(userId, obligationId) }
                val draft = PhotoDraft(mutable.value.flow?.id, requirementId, kind, name, "offline-${UUID.randomUUID()}", obligationId = obligationId)
                requireNotNull(offline).drafts.saveOfflinePhotoDraft(userId, obligationId, draft)
                mutable.value = mutable.value.copy(draft = draft, preview = null)
                withContext(ioDispatcher) { files.file(userId, draft).writeBytes(bytes) }
                inspectDraft(draft)
                previous?.let { withContext(ioDispatcher) { files.discard(userId, it) } }
                return@perform
            }
            val flow = currentFlow()
            if (!flow.canEdit || mutable.value.evidenceId != null || mutable.value.submissionPending) {
                throw unavailable("La actividad no admite otra firma.")
            }
            val previous = mutable.value.draft
            if (previous?.uploadPending == true) throw unavailable("Primero confirma o reintenta la firma pendiente.")
            if (bytes.isEmpty() || bytes.size > MAX_SIGNATURE_BYTES) throw unavailable("La firma debe ser PNG de hasta 1 MB.")
            val name = withContext(ioDispatcher) { files.create(userId, flow.id) }
            val draft = PhotoDraft(flow.id, requirementId, kind, name, "signature-${UUID.randomUUID()}")
            store.savePhotoDraft(userId, draft)
            mutable.value = mutable.value.copy(draft = draft, preview = null)
            withContext(ioDispatcher) { files.file(userId, draft).writeBytes(bytes) }
            inspectDraft(draft)
            if (previous != null) withContext(ioDispatcher) { files.discard(userId, previous) }
        }
    }

    private fun validateImage(image: CapturedPhoto) {
        if (evidenceType == EvidenceType.SIGNATURE && (image.contentType != "image/png" || image.bytes.size > MAX_SIGNATURE_BYTES)) {
            throw unavailable("La firma debe ser PNG de hasta 1 MB.")
        }
    }

    fun attachLocation() {
        if (!mutable.value.canCapture || mutable.value.draft?.checksum == null) return
        perform {
            val draft = mutable.value.draft ?: return@perform
            val point = location.current()
            require(point.latitude in -90.0..90.0 && point.longitude in -180.0..180.0 && point.accuracyMeters > 0)
            val updated = draft.copy(location = point)
            if (updated.obligationId != null) requireNotNull(offline).drafts.saveOfflinePhotoDraft(userId, obligationId, updated)
            else store.savePhotoDraft(userId, updated)
            mutable.value = mutable.value.copy(draft = updated)
        }
    }

    fun upload() {
        if (!mutable.value.canUpload) return
        perform {
            if (useLocal()) {
                loadLocal()
                var localDraft = mutable.value.draft ?: return@perform
                if (mutable.value.localQueuedOperationId != null) return@perform
                if (!mutable.value.localCanEdit && !localDraft.uploadPending) throw unavailable("La actividad ya no admite nuevas fotografías.")
                val image = withContext(ioDispatcher) { files.inspect(userId, localDraft) }
                validateImage(image)
                if (image.checksum != localDraft.checksum) throw unavailable("El archivo cambió; no se guardarán otros bytes con la misma solicitud.")
                val access = requireNotNull(offline)
                localDraft = localDraft.copy(uploadPending = true)
                access.drafts.saveOfflinePhotoDraft(userId, obligationId, localDraft)
                mutable.value = mutable.value.copy(draft = localDraft)
                val capture = OfflineEvidenceCapture(access.operationId(localDraft.idempotencyKey), kind, requirementId, evidenceType,
                    requireNotNull(localDraft.capturedAt), location = localDraft.location,
                    file = OfflineFileReference("user-$userId/obligation-$obligationId/${localDraft.fileName}", evidenceType,
                        image.contentType, image.checksum, image.bytes.size.toLong()))
                val saved = try { access.save(capture) } catch (failure: IllegalArgumentException) {
                    if (access.load().queued.none { it.operation.clientOperationId == capture.operationId }) {
                        val rejected = localDraft.copy(uploadPending = false)
                        access.drafts.saveOfflinePhotoDraft(userId, obligationId, rejected)
                        mutable.value = mutable.value.copy(draft = rejected)
                    }
                    throw unavailable(failure.message ?: "Revisa la fotografía antes de guardarla.")
                }
                mutable.value = mutable.value.copy(localQueuedOperationId = saved.operation.clientOperationId, localCanEdit = false)
                access.drafts.removeOfflinePhotoDraft(userId, obligationId, kind, requirementId)
                return@perform
            }
            var draft = mutable.value.draft ?: return@perform
            val flow = currentFlow()
            val already = findUploadedDraft(flow, draft)
            if (already != null) {
                accept(already, draft)
                return@perform
            }
            mutable.value.evidenceId?.let {
                loadRegistered(it)
                throw unavailable("Este requisito ya tiene una fotografía registrada; no puede reemplazarse.")
            }
            val photo = withContext(ioDispatcher) { files.inspect(userId, draft) }
            validateImage(photo)
            if (photo.checksum != draft.checksum) throw unavailable("El archivo cambió; no se enviarán otros bytes con la misma solicitud.")
            if (!draft.uploadPending) {
                if (!flow.canEdit || mutable.value.submissionPending) throw unavailable("La actividad ya no admite fotografías.")
                if (mutable.value.requiresLocation && draft.location == null) throw unavailable("Este requisito exige registrar la ubicación de la foto.")
                draft = draft.copy(expectedVersion = flow.version, uploadPending = true)
                store.savePhotoDraft(userId, draft)
                mutable.value = mutable.value.copy(draft = draft)
            }
            val evidenceId = try {
                repository.uploadPhoto(PhotoUpload(draft, photo.bytes, evidenceType))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val recovered = try {
                    val latest = currentFlow()
                    findUploadedDraft(latest, draft)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
                if (recovered != null) {
                    accept(recovered, draft)
                    return@perform
                }
                val failure = error as? OperationsFailure
                if (failure != null && failure.kind !in setOf(OperationsFailureKind.SERVER, OperationsFailureKind.UNKNOWN)) {
                    val rejected = draft.copy(uploadPending = false, expectedVersion = null)
                    store.savePhotoDraft(userId, rejected)
                    mutable.value = mutable.value.copy(draft = rejected)
                    throw error
                }
                throw OperationsFailure(OperationsFailureKind.SERVER,
                    "No se confirmó la subida. Conservamos la foto: actualiza o reintenta sin volver a tomarla.")
            }
            accept(evidenceId, draft)
        }
    }

    private suspend fun findUploadedDraft(flow: ExecutionFlow, draft: PhotoDraft): Long? {
        val checksum = draft.checksum ?: return null
        if (kind == PhotoKind.EVIDENCE_REQUIREMENT) {
            return flow.evidenceRequirements.firstOrNull { it.id == requirementId }?.evidence
                ?.firstOrNull { evidence -> evidence.checksum == checksum && evidence.capturedAt != null &&
                    runCatching { java.time.Instant.parse(evidence.capturedAt) == java.time.Instant.parse(draft.capturedAt) }.getOrDefault(false) }?.id
        }
        val id = flow.photoRequirements.firstOrNull { it.id == requirementId }?.evidenceId ?: return null
        val registered = repository.photoContent(id)
        return if (withContext(ioDispatcher) { photoChecksum(registered.bytes) } == checksum) id else null
    }

    private suspend fun accept(evidenceId: Long, draft: PhotoDraft) {
        acceptedEvidenceId = evidenceId
        mutable.value = mutable.value.copy(evidenceId = evidenceId)
        store.removePhotoDraft(userId, draft)
        withContext(ioDispatcher) { files.discard(userId, draft) }
        mutable.value = mutable.value.copy(draft = null)
        loadRegistered(evidenceId)
    }

    private suspend fun loadRegistered(evidenceId: Long) {
        val photo = repository.photoContent(evidenceId)
        mutable.value = mutable.value.copy(evidenceId = evidenceId, preview = photo.bytes)
    }

    fun discard() {
        val draft = mutable.value.draft ?: return
        if (draft.uploadPending || mutable.value.busy) return
        perform {
            if (draft.obligationId != null) requireNotNull(offline).drafts.removeOfflinePhotoDraft(userId, obligationId, kind, requirementId)
            else store.removePhotoDraft(userId, draft)
            withContext(ioDispatcher) { files.discard(userId, draft) }
            mutable.value = mutable.value.copy(draft = null,
                preview = if (mutable.value.evidenceId != null) mutable.value.preview else null)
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
                            loadLocal()
                            mutable.value = mutable.value.copy(error = "Sin conexión. La captura se conserva; puedes guardarla en este dispositivo.")
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) {
                            mutable.value = mutable.value.copy(localCanEdit = false, flowConfirmed = false,
                                error = "No se pudo recuperar la captura local. Los registros pendientes se conservan; vuelve a intentarlo.")
                        }
                        return@withLock
                    }
                    val denied = failure?.kind in setOf(OperationsFailureKind.FORBIDDEN, OperationsFailureKind.UNAUTHENTICATED)
                    if (denied) {
                        try { offline?.invalidateAccess() }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { /* Se bloquea el acceso aunque falle el almacenamiento. */ }
                    }
                    mutable.value = mutable.value.copy(error = failure?.message ?: "No se pudo preparar o consultar la foto. Inténtalo nuevamente.",
                        sessionExpired = failure?.kind == OperationsFailureKind.UNAUTHENTICATED,
                        accessDenied = denied,
                        localCanEdit = if (denied) false else mutable.value.localCanEdit,
                        flowConfirmed = if (denied) false else mutable.value.flowConfirmed,
                        preview = if (denied) null else mutable.value.preview)
                } finally { mutable.value = mutable.value.copy(busy = false) }
            }
        }
    }

    private fun unavailable(message: String) = OperationsFailure(OperationsFailureKind.INVALID_REQUEST, message)
}
