package com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel

import com.opervia.example.serviceCompliance.features.operations.domain.model.*
import com.opervia.example.serviceCompliance.features.operations.domain.repository.FieldOperationsStore
import com.opervia.example.serviceCompliance.features.operations.domain.repository.OperationsRepository
import com.opervia.example.serviceCompliance.features.operations.domain.repository.OfflineOperationStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class FieldExecutionViewModelTest {
    private lateinit var repository: FakeRepository
    private lateinit var store: FakeStore

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        repository = FakeRepository()
        store = FakeStore()
    }

    @After
    fun tearDown() { Dispatchers.resetMain() }

    private fun model() = FieldViewModel(repository, 120, null, store, 42)

    @Test
    fun openingTheDetailDoesNotStartOrRegisterAnExecution() = runTest {
        val model = model()
        advanceUntilIdle()
        assertTrue(model.state.value.flowConfirmed)
        assertNull(model.state.value.flow)
        assertTrue(repository.startKeys.isEmpty())
        assertTrue(store.records.isEmpty())
    }

    @Test
    fun startWaitsForServerAndPreventsDoubleClick() = runTest {
        val model = model()
        advanceUntilIdle()
        val response = CompletableDeferred<ExecutionFlow>()
        repository.onStart = { response.await() }
        var navigations = 0
        model.start { navigations++ }
        model.start { navigations++ }
        runCurrent()
        assertEquals(0, navigations)
        assertNull(model.state.value.flow)
        assertTrue(model.state.value.busy)
        response.complete(flow())
        advanceUntilIdle()
        assertEquals(1, repository.startKeys.size)
        assertEquals(1, navigations)
        assertEquals(310L, model.state.value.flow?.id)
        assertTrue(store.records.isEmpty())
    }

    @Test
    fun reopeningRecoversSavedStepsWithoutStartingAgain() = runTest {
        repository.current = flow(done = true, version = 3)
        val model = model()
        advanceUntilIdle()
        model.start {}
        advanceUntilIdle()
        assertTrue(model.state.value.flow!!.steps.single().completed)
        assertEquals(3L, model.state.value.flow!!.version)
        assertTrue(repository.startKeys.isEmpty())
        assertTrue(store.records.isEmpty())
    }

    @Test
    fun checkboxChangesOnlyAfterConfirmationAndUsesServerVersion() = runTest {
        repository.current = flow(version = 4)
        val model = model()
        advanceUntilIdle()
        val response = CompletableDeferred<ExecutionFlow>()
        repository.onStep = { _, _ -> response.await() }
        model.updateStep(701, true)
        runCurrent()
        assertFalse(model.state.value.flow!!.steps.single().completed)
        assertFalse(model.state.value.canEditSteps)
        assertEquals(4L, repository.stepVersions.single())
        response.complete(flow(done = true, version = 5))
        advanceUntilIdle()
        assertTrue(model.state.value.flow!!.steps.single().completed)
        assertEquals(5L, model.state.value.flow!!.version)
    }

    @Test
    fun versionConflictRefreshesProgressWithoutPermanentLock() = runTest {
        repository.current = flow(version = 4)
        val model = model()
        advanceUntilIdle()
        repository.onStep = { _, _ ->
            repository.current = flow(version = 6)
            throw OperationsFailure(OperationsFailureKind.CONFLICT, "La ejecución cambió", "VERSION_CONFLICT")
        }
        model.updateStep(701, true)
        advanceUntilIdle()
        assertEquals(6L, model.state.value.flow!!.version)
        assertTrue(model.state.value.canEditSteps)
        assertFalse(model.state.value.submissionUncertain)
        assertEquals("La ejecución cambió", model.state.value.error)
    }

    @Test
    fun lostStepResponseRecoversConfirmedValue() = runTest {
        repository.current = flow()
        val model = model()
        advanceUntilIdle()
        repository.onStep = { _, _ ->
            repository.current = flow(done = true, version = 1)
            throw OperationsFailure(OperationsFailureKind.SERVER, "Respuesta perdida")
        }
        model.updateStep(701, true)
        advanceUntilIdle()
        assertTrue(model.state.value.flow!!.steps.single().completed)
        assertNull(model.state.value.error)
        assertEquals(1, repository.stepVersions.size)
    }

    @Test
    fun failedStartKeepsTheSameKeyAcrossViewModels() = runTest {
        val first = model()
        advanceUntilIdle()
        repository.onStart = { throw OperationsFailure(OperationsFailureKind.SERVER, "Respuesta perdida") }
        first.start {}
        advanceUntilIdle()
        val second = model()
        advanceUntilIdle()
        repository.onStart = { flow() }
        second.start {}
        advanceUntilIdle()
        assertEquals(2, repository.startKeys.size)
        assertEquals(repository.startKeys[0], repository.startKeys[1])
        assertEquals(310L, second.state.value.flow?.id)
    }

    @Test
    fun lostStartResponseRecoversTheExecutionCreatedByServer() = runTest {
        val model = model()
        advanceUntilIdle()
        repository.onStart = {
            repository.current = flow()
            throw OperationsFailure(OperationsFailureKind.SERVER, "Respuesta perdida")
        }
        var opened = false
        model.start { opened = true }
        advanceUntilIdle()
        assertTrue(opened)
        assertEquals(310L, model.state.value.flow?.id)
        assertEquals(1, repository.startKeys.size)
        assertNull(model.state.value.error)
    }

    @Test
    fun missingPhotoPreventsSubmissionWithoutInventingCompletion() = runTest {
        repository.current = flow(done = true, photos = listOf(
            ExecutionPhotoRequirement(801, "Piso limpio", null, 1, null, null)))
        val model = model()
        advanceUntilIdle()
        model.submitFlow("Terminado")
        advanceUntilIdle()
        assertFalse(model.state.value.flow!!.canSubmit)
        assertTrue(repository.submissions.isEmpty())
        assertTrue(store.records.isEmpty())
    }

    @Test
    fun submittedRecordUsesServerResultAndSubmissionTime() = runTest {
        repository.current = flow(done = true)
        val model = model()
        advanceUntilIdle()
        repository.onSubmit = { flow(done = true).copy(state = ExecutionState.SUBMITTED,
            obligationStatus = "SUBMITTED", canEdit = false, result = ExecutionResult.COMPLETED,
            submittedAt = "2026-11-25T19:00:00Z", notes = it.notes) }
        model.submitFlow("  Revisado  ")
        advanceUntilIdle()
        assertEquals("Revisado", repository.submissions.single().notes)
        assertEquals("2026-11-25T19:00:00Z", store.records.single().executedAt)
        assertEquals(ExecutionResult.COMPLETED, store.records.single().result)
        assertNull(store.pending)
    }

    @Test
    fun uncertainSubmissionSurvivesReopeningAndReusesExactRequest() = runTest {
        repository.current = flow(done = true, version = 3)
        val first = model()
        advanceUntilIdle()
        repository.onSubmit = { throw OperationsFailure(OperationsFailureKind.SERVER, "Respuesta perdida") }
        first.submitFlow("Notas originales")
        advanceUntilIdle()
        assertNotNull(store.pending)
        assertTrue(store.records.isEmpty())
        val second = model()
        advanceUntilIdle()
        assertFalse(second.state.value.canEditSteps)
        repository.onSubmit = { flow(done = true).copy(state = ExecutionState.SUBMITTED,
            obligationStatus = "SUBMITTED", canEdit = false, result = ExecutionResult.COMPLETED,
            submittedAt = "2026-11-25T19:00:00Z", notes = it.notes) }
        second.submitFlow("No debe reemplazar las notas")
        advanceUntilIdle()
        assertEquals(repository.submissions[0], repository.submissions[1])
        assertNull(store.pending)
        assertEquals(1, store.records.size)
    }

    @Test
    fun definiteRejectionClearsPendingRequestAndAllowsCorrection() = runTest {
        repository.current = flow(done = true)
        val model = model()
        advanceUntilIdle()
        repository.onSubmit = { throw OperationsFailure(OperationsFailureKind.INVALID_REQUEST, "Evidencia incompleta") }
        model.submitFlow(null)
        advanceUntilIdle()
        assertNull(store.pending)
        assertTrue(model.state.value.canEditSteps)
        assertEquals("Evidencia incompleta", model.state.value.error)
        assertFalse(model.state.value.submissionUncertain)
    }

    @Test
    fun overdueExecutionKeepsProgressReadOnly() = runTest {
        repository.current = flow(done = true).copy(canEdit = false, obligationStatus = "OVERDUE")
        val model = model()
        advanceUntilIdle()
        model.updateStep(701, false)
        model.submitFlow(null)
        advanceUntilIdle()
        assertTrue(model.state.value.flow!!.steps.single().completed)
        assertFalse(model.state.value.canEditSteps)
        assertTrue(repository.stepVersions.isEmpty())
        assertTrue(repository.submissions.isEmpty())
    }

    @Test
    fun revokedAccessRemovesDetailAndProgress() = runTest {
        repository.current = flow()
        val model = model()
        advanceUntilIdle()
        repository.readFailure = OperationsFailure(OperationsFailureKind.UNAUTHENTICATED, "Sesión vencida")
        model.refresh()
        advanceUntilIdle()
        assertNull(model.state.value.detail)
        assertNull(model.state.value.flow)
        assertTrue(model.state.value.sessionExpired)
        repository.readFailure = null
        model.refresh()
        advanceUntilIdle()
        assertFalse(model.state.value.sessionExpired)
        assertTrue(model.state.value.canEditSteps)
    }

    @Test
    fun impedimentKeepsStepsAndPhotosWithoutCompletingOrAddingHistory() = runTest {
        val photo = ExecutionPhotoRequirement(801, "Piso", null, 1, 901, "/api/v1/evidence/901/content")
        repository.current = flow(version = 4, photos = listOf(photo))
        val model = model()
        advanceUntilIdle()
        model.reportException(ExceptionReason.MISSING_SUPPLIES, "  Faltan paños  ", 701, listOf(901, 901))
        advanceUntilIdle()
        val report = repository.reports.single()
        assertEquals(4L, report.expectedVersion)
        assertEquals("Faltan paños", report.description)
        assertEquals(listOf(901L), report.evidenceIds)
        assertEquals(701L, report.stepId)
        assertEquals(ExecutionState.IN_PROGRESS, model.state.value.flow!!.state)
        assertFalse(model.state.value.flow!!.steps.single().completed)
        assertEquals(photo, model.state.value.flow!!.photoRequirements.single())
        assertFalse(model.state.value.flow!!.canSubmit)
        assertNull(model.state.value.execution)
        assertTrue(store.records.isEmpty())
        assertNotNull(model.state.value.reportedException)
        assertNull(store.pendingReport)
        assertTrue(model.state.value.canEditSteps)
    }

    @Test
    fun invalidDetailOrReferencesNeverSendAnImpediment() = runTest {
        repository.current = flow()
        val model = model()
        advanceUntilIdle()
        model.reportException(ExceptionReason.OTHER, " ", null, emptyList())
        advanceUntilIdle()
        model.reportException(ExceptionReason.OTHER, "x".repeat(2001), null, emptyList())
        advanceUntilIdle()
        model.reportException(ExceptionReason.OTHER, "Detalle", 999, emptyList())
        advanceUntilIdle()
        model.reportException(ExceptionReason.OTHER, "Detalle", null, listOf(999))
        advanceUntilIdle()
        assertTrue(repository.reports.isEmpty())
        assertNull(store.pendingReport)
    }

    @Test
    fun serverConfirmedImpedimentIsRecoveredWhenResponseIsLost() = runTest {
        repository.current = flow()
        val model = model()
        advanceUntilIdle()
        repository.onReport = { report ->
            repository.current = flow(version = 1).copy(exceptions = listOf(confirmed(report)))
            throw OperationsFailure(OperationsFailureKind.SERVER, "Respuesta perdida")
        }
        model.reportException(ExceptionReason.AREA_CLOSED, "Puerta cerrada", null, emptyList())
        advanceUntilIdle()
        assertEquals(1, repository.reports.size)
        assertEquals(601L, model.state.value.reportedException?.id)
        assertNull(store.pendingReport)
        assertNull(model.state.value.error)
        assertTrue(store.records.isEmpty())
    }

    @Test
    fun uncertainImpedimentSurvivesReopeningAndReplaysExactRequest() = runTest {
        repository.current = flow(version = 4)
        val first = model()
        advanceUntilIdle()
        repository.onReport = { throw OperationsFailure(OperationsFailureKind.SERVER, "Sin conexión") }
        first.reportException(ExceptionReason.SAFETY_RISK, "Cable expuesto", 701, emptyList())
        advanceUntilIdle()
        assertNotNull(store.pendingReport)
        assertNull(first.state.value.reportedException)
        assertFalse(first.state.value.canEditSteps)
        first.updateStep(701, true)
        first.submitFlow(null)
        advanceUntilIdle()
        assertTrue(repository.stepVersions.isEmpty())
        assertTrue(repository.submissions.isEmpty())
        val second = model()
        advanceUntilIdle()
        repository.onReport = { report -> flow(version = 5).copy(exceptions = listOf(confirmed(report))) }
        second.reportException(ExceptionReason.OTHER, "No cambiar el reporte", null, emptyList())
        advanceUntilIdle()
        assertEquals(repository.reports[0], repository.reports[1])
        assertNull(store.pendingReport)
        assertEquals("Cable expuesto", second.state.value.reportedException?.description)
        assertTrue(second.state.value.canEditSteps)
    }

    @Test
    fun refreshReconcilesAcceptedImpedimentAfterProcessRestart() = runTest {
        repository.current = flow()
        val first = model()
        advanceUntilIdle()
        repository.onReport = { throw OperationsFailure(OperationsFailureKind.SERVER, "Sin respuesta") }
        first.reportException(ExceptionReason.OTHER, "Evento en el área", null, emptyList())
        advanceUntilIdle()
        val saved = requireNotNull(store.pendingReport)
        repository.current = flow(version = 1).copy(exceptions = listOf(confirmed(saved)))
        val reopened = model()
        advanceUntilIdle()
        assertNull(store.pendingReport)
        assertEquals(saved.operationId, reopened.state.value.reportedException?.operationId)
        assertEquals(1, repository.reports.size)
    }

    @Test
    fun versionConflictClearsRejectedReportAndRecoversLatestProgress() = runTest {
        repository.current = flow(version = 3)
        val model = model()
        advanceUntilIdle()
        repository.onReport = {
            repository.current = flow(done = true, version = 4)
            throw OperationsFailure(OperationsFailureKind.CONFLICT, "El avance cambió", "VERSION_CONFLICT")
        }
        model.reportException(ExceptionReason.AREA_CLOSED, "Puerta cerrada", null, emptyList())
        advanceUntilIdle()
        assertNull(store.pendingReport)
        assertEquals(4L, model.state.value.flow?.version)
        assertTrue(model.state.value.flow!!.steps.single().completed)
        assertTrue(model.state.value.canEditSteps)
        assertEquals("El avance cambió", model.state.value.error)
        assertNull(model.state.value.reportedException)
    }

    @Test
    fun missingOperationInSuccessResponseDoesNotInventConfirmation() = runTest {
        repository.current = flow()
        val model = model()
        advanceUntilIdle()
        repository.onReport = { flow() }
        model.reportException(ExceptionReason.OTHER, "Detalle", null, emptyList())
        advanceUntilIdle()
        assertNotNull(store.pendingReport)
        assertNull(model.state.value.reportedException)
        assertNotNull(model.state.value.error)
        assertTrue(store.records.isEmpty())
    }

    @Test
    fun newReportIsRejectedAfterDeadlineButPendingReplayCanBeConfirmed() = runTest {
        repository.current = flow().copy(canEdit = false, obligationStatus = "OVERDUE")
        val model = model()
        advanceUntilIdle()
        model.reportException(ExceptionReason.AREA_CLOSED, "Puerta cerrada", null, emptyList())
        advanceUntilIdle()
        assertTrue(repository.reports.isEmpty())
        val pending = PendingExceptionReport(310, "exception-test-key", "operation-test", ExceptionReason.AREA_CLOSED,
            "Puerta cerrada", null, emptyList(), 0)
        store.pendingReport = pending
        model.refresh()
        advanceUntilIdle()
        repository.onReport = { requireNotNull(repository.current).copy(exceptions = listOf(confirmed(it))) }
        model.reportException(ExceptionReason.OTHER, "Ignorado", null, emptyList())
        advanceUntilIdle()
        assertEquals(pending, repository.reports.single())
        assertEquals("OVERDUE", model.state.value.flow?.obligationStatus)
        assertNotNull(model.state.value.reportedException)
        assertTrue(store.records.isEmpty())
    }

    @Test
    fun finalSubmissionPendingPreventsReportingAnotherImpediment() = runTest {
        repository.current = flow(done = true)
        store.pending = PendingExecutionSubmission(310, "submit-test-key", 0, null)
        val model = model()
        advanceUntilIdle()
        model.reportException(ExceptionReason.OTHER, "Detalle", null, emptyList())
        advanceUntilIdle()
        assertTrue(repository.reports.isEmpty())
        assertNull(store.pendingReport)
    }

    @Test
    fun reportWaitsForServerAndRejectsDoubleClick() = runTest {
        repository.current = flow()
        val model = model()
        advanceUntilIdle()
        val response = CompletableDeferred<ExecutionFlow>()
        repository.onReport = { response.await() }
        model.reportException(ExceptionReason.OTHER, "Detalle", null, emptyList())
        model.reportException(ExceptionReason.OTHER, "Duplicado", null, emptyList())
        runCurrent()
        assertNull(model.state.value.reportedException)
        assertTrue(model.state.value.busy)
        response.complete(flow(version = 1).copy(exceptions = listOf(confirmed(repository.reports.single()))))
        advanceUntilIdle()
        assertEquals(1, repository.reports.size)
        assertNotNull(model.state.value.reportedException)
    }

    @Test
    fun confirmedProgressIsCachedWithVersionAndAllEvidenceRequirements() = runTest {
        repository.current = flow(done = true, version = 8).copy(evidenceRequirements = listOf(
            ExecutionEvidenceRequirement(901, EvidenceType.QR_CODE, true, 1, 2, 1,
                mapOf("expectedPrefix" to "OP-"), listOf(RequiredEvidence(902, EvidenceType.QR_CODE,
                    null, "OP-RECEPCION", "2026-11-25T19:00:00Z")))))
        val model = model()
        advanceUntilIdle()
        val snapshot = store.snapshots.getValue(42L to 120L)
        assertEquals(model.state.value.detail, snapshot.detail)
        assertEquals(repository.current, snapshot.flow)
        assertEquals(8L, snapshot.flow!!.version)
        assertEquals("OP-", snapshot.flow.evidenceRequirements.single().constraints["expectedPrefix"])
        assertNotNull(snapshot.savedAt)
        assertTrue(store.records.isEmpty())
    }

    @Test
    fun connectionLossRestoresDownloadedProgressAcrossViewModelsWithoutEnablingWrites() = runTest {
        repository.current = flow(done = true, version = 5)
        model()
        advanceUntilIdle()
        repository.readFailure = disconnected()
        val reopened = model()
        advanceUntilIdle()
        assertTrue(reopened.state.value.showingCachedDetail)
        assertEquals(5L, reopened.state.value.flow!!.version)
        assertTrue(reopened.state.value.flow!!.steps.single().completed)
        assertFalse(reopened.state.value.flowConfirmed)
        assertFalse(reopened.state.value.canEditSteps)
        assertNull(reopened.state.value.error)
        reopened.start { fail("No debe iniciar sin conexión") }
        reopened.updateStep(701, false)
        reopened.submitFlow("No debe enviarse")
        reopened.reportException(ExceptionReason.OTHER, "No debe enviarse", null, emptyList())
        advanceUntilIdle()
        assertTrue(repository.startKeys.isEmpty())
        assertTrue(repository.stepVersions.isEmpty())
        assertTrue(repository.submissions.isEmpty())
        assertTrue(repository.reports.isEmpty())
        assertNull(store.pending)
        assertNull(store.pendingReport)
        assertTrue(store.records.isEmpty())
    }

    @Test
    fun failureReadingExecutionDoesNotOverwriteTheFullSnapshotWithEmptyProgress() = runTest {
        repository.current = flow(done = true, version = 6)
        model()
        advanceUntilIdle()
        val snapshot = store.snapshots.getValue(42L to 120L)
        repository.currentFailure = disconnected()
        val reopened = model()
        advanceUntilIdle()
        assertTrue(reopened.state.value.showingCachedDetail)
        assertEquals(snapshot, store.snapshots[42L to 120L])
        assertEquals(6L, reopened.state.value.flow!!.version)
    }

    @Test
    fun accessErrorsInvalidateOnlyTheDownloadedDetailAndCannotBeBypassedOffline() = runTest {
        for (kind in listOf(OperationsFailureKind.UNAUTHENTICATED, OperationsFailureKind.FORBIDDEN,
                OperationsFailureKind.NOT_FOUND)) {
            repository.readFailure = null
            repository.current = flow()
            model()
            advanceUntilIdle()
            store.pending = PendingExecutionSubmission(310, "pending", 0, "Conservar")
            repository.readFailure = OperationsFailure(kind, "Acceso retirado")
            val denied = model()
            advanceUntilIdle()
            assertNull(denied.state.value.detail)
            assertNull(store.snapshots[42L to 120L])
            assertNotNull(store.pending)
            val offline = FieldViewModel(repository, 120, null, store, 42, offlineMode = true)
            advanceUntilIdle()
            assertNull(offline.state.value.detail)
            assertFalse(offline.state.value.flowConfirmed)
            assertNotNull(offline.state.value.error)
        }
    }

    @Test
    fun serverErrorIsNotTreatedAsDisconnectionOrPermissionToUseACachedExecution() = runTest {
        repository.current = flow()
        model()
        advanceUntilIdle()
        repository.readFailure = OperationsFailure(OperationsFailureKind.SERVER, "Error interno")
        val reopened = model()
        advanceUntilIdle()
        assertFalse(reopened.state.value.showingCachedDetail)
        assertNull(reopened.state.value.detail)
        assertEquals("Error interno", reopened.state.value.error)
        assertNotNull(store.snapshots[42L to 120L])
    }

    @Test
    fun offlineStartupReadsOnlyLocalDataAndDoesNotCallTheApi() = runTest {
        repository.current = flow(version = 7)
        model()
        advanceUntilIdle()
        val detailReads = repository.detailReads
        val executionReads = repository.executionReads
        val offline = FieldViewModel(repository, 120, null, store, 42, offlineMode = true)
        advanceUntilIdle()
        offline.refresh()
        offline.start { fail("Solo lectura") }
        advanceUntilIdle()
        assertTrue(offline.state.value.showingCachedDetail)
        assertEquals(7L, offline.state.value.flow!!.version)
        assertEquals(detailReads, repository.detailReads)
        assertEquals(executionReads, repository.executionReads)
        assertTrue(repository.startKeys.isEmpty())
    }

    @Test
    fun undownloadedActivityAndOtherAccountsCannotInventOrReadADetail() = runTest {
        repository.current = flow()
        model()
        advanceUntilIdle()
        for ((userId, obligationId) in listOf(43L to 120L, 42L to 121L)) {
            val offline = FieldViewModel(repository, obligationId, null, store, userId, offlineMode = true)
            advanceUntilIdle()
            assertNull(offline.state.value.detail)
            assertNull(offline.state.value.flow)
            assertFalse(offline.state.value.flowConfirmed)
            assertNotNull(offline.state.value.error)
        }
    }

    @Test
    fun reconnectionReplacesTheSnapshotAndRestoresServerConfirmedEditing() = runTest {
        repository.current = flow(version = 2)
        model()
        advanceUntilIdle()
        repository.readFailure = disconnected()
        val reopened = model()
        advanceUntilIdle()
        repository.readFailure = null
        repository.current = flow(done = true, version = 9)
        reopened.refresh()
        advanceUntilIdle()
        assertFalse(reopened.state.value.showingCachedDetail)
        assertTrue(reopened.state.value.canEditSteps)
        assertEquals(9L, store.snapshots.getValue(42L to 120L).flow!!.version)
    }

    @Test
    fun confirmedAbsenceOfAnExecutionReplacesPreviouslyCachedProgress() = runTest {
        repository.current = flow()
        val model = model()
        advanceUntilIdle()
        repository.current = null
        model.refresh()
        advanceUntilIdle()
        assertNull(store.snapshots.getValue(42L to 120L).flow)
        assertNull(model.state.value.flow)
        assertTrue(model.state.value.flowConfirmed)
    }

    @Test
    fun stepConfirmationUpdatesThePersistedSnapshotAndCacheFailureDoesNotHideServerSuccess() = runTest {
        repository.current = flow()
        val model = model()
        advanceUntilIdle()
        model.updateStep(701, true)
        advanceUntilIdle()
        assertTrue(store.snapshots.getValue(42L to 120L).flow!!.steps.single().completed)
        store.cacheFailure = true
        model.updateStep(701, false)
        advanceUntilIdle()
        assertFalse(model.state.value.flow!!.steps.single().completed)
        assertTrue(model.state.value.flowConfirmed)
        assertTrue(model.state.value.canEditSteps)
        assertNotNull(model.state.value.detailCacheWarning)
        assertNull(model.state.value.error)
    }

    private fun disconnected() = OperationsFailure(OperationsFailureKind.SERVER,
        "Sin conexión", cause = IOException("Red no disponible"))

    private val offlineClock = Clock.fixed(Instant.parse("2026-11-25T19:00:00Z"), ZoneOffset.UTC)

    private suspend fun download(flow: ExecutionFlow? = null) {
        repository.detailSteps = listOf(ObligationStep(701, "Piso", "Limpiar", 1))
        store.saveDetail(42, CachedObligationDetail(42, repository.obligationDetail(120), flow, offlineClock.instant().toString()))
    }

    private fun offlineModel(queue: FakeOfflineStore, offline: Boolean = true, clock: Clock = offlineClock) =
        FieldViewModel(repository, 120, null, store, 42, offlineMode = offline, offlineStore = queue, clock = clock, ioDispatcher = Dispatchers.Main)

    @Test fun finalOfflineSubmissionSurvivesRestartWithoutCreatingHistoryOrConfirmingCompletion() = runTest {
        download(flow(done = true, version = 7))
        val original = store.snapshots.getValue(42L to 120L)
        val queue = FakeOfflineStore()
        val model = offlineModel(queue); advanceUntilIdle()
        assertTrue(model.state.value.canSubmitOffline)
        model.submitFlow("  Notas originales  "); advanceUntilIdle()
        val saved = requireNotNull(model.state.value.localProgress!!.submission)
        assertEquals("Notas originales", saved.operation.notes)
        assertEquals(310L, saved.operation.executionId)
        assertEquals(7L, saved.operation.expectedVersion)
        assertFalse(model.state.value.canEditSteps)
        assertFalse(model.state.value.canSubmitOffline)
        assertEquals(ExecutionState.IN_PROGRESS, model.state.value.flow!!.state)
        assertNull(model.state.value.execution)
        assertNull(store.pending)
        assertTrue(store.records.isEmpty())
        assertTrue(repository.submissions.isEmpty())
        val reopened = offlineModel(queue); advanceUntilIdle()
        assertEquals(saved, reopened.state.value.localProgress!!.submission)
        reopened.submitFlow("No sobrescribir"); reopened.updateStep(701, false); advanceUntilIdle()
        reopened.reportException(ExceptionReason.OTHER, "No cambiar", null, emptyList()); advanceUntilIdle()
        assertEquals(listOf(saved), queue.operations(42))
        assertEquals(original, store.snapshots[42L to 120L])
    }

    @Test fun failedFinalWriteRetainsExactRequestAndDoesNotLockWorkBeforeItIsSaved() = runTest {
        download(flow(done = true))
        val queue = FakeOfflineStore().apply { failWrites = true }
        val model = offlineModel(queue); advanceUntilIdle()
        model.submitFlow("Original"); advanceUntilIdle()
        assertNull(model.state.value.localProgress?.submission)
        assertTrue(model.state.value.canEditSteps)
        assertNotNull(model.state.value.error)
        queue.failWrites = false
        model.submitFlow("No cambiar solicitud incierta"); advanceUntilIdle()
        assertEquals(queue.submitAttempts[0], queue.submitAttempts[1])
        assertEquals("Original", model.state.value.localProgress!!.submission!!.operation.notes)
    }

    @Test fun interruptedFinalWriteRecoversItsSingleRowAndImmediatelyFreezesEditing() = runTest {
        download(flow(done = true))
        val queue = FakeOfflineStore().apply { interruptSubmissionAfterCommit = true }
        val model = offlineModel(queue); advanceUntilIdle()
        model.submitFlow("Original"); advanceUntilIdle()
        val saved = queue.operations(42).single()
        assertEquals(saved, model.state.value.localProgress!!.submission)
        assertFalse(model.state.value.canEditSteps)
        model.submitFlow("Distinto"); advanceUntilIdle()
        assertEquals(listOf(saved), queue.operations(42))
        assertEquals(1, queue.submitAttempts.size)
    }

    @Test fun connectivityLossBeforePreparingTheOnlineSubmissionSavesItLocally() = runTest {
        download(flow(done = true, version = 3))
        repository.current = flow(done = true, version = 3)
        val queue = FakeOfflineStore()
        val model = offlineModel(queue, offline = false); advanceUntilIdle()
        repository.currentFailure = disconnected()
        model.submitFlow("Revisado"); advanceUntilIdle()
        assertNotNull(model.state.value.localProgress!!.submission)
        assertNull(store.pending)
        assertTrue(repository.submissions.isEmpty())
    }

    @Test fun incompleteExpiredOrUncertainOnlineSubmissionsCannotGenerateAFinalOfflineOperation() = runTest {
        download(flow(done = false))
        val queue = FakeOfflineStore()
        val incomplete = offlineModel(queue); advanceUntilIdle()
        incomplete.submitFlow(null); advanceUntilIdle()
        assertTrue(queue.operations(42).isEmpty())
        download(flow(done = true))
        val expired = offlineModel(queue, clock = Clock.fixed(Instant.parse("2026-11-26T00:00:00Z"), ZoneOffset.UTC))
        advanceUntilIdle()
        expired.submitFlow(null); advanceUntilIdle()
        assertTrue(queue.operations(42).isEmpty())
        store.pending = PendingExecutionSubmission(310, "submit-original", 0, "Respuesta incierta")
        val uncertain = offlineModel(queue); advanceUntilIdle()
        uncertain.submitFlow(null); advanceUntilIdle()
        assertTrue(queue.operations(42).isEmpty())
        assertNotNull(store.pending)
        assertTrue(repository.submissions.isEmpty())
    }

    @Test fun offlineReportUsesTheLocalExecutionAndDoesNotCompleteOrEvaluateTheActivity() = runTest {
        download()
        val queue = FakeOfflineStore()
        val model = offlineModel(queue); advanceUntilIdle()
        model.start {}; advanceUntilIdle()
        model.reportException(ExceptionReason.AREA_CLOSED, "  Puerta cerrada  ", 701, emptyList()); advanceUntilIdle()
        val saved = requireNotNull(model.state.value.localReportedException)
        assertEquals("Puerta cerrada", saved.operation.description)
        assertNull(saved.operation.executionId)
        assertEquals(model.state.value.localProgress!!.startOperationId, saved.operation.executionRef)
        assertNull(model.state.value.reportedException)
        assertNull(model.state.value.pendingException)
        assertNull(model.state.value.execution)
        assertTrue(model.state.value.canEditSteps)
        val reopened = offlineModel(queue); advanceUntilIdle()
        assertEquals(listOf(saved), reopened.state.value.localProgress!!.exceptions)
        assertTrue(repository.reports.isEmpty())
        assertTrue(store.records.isEmpty())
    }

    @Test fun failedOfflineReportRetainsItsRequestAndCannotPretendItWasSaved() = runTest {
        download(flow(version = 7))
        val queue = FakeOfflineStore().apply { failWrites = true }
        val model = offlineModel(queue); advanceUntilIdle()
        model.reportException(ExceptionReason.OTHER, "Falta acceso", null, emptyList()); advanceUntilIdle()
        assertNull(model.state.value.localReportedException)
        assertNotNull(model.state.value.error)
        assertTrue(queue.operations(42).isEmpty())
        queue.failWrites = false
        model.reportException(ExceptionReason.OTHER, "Falta acceso", null, emptyList()); advanceUntilIdle()
        assertEquals(queue.reportAttempts[0], queue.reportAttempts[1])
        assertNotNull(model.state.value.localReportedException)
        assertEquals(1, queue.operations(42).size)
    }

    @Test fun interruptedReportRecoversItsOriginalUuidEvenWhenTheFormWasChanged() = runTest {
        download(flow(version = 7))
        val queue = FakeOfflineStore().apply { interruptReportAfterCommit = true }
        val model = offlineModel(queue); advanceUntilIdle()
        model.reportException(ExceptionReason.SAFETY_RISK, "Cable expuesto", 701, emptyList()); advanceUntilIdle()
        val original = queue.operations(42).single()
        assertNull(model.state.value.localReportedException)
        model.reportException(ExceptionReason.OTHER, "No sobrescribir", null, emptyList()); advanceUntilIdle()
        assertEquals(original, model.state.value.localReportedException)
        assertEquals(listOf(original), queue.operations(42))
        model.reportException(ExceptionReason.OTHER, "Doble pulsación", null, emptyList()); advanceUntilIdle()
        assertEquals(2, queue.reportAttempts.size)
    }

    @Test fun connectionLostBeforePreparingTheOnlineReportFallsBackToRoom() = runTest {
        download(flow(version = 3))
        repository.current = flow(version = 3)
        val queue = FakeOfflineStore()
        val model = offlineModel(queue, offline = false); advanceUntilIdle()
        repository.currentFailure = disconnected()
        model.reportException(ExceptionReason.MISSING_SUPPLIES, "Faltan paños", null, emptyList()); advanceUntilIdle()
        assertNotNull(model.state.value.localReportedException)
        assertEquals(3L, queue.operations(42).single().operation.expectedVersion)
        assertTrue(repository.reports.isEmpty())
        assertNull(store.pendingReport)
    }

    @Test fun expiredOrUncertainOnlineRequestsCannotCreateAnotherOfflineReport() = runTest {
        download(flow(version = 3))
        val queue = FakeOfflineStore()
        val expired = offlineModel(queue, clock = Clock.fixed(Instant.parse("2026-11-26T00:00:00Z"), ZoneOffset.UTC))
        advanceUntilIdle()
        expired.reportException(ExceptionReason.OTHER, "Detalle", null, emptyList()); advanceUntilIdle()
        assertTrue(queue.operations(42).isEmpty())
        store.pendingReport = PendingExceptionReport(310, "exception-original", UUID.randomUUID().toString(),
            ExceptionReason.OTHER, "Respuesta incierta", null, emptyList(), 3)
        val uncertain = offlineModel(queue); advanceUntilIdle()
        uncertain.reportException(ExceptionReason.OTHER, "No duplicar", null, emptyList()); advanceUntilIdle()
        assertTrue(queue.operations(42).isEmpty())
        assertNotNull(store.pendingReport)
        assertTrue(repository.reports.isEmpty())
    }

    @Test
    fun offlineStartIsSavedBeforeNavigationAndReusesItsUuidAfterReopening() = runTest {
        download()
        val queue = FakeOfflineStore()
        val model = offlineModel(queue)
        advanceUntilIdle()
        assertTrue(model.state.value.canStartOffline)
        var opened = 0
        val saved = CompletableDeferred<Unit>()
        queue.writeGate = saved
        model.start { opened++ }
        model.start { opened++ }
        runCurrent()
        assertEquals(0, opened)
        assertNull(model.state.value.localProgress)
        saved.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, opened)
        val original = queue.operations(42, 120).single()
        assertEquals(OfflineOperationType.START_EXECUTION, original.operation.type)
        assertNull(model.state.value.flow)
        assertNull(model.state.value.execution)
        assertFalse(model.state.value.flowConfirmed)
        assertTrue(model.state.value.canEditSteps)
        val reopened = offlineModel(queue)
        advanceUntilIdle()
        reopened.start { opened++ }
        advanceUntilIdle()
        assertEquals(listOf(original), queue.operations(42, 120))
        assertEquals(original.operation.clientOperationId, reopened.state.value.localProgress?.startOperationId)
        assertTrue(repository.startKeys.isEmpty())
        assertTrue(store.records.isEmpty())
    }

    @Test
    fun offlineStepsAndUndoSurviveRestartWithoutChangingConfirmedSnapshots() = runTest {
        download(flow(version = 4))
        val confirmed = store.snapshots.getValue(42L to 120L)
        val queue = FakeOfflineStore()
        val model = offlineModel(queue)
        advanceUntilIdle()
        model.updateStep(701, true)
        advanceUntilIdle()
        model.updateStep(701, false)
        advanceUntilIdle()
        val operations = queue.operations(42, 120)
        assertEquals(listOf(4L, 5L), operations.map { it.operation.expectedVersion })
        assertEquals(listOf(operations[0].operation.clientOperationId), operations[1].operation.dependsOn)
        val reopened = offlineModel(queue)
        advanceUntilIdle()
        assertFalse(reopened.state.value.localProgress!!.steps.single().completed)
        assertEquals(6L, reopened.state.value.localProgress!!.projectedVersion)
        assertEquals(confirmed, store.snapshots[42L to 120L])
        assertEquals(4L, reopened.state.value.flow!!.version)
        assertTrue(repository.stepVersions.isEmpty())
        assertTrue(store.records.isEmpty())
    }

    @Test
    fun stepsFollowingALocalStartUseItsReferenceInsteadOfInventingAServerId() = runTest {
        download()
        val queue = FakeOfflineStore()
        val model = offlineModel(queue)
        advanceUntilIdle()
        model.start {}
        advanceUntilIdle()
        model.updateStep(701, true)
        advanceUntilIdle()
        val operations = queue.operations(42, 120)
        val step = operations.last().operation
        assertNull(step.executionId)
        assertEquals(operations.first().operation.clientOperationId, step.executionRef)
        assertEquals(0L, step.expectedVersion)
        assertTrue(model.state.value.localProgress!!.steps.single().completed)
        assertNull(model.state.value.flow)
    }

    @Test
    fun failedQueueWriteCannotChangeACheckboxOrPretendThatAnExecutionStarted() = runTest {
        download()
        val queue = FakeOfflineStore().apply { failWrites = true }
        val model = offlineModel(queue)
        advanceUntilIdle()
        model.start { fail("No debe navegar sin guardar") }
        advanceUntilIdle()
        assertNull(model.state.value.localProgress)
        assertNotNull(model.state.value.error)
        assertTrue(queue.operations(42).isEmpty())
        download(flow())
        model.refresh()
        advanceUntilIdle()
        model.updateStep(701, true)
        advanceUntilIdle()
        assertFalse(model.state.value.flow!!.steps.single().completed)
        assertNull(model.state.value.localProgress)
        assertTrue(queue.operations(42).isEmpty())
    }

    @Test
    fun reconnectingPreservesPendingStepsAndKeepsWritesOnTheQueue() = runTest {
        download(flow(version = 4))
        val queue = FakeOfflineStore()
        val offline = offlineModel(queue)
        advanceUntilIdle()
        offline.updateStep(701, true)
        advanceUntilIdle()
        val original = queue.operations(42).single()
        repository.current = flow(version = 4)
        val online = offlineModel(queue, offline = false)
        advanceUntilIdle()
        assertEquals(listOf(original), queue.operations(42))
        assertTrue(online.state.value.localProgress!!.steps.single().completed)
        assertFalse(online.state.value.canUseOnlineActions)
        online.updateStep(701, false)
        online.submitFlow("No enviar todavía")
        advanceUntilIdle()
        assertEquals(2, queue.operations(42).size)
        assertTrue(repository.stepVersions.isEmpty())
        assertTrue(repository.submissions.isEmpty())
    }

    @Test
    fun changedServerVersionBlocksFurtherEditingWithoutDiscardingLocalWork() = runTest {
        download(flow(version = 4))
        val queue = FakeOfflineStore()
        val model = offlineModel(queue)
        advanceUntilIdle()
        model.updateStep(701, true)
        advanceUntilIdle()
        val original = queue.operations(42)
        repository.current = flow(version = 9)
        val online = offlineModel(queue, offline = false)
        advanceUntilIdle()
        assertNotNull(online.state.value.localProgress?.blockedReason)
        assertFalse(online.state.value.canEditSteps)
        online.updateStep(701, false)
        advanceUntilIdle()
        assertEquals(original, queue.operations(42))
        assertTrue(repository.stepVersions.isEmpty())
    }

    @Test
    fun anotherScreenCannotBypassWorkAddedToTheQueueSinceItsLastRefresh() = runTest {
        repository.detailSteps = listOf(ObligationStep(701, "Piso", "Limpiar", 1))
        repository.current = flow(version = 4)
        val queue = FakeOfflineStore()
        val online = offlineModel(queue, offline = false)
        advanceUntilIdle()
        assertNull(online.state.value.localProgress)
        val offline = offlineModel(queue)
        advanceUntilIdle()
        offline.updateStep(701, true)
        advanceUntilIdle()
        online.updateStep(701, false)
        advanceUntilIdle()
        assertTrue(repository.stepVersions.isEmpty())
        assertEquals(listOf(4L, 5L), queue.operations(42).map { it.operation.expectedVersion })
        assertFalse(online.state.value.localProgress!!.steps.single().completed)
    }

    @Test
    fun expiredWindowAndUncertainSubmissionPreventNewOfflineWork() = runTest {
        download(flow())
        val queue = FakeOfflineStore()
        val model = offlineModel(queue)
        advanceUntilIdle()
        model.updateStep(701, true)
        advanceUntilIdle()
        val original = queue.operations(42)
        val expired = offlineModel(queue, clock = Clock.fixed(Instant.parse("2026-11-25T23:00:00Z"), ZoneOffset.UTC))
        advanceUntilIdle()
        assertFalse(expired.state.value.canEditSteps)
        expired.updateStep(701, false)
        advanceUntilIdle()
        assertEquals(original, queue.operations(42))
        store.pending = PendingExecutionSubmission(310, "uncertain", 0, null)
        val uncertain = offlineModel(queue)
        advanceUntilIdle()
        assertFalse(uncertain.state.value.canEditSteps)
        uncertain.updateStep(701, false)
        advanceUntilIdle()
        assertEquals(original, queue.operations(42))
    }

    @Test
    fun revokedAccessHidesTheActivityButRetainsTheRoomQueue() = runTest {
        download(flow())
        val queue = FakeOfflineStore()
        val model = offlineModel(queue)
        advanceUntilIdle()
        model.updateStep(701, true)
        advanceUntilIdle()
        val original = queue.operations(42)
        repository.readFailure = OperationsFailure(OperationsFailureKind.FORBIDDEN, "Sin acceso")
        val online = offlineModel(queue, offline = false)
        advanceUntilIdle()
        assertNull(online.state.value.detail)
        assertNull(online.state.value.localProgress)
        assertEquals(original, queue.operations(42))
        val reopened = offlineModel(queue)
        advanceUntilIdle()
        assertNull(reopened.state.value.detail)
        assertFalse(reopened.state.value.canEditSteps)
    }

    @Test
    fun lostStepResponseWithUnreachableServerIsStoredUsingTheOriginalVersion() = runTest {
        repository.detailSteps = listOf(ObligationStep(701, "Piso", "Limpiar", 1))
        repository.current = flow(version = 4)
        val queue = FakeOfflineStore()
        val model = offlineModel(queue, offline = false)
        advanceUntilIdle()
        repository.onStep = { _, _ -> repository.currentFailure = disconnected(); throw disconnected() }
        model.updateStep(701, true)
        advanceUntilIdle()
        assertEquals(4L, queue.operations(42).single().operation.expectedVersion)
        assertTrue(model.state.value.localProgress!!.steps.single().completed)
        assertNull(model.state.value.error)
        assertTrue(store.records.isEmpty())
    }

    @Test
    fun lostStartResponseUsesTheSameIdempotencyUuidForTheQueuedStart() = runTest {
        repository.detailSteps = listOf(ObligationStep(701, "Piso", "Limpiar", 1))
        val queue = FakeOfflineStore()
        val model = offlineModel(queue, offline = false)
        advanceUntilIdle()
        repository.onStart = { repository.currentFailure = disconnected(); throw disconnected() }
        var opened = false
        model.start { opened = true }
        advanceUntilIdle()
        assertTrue(opened)
        assertEquals("offline-${queue.operations(42).single().operation.clientOperationId}", repository.startKeys.single())
        assertNull(model.state.value.flow)
        assertNull(model.state.value.execution)
    }

    @Test
    fun oldUnconfirmedStartKeysRequireOnlineRecoveryInsteadOfCreatingAnotherStart() = runTest {
        download()
        store.forcedStartKey = "start-${UUID.randomUUID()}"
        val queue = FakeOfflineStore()
        val model = offlineModel(queue)
        advanceUntilIdle()
        model.start { fail("Debe confirmar el inicio anterior") }
        advanceUntilIdle()
        assertTrue(queue.operations(42).isEmpty())
        assertNotNull(model.state.value.error)
    }

    @Test
    fun queueReadFailureBlocksOnlineWritesBecausePendingWorkCannotBeRuledOut() = runTest {
        repository.current = flow()
        val queue = FakeOfflineStore().apply { failReads = true }
        val model = offlineModel(queue, offline = false)
        advanceUntilIdle()
        assertFalse(model.state.value.queueReady)
        assertFalse(model.state.value.canEditSteps)
        model.updateStep(701, true)
        advanceUntilIdle()
        assertTrue(repository.stepVersions.isEmpty())
        assertNotNull(model.state.value.error)
    }

    private class FakeOfflineStore : OfflineOperationStore {
        val submitAttempts = mutableListOf<OfflineExecutionSubmission>()
        var interruptSubmissionAfterCommit = false
        override suspend fun recordSubmission(userId: Long, snapshot: CachedObligationDetail, submission: OfflineExecutionSubmission): QueuedOfflineOperation {
            submitAttempts.add(submission)
            val queued = operations(userId, snapshot.detail.obligation.id)
            queued.firstOrNull { it.operation.type == OfflineOperationType.SUBMIT_EXECUTION }?.let { return it }
            val local = LocalExecutionProgress.from(snapshot, queued)
            val saved = enqueue(userId, snapshot.detail.obligation.id, OfflineOperation(OfflineOperationType.SUBMIT_EXECUTION,
                clientOperationId = submission.operationId, dependsOn = queued.map { it.operation.clientOperationId },
                executionId = if (local?.startOperationId == null) snapshot.flow?.id else null, executionRef = local?.startOperationId,
                expectedVersion = local?.projectedVersion ?: requireNotNull(snapshot.flow).version, notes = submission.normalized().notes))
            if (interruptSubmissionAfterCommit) { interruptSubmissionAfterCommit = false; throw IOException("Cierre después de guardar") }
            return saved
        }
        val reportAttempts = mutableListOf<OfflineExceptionReport>()
        var interruptReportAfterCommit = false
        override suspend fun recordException(userId: Long, snapshot: CachedObligationDetail, report: OfflineExceptionReport): QueuedOfflineOperation {
            reportAttempts.add(report)
            val queued = operations(userId, snapshot.detail.obligation.id)
            val local = LocalExecutionProgress.from(snapshot, queued)
            val saved = enqueue(userId, snapshot.detail.obligation.id, OfflineOperation(OfflineOperationType.REPORT_EXCEPTION,
                clientOperationId = report.operationId, reason = report.reason, description = report.description, stepId = report.stepId,
                evidenceIds = report.evidenceIds, evidenceRefs = report.evidenceRefs,
                executionId = if (local?.startOperationId == null) snapshot.flow?.id else null, executionRef = local?.startOperationId,
                expectedVersion = local?.projectedVersion ?: requireNotNull(snapshot.flow).version))
            if (interruptReportAfterCommit) { interruptReportAfterCommit = false; throw IOException("Cierre tras guardar") }
            return saved
        }
        override suspend fun recordEvidence(userId: Long, snapshot: CachedObligationDetail, capture: OfflineEvidenceCapture): QueuedOfflineOperation = error("No se usa en pruebas de pasos")
        private val values = mutableListOf<QueuedOfflineOperation>()
        var failWrites = false
        var failReads = false
        var writeGate: CompletableDeferred<Unit>? = null
        override suspend fun operations(userId: Long, obligationId: Long?): List<QueuedOfflineOperation> {
            if (failReads) throw IOException("No se pudo leer la cola")
            return values.filter { it.userId == userId && (obligationId == null || it.obligationId == obligationId) }
        }
        override suspend fun enqueue(userId: Long, obligationId: Long, operation: OfflineOperation,
                                     file: OfflineFileReference?): QueuedOfflineOperation {
            if (failWrites) throw IOException("No se pudo guardar en la cola")
            writeGate?.await()
            return values.firstOrNull { it.userId == userId && it.operation.clientOperationId == operation.clientOperationId }
                ?: QueuedOfflineOperation(values.size + 1L, userId, obligationId, operation, "2026-11-25T19:00:00Z", file).also(values::add)
        }
        override suspend fun recordStart(userId: Long, snapshot: CachedObligationDetail, operationId: UUID) =
            enqueue(userId, snapshot.detail.obligation.id, OfflineOperation(OfflineOperationType.START_EXECUTION,
                clientOperationId = operationId, obligationId = snapshot.detail.obligation.id))
        override suspend fun recordStep(userId: Long, snapshot: CachedObligationDetail, stepId: Long, completed: Boolean): QueuedOfflineOperation? {
            val queued = operations(userId, snapshot.detail.obligation.id)
            val local = LocalExecutionProgress.from(snapshot, queued)
            val version = local?.projectedVersion ?: requireNotNull(snapshot.flow).version
            return enqueue(userId, snapshot.detail.obligation.id, OfflineOperation(OfflineOperationType.UPDATE_STEP,
                dependsOn = queued.lastOrNull()?.let { listOf(it.operation.clientOperationId) }.orEmpty(),
                executionId = if (local?.startOperationId == null) snapshot.flow?.id else null,
                executionRef = local?.startOperationId, stepId = stepId, completed = completed, expectedVersion = version))
        }
    }

    private class FakeStore : FieldOperationsStore {
        var forcedStartKey: String? = null
        val snapshots = mutableMapOf<Pair<Long, Long>, CachedObligationDetail>()
        var cacheFailure = false
        override suspend fun cachedDetail(userId: Long, obligationId: Long) = snapshots[userId to obligationId]
        override suspend fun saveDetail(userId: Long, snapshot: CachedObligationDetail) {
            if (cacheFailure) throw IOException("Sin espacio")
            snapshots[userId to snapshot.detail.obligation.id] = snapshot
        }
        override suspend fun removeDetail(userId: Long, obligationId: Long) { snapshots.remove(userId to obligationId) }
        var pendingReport: PendingExceptionReport? = null
        override suspend fun pendingException(userId: Long, obligationId: Long) = pendingReport
        override suspend fun saveException(userId: Long, obligationId: Long, report: PendingExceptionReport) { pendingReport = report }
        override suspend fun clearException(userId: Long, obligationId: Long) { pendingReport = null }
        val records = mutableListOf<ExecutionRecord>()
        var pending: PendingExecutionSubmission? = null
        private val keys = mutableMapOf<Pair<Long, Long>, String>()
        override suspend fun startKey(userId: Long, obligationId: Long) =
            forcedStartKey ?: keys.getOrPut(userId to obligationId) { "offline-${UUID.nameUUIDFromBytes("$userId:$obligationId".toByteArray())}" }
        override suspend fun saveExecution(userId: Long, execution: ExecutionRecord, obligation: AssignedObligation?) {
            records.removeAll { it.id == execution.id }
            records.add(execution)
        }
        override suspend fun pendingSubmission(userId: Long, obligationId: Long) = pending
        override suspend fun saveSubmission(userId: Long, obligationId: Long, submission: PendingExecutionSubmission) {
            pending = submission
        }
        override suspend fun clearSubmission(userId: Long, obligationId: Long) { pending = null }
    }

    private class FakeRepository : OperationsRepository {
        val reports = mutableListOf<PendingExceptionReport>()
        var onReport: suspend (PendingExceptionReport) -> ExecutionFlow = { report ->
            requireNotNull(current).copy(version = report.expectedVersion + 1,
                exceptions = requireNotNull(current).exceptions + confirmed(report))
        }
        override suspend fun uploadStructuredEvidence(draft: StructuredEvidenceDraft): RequiredEvidence = error("No usado")
        override suspend fun reportException(report: PendingExceptionReport): ExecutionFlow {
            reports.add(report)
            return onReport(report).also { current = it }
        }
        override suspend fun uploadPhoto(upload: PhotoUpload): Long = error("No usado")
        override suspend fun photoContent(evidenceId: Long): PrivatePhoto = error("No usado")
        var current: ExecutionFlow? = null
        var readFailure: OperationsFailure? = null
        var currentFailure: OperationsFailure? = null
        var detailReads = 0
        var executionReads = 0
        var detailSteps: List<ObligationStep> = emptyList()
        val startKeys = mutableListOf<String>()
        val stepVersions = mutableListOf<Long>()
        val submissions = mutableListOf<PendingExecutionSubmission>()
        var onStart: suspend () -> ExecutionFlow = { flow() }
        var onStep: suspend (Boolean, Long) -> ExecutionFlow = { completed, version -> flow(completed, version + 1) }
        var onSubmit: suspend (PendingExecutionSubmission) -> ExecutionFlow = { error("Configura la respuesta de envío") }
        override suspend fun obligationDetail(id: Long): ObligationDetail {
            detailReads++
            readFailure?.let { throw it }
            return ObligationDetail(AssignedObligation(120, "Recepción", "Limpiar", "Centro", "ASSIGNED", "2026-11-25T23:00:00Z"),
                "2026-11-25T15:00:00Z", "America/Lima", detailSteps, emptyList())
        }
        override suspend fun currentExecution(obligationId: Long): ExecutionFlow? {
            executionReads++
            currentFailure?.let { throw it }
            return current
        }
        override suspend fun startExecution(obligationId: Long, idempotencyKey: String): ExecutionFlow {
            startKeys.add(idempotencyKey)
            return onStart().also { current = it }
        }
        override suspend fun updateStep(executionId: Long, stepId: Long, completed: Boolean, expectedVersion: Long): ExecutionFlow {
            stepVersions.add(expectedVersion)
            return onStep(completed, expectedVersion).also { current = it }
        }
        override suspend fun submitExecution(submission: PendingExecutionSubmission): ExecutionFlow {
            submissions.add(submission)
            return onSubmit(submission).also { current = it }
        }
        override suspend fun executionHistory(query: ExecutionHistoryQuery, cursor: String?): ExecutionHistoryPage = error("No usado")
        override suspend fun assignedObligations(): List<AssignedObligation> = error("El flujo no debe recargar el listado")
        override suspend fun registerExecution(obligationId: Long, result: ExecutionResult, notes: String?): ExecutionRecord =
            error("No debe usar el envío anterior")
        override suspend fun execution(id: Long): ExecutionRecord = error("No usado")
        override suspend fun evidence(id: Long): List<EvidenceRecord> = error("No usado")
        override suspend fun addEvidence(executionId: Long, type: EvidenceType, url: String, description: String?): EvidenceRecord = error("No usado")
    }

    companion object {
        private fun confirmed(report: PendingExceptionReport) = ExecutionException(601, report.stepId, report.reason,
            report.description, 42, "2026-11-25T20:00:00Z", report.operationId, report.evidenceIds)

        private fun flow(done: Boolean = false, version: Long = 0,
                         photos: List<ExecutionPhotoRequirement> = emptyList()) = ExecutionFlow(
            id = 310, obligationId = 120, operatorId = 42, state = ExecutionState.IN_PROGRESS,
            obligationStatus = "IN_PROGRESS", result = null, startedAt = "2026-11-25T15:01:00Z",
            submittedAt = null, startsAt = "2026-11-25T15:00:00Z", dueAt = "2026-11-25T23:00:00Z",
            timezone = "America/Lima", version = version, canEdit = true, notes = null,
            steps = listOf(ExecutionStep(701, "Piso", "Limpiar", 1, done)),
            photoRequirements = photos, evidenceRequirements = emptyList())
    }
}
