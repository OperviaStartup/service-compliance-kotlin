package com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel

import com.opervia.example.serviceCompliance.features.operations.domain.model.CapturedPhoto
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveAction
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveActionState
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveActionStatus
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveAttentionDraft
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveAttentionPhoto
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveAttentionSubmission
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveAttentionUpload
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveEvidence
import com.opervia.example.serviceCompliance.features.operations.domain.model.NotificationReadState
import com.opervia.example.serviceCompliance.features.operations.domain.model.OperatorNotificationPage
import com.opervia.example.serviceCompliance.features.operations.domain.model.OperationsFailure
import com.opervia.example.serviceCompliance.features.operations.domain.model.OperationsFailureKind
import com.opervia.example.serviceCompliance.features.operations.domain.model.PendingCorrectiveAttention
import com.opervia.example.serviceCompliance.features.operations.domain.model.PrivatePhoto
import com.opervia.example.serviceCompliance.features.operations.domain.repository.CorrectiveAttentionStore
import com.opervia.example.serviceCompliance.features.operations.domain.repository.CorrectiveEvidenceFiles
import com.opervia.example.serviceCompliance.features.operations.domain.repository.FollowUpRepository
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CorrectiveActionViewModelTest {
    private lateinit var temp: File

    @Before fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        temp = Files.createTempDirectory("corrective-test").toFile()
    }

    @After fun tearDown() {
        Dispatchers.resetMain()
        temp.deleteRecursively()
    }

    @Test fun loadRestoresDraftPhotosAndSubmissions() = runTest {
        val fixture = Fixture()
        val photo = fixture.files.seed("photo-1.jpg", "sum-1")
        fixture.store.drafts[key] = CorrectiveAttentionDraft("Detalle previo", listOf(photo))
        fixture.repository.submissions += submission(1, checksum = "old")
        val model = fixture.model(this)
        advanceUntilIdle()

        val state = model.state.value
        assertEquals(ACTION, state.action?.id)
        assertEquals(listOf(1), state.submissions.map { it.submissionNumber })
        assertEquals("Detalle previo", state.details)
        assertEquals(listOf("photo-1.jpg"), state.photos.map { it.fileName })
        assertTrue(state.canSubmit)
        assertTrue(state.loaded)
        assertNotNull(state.preview)
        assertNull(state.submitError)
    }

    @Test fun returnedActionStaysOpenForResubmission() = runTest {
        val fixture = Fixture(action(ACTION, state = CorrectiveActionState.RETURNED))
        val photo = fixture.files.seed("photo-1.jpg", "sum-1")
        fixture.store.drafts[key] = CorrectiveAttentionDraft("Corrección", listOf(photo))
        val model = fixture.model(this)
        advanceUntilIdle()

        assertTrue(model.state.value.canSubmit)
        assertTrue(model.state.value.canEdit)
    }

    @Test fun lostResponseIsRetriedWithTheSameKeyAndContent() = runTest {
        val fixture = Fixture()
        val photo = fixture.files.seed("photo-1.jpg", "sum-1")
        fixture.store.drafts[key] = CorrectiveAttentionDraft("Trabajo realizado", listOf(photo))
        var attempts = 0
        fixture.repository.onSubmit = { _, upload ->
            attempts++
            if (attempts == 1) throw IOException("Se perdió la respuesta del servidor")
            submission(1, version = upload.expectedVersion, details = upload.details)
        }
        val model = fixture.model(this)
        advanceUntilIdle()

        model.submit()
        advanceUntilIdle()
        assertNotNull("El intento incierto debe conservarse", model.state.value.pending)
        assertNotNull(model.state.value.submitError)
        assertEquals(1, fixture.repository.uploads.size)

        model.retryPending()
        advanceUntilIdle()
        val first = fixture.repository.uploads.first()
        val second = fixture.repository.uploads.last()
        assertEquals(first.idempotencyKey, second.idempotencyKey)
        assertEquals(first.details, second.details)
        assertEquals(first.files.size, second.files.size)
        assertEquals("ca-test-key-01", second.idempotencyKey)
        assertNull(model.state.value.pending)
        assertNull(fixture.store.pending(USER, ACTION))
        assertNull(fixture.store.draft(USER, ACTION))
        assertTrue(model.state.value.photos.isEmpty())
        assertTrue(model.state.value.info!!.contains("Atención 1"))
        assertTrue(fixture.files.discarded.contains("photo-1.jpg"))
    }

    @Test fun conflictWithMatchingSubmissionCompletesWithoutDuplicating() = runTest {
        val fixture = Fixture()
        val photo = fixture.files.seed("photo-1.jpg", "sum-1")
        fixture.store.drafts[key] = CorrectiveAttentionDraft("Trabajo realizado", listOf(photo))
        fixture.repository.onSubmit = { _, _ ->
            throw OperationsFailure(OperationsFailureKind.CONFLICT, "Conflicto", "VERSION_CONFLICT")
        }
        fixture.repository.submissions += submission(
            1,
            version = 4,
            details = "Trabajo realizado",
            checksum = "sum-1"
        )
        val model = fixture.model(this)
        advanceUntilIdle()

        model.submit()
        advanceUntilIdle()

        assertEquals(1, fixture.repository.uploads.size)
        assertNull(model.state.value.pending)
        assertTrue(model.state.value.photos.isEmpty())
        assertTrue(model.state.value.info!!.contains("Atención 1"))
        assertNull(fixture.store.pending(USER, ACTION))
    }

    @Test fun conflictWithoutMatchingSubmissionKeepsAttemptForRefresh() = runTest {
        val fixture = Fixture()
        val photo = fixture.files.seed("photo-1.jpg", "sum-1")
        fixture.store.drafts[key] = CorrectiveAttentionDraft("Trabajo realizado", listOf(photo))
        fixture.repository.onSubmit = { _, _ ->
            throw OperationsFailure(OperationsFailureKind.CONFLICT, "Conflicto", "VERSION_CONFLICT")
        }
        val model = fixture.model(this)
        advanceUntilIdle()

        model.submit()
        advanceUntilIdle()

        val state = model.state.value
        assertNotNull(state.pending)
        assertTrue(state.submitError!!.contains("La acción cambió"))
        assertNotNull(fixture.store.pending(USER, ACTION))
        assertEquals(ACTION, state.action?.id)
    }

    @Test fun discardPendingAsDraftKeepsDetailAndPhotosEditable() = runTest {
        val fixture = Fixture()
        val photo = fixture.files.seed("photo-1.jpg", "sum-1")
        fixture.store.drafts[key] = CorrectiveAttentionDraft("Trabajo realizado", listOf(photo))
        fixture.repository.onSubmit = { _, _ -> throw IOException("Sin respuesta") }
        val model = fixture.model(this)
        advanceUntilIdle()

        model.submit()
        advanceUntilIdle()
        assertNotNull(model.state.value.pending)

        model.discardPendingAsDraft()
        advanceUntilIdle()
        val state = model.state.value
        assertNull(state.pending)
        assertEquals("Trabajo realizado", state.details)
        assertEquals(listOf("photo-1.jpg"), state.photos.map { it.fileName })
        assertTrue(state.info!!.contains("borrador"))
        assertEquals("Trabajo realizado", fixture.store.draft(USER, ACTION)?.details)
        assertNull(fixture.store.pending(USER, ACTION))
    }

    @Test fun doubleSubmitKeepsOneImmutableAttempt() = runTest {
        val fixture = Fixture()
        val photo = fixture.files.seed("photo-1.jpg", "sum-1")
        fixture.store.drafts[key] = CorrectiveAttentionDraft("Trabajo realizado", listOf(photo))
        fixture.repository.onSubmit = { _, _ -> throw IOException("Respuesta perdida") }
        val model = fixture.model(this)
        advanceUntilIdle()
        model.submit()
        model.submit()
        advanceUntilIdle()
        assertEquals(1, fixture.repository.uploads.size)
        assertEquals(KEY, fixture.store.pending(USER, ACTION)?.idempotencyKey)
        assertTrue(fixture.files.discarded.isEmpty())
    }

    @Test fun conflictWithUnavailableHistoryDoesNotDiscardAttemptOrPhotos() = runTest {
        val fixture = Fixture()
        val photo = fixture.files.seed("photo-1.jpg", "sum-1")
        fixture.store.drafts[key] = CorrectiveAttentionDraft("Trabajo realizado", listOf(photo))
        fixture.repository.onSubmit = { _, _ ->
            fixture.repository.onSubmissions = { throw IOException("Sin conexión") }
            throw OperationsFailure(OperationsFailureKind.CONFLICT, "Conflicto", "VERSION_CONFLICT")
        }
        val model = fixture.model(this)
        advanceUntilIdle()
        model.submit()
        advanceUntilIdle()
        assertEquals(KEY, fixture.store.pending(USER, ACTION)?.idempotencyKey)
        assertNotNull(model.state.value.pending)
        assertTrue(fixture.files.discarded.isEmpty())
    }

    @Test fun reopeningRefreshesReturnedActionAndKeepsTheDraft() = runTest {
        val fixture = Fixture(action(ACTION, state = CorrectiveActionState.ATTENTION_SUBMITTED))
        val model = fixture.model(this)
        advanceUntilIdle()
        assertFalse(model.state.value.canEdit)
        fixture.repository.currentAction = action(ACTION, state = CorrectiveActionState.RETURNED).copy(version = 5)
        model.refreshIfLoaded()
        advanceUntilIdle()
        assertTrue(model.state.value.canEdit)
        assertEquals(5L, model.state.value.action?.version)
        model.updateDetails("Nueva atención")
        advanceUntilIdle()
        model.refreshIfLoaded()
        advanceUntilIdle()
        assertEquals("Nueva atención", model.state.value.details)
    }

    @Test fun permissionRevokedOnRefreshHidesPreviouslyLoadedServerData() = runTest {
        val fixture = Fixture()
        fixture.repository.submissions += submission(1)
        val model = fixture.model(this)
        advanceUntilIdle()
        fixture.repository.onAction = {
            throw OperationsFailure(OperationsFailureKind.FORBIDDEN, "Asignación retirada")
        }
        model.refresh()
        advanceUntilIdle()
        assertNull(model.state.value.action)
        assertTrue(model.state.value.submissions.isEmpty())
        assertTrue(model.state.value.accessDenied)
    }

    @Test fun acceptedAttentionCannotBeSubmittedAgainWhenTheFollowupReadFails() = runTest {
        val fixture = Fixture()
        val photo = fixture.files.seed("photo-1.jpg", "sum-1")
        fixture.store.drafts[key] = CorrectiveAttentionDraft("Trabajo realizado", listOf(photo))
        fixture.repository.onSubmit = { _, upload ->
            fixture.repository.onAction = { throw IOException("No se pudo actualizar") }
            submission(1, version = upload.expectedVersion + 1)
        }
        val model = fixture.model(this)
        advanceUntilIdle()
        model.submit()
        advanceUntilIdle()
        assertEquals(CorrectiveActionState.ATTENTION_SUBMITTED, model.state.value.action?.state)
        assertFalse(model.state.value.canEdit)
        assertNull(model.state.value.pending)
        model.submit()
        advanceUntilIdle()
        assertEquals(1, fixture.repository.uploads.size)
    }

    @Test fun sessionLostWhileReconcilingKeepsTheOriginalAttemptPrivate() = runTest {
        val fixture = Fixture()
        val photo = fixture.files.seed("photo-1.jpg", "sum-1")
        fixture.store.drafts[key] = CorrectiveAttentionDraft("Trabajo realizado", listOf(photo))
        fixture.repository.onSubmit = { _, _ ->
            fixture.repository.onAction = {
                throw OperationsFailure(OperationsFailureKind.UNAUTHENTICATED, "Sesión vencida")
            }
            throw OperationsFailure(OperationsFailureKind.CONFLICT, "Conflicto", "VERSION_CONFLICT")
        }
        val model = fixture.model(this)
        advanceUntilIdle()
        model.submit()
        advanceUntilIdle()
        assertTrue(model.state.value.sessionExpired)
        assertNull(model.state.value.action)
        assertEquals(KEY, fixture.store.pending(USER, ACTION)?.idempotencyKey)
        assertTrue(fixture.files.discarded.isEmpty())
    }

    @Test fun captureAccumulatesPhotosUpToFiveAndEnforcesDetailLimit() = runTest {
        val fixture = Fixture()
        val model = fixture.model(this)
        advanceUntilIdle()

        repeat(5) {
            var ready: File? = null
            model.prepareCapture { ready = it }
            advanceUntilIdle()
            assertNotNull(ready)
            model.captureReturned(true)
            advanceUntilIdle()
        }
        assertEquals(5, model.state.value.photos.size)

        var sixth: File? = null
        model.prepareCapture { sixth = it }
        advanceUntilIdle()
        assertNull("El límite de fotografías debe respetarse", sixth)
        assertEquals(5, model.state.value.photos.size)

        model.updateDetails("x".repeat(2001))
        assertEquals("", model.state.value.details)
        model.updateDetails("Detalle válido")
        advanceUntilIdle()
        assertEquals("Detalle válido", fixture.store.draft(USER, ACTION)?.details)
    }

    @Test fun removedPhotoIsDiscardedFromStorageAndDraft() = runTest {
        val fixture = Fixture()
        val photo = fixture.files.seed("photo-1.jpg", "sum-1")
        fixture.store.drafts[key] = CorrectiveAttentionDraft("Detalle", listOf(photo))
        val model = fixture.model(this)
        advanceUntilIdle()

        model.removePhoto(model.state.value.photos.single())
        advanceUntilIdle()

        assertTrue(model.state.value.photos.isEmpty())
        assertTrue(fixture.files.discarded.contains("photo-1.jpg"))
        assertTrue(fixture.store.draft(USER, ACTION)!!.photos.isEmpty())
        assertFalse(model.state.value.canSubmit)
    }

    @Test fun evidencePreviewLoadsAndExpiredSessionIsReported() = runTest {
        val fixture = Fixture()
        fixture.repository.evidence = PrivatePhoto(byteArrayOf(9, 8, 7), "image/png")
        val model = fixture.model(this)
        advanceUntilIdle()

        model.previewEvidence(2, 901)
        advanceUntilIdle()
        assertTrue(model.state.value.evidencePreview!!.contentEquals(byteArrayOf(9, 8, 7)))
        assertTrue(model.state.value.evidencePreviewLabel!!.contains("Intento 2"))
        assertFalse(model.state.value.evidencePreviewLoading)

        model.dismissEvidencePreview()
        assertNull(model.state.value.evidencePreview)

        fixture.repository.onEvidence = { _, _ ->
            throw OperationsFailure(OperationsFailureKind.UNAUTHENTICATED, "Sesión vencida")
        }
        model.previewEvidence(2, 901)
        advanceUntilIdle()
        assertTrue(model.state.value.sessionExpired)
        assertFalse(model.state.value.canEdit)
        assertTrue(model.state.value.submitError!!.contains("sesión"))
        assertNull(model.state.value.evidencePreview)
    }

    @Test fun foreignCorrectiveActionIsRejectedWithoutLeakingDetail() = runTest {
        val fixture = Fixture(action(ACTION, assignee = 999))
        val model = fixture.model(this)
        advanceUntilIdle()

        val state = model.state.value
        assertTrue(state.accessDenied)
        assertNull(state.action)
        assertTrue(state.error!!.contains("no está asignada"))
        assertTrue(fixture.repository.submissionRequests.isEmpty())
    }

    @Test fun missingLocalFilesAreFlaggedForPendingAttempt() = runTest {
        val fixture = Fixture()
        val photo = CorrectiveAttentionPhoto(
            fileName = "gone.jpg",
            contentType = "image/jpeg",
            checksum = "sum-gone",
            capturedAt = "2026-12-02T12:00:00Z",
            fileSize = 3
        )
        fixture.store.pendings[key] = PendingCorrectiveAttention(
            "ca-test-key-01", 1, "Trabajo realizado", listOf(photo)
        )
        val model = fixture.model(this)
        advanceUntilIdle()

        assertTrue(model.state.value.pendingFilesMissing)
        assertNotNull(model.state.value.pending)
        assertEquals(listOf("gone.jpg"), model.state.value.photos.map { it.fileName })
    }

    private inner class Fixture(
        val action: CorrectiveAction = action(ACTION)
    ) {
        val repository = FakeRepository(action)
        val files = FakeFiles(temp)
        val store = FakeStore()

        fun model(scope: TestScope) = CorrectiveActionViewModel(
            repository = repository,
            store = store,
            files = files,
            userId = USER,
            actionId = ACTION,
            ioDispatcher = StandardTestDispatcher(scope.testScheduler),
            newIdempotencyKey = { KEY }
        )
    }

    private class FakeRepository(var currentAction: CorrectiveAction) : FollowUpRepository {
        override suspend fun assignedCorrectiveActions(cursor: String?, limit: Int) =
            com.opervia.example.serviceCompliance.features.operations.domain.model.AssignedCorrectiveActionPage(
                listOf(currentAction), null, false, "2026-12-03T12:00:00Z")
        val submissions = mutableListOf<CorrectiveAttentionSubmission>()
        val uploads = mutableListOf<CorrectiveAttentionUpload>()
        val submissionRequests = mutableListOf<Long>()
        var evidence = PrivatePhoto(byteArrayOf(1), "image/jpeg")
        var onSubmit: suspend (Long, CorrectiveAttentionUpload) -> CorrectiveAttentionSubmission =
            { _, upload -> submission(1, version = upload.expectedVersion + 1, details = upload.details) }
        var onEvidence: suspend (Long, Long) -> PrivatePhoto = { _, _ -> evidence }
        var onAction: suspend () -> CorrectiveAction = { currentAction }
        var onSubmissions: suspend () -> List<CorrectiveAttentionSubmission> = { submissions.toList() }

        override suspend fun notifications(
            types: Set<String>,
            read: Boolean?,
            cursor: String?,
            limit: Int
        ): OperatorNotificationPage = error("No usado")

        override suspend fun setNotificationRead(id: String, read: Boolean): NotificationReadState =
            error("No usado")

        override suspend fun correctiveAction(id: Long): CorrectiveAction = onAction()

        override suspend fun correctiveSubmissions(actionId: Long): List<CorrectiveAttentionSubmission> =
            onSubmissions()

        override suspend fun submitCorrectiveAttention(
            actionId: Long,
            upload: CorrectiveAttentionUpload
        ): CorrectiveAttentionSubmission {
            submissionRequests += actionId
            uploads += upload
            return onSubmit(actionId, upload)
        }

        override suspend fun correctiveEvidenceContent(actionId: Long, evidenceId: Long): PrivatePhoto =
            onEvidence(actionId, evidenceId)
    }

    private class FakeStore : CorrectiveAttentionStore {
        val drafts = mutableMapOf<Pair<Long, Long>, CorrectiveAttentionDraft>()
        val pendings = mutableMapOf<Pair<Long, Long>, PendingCorrectiveAttention>()

        override suspend fun draft(userId: Long, actionId: Long) = drafts[userId to actionId]

        override suspend fun saveDraft(userId: Long, actionId: Long, draft: CorrectiveAttentionDraft) {
            drafts[userId to actionId] = draft
        }

        override suspend fun clearDraft(userId: Long, actionId: Long) {
            drafts.remove(userId to actionId)
        }

        override suspend fun pending(userId: Long, actionId: Long) = pendings[userId to actionId]

        override suspend fun savePending(userId: Long, actionId: Long, pending: PendingCorrectiveAttention) {
            pendings[userId to actionId] = pending
        }

        override suspend fun clearPending(userId: Long, actionId: Long) {
            pendings.remove(userId to actionId)
        }
    }

    private class FakeFiles(private val temp: File) : CorrectiveEvidenceFiles {
        private val items = mutableMapOf<String, CapturedPhoto>()
        val discarded = mutableListOf<String>()
        private var counter = 0

        override fun create(userId: Long, actionId: Long): String {
            val name = "photo-${++counter}.jpg"
            val bytes = byteArrayOf(counter.toByte(), 1, 2)
            items[name] = CapturedPhoto(bytes, "image/jpeg", "sum-$name", "2026-12-02T12:00:00Z")
            return name
        }

        override fun file(userId: Long, actionId: Long, fileName: String): File =
            File(temp, "$userId-$actionId-$fileName")

        override fun inspect(userId: Long, actionId: Long, fileName: String): CapturedPhoto =
            items[fileName] ?: throw IllegalStateException("Archivo no disponible")

        override fun discard(userId: Long, actionId: Long, fileName: String) {
            items.remove(fileName)
            file(userId, actionId, fileName).delete()
            discarded += fileName
        }

        fun seed(fileName: String, checksum: String): CorrectiveAttentionPhoto {
            val bytes = byteArrayOf(4, 5, 6)
            items[fileName] = CapturedPhoto(bytes, "image/jpeg", checksum, "2026-12-02T12:00:00Z")
            file(USER, ACTION, fileName).apply {
                parentFile?.mkdirs()
                writeBytes(bytes)
            }
            return CorrectiveAttentionPhoto(
                fileName = fileName,
                contentType = "image/jpeg",
                checksum = checksum,
                capturedAt = "2026-12-02T12:00:00Z",
                fileSize = bytes.size.toLong()
            )
        }
    }

    private companion object {
        const val USER = 8L
        const val ACTION = 77L
        const val KEY = "ca-test-key-01"
        val key = USER to ACTION

        fun action(
            id: Long,
            state: CorrectiveActionState = CorrectiveActionState.ASSIGNED,
            assignee: Long = USER
        ) =
            CorrectiveAction(
                id = id,
                caseId = 10,
                sourceComplianceResultId = 5,
                assigneeId = assignee,
                description = "Corregir señalización",
                targetDate = "2026-12-10",
                timezone = "America/Lima",
                state = state,
                status = when (state) {
                    CorrectiveActionState.ASSIGNED -> CorrectiveActionStatus.ASSIGNED
                    CorrectiveActionState.ATTENTION_SUBMITTED -> CorrectiveActionStatus.ATTENTION_SUBMITTED
                    CorrectiveActionState.RETURNED -> CorrectiveActionStatus.RETURNED
                    CorrectiveActionState.CLOSED -> CorrectiveActionStatus.CLOSED
                },
                version = 3,
                createdAt = "2026-12-01T12:00:00Z",
                updatedAt = "2026-12-02T12:00:00Z",
                closedAt = null,
                events = emptyList()
            )

        fun submission(
            number: Int,
            version: Long = 1,
            details: String = "Trabajo realizado",
            checksum: String = "sum-1"
        ) = CorrectiveAttentionSubmission(
            id = 900L + number,
            correctiveActionId = ACTION,
            submissionNumber = number,
            actionVersion = version,
            details = details,
            submittedAt = "2026-12-02T12:00:00Z",
            evidence = listOf(
                CorrectiveEvidence(
                    id = 901,
                    order = 1,
                    contentType = "image/jpeg",
                    fileSize = 3,
                    checksum = checksum,
                    capturedAt = "2026-12-02T12:00:00Z",
                    createdAt = "2026-12-02T12:00:01Z",
                    contentPath = "/api/v1/corrective-actions/$ACTION/evidence/901/content"
                )
            )
        )
    }
}
