package com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveAction
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveActionState
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveActionStatus
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveAttentionDraft
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveAttentionFile
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveAttentionPhoto
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveAttentionSubmission
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveAttentionUpload
import com.opervia.example.serviceCompliance.features.operations.domain.model.OperationsFailure
import com.opervia.example.serviceCompliance.features.operations.domain.model.OperationsFailureKind
import com.opervia.example.serviceCompliance.features.operations.domain.model.PendingCorrectiveAttention
import com.opervia.example.serviceCompliance.features.operations.domain.repository.CorrectiveAttentionStore
import com.opervia.example.serviceCompliance.features.operations.domain.repository.CorrectiveEvidenceFiles
import com.opervia.example.serviceCompliance.features.operations.domain.repository.FollowUpRepository
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_PHOTOS = 5
private const val MAX_DETAILS = 2000
private const val DRAFT_SAVE_DELAY_MS = 300L

data class CorrectiveActionUiState(
    val action: CorrectiveAction? = null,
    val submissions: List<CorrectiveAttentionSubmission> = emptyList(),
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val error: String? = null,
    val sessionExpired: Boolean = false,
    val accessDenied: Boolean = false,
    val details: String = "",
    val photos: List<CorrectiveAttentionPhoto> = emptyList(),
    val pending: PendingCorrectiveAttention? = null,
    val pendingFilesMissing: Boolean = false,
    val preview: ByteArray? = null,
    val previewName: String? = null,
    val captureFileName: String? = null,
    val submitting: Boolean = false,
    val submitError: String? = null,
    val info: String? = null,
    val evidencePreview: ByteArray? = null,
    val evidencePreviewLabel: String? = null,
    val evidencePreviewLoading: Boolean = false
) {
    val canEdit: Boolean
        get() = !loading && !submitting && pending == null && !sessionExpired && !accessDenied &&
            action?.canSubmitAttention == true

    val canSubmit: Boolean
        get() = canEdit && details.isNotBlank() && details.length <= MAX_DETAILS &&
            photos.size in 1..MAX_PHOTOS
}

/**
 * Atención de una acción correctiva asignada.
 *
 * El borrador y la solicitud incierta viven separados por cuenta y acción. Antes de enviar se
 * persiste la clave de idempotencia y las huellas de las fotografías; un reintento reutiliza
 * exactamente la misma solicitud para que el backend pueda responder sin duplicar el envío.
 */
class CorrectiveActionViewModel(
    private val repository: FollowUpRepository,
    private val store: CorrectiveAttentionStore,
    private val files: CorrectiveEvidenceFiles,
    private val userId: Long,
    private val actionId: Long,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val newIdempotencyKey: () -> String = { "ca-${UUID.randomUUID()}" }
) : ViewModel() {
    private val mutable = MutableStateFlow(CorrectiveActionUiState(loading = true))
    val state = mutable.asStateFlow()
    private var draftSave: Job? = null

    init {
        viewModelScope.launch { load(keepVisible = false) }
    }

    fun refresh() {
        if (mutable.value.loading || mutable.value.submitting) return
        viewModelScope.launch { load(keepVisible = mutable.value.loaded) }
    }

    /** Recarga al reabrir el detalle sin duplicar la carga inicial del ViewModel. */
    fun refreshIfLoaded() {
        if (!mutable.value.loaded) return
        refresh()
    }

    fun updateDetails(value: String) {
        if (!mutable.value.canEdit || value.length > MAX_DETAILS) return
        mutable.value = mutable.value.copy(details = value, submitError = null)
        draftSave?.cancel()
        draftSave = viewModelScope.launch {
            delay(DRAFT_SAVE_DELAY_MS)
            persistDraft()
        }
    }

    /** Guarda el texto pendiente antes de abandonar la pantalla. */
    fun flushDraft() {
        if (!mutable.value.canEdit) return
        draftSave?.cancel()
        viewModelScope.launch { persistDraft() }
    }

    fun prepareCapture(onReady: (File) -> Unit) {
        val current = mutable.value
        if (!current.canEdit || current.photos.size >= MAX_PHOTOS || current.captureFileName != null) return
        viewModelScope.launch {
            try {
                val name = withContext(ioDispatcher) { files.create(userId, actionId) }
                val file = withContext(ioDispatcher) { files.file(userId, actionId, name) }
                mutable.value = mutable.value.copy(captureFileName = name, submitError = null)
                onReady(file)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutable.value = mutable.value.copy(
                    submitError = error.message ?: "No se pudo preparar la cámara del dispositivo."
                )
            }
        }
    }

    fun captureReturned(success: Boolean, failureMessage: String? = null) {
        val name = mutable.value.captureFileName ?: return
        viewModelScope.launch {
            try {
                if (!success) {
                    discardFile(name)
                    mutable.value = mutable.value.copy(
                        captureFileName = null,
                        submitError = failureMessage ?: "No se recibió la fotografía. Inténtalo de nuevo."
                    )
                    return@launch
                }
                val image = withContext(ioDispatcher) { files.inspect(userId, actionId, name) }
                val current = mutable.value
                if (!current.canEdit) {
                    discardFile(name)
                    mutable.value = current.copy(
                        captureFileName = null,
                        submitError = "La acción ya no admite nuevas fotografías."
                    )
                    return@launch
                }
                if (current.photos.size >= MAX_PHOTOS) {
                    discardFile(name)
                    mutable.value = current.copy(
                        captureFileName = null,
                        submitError = "Puedes adjuntar como máximo $MAX_PHOTOS fotografías."
                    )
                    return@launch
                }
                val photo = CorrectiveAttentionPhoto(
                    fileName = name,
                    contentType = image.contentType,
                    checksum = image.checksum,
                    capturedAt = safeCapturedAt(image.capturedAt),
                    fileSize = image.bytes.size.toLong()
                )
                val photos = current.photos + photo
                val draft = CorrectiveAttentionDraft(current.details, photos)
                store.saveDraft(userId, actionId, draft)
                mutable.value = current.copy(
                    photos = photos,
                    preview = image.bytes,
                    previewName = name,
                    captureFileName = null,
                    submitError = null
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                discardFile(name)
                mutable.value = mutable.value.copy(
                    captureFileName = null,
                    submitError = error.message ?: "La fotografía no se pudo validar."
                )
            }
        }
    }

    fun capturePermissionDenied() {
        mutable.value = mutable.value.copy(submitError = "Concede el permiso de cámara para tomar una fotografía.")
    }

    fun removePhoto(photo: CorrectiveAttentionPhoto) {
        val current = mutable.value
        if (!current.canEdit || current.photos.none { it.fileName == photo.fileName }) return
        viewModelScope.launch {
            val photos = current.photos.filterNot { it.fileName == photo.fileName }
            try {
                store.saveDraft(userId, actionId, CorrectiveAttentionDraft(current.details, photos))
                discardFile(photo.fileName)
                mutable.value = mutable.value.copy(
                    photos = photos,
                    preview = photos.lastOrNull()?.let { preview(it) },
                    previewName = photos.lastOrNull()?.fileName,
                    submitError = null
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutable.value = mutable.value.copy(
                    submitError = error.message ?: "No se pudo quitar la fotografía."
                )
            }
        }
    }

    fun previewPhoto(photo: CorrectiveAttentionPhoto) {
        val current = mutable.value
        if (current.photos.none { it.fileName == photo.fileName }) return
        if (current.previewName == photo.fileName && current.preview != null) return
        viewModelScope.launch {
            val bytes = preview(photo)
            mutable.value = if (bytes != null) {
                mutable.value.copy(preview = bytes, previewName = photo.fileName)
            } else {
                mutable.value.copy(submitError = "No se pudo abrir la fotografía guardada. Vuelve a capturarla.")
            }
        }
    }

    fun submit() {
        val current = mutable.value
        val action = current.action ?: return
        if (!current.canSubmit || current.submitting) return
        val details = current.details.trim()
        if (details.isEmpty() || details.length > MAX_DETAILS) {
            mutable.value = current.copy(submitError = "Describe la atención con un máximo de 2000 caracteres.")
            return
        }
        if (current.photos.size !in 1..MAX_PHOTOS) {
            mutable.value = current.copy(submitError = "Adjunta entre 1 y 5 fotografías.")
            return
        }
        val pending = try {
            PendingCorrectiveAttention(newIdempotencyKey(), action.version, details, current.photos)
        } catch (error: IllegalArgumentException) {
            mutable.value = current.copy(submitError = error.message ?: "El envío no es válido.")
            return
        }
        // Bloquea un segundo toque antes de la primera escritura suspendida en disco.
        draftSave?.cancel()
        mutable.value = current.copy(submitting = true, submitError = null)
        viewModelScope.launch {
            try {
                store.savePending(userId, actionId, pending)
                mutable.value = mutable.value.copy(
                    pending = pending,
                    details = details,
                    submitError = null,
                    info = null
                )
                send(pending)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutable.value = mutable.value.copy(
                    submitError = error.message ?: "No se pudo guardar el intento de envío."
                )
            } finally {
                mutable.value = mutable.value.copy(submitting = false)
            }
        }
    }

    fun retryPending() {
        val pending = mutable.value.pending ?: return
        if (mutable.value.submitting || mutable.value.loading || mutable.value.sessionExpired ||
            mutable.value.accessDenied || mutable.value.pendingFilesMissing) return
        mutable.value = mutable.value.copy(submitting = true, submitError = null)
        viewModelScope.launch { send(pending) }
    }

    /**
     * Conserva el detalle y las fotografías como borrador local, pero libera el intento incierto
     * para que el operario pueda corregirlo si el servidor ya no admite esa versión.
     */
    fun discardPendingAsDraft() {
        val pending = mutable.value.pending ?: return
        if (mutable.value.submitting) return
        viewModelScope.launch {
            try {
                convertPendingToDraft(
                    pending,
                    "El intento se conservó como borrador. Revisa el detalle y vuelve a enviarlo cuando la acción lo permita."
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutable.value = mutable.value.copy(
                    submitError = error.message ?: "No se pudo conservar el intento como borrador."
                )
            }
        }
    }

    /** Traslada el intento incierto a un borrador editable sin perder el detalle ni las fotografías. */
    private suspend fun convertPendingToDraft(
        pending: PendingCorrectiveAttention,
        info: String
    ) {
        store.saveDraft(userId, actionId, CorrectiveAttentionDraft(pending.details, pending.photos))
        store.clearPending(userId, actionId)
        mutable.value = mutable.value.copy(
            pending = null,
            pendingFilesMissing = false,
            details = pending.details,
            photos = pending.photos,
            preview = pending.photos.lastOrNull()?.let { preview(it) },
            previewName = pending.photos.lastOrNull()?.fileName,
            submitError = null,
            info = info
        )
    }

    fun dismissInfo() {
        mutable.value = mutable.value.copy(info = null)
    }

    fun previewEvidence(submissionNumber: Int, evidenceId: Long) {
        if (mutable.value.evidencePreviewLoading) return
        mutable.value = mutable.value.copy(
            evidencePreviewLoading = true,
            evidencePreviewLabel = "Intento $submissionNumber · evidencia $evidenceId"
        )
        viewModelScope.launch {
            try {
                val photo = repository.correctiveEvidenceContent(actionId, evidenceId)
                mutable.value = mutable.value.copy(
                    evidencePreview = photo.bytes,
                    evidencePreviewLabel = "Intento $submissionNumber · evidencia $evidenceId"
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val failure = error as? OperationsFailure
                mutable.value = mutable.value.copy(
                    evidencePreview = null,
                    evidencePreviewLabel = null,
                    submitError = when (failure?.kind) {
                        OperationsFailureKind.UNAUTHENTICATED ->
                            "La sesión venció. Inicia sesión nuevamente para consultar la evidencia."
                        OperationsFailureKind.NOT_FOUND -> "La evidencia ya no está disponible."
                        else -> error.message ?: "No se pudo descargar la evidencia."
                    },
                    sessionExpired = mutable.value.sessionExpired ||
                        failure?.kind == OperationsFailureKind.UNAUTHENTICATED
                )
            } finally {
                mutable.value = mutable.value.copy(evidencePreviewLoading = false)
            }
        }
    }

    fun dismissEvidencePreview() {
        mutable.value = mutable.value.copy(evidencePreview = null, evidencePreviewLabel = null)
    }

    private suspend fun load(keepVisible: Boolean) {
        mutable.value = mutable.value.copy(
            loading = true,
            error = null,
            accessDenied = false,
            sessionExpired = false
        )
        try {
            val action = repository.correctiveAction(actionId)
            if (action.assigneeId != userId) {
                throw OperationsFailure(
                    OperationsFailureKind.FORBIDDEN,
                    "Esta acción correctiva no está asignada a tu cuenta."
                )
            }
            val submissions = repository.correctiveSubmissions(actionId)
            var draft = store.draft(userId, actionId)
            var pending = store.pending(userId, actionId)
            var info: String? = null
            var pendingFilesMissing = false
            if (pending != null) {
                val confirmed = confirmedSubmission(pending, submissions)
                if (confirmed != null) {
                    store.clearPending(userId, actionId)
                    store.clearDraft(userId, actionId)
                    pending.photos.forEach { discardFile(it.fileName) }
                    pending = null
                    draft = null
                    info = "El intento anterior quedó confirmado como atención ${confirmed.submissionNumber}. No se envió dos veces."
                } else {
                    pendingFilesMissing = pending.photos.any { !fileExists(it.fileName) }
                }
            }
            val photos = pending?.photos ?: draft?.photos.orEmpty()
            val details = pending?.details ?: draft?.details.orEmpty()
            mutable.value = mutable.value.copy(
                action = action,
                submissions = submissions.sortedBy { it.submissionNumber },
                loaded = true,
                details = details.take(MAX_DETAILS),
                photos = photos.take(MAX_PHOTOS),
                pending = pending,
                pendingFilesMissing = pendingFilesMissing,
                preview = photos.lastOrNull()?.let { preview(it) },
                previewName = photos.lastOrNull()?.fileName,
                captureFileName = null,
                info = info ?: mutable.value.info,
                submitError = null
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val failure = error as? OperationsFailure
            val denied = failure?.kind in setOf(
                OperationsFailureKind.UNAUTHENTICATED, OperationsFailureKind.FORBIDDEN,
                OperationsFailureKind.NOT_FOUND
            )
            mutable.value = mutable.value.copy(
                error = when (failure?.kind) {
                    OperationsFailureKind.UNAUTHENTICATED ->
                        "La sesión venció. Inicia sesión nuevamente para consultar esta acción."
                    OperationsFailureKind.FORBIDDEN ->
                        "Esta acción correctiva no está asignada a tu cuenta."
                    OperationsFailureKind.NOT_FOUND ->
                        "La acción correctiva ya no está disponible para tu cuenta."
                    else -> error.message ?: "No se pudo consultar la acción correctiva."
                },
                action = if (keepVisible && !denied) mutable.value.action else null,
                submissions = if (keepVisible && !denied) mutable.value.submissions else emptyList(),
                evidencePreview = null,
                sessionExpired = mutable.value.sessionExpired ||
                    failure?.kind == OperationsFailureKind.UNAUTHENTICATED,
                accessDenied = failure?.kind == OperationsFailureKind.FORBIDDEN
            )
        } finally {
            mutable.value = mutable.value.copy(loading = false)
        }
    }

    private suspend fun send(pending: PendingCorrectiveAttention) {
        mutable.value = mutable.value.copy(submitting = true, submitError = null)
        try {
            val upload = buildUpload(pending)
            val submission = repository.submitCorrectiveAttention(actionId, upload)
            completeSubmission(submission, pending)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val failure = error as? OperationsFailure
            if (failure?.kind == OperationsFailureKind.CONFLICT) {
                try {
                    val action = repository.correctiveAction(actionId)
                    if (action.assigneeId != userId) {
                        throw OperationsFailure(OperationsFailureKind.FORBIDDEN,
                            "Esta acción correctiva no está asignada a tu cuenta.")
                    }
                    val submissions = repository.correctiveSubmissions(actionId)
                    val reconciled = confirmedSubmission(pending, submissions)
                    if (reconciled != null) {
                        completeSubmission(reconciled, pending)
                        return
                    }
                    mutable.value = mutable.value.copy(
                        action = action,
                        submissions = submissions.sortedBy { it.submissionNumber }
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (refreshError: Exception) {
                    val refreshFailure = refreshError as? OperationsFailure
                    if (refreshFailure?.kind == OperationsFailureKind.UNAUTHENTICATED) {
                        mutable.value = mutable.value.copy(sessionExpired = true, action = null,
                            submissions = emptyList(), evidencePreview = null)
                    } else if (refreshFailure?.kind in setOf(OperationsFailureKind.FORBIDDEN,
                            OperationsFailureKind.NOT_FOUND)) {
                        mutable.value = mutable.value.copy(accessDenied = true, action = null,
                            submissions = emptyList(), evidencePreview = null)
                    }
                }
                // Una respuesta incierta conserva su identidad y sus fotos. El operario puede
                // actualizar y recuperar explícitamente el borrador, sin crear otro envío a ciegas.
            }
            mutable.value = mutable.value.copy(
                action = if (failure?.kind in setOf(OperationsFailureKind.UNAUTHENTICATED,
                        OperationsFailureKind.FORBIDDEN, OperationsFailureKind.NOT_FOUND)) null else mutable.value.action,
                submissions = if (failure?.kind in setOf(OperationsFailureKind.UNAUTHENTICATED,
                        OperationsFailureKind.FORBIDDEN, OperationsFailureKind.NOT_FOUND)) emptyList() else mutable.value.submissions,
                accessDenied = mutable.value.accessDenied || failure?.kind in setOf(
                    OperationsFailureKind.FORBIDDEN, OperationsFailureKind.NOT_FOUND),
                submitError = when (failure?.kind) {
                    OperationsFailureKind.UNAUTHENTICATED ->
                        "La sesión venció. El envío quedó guardado con su clave para reintentarlo."
                    OperationsFailureKind.FORBIDDEN ->
                        "La acción ya no está asignada a tu cuenta. El intento local se conserva."
                    OperationsFailureKind.NOT_FOUND ->
                        "La acción correctiva ya no está disponible. El intento local se conserva."
                    OperationsFailureKind.CONFLICT -> conflictMessage(failure.code)
                    else -> error.message ?: "No se pudo confirmar el envío. Reintenta con la misma solicitud."
                },
                sessionExpired = mutable.value.sessionExpired ||
                    failure?.kind == OperationsFailureKind.UNAUTHENTICATED
            )
        } finally {
            mutable.value = mutable.value.copy(submitting = false)
        }
    }

    private suspend fun completeSubmission(
        submission: CorrectiveAttentionSubmission,
        pending: PendingCorrectiveAttention
    ) {
        store.clearPending(userId, actionId)
        store.clearDraft(userId, actionId)
        pending.photos.forEach { discardFile(it.fileName) }
        mutable.value = mutable.value.copy(
            pending = null,
            pendingFilesMissing = false,
            details = "",
            photos = emptyList(),
            preview = null,
            previewName = null,
            captureFileName = null,
            submitError = null,
            info = "Atención ${submission.submissionNumber} enviada. El supervisor revisará las fotografías."
        )
        // La atención ya fue aceptada. Aunque falle la consulta posterior, no se ofrece enviarla otra vez.
        mutable.value = mutable.value.copy(
            action = mutable.value.action?.copy(
                state = CorrectiveActionState.ATTENTION_SUBMITTED,
                status = CorrectiveActionStatus.ATTENTION_SUBMITTED,
                version = submission.actionVersion
            ),
            submissions = (mutable.value.submissions + submission).distinctBy { it.id }
        )
        try {
            val action = repository.correctiveAction(actionId)
            if (action.assigneeId != userId) {
                throw OperationsFailure(OperationsFailureKind.FORBIDDEN, "La asignación cambió.")
            }
            val submissions = repository.correctiveSubmissions(actionId)
            mutable.value = mutable.value.copy(
                action = action,
                submissions = submissions.sortedBy { it.submissionNumber },
                loaded = true
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val kind = (error as? OperationsFailure)?.kind
            val denied = kind in setOf(OperationsFailureKind.UNAUTHENTICATED,
                OperationsFailureKind.FORBIDDEN, OperationsFailureKind.NOT_FOUND)
            mutable.value = mutable.value.copy(
                action = if (denied) null else mutable.value.action,
                submissions = if (denied) emptyList() else mutable.value.submissions,
                sessionExpired = kind == OperationsFailureKind.UNAUTHENTICATED,
                accessDenied = kind in setOf(OperationsFailureKind.FORBIDDEN, OperationsFailureKind.NOT_FOUND),
                error = "La atención fue enviada. Actualiza para consultar el estado más reciente."
            )
        }
    }

    private fun confirmedSubmission(
        pending: PendingCorrectiveAttention,
        submissions: List<CorrectiveAttentionSubmission>
    ): CorrectiveAttentionSubmission? = submissions.firstOrNull { submission ->
        // El backend registra la versión de la acción después de incrementarla al guardar el envío.
        submission.correctiveActionId == actionId &&
            submission.actionVersion == pending.expectedVersion + 1 &&
            submission.details == pending.details.trim() &&
            submission.evidence.size == pending.photos.size &&
            submission.evidence.map { it.checksum }.sorted() ==
            pending.photos.map { it.checksum }.sorted()
    }

    private suspend fun buildUpload(pending: PendingCorrectiveAttention): CorrectiveAttentionUpload {
        val uploads = pending.photos.map { photo ->
            val image = withContext(ioDispatcher) { files.inspect(userId, actionId, photo.fileName) }
            if (image.checksum != photo.checksum || image.contentType != photo.contentType) {
                throw OperationsFailure(
                    OperationsFailureKind.INVALID_REQUEST,
                    "Una fotografía local cambió. Vuelve a capturarla antes de enviar."
                )
            }
            CorrectiveAttentionFile(image.bytes, image.contentType, photo.capturedAt)
        }
        return CorrectiveAttentionUpload(
            idempotencyKey = pending.idempotencyKey,
            expectedVersion = pending.expectedVersion,
            details = pending.details,
            files = uploads
        )
    }

    private suspend fun persistDraft() {
        val current = mutable.value
        if (!current.canEdit) return
        try {
            store.saveDraft(userId, actionId, CorrectiveAttentionDraft(current.details, current.photos))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            mutable.value = mutable.value.copy(
                submitError = "El borrador no se pudo guardar en este dispositivo."
            )
        }
    }

    private suspend fun preview(photo: CorrectiveAttentionPhoto): ByteArray? =
        withContext(ioDispatcher) {
            runCatching { files.inspect(userId, actionId, photo.fileName).bytes }.getOrNull()
        }

    private suspend fun fileExists(name: String): Boolean = withContext(ioDispatcher) {
        runCatching { files.file(userId, actionId, name).isFile }.getOrDefault(false)
    }

    private suspend fun discardFile(name: String) {
        withContext(ioDispatcher) { runCatching { files.discard(userId, actionId, name) } }
    }

    private fun safeCapturedAt(value: String): String {
        val parsed = runCatching { Instant.parse(value) }.getOrNull()
        return if (parsed == null || parsed.isAfter(Instant.now())) Instant.now().toString() else value
    }

    private fun conflictMessage(code: String?): String = when (code) {
        "VERSION_CONFLICT" ->
            "La acción cambió desde la última lectura. Revisa el estado y vuelve a enviar; tus fotografías se conservan."
        "CORRECTIVE_ACTION_INVALID_STATE" ->
            "La acción ya no admite un nuevo envío. Revisa la respuesta del supervisor; tus fotografías se conservan."
        "IDEMPOTENCY_KEY_MISMATCH" ->
            "La clave del intento ya se usó con otro contenido. Conserva el borrador y revisa las fotografías."
        else -> "El servidor rechazó el envío porque la acción cambió. Actualiza y revisa el intento."
    }

}
