package com.opervia.example.serviceCompliance.features.operations.data

import android.graphics.Bitmap
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opervia.example.serviceCompliance.features.operations.data.offline.*
import com.opervia.example.serviceCompliance.features.operations.domain.model.*
import com.opervia.example.serviceCompliance.features.operations.domain.repository.*
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.lang.reflect.Proxy
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel.FieldViewModel
import com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel.PhotoViewModel
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfflineSyncEngineInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    @get:Rule val temporary = TemporaryFolder(context.cacheDir)
    private val databaseName = "offline-sync-test-${UUID.randomUUID()}.db"
    private lateinit var db: OfflineQueueDatabase
    private lateinit var queue: RoomOfflineOperationStore
    private lateinit var cache: LocalFieldOperationsStore
    private lateinit var files: LocalPhotoFiles
    private lateinit var job: Job
    private lateinit var snapshot: CachedObligationDetail
    private lateinit var server: Server
    private var account = 42L
    private lateinit var image: java.io.File

    private fun open() {
        db = Room.databaseBuilder(context, OfflineQueueDatabase::class.java, databaseName).addMigrations(OfflineQueueDatabase.MIGRATION_1_2).build()
        queue = RoomOfflineOperationStore(db)
        job = SupervisorJob()
        cache = LocalFieldOperationsStore(PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job),
            produceFile = { temporary.root.resolve("cache.preferences_pb") }))
        files = LocalPhotoFiles(temporary.root.resolve("field-photos"))
    }
    private suspend fun close() { job.cancelAndJoin(); db.close() }
    @Before fun setup(): Unit = runBlocking {
        open()
        val now = Instant.now()
        val detail = ObligationDetail(AssignedObligation(120, "Recepción", "Limpiar", "Centro", "ASSIGNED", now.plusSeconds(3600).toString()),
            now.minusSeconds(60).toString(), "America/Lima", listOf(ObligationStep(701, "Limpiar", null, 1)),
            listOf(ObligationPhotoRequirement(801, "Piso limpio", null, 1)), emptyList())
        snapshot = CachedObligationDetail(42, detail, null, now.toString())
        cache.saveDetail(42, snapshot)
        server = Server()
    }
    @After fun cleanup(): Unit = runBlocking {
        close()
        check(databaseName.startsWith("offline-sync-test-")); context.deleteDatabase(databaseName)
    }

    private suspend fun scenario(toggles: Int = 1): List<QueuedOfflineOperation> {
        queue.recordStart(42, snapshot, UUID.randomUUID())
        repeat(toggles) { queue.recordStep(42, snapshot, 701, it % 2 == 0) }
        val name = files.createOffline(42, 120)
        val draft = PhotoDraft(null, 801, PhotoKind.PHOTO_REQUIREMENT, name, "offline-${UUID.randomUUID()}", obligationId = 120)
        image = files.file(42, draft)
        val bitmap = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888)
        image.writeBytes(ByteArrayOutputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it); it.toByteArray() }); bitmap.recycle()
        val captured = files.inspect(42, draft)
        val photo = queue.recordEvidence(42, snapshot, OfflineEvidenceCapture(UUID.randomUUID(), PhotoKind.PHOTO_REQUIREMENT, 801,
            EvidenceType.PHOTO, captured.capturedAt, file = OfflineFileReference("user-42/obligation-120/$name", EvidenceType.PHOTO,
                captured.contentType, captured.checksum, captured.bytes.size.toLong())))
        queue.recordException(42, snapshot, OfflineExceptionReport(UUID.randomUUID(), ExceptionReason.MISSING_SUPPLIES,
            "Se repusieron los insumos", 701, emptyList(), listOf(photo.operation.clientOperationId)))
        queue.recordSubmission(42, snapshot, OfflineExecutionSubmission(UUID.randomUUID(), "Revisado"))
        return queue.operations(42, 120)
    }

    private fun engine(store: FieldOperationsStore = cache) = OfflineSyncEngine(queue, queue, store, files,
        { OfflineSyncConnection(server, server.repository) }, { it == account })

    @Test fun allEffectsAreConfirmedBeforeCacheAndQueueAreReconciledAndFilesAreRetained() = runBlocking {
        val original = scenario()
        val result = engine().synchronize(42)
        assertFalse(result.retry)
        assertTrue(queue.operations(42).isEmpty())
        assertEquals(original.size, queue.receipts(42).size)
        assertTrue(queue.receipts(42).all { it.outcome == OfflineSyncOutcome.SYNCED && it.reconciled })
        assertEquals(ExecutionState.SUBMITTED, cache.cachedDetail(42, 120)!!.flow!!.state)
        assertEquals(ExecutionResult.COMPLETED, cache.loadExecutions(42).single().result)
        assertEquals("SUBMITTED", cache.loadObligations(42).single().status)
        assertEquals(1, server.requests.size)
        assertTrue(image.exists())
        val captured = original.single { it.operation.type == OfflineOperationType.ATTACH_EVIDENCE }
        assertEquals(mapOf(captured.operation.clientOperationId to 901L), queue.confirmedEvidence(42,120))
        assertTrue(queue.confirmedEvidence(43,120).isEmpty())
        assertTrue(queue.confirmedEvidence(42,121).isEmpty())
        assertEquals(901L, queue.resolvedOperation(42,120,captured.operation.clientOperationId)!!.sync!!.resourceId)
        assertNull(queue.resolvedOperation(43,120,captured.operation.clientOperationId))
        close(); open()
        assertTrue(queue.operations(42).isEmpty())
        assertEquals(original.size, queue.receipts(42).size)
    }

    @Test fun lostResponseReplaysTheSameManifestWithoutDuplicatingAnyServerEffect() = runBlocking {
        val original = scenario(); server.loseResponse = true
        assertTrue(engine().synchronize(42).retry)
        assertTrue(cache.loadExecutions(42).isEmpty())
        assertEquals(original.map { it.operation }, queue.operations(42).map { it.operation })
        close(); open()
        assertFalse(engine().synchronize(42).retry)
        assertEquals(server.requests[0], server.requests[1])
        assertEquals(original.size, server.applied.size)
        assertEquals(1, cache.loadExecutions(42).size)
    }

    @Test fun partialRetryDoesNotResendConfirmedFilesAndPreservesReferencesToThePriorBatch() = runBlocking {
        val original = scenario(); server.retryReport = true
        assertTrue(engine().synchronize(42).retry)
        assertEquals(3, queue.receipts(42).count { it.outcome == OfflineSyncOutcome.SYNCED })
        assertFalse(engine().synchronize(42).retry)
        assertEquals(original.takeLast(2).map { it.operation }, server.requests[1].items)
        assertEquals(listOf(1, 0), server.uploadCounts)
        assertEquals(original.size, server.applied.size)
    }

    @Test fun moreThanFiftyOperationsAreSplitWithOriginalUuidsDependenciesAndVersions() = runBlocking {
        val original = scenario(toggles = 55)
        assertFalse(engine().synchronize(42).retry)
        assertEquals(listOf(50, 9), server.requests.map { it.items.size })
        assertEquals(original.map { it.operation }, server.requests.flatMap { it.items })
        assertEquals(original.size, server.applied.size)
        assertEquals(58L, cache.cachedDetail(42, 120)!!.flow!!.version)
    }

    @Test fun terminalConflictPreservesAllLocalWorkAndPreventsNewMutations() = runBlocking {
        val original = scenario(); server.conflict = true
        assertFalse(engine().synchronize(42).retry)
        assertEquals(original.map { it.operation }, queue.operations(42).map { it.operation })
        assertTrue(queue.receipts(42).any { it.code == "VERSION_CONFLICT" })
        assertTrue(cache.loadExecutions(42).isEmpty())
        assertTrue(image.exists())
        try { queue.recordStep(42, snapshot, 701, false); fail("No rebasa un conflicto") }
        catch (_: IllegalArgumentException) { }
    }

    @Test fun changedFileIsNotTransmittedAndItsOperationRemainsAvailableForReview() = runBlocking {
        val original = scenario(); image.appendBytes(byteArrayOf(1))
        assertFalse(engine().synchronize(42).retry)
        assertTrue(server.requests.isEmpty())
        assertEquals("LOCAL_FILE_INVALID", queue.receipts(42).single().code)
        assertEquals(original.map { it.operation }, queue.operations(42).map { it.operation })
        assertTrue(image.exists())
    }

    @Test fun switchingAccountsAfterTheRequestNeverConfirmsAnotherAccountsLocalQueue() = runBlocking {
        val original = scenario(); server.afterRequest = { account = 43 }
        assertTrue(engine().synchronize(42).authenticationRequired)
        assertTrue(queue.receipts(42).none { it.outcome == OfflineSyncOutcome.SYNCED })
        assertEquals(original.map { it.operation }, queue.operations(42).map { it.operation })
        assertTrue(engine().synchronize(42).authenticationRequired)
        assertEquals(1, server.requests.size)
        server.afterRequest = {}; account = 42
        assertFalse(engine().synchronize(42).retry)
        assertEquals(original.size, server.applied.size)
    }

    @Test fun cacheFailureKeepsConfirmedReceiptsAndRecoveryNeverRepeatsTheAcceptedPost() = runBlocking {
        scenario()
        val failing = object : FieldOperationsStore by cache {
            override suspend fun saveSynchronizedDetail(userId: Long, snapshot: CachedObligationDetail) { throw IOException("Disco temporalmente ocupado") }
        }
        assertTrue(engine(failing).synchronize(42).retry)
        assertTrue(queue.operations(42).all { it.sync?.outcome == OfflineSyncOutcome.SYNCED })
        assertNull(cache.cachedDetail(42, 120)!!.flow)
        close(); open()
        assertFalse(engine().synchronize(42).retry)
        assertEquals(1, server.requests.size)
        assertTrue(queue.operations(42).isEmpty())
    }

    @Test fun manualAndAutomaticConsumersShareTheSameExclusion() = runBlocking {
        scenario(); val engine = engine()
        coroutineScope { listOf(async { engine.synchronize(42) }, async { engine.synchronize(42) }).awaitAll() }
        assertEquals(1, server.requests.size)
        assertEquals(1, cache.loadExecutions(42).size)
    }

    @Test fun anOpenActivityReceivesTheConfirmedResultAndOldPhotoLinksStillOpenItsPrivateCopy() = runBlocking {
        val original = scenario()
        val captured = original.single { it.operation.type == OfflineOperationType.ATTACH_EVIDENCE }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val models = ViewModelStore()
        lateinit var model: FieldViewModel
        instrumentation.runOnMainSync {
            val factory = object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T: ViewModel> create(modelClass: Class<T>): T = FieldViewModel(server.repository,120,null,cache,42,
                    offlineMode=true,offlineStore=queue,photoFiles=files) as T
            }
            model=ViewModelProvider(models,factory)[FieldViewModel::class.java]
        }
        try {
            withTimeout(10000) { model.state.first { !it.busy } }
            assertNotNull(model.state.value.localProgress!!.submission)
            assertFalse(engine().synchronize(42).retry)
            withTimeout(10000) { model.state.first { it.flow?.state == ExecutionState.SUBMITTED && it.localProgress == null } }
            assertEquals(ExecutionResult.COMPLETED,model.state.value.execution!!.result)
            val access=OfflineEvidenceAccess(cache,queue,cache,42,120,forceOffline=true)
            lateinit var photo: PhotoViewModel
            instrumentation.runOnMainSync {
                val location=object:PhotoLocationProvider { override suspend fun current()=PhotoLocation(-12.1,-77.03,8.0) }
                photo=PhotoViewModel(server.repository,cache,files,location,42,120,PhotoKind.PHOTO_REQUIREMENT,801,
                    offline=access,requestedLocalOperationId=captured.operation.clientOperationId)
            }
            val view=withTimeout(10000) { photo.state.first { !it.busy } }
            assertEquals(901L,view.evidenceId)
            assertNull(view.localQueuedOperationId)
            assertArrayEquals(image.readBytes(),view.preview)
            assertFalse(view.canCapture)
        } finally { instrumentation.runOnMainSync { models.clear() } }
    }

    @Test fun validationCanRenewTheOwnedSessionBeforeSendingAndNeverRunsForAnotherAccount() = runBlocking {
        scenario();var validations=0
        val engine=OfflineSyncEngine(queue,queue,cache,files,{ OfflineSyncConnection(server,server.repository) },{ it==account },
            validateSession={ validations++;it==account })
        assertTrue(engine.synchronize(43).authenticationRequired)
        assertEquals(0,validations)
        assertTrue(server.requests.isEmpty())
        assertFalse(engine.synchronize(42).retry)
        assertEquals(1,validations)
        assertEquals(1,server.requests.size)
    }

    @Test fun aTokenExpiringBeforeThePostIsRenewedOnceAndReusesTheExactBatch() = runBlocking {
        val original=scenario();server.unauthorizedOnce=true;var validations=0
        val engine=OfflineSyncEngine(queue,queue,cache,files,{ OfflineSyncConnection(server,server.repository) },{ it==account },
            validateSession={ validations++;true })
        assertFalse(engine.synchronize(42).retry)
        assertEquals(2,validations)
        assertEquals(server.requests[0],server.requests[1])
        assertEquals(original.size,server.applied.size)
        assertTrue(queue.operations(42).isEmpty())
    }

    @Test fun receiptAloneDoesNotArchiveEvidenceMissingFromTheAuthoritativeExecutionView() = runBlocking {
        scenario();server.incompleteView=true
        assertTrue(engine().synchronize(42).retry)
        assertTrue(queue.operations(42).isNotEmpty())
        assertNull(cache.cachedDetail(42,120)!!.flow)
        server.incompleteView=false
        assertFalse(engine().synchronize(42).retry)
        assertEquals(1,server.requests.size)
        assertTrue(queue.operations(42).isEmpty())
    }

    private inner class Server : OfflineSyncTransport {
        val requests = mutableListOf<OfflineSyncBatch>()
        val applied = mutableMapOf<UUID, OfflineSyncItemResult>()
        val uploadCounts = mutableListOf<Int>()
        var flow: ExecutionFlow? = null
        var loseResponse = false
        var retryReport = false
        var conflict = false
        var afterRequest: () -> Unit = {}
        var unauthorizedOnce=false
        var incompleteView=false
        val repository = Proxy.newProxyInstance(OperationsRepository::class.java.classLoader, arrayOf(OperationsRepository::class.java)) { _, method, _ ->
            when (method.name) {
                "obligationDetail" -> snapshot.detail.copy(obligation = snapshot.detail.obligation.copy(status = flow?.obligationStatus ?: "ASSIGNED"))
                "currentExecution" -> if (incompleteView) flow?.copy(photoRequirements=flow!!.photoRequirements.map { it.copy(evidenceId=null) }) else flow
                else -> throw AssertionError("Lectura inesperada: ${method.name}")
            }
        } as OperationsRepository

        override suspend fun send(batch: OfflineSyncBatch, files: List<OfflineSyncFile>): OfflineSyncResponse {
            requests.add(batch); uploadCounts.add(files.size)
            if (unauthorizedOnce) { unauthorizedOnce=false;throw OfflineAuthenticationRequired() }
            val results = mutableMapOf<UUID, OfflineSyncItemResult>()
            for (item in batch.items) {
                val previous = applied[item.clientOperationId]
                val dependency = item.dependencies().mapNotNull { results[it] ?: applied[it] }.firstOrNull { it.outcome != OfflineSyncOutcome.SYNCED }
                val result = when {
                    previous != null -> previous
                    dependency != null -> OfflineSyncItemResult(item.clientOperationId, dependency.outcome, "DEPENDENCY_${dependency.outcome}")
                    conflict && item.type == OfflineOperationType.UPDATE_STEP -> OfflineSyncItemResult(item.clientOperationId, OfflineSyncOutcome.REQUIRES_ATTENTION, "VERSION_CONFLICT")
                    retryReport && item.type == OfflineOperationType.REPORT_EXCEPTION -> OfflineSyncItemResult(item.clientOperationId, OfflineSyncOutcome.RETRYABLE, "TEMPORARY_UNAVAILABLE")
                    else -> apply(item, files)
                }
                results[item.clientOperationId] = result
                if (result.outcome != OfflineSyncOutcome.RETRYABLE) applied[item.clientOperationId] = result
            }
            retryReport = false
            afterRequest()
            if (loseResponse) { loseResponse = false; throw IOException("Respuesta perdida") }
            return OfflineSyncResponse(batch.batchId, batch.items.map { results.getValue(it.clientOperationId) })
        }

        private fun apply(item: OfflineOperation, files: List<OfflineSyncFile>): OfflineSyncItemResult {
            if (item.type == OfflineOperationType.START_EXECUTION) {
                flow = ExecutionFlow(310, 120, 42, ExecutionState.IN_PROGRESS, "IN_PROGRESS", null, Instant.now().toString(), null,
                    snapshot.detail.startsAt, snapshot.detail.obligation.dueAt, "America/Lima", 0, true, null,
                    listOf(ExecutionStep(701, "Limpiar", null, 1, false)), listOf(ExecutionPhotoRequirement(801, "Piso limpio", null, 1, null, null)), emptyList())
                return OfflineSyncItemResult(item.clientOperationId, OfflineSyncOutcome.SYNCED, "SYNCED", "EXECUTION", 310, 0)
            }
            var current = requireNotNull(flow)
            assertEquals(current.version, item.expectedVersion)
            var type = "EXECUTION"; var id = 310L
            when (item.type) {
                OfflineOperationType.UPDATE_STEP -> current = current.copy(steps = current.steps.map { it.copy(completed = item.completed == true) })
                OfflineOperationType.ATTACH_EVIDENCE -> {
                    assertEquals(photoChecksum(image.readBytes()), photoChecksum(files.single { it.fileKey == item.fileKey }.bytes))
                    current = current.copy(photoRequirements = current.photoRequirements.map { it.copy(evidenceId = 901, contentPath = "/api/v1/evidence/901/content") })
                    type = "EVIDENCE"; id = 901
                }
                OfflineOperationType.REPORT_EXCEPTION -> {
                    assertTrue(item.evidenceRefs.all { applied[it]?.resourceType == "EVIDENCE" || requests.last().items.any { parent -> parent.clientOperationId == it } })
                    type = "EXCEPTION"; id = 501
                    current=current.copy(exceptions=current.exceptions + ExecutionException(501,item.stepId,requireNotNull(item.reason),
                        requireNotNull(item.description),42,Instant.now().toString(),item.clientOperationId.toString(),
                        item.evidenceIds + item.evidenceRefs.map { requireNotNull(applied[it]?.resourceId) }))
                }
                OfflineOperationType.SUBMIT_EXECUTION -> {
                    assertTrue(current.requirementsComplete)
                    current = current.copy(state = ExecutionState.SUBMITTED, obligationStatus = "SUBMITTED", canEdit = false,
                        result = ExecutionResult.COMPLETED, submittedAt = Instant.now().toString(), notes = item.notes)
                }
                else -> error("Operación inesperada")
            }
            flow = current.copy(version = current.version + 1)
            return OfflineSyncItemResult(item.clientOperationId, OfflineSyncOutcome.SYNCED, "SYNCED", type, id, flow!!.version)
        }
    }
}
