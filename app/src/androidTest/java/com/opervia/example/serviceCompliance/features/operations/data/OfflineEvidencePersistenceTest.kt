package com.opervia.example.serviceCompliance.features.operations.data

import android.graphics.Bitmap
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opervia.example.serviceCompliance.features.operations.data.offline.*
import com.opervia.example.serviceCompliance.features.operations.domain.model.*
import com.opervia.example.serviceCompliance.features.operations.domain.repository.*
import com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.Proxy
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** Usa SQLite, DataStore y archivos reales; un acceso accidental a HTTP hace fallar la prueba. */
@RunWith(AndroidJUnit4::class)
class OfflineEvidencePersistenceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    @get:Rule val temporary = TemporaryFolder(context.cacheDir)
    private val databaseName = "offline-evidence-test-${UUID.randomUUID()}.db"
    private val databases = mutableListOf<OfflineQueueDatabase>()
    private val jobs = mutableListOf<Job>()
    private lateinit var store: LocalFieldOperationsStore
    private lateinit var queue: RoomOfflineOperationStore
    private lateinit var files: LocalPhotoFiles
    private lateinit var snapshot: CachedObligationDetail
    private var cleanupFailure = false
    private val location = object : PhotoLocationProvider {
        override suspend fun current() = PhotoLocation(-12.1, -77.03, 8.0)
    }
    private val noHttp = Proxy.newProxyInstance(OperationsRepository::class.java.classLoader,
        arrayOf(OperationsRepository::class.java)) { _, method, _ ->
        throw AssertionError("No debe llamar HTTP offline: ${method.name}")
    } as OperationsRepository

    private fun reopen() {
        val job = SupervisorJob().also(jobs::add)
        store = LocalFieldOperationsStore(PreferenceDataStoreFactory.create(
            scope = CoroutineScope(Dispatchers.IO + job), produceFile = { temporary.root.resolve("drafts.preferences_pb") }))
        val db = Room.databaseBuilder(context, OfflineQueueDatabase::class.java, databaseName).build().also(databases::add)
        queue = RoomOfflineOperationStore(db)
        files = LocalPhotoFiles(temporary.root.resolve("field-photos"))
    }

    private suspend fun close() {
        jobs.forEach { it.cancelAndJoin() }; jobs.clear()
        databases.forEach { it.close() }; databases.clear()
    }

    @Before fun setup(): Unit = runBlocking {
        reopen()
        val now = Instant.now()
        val requirements = listOf(
            ExecutionEvidenceRequirement(901, EvidenceType.PHOTO, true, 1, 2, 1, emptyMap(), emptyList()),
            ExecutionEvidenceRequirement(902, EvidenceType.QR_CODE, true, 1, 1, 2, mapOf("expectedPrefix" to "OPER-"), emptyList()),
            ExecutionEvidenceRequirement(903, EvidenceType.LOCATION, true, 1, 1, 3, mapOf("maxAccuracyMeters" to "20"), emptyList()),
            ExecutionEvidenceRequirement(904, EvidenceType.SIGNATURE, true, 1, 1, 4, emptyMap(), emptyList()))
        val detail = ObligationDetail(AssignedObligation(120, "Inspeccionar", "Revisar", "Centro local", "ASSIGNED",
            now.plusSeconds(3600).toString()), now.minusSeconds(60).toString(), "America/Lima",
            listOf(ObligationStep(701, "Preparar", null, 1)), listOf(ObligationPhotoRequirement(801, "Área limpia", null, 1)), requirements)
        snapshot = CachedObligationDetail(42, detail, null, now.toString())
        store.saveDetail(42, snapshot)
        queue.recordStart(42, snapshot, UUID.randomUUID())
    }

    @After fun teardown(): Unit = runBlocking {
        close()
        check(databaseName.startsWith("offline-evidence-test-"))
        context.deleteDatabase(databaseName)
    }

    private fun access(): OfflineEvidenceAccess {
        val drafts = object : OfflineEvidenceDraftStore by store {
            override suspend fun removeOfflinePhotoDraft(userId: Long, obligationId: Long, kind: PhotoKind, requirementId: Long) {
                if (cleanupFailure) { cleanupFailure = false; throw java.io.IOException("Cierre durante limpieza") }
                store.removeOfflinePhotoDraft(userId, obligationId, kind, requirementId)
            }
        }
        return OfflineEvidenceAccess(store, queue, drafts, 42, 120, forceOffline = true)
    }

    private fun photo(kind: PhotoKind = PhotoKind.PHOTO_REQUIREMENT, id: Long = 801,
                      type: EvidenceType = EvidenceType.PHOTO, selected: UUID? = null): PhotoViewModel {
        lateinit var result: PhotoViewModel
        instrumentation.runOnMainSync { result = PhotoViewModel(noHttp, store, files, location, 42, 120,
            kind, id, evidenceType = type, offline = access(), requestedLocalOperationId = selected) }
        return result
    }

    private fun structured(id: Long): StructuredEvidenceViewModel {
        lateinit var result: StructuredEvidenceViewModel
        instrumentation.runOnMainSync { result = StructuredEvidenceViewModel(noHttp, store, location, 42, 120, id,
            qrImages = object : QrImageReader { override suspend fun read(uri: String) = "OPER-IMAGEN" }, offline = access()) }
        return result
    }

    private suspend fun idle(model: PhotoViewModel) = withTimeout(15000) { model.state.first { !it.busy } }
    private suspend fun idle(model: StructuredEvidenceViewModel) = withTimeout(15000) { model.state.first { !it.busy } }
    private fun png(): ByteArray {
        val bitmap = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888)
        return try { ByteArrayOutputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it); it.toByteArray() } }
        finally { bitmap.recycle() }
    }
    private suspend fun capture(model: PhotoViewModel): File {
        idle(model)
        var image: File? = null
        instrumentation.runOnMainSync { model.prepareCapture { image = it } }
        idle(model)
        requireNotNull(image).writeBytes(png())
        instrumentation.runOnMainSync { model.captureReturned(true) }
        assertNotNull(idle(model).preview)
        return requireNotNull(image)
    }

    @Test fun photoDraftAndQueuedBytesSurviveRestartWithoutServerExecutionIdOrReplacement() = runBlocking {
        val first = photo()
        val image = capture(first)
        val draft = requireNotNull(first.state.value.draft)
        assertNull(draft.executionId)
        assertEquals(120L, draft.obligationId)
        close(); reopen()
        val restored = photo()
        assertArrayEquals(png(), idle(restored).preview)
        instrumentation.runOnMainSync { restored.upload() }
        val state = idle(restored)
        assertNotNull(state.localQueuedOperationId)
        assertNull(state.evidenceId)
        assertFalse(state.canCapture)
        assertTrue(image.exists())
        val pending = queue.operations(42, 120).last()
        assertEquals(photoChecksum(image.readBytes()), pending.file!!.checksum)
        assertNull(pending.operation.executionId)
        assertEquals(queue.operations(42, 120).first().operation.clientOperationId, pending.operation.executionRef)
        close(); reopen()
        val viewed = photo(selected = pending.operation.clientOperationId)
        assertArrayEquals(image.readBytes(), idle(viewed).preview)
        instrumentation.runOnMainSync { viewed.discard(); viewed.prepareCapture { fail("No reemplazar") }; viewed.upload() }
        idle(viewed)
        assertEquals(2, queue.operations(42, 120).size)
        assertTrue(image.exists())
        assertNull(store.offlinePhotoDraft(43, 120, PhotoKind.PHOTO_REQUIREMENT, 801))
        assertTrue(queue.operations(43).isEmpty())
    }

    @Test fun typedPhotoAndSignatureKeepSeparateFilesAndProjectedVersions() = runBlocking {
        val image = photo(PhotoKind.EVIDENCE_REQUIREMENT, 901)
        capture(image)
        instrumentation.runOnMainSync { image.upload() }; idle(image)
        val signature = photo(PhotoKind.EVIDENCE_REQUIREMENT, 904, EvidenceType.SIGNATURE)
        idle(signature)
        instrumentation.runOnMainSync { signature.saveSignature(png()) }; idle(signature)
        assertNull(signature.state.value.evidenceId)
        instrumentation.runOnMainSync { signature.upload() }; idle(signature)
        val rows = queue.operations(42, 120)
        assertEquals(listOf(EvidenceType.PHOTO, EvidenceType.SIGNATURE), rows.drop(1).map { it.file!!.type })
        assertEquals(listOf(0L, 1L), rows.drop(1).map { it.operation.expectedVersion })
        assertNotEquals(rows[1].file!!.relativePath, rows[2].file!!.relativePath)
        assertNull(store.cachedDetail(42, 120)!!.flow)
        close(); reopen()
        assertNotNull(idle(photo(PhotoKind.EVIDENCE_REQUIREMENT, 904, EvidenceType.SIGNATURE)).preview)
    }

    @Test fun qrImageAndLocationPersistRealValuesAndStaySeparateFromConfirmedEvidence() = runBlocking {
        val qr = structured(902); idle(qr)
        instrumentation.runOnMainSync { qr.captureQr("OTHER-") }; idle(qr)
        assertNull(qr.state.value.draft)
        instrumentation.runOnMainSync { qr.captureQrImage("content://test/code") }; idle(qr)
        val captured = qr.state.value.draft!!.capturedAt
        close(); reopen()
        val restored = structured(902)
        assertEquals("OPER-IMAGEN", idle(restored).draft!!.textValue)
        instrumentation.runOnMainSync { restored.upload() }; idle(restored)
        assertTrue(restored.state.value.requirement!!.evidence.isEmpty())
        assertEquals(1, restored.state.value.localEvidence.size)
        assertFalse(restored.state.value.canCapture)
        val gps = structured(903); idle(gps)
        instrumentation.runOnMainSync { gps.captureLocation() }; idle(gps)
        instrumentation.runOnMainSync { gps.upload() }; idle(gps)
        val rows = queue.operations(42, 120).drop(1)
        assertEquals(captured, rows[0].operation.capturedAt)
        assertEquals("OPER-IMAGEN", rows[0].operation.textValue)
        assertEquals(-12.1, rows[1].operation.latitude!!, 0.0)
        assertEquals(8.0, rows[1].operation.accuracyMeters!!, 0.0)
        assertTrue(rows.all { it.file == null })
    }

    @Test fun interruptedDraftCleanupRecoversTheSameOperationAndRetainsItsFile() = runBlocking {
        val model = photo()
        val image = capture(model)
        cleanupFailure = true
        instrumentation.runOnMainSync { model.upload() }; idle(model)
        assertEquals(2, queue.operations(42, 120).size)
        assertNotNull(store.offlinePhotoDraft(42, 120, PhotoKind.PHOTO_REQUIREMENT, 801))
        close(); reopen()
        val recovered = photo()
        assertNotNull(idle(recovered).localQueuedOperationId)
        assertNull(store.offlinePhotoDraft(42, 120, PhotoKind.PHOTO_REQUIREMENT, 801))
        assertTrue(image.exists())
        assertEquals(2, queue.operations(42, 120).size)
    }

    @Test fun changedQueuedFileIsNeverAcceptedAsTheOriginalCaptureOrRemoved() = runBlocking {
        val model = photo()
        val image = capture(model)
        instrumentation.runOnMainSync { model.upload() }; idle(model)
        val original = queue.operations(42, 120)
        image.appendBytes(byteArrayOf(1))
        close(); reopen()
        val restored = photo()
        assertNotNull(idle(restored).error)
        assertNull(restored.state.value.preview)
        assertFalse(restored.state.value.canCapture)
        assertEquals(original, queue.operations(42, 120))
        assertTrue(image.exists())
    }

    @Test fun offlineReportLinksTheSavedPhotoAndPreservesStepsAcrossRestartWithoutHttp() = runBlocking {
        val camera = photo()
        val image = capture(camera)
        instrumentation.runOnMainSync { camera.upload() }; idle(camera)
        val photoOperation = queue.operations(42, 120).last().operation.clientOperationId
        fun field(): FieldViewModel {
            lateinit var model: FieldViewModel
            instrumentation.runOnMainSync { model = FieldViewModel(noHttp, 120, null, store, 42,
                offlineMode = true, offlineStore = queue) }
            return model
        }
        suspend fun ready(model: FieldViewModel) = withTimeout(15000) { model.state.first { !it.busy } }
        val model = field(); ready(model)
        instrumentation.runOnMainSync { model.updateStep(701, true) }; ready(model)
        instrumentation.runOnMainSync { model.reportException(ExceptionReason.MISSING_SUPPLIES, "  Faltan paños  ", 701,
            emptyList(), listOf(photoOperation)) }
        val result = ready(model)
        assertNull(result.error)
        assertNull(result.pendingException)
        assertNull(result.reportedException)
        val report = requireNotNull(result.localReportedException)
        assertEquals("Faltan paños", report.operation.description)
        assertEquals(listOf(photoOperation), report.operation.evidenceRefs)
        assertEquals(2L, report.operation.expectedVersion)
        assertTrue(result.canEditSteps)
        assertNull(result.execution)
        instrumentation.runOnMainSync { model.reportException(ExceptionReason.OTHER, "Duplicado", null, emptyList()) }
        ready(model)
        assertEquals(4, queue.operations(42, 120).size)
        instrumentation.runOnMainSync { model.updateStep(701, false) }; ready(model)
        close(); reopen()
        val restored = ready(field())
        assertEquals(listOf(report), restored.localProgress!!.exceptions)
        assertFalse(restored.localProgress!!.steps.single().completed)
        assertTrue(restored.canEditSteps)
        assertTrue(image.exists())
        assertNull(store.cachedDetail(42, 120)!!.flow)
    }

    private fun field(): FieldViewModel {
        lateinit var result: FieldViewModel
        instrumentation.runOnMainSync { result = FieldViewModel(noHttp, 120, null, store, 42,
            offlineMode = true, offlineStore = queue, photoFiles = files) }
        return result
    }
    private suspend fun idle(model: FieldViewModel) = withTimeout(15000) { model.state.first { !it.busy } }

    @Test fun finalSubmissionUsesAllEvidenceTypesAndStaysPendingAfterRestartWithoutHttp() = runBlocking {
        val traditional = photo(); val photoFile = capture(traditional)
        instrumentation.runOnMainSync { traditional.upload() }; idle(traditional)
        val typed = photo(PhotoKind.EVIDENCE_REQUIREMENT, 901); val typedFile = capture(typed)
        instrumentation.runOnMainSync { typed.upload() }; idle(typed)
        val signature = photo(PhotoKind.EVIDENCE_REQUIREMENT, 904, EvidenceType.SIGNATURE); idle(signature)
        instrumentation.runOnMainSync { signature.saveSignature(png()) }; idle(signature)
        instrumentation.runOnMainSync { signature.upload() }; idle(signature)
        val qr = structured(902); idle(qr)
        instrumentation.runOnMainSync { qr.captureQr("OPER-1") }; idle(qr)
        instrumentation.runOnMainSync { qr.upload() }; idle(qr)
        val gps = structured(903); idle(gps)
        instrumentation.runOnMainSync { gps.captureLocation() }; idle(gps)
        instrumentation.runOnMainSync { gps.upload() }; idle(gps)
        val model = field(); idle(model)
        assertFalse(model.state.value.canSubmitOffline)
        instrumentation.runOnMainSync { model.updateStep(701, true) }; idle(model)
        assertTrue(model.state.value.canSubmitOffline)
        val before = queue.operations(42, 120)
        instrumentation.runOnMainSync { model.submitFlow("  Revisado offline  ") }
        val result = idle(model)
        assertNull(result.error)
        val saved = requireNotNull(result.localProgress!!.submission)
        assertEquals("Revisado offline", saved.operation.notes)
        assertEquals(before.map { it.operation.clientOperationId }, saved.operation.dependsOn)
        assertEquals(6L, saved.operation.expectedVersion)
        assertNull(saved.operation.executionId)
        assertNull(result.execution)
        assertFalse(result.canEditSteps)
        assertFalse(result.canSubmitOffline)
        instrumentation.runOnMainSync { model.updateStep(701, false); model.submitFlow("No reemplazar") }; idle(model)
        close(); reopen()
        val restored = idle(field())
        assertEquals(saved, restored.localProgress!!.submission)
        assertTrue(restored.localProgress!!.steps.single().completed)
        assertFalse(restored.canEditSteps)
        assertFalse(idle(structured(902)).canCapture)
        assertTrue(photoFile.exists())
        assertTrue(typedFile.exists())
        assertNull(store.cachedDetail(42, 120)!!.flow)
        assertEquals(before.size + 1, queue.operations(42, 120).size)
    }

    @Test fun changedOrMissingPhotoPreventsFinalSubmissionWithoutDeletingPendingWork() = runBlocking {
        snapshot = snapshot.copy(detail = snapshot.detail.copy(evidenceRequirements = emptyList()))
        store.saveDetail(42, snapshot)
        val camera = photo(); val image = capture(camera)
        instrumentation.runOnMainSync { camera.upload() }; idle(camera)
        val model = field(); idle(model)
        instrumentation.runOnMainSync { model.updateStep(701, true) }; idle(model)
        val before = queue.operations(42, 120)
        assertTrue(model.state.value.canSubmitOffline)
        image.appendBytes(byteArrayOf(1))
        instrumentation.runOnMainSync { model.submitFlow(null) }; idle(model)
        assertNotNull(model.state.value.error)
        assertEquals(before, queue.operations(42, 120))
        assertNull(model.state.value.localProgress!!.submission)
        check(image.canonicalPath.startsWith(temporary.root.canonicalPath + File.separator))
        assertTrue(image.delete())
        instrumentation.runOnMainSync { model.submitFlow(null) }; idle(model)
        assertNotNull(model.state.value.error)
        assertEquals(before, queue.operations(42, 120))
        assertTrue(model.state.value.canEditSteps)
    }
}
