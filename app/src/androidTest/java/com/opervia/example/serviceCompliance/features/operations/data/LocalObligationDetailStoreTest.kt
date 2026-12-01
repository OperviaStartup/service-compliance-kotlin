package com.opervia.example.serviceCompliance.features.operations.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opervia.example.serviceCompliance.features.operations.domain.model.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalObligationDetailStoreTest {
    @get:Rule val temporary = TemporaryFolder(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)
    private val jobs = mutableListOf<Job>()

    private fun store(): LocalFieldOperationsStore {
        val job = SupervisorJob().also(jobs::add)
        return LocalFieldOperationsStore(PreferenceDataStoreFactory.create(
            scope = CoroutineScope(Dispatchers.IO + job),
            produceFile = { temporary.root.resolve("details.preferences_pb") }
        ))
    }

    private suspend fun closeStores() {
        jobs.forEach { it.cancelAndJoin() }
        jobs.clear()
    }

    @After fun tearDown() = runBlocking { closeStores() }

    @Test
    fun offlineDraftsKeepTheirObligationScopeAndActualCaptureAcrossReopening() = runBlocking {
        val store = store()
        val photo = PhotoDraft(null, 801, PhotoKind.PHOTO_REQUIREMENT, "${java.util.UUID.randomUUID()}.jpg",
            "offline-${java.util.UUID.randomUUID()}", "2026-12-01T15:00:00Z", "image/png", "a".repeat(64),
            uploadPending = true, obligationId = 120)
        val qr = StructuredEvidenceDraft(null, 902, EvidenceType.QR_CODE, "offline-${java.util.UUID.randomUUID()}",
            "2026-12-01T15:01:00Z", textValue = "OPER-1", obligationId = 120)
        store.saveOfflinePhotoDraft(42, 120, photo)
        store.saveOfflineStructuredDraft(42, 120, qr)
        closeStores()
        val reopened = store()
        assertEquals(photo, reopened.offlinePhotoDraft(42, 120, photo.kind, 801))
        assertEquals(qr, reopened.offlineStructuredDraft(42, 120, 902))
        assertNull(reopened.offlinePhotoDraft(43, 120, photo.kind, 801))
        assertNull(reopened.offlinePhotoDraft(42, 121, photo.kind, 801))
        assertNull(reopened.offlinePhotoDraft(42, 120, PhotoKind.EVIDENCE_REQUIREMENT, 801))
        assertNull(reopened.offlineStructuredDraft(43, 120, 902))
        assertNull(reopened.offlineStructuredDraft(42, 121, 902))
        reopened.removeOfflinePhotoDraft(42, 120, photo.kind, 801)
        assertEquals(qr, reopened.offlineStructuredDraft(42, 120, 902))
    }

    @Test
    fun fullDetailAndConfirmedProgressSurviveClosingAndReopeningTheDataStore() = runBlocking {
        val expected = snapshot()
        store().saveDetail(42, expected)
        closeStores()
        val restored = store().cachedDetail(42, 120)
        assertEquals(expected, restored)
        assertEquals(8L, restored!!.flow!!.version)
        assertEquals(EvidenceType.entries.toSet(), restored.flow!!.evidenceRequirements.map { it.type }.toSet())
        assertTrue(restored.flow!!.steps.first().completed)
        assertFalse(restored.flow!!.steps.last().completed)
    }

    @Test
    fun startKeyKeepsTheOfflineUuidAcrossStoreRecreation() = runBlocking {
        val original = store().startKey(42, 120)
        assertTrue(original.startsWith("offline-"))
        java.util.UUID.fromString(original.removePrefix("offline-"))
        closeStores()
        val reopened = store()
        assertEquals(original, reopened.startKey(42, 120))
        assertNotEquals(original, reopened.startKey(43, 120))
    }

    @Test
    fun snapshotsAreIsolatedByAccountAndObligationAndReplacingOneDoesNotChangeTheOthers() = runBlocking {
        val store = store()
        val original = snapshot()
        val anotherUser = original.copy(userId = 43, flow = original.flow!!.copy(operatorId = 43))
        val anotherObligation = original.copy(
            detail = original.detail.copy(obligation = original.detail.obligation.copy(id = 121)),
            flow = original.flow!!.copy(id = 311, obligationId = 121))
        store.saveDetail(42, original)
        store.saveDetail(43, anotherUser)
        store.saveDetail(42, anotherObligation)
        store.saveDetail(42, original.copy(flow = null))
        assertNull(store.cachedDetail(42, 120)!!.flow)
        assertEquals(anotherUser, store.cachedDetail(43, 120))
        assertEquals(anotherObligation, store.cachedDetail(42, 121))
        assertNull(store.cachedDetail(44, 120))
        assertNull(store.cachedDetail(42, 122))
    }

    @Test
    fun removingARevokedDetailPreservesUncertainSubmissionsAndExceptions() = runBlocking {
        val store = store()
        val pending = PendingExecutionSubmission(310, "pending-submission", 8, "Conservar notas")
        val exception = PendingExceptionReport(310, "pending-exception", "operation", ExceptionReason.OTHER,
            "Conservar impedimento", 701, listOf(801), 8)
        store.saveDetail(42, snapshot())
        store.saveSubmission(42, 120, pending)
        store.saveException(42, 120, exception)
        store.removeDetail(42, 120)
        closeStores()
        val reopened = store()
        assertNull(reopened.cachedDetail(42, 120))
        assertEquals(pending, reopened.pendingSubmission(42, 120))
        assertEquals(exception, reopened.pendingException(42, 120))
    }

    @Test
    fun mismatchedExecutionOrUserCannotBeWrittenUnderAnotherAccountsKey() = runBlocking {
        val store = store()
        val original = snapshot()
        val invalid = listOf(original, original.copy(userId = 43),
            original.copy(userId = 43, flow = original.flow!!.copy(operatorId = 43, obligationId = 121)))
        for (snapshot in invalid) {
            try {
                store.saveDetail(43, snapshot)
                fail("Debe rechazar datos ajenos a la cuenta o actividad")
            } catch (_: IllegalArgumentException) {
                assertNull(store.cachedDetail(43, 120))
            }
        }
    }

    @Test
    fun anExistingListDoesNotInventADownloadedDetail() = runBlocking {
        val store = store()
        store.saveObligations(42, listOf(snapshot().detail.obligation))
        assertNull(store.cachedDetail(42, 120))
        store.saveDetail(42, snapshot().copy(flow = null))
        closeStores()
        assertNull(store().cachedDetail(42, 120)!!.flow)
    }

    private fun snapshot(): CachedObligationDetail {
        val obligation = AssignedObligation(120, "Recepción", "Preparar, limpiar y ordenar.", "Centro de pruebas",
            "IN_PROGRESS", "2026-12-01T23:00:00Z")
        val detail = ObligationDetail(obligation, "2026-12-01T15:00:00Z", "America/Lima",
            listOf(ObligationStep(701, "Preparar", "Señalizar el área", 1),
                ObligationStep(702, "Limpiar", "Dejar el piso seco", 2)),
            listOf(ObligationPhotoRequirement(710, "Piso", "Mostrar el piso completo", 1)))
        val flow = ExecutionFlow(310, 120, 42, ExecutionState.IN_PROGRESS, "IN_PROGRESS", null,
            "2026-12-01T15:01:00Z", null, detail.startsAt, obligation.dueAt, detail.timezone, 8, true,
            "Avance confirmado", detail.steps.map { ExecutionStep(it.id, it.title, it.instructions, it.position, it.id == 701L) },
            listOf(ExecutionPhotoRequirement(710, "Piso", "Mostrar el piso completo", 1, 801,
                "/api/v1/evidence/801/content")),
            listOf(
                ExecutionEvidenceRequirement(720, EvidenceType.PHOTO, true, 1, 3, 1,
                    mapOf("requireGeolocation" to "true"), listOf(RequiredEvidence(802, EvidenceType.PHOTO,
                        "/api/v1/evidence/802/content", null, "2026-12-01T15:02:00Z", "checksum", -12.1, -77.0, 5.0))),
                ExecutionEvidenceRequirement(721, EvidenceType.QR_CODE, true, 1, 1, 2,
                    mapOf("expectedPrefix" to "OP-"), listOf(RequiredEvidence(803, EvidenceType.QR_CODE, null,
                        "OP-RECEPCION", "2026-12-01T15:03:00Z"))),
                ExecutionEvidenceRequirement(722, EvidenceType.LOCATION, false, 0, 1, 3,
                    mapOf("maxAccuracyMeters" to "20"), emptyList()),
                ExecutionEvidenceRequirement(723, EvidenceType.SIGNATURE, true, 1, 1, 4, emptyMap(), emptyList())),
            listOf(ExecutionException(804, 702, ExceptionReason.OTHER, "Faltan insumos", 42,
                "2026-12-01T15:04:00Z", "exception-operation", listOf(801))))
        return CachedObligationDetail(42, detail, flow, "2026-12-01T15:05:00Z")
    }
}
