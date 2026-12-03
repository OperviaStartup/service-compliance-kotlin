package com.opervia.example.serviceCompliance.features.operations.data

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opervia.example.serviceCompliance.features.operations.data.offline.OfflineQueueDatabase
import com.opervia.example.serviceCompliance.features.operations.data.offline.RoomOfflineOperationStore
import com.opervia.example.serviceCompliance.features.operations.data.offline.OfflineDependencyEntity
import com.opervia.example.serviceCompliance.features.operations.domain.model.*
import java.util.UUID
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomOfflineOperationStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val databaseName = "offline-queue-test-${UUID.randomUUID()}.db"
    private val databases = mutableListOf<OfflineQueueDatabase>()

    private fun database() = Room.databaseBuilder(context, OfflineQueueDatabase::class.java, databaseName)
        .build().also(databases::add)

    @After
    fun cleanup() {
        databases.forEach { it.close() }
        // Únicamente la base con nombre aleatorio de este test; nunca la cola o caché del usuario.
        check(databaseName.startsWith("offline-queue-test-"))
        context.deleteDatabase(databaseName)
    }

    @Test
    fun everyOperationTypeAndItsDependenciesSurviveClosingAndReopeningSQLite() = runBlocking {
        val db = database()
        val store = RoomOfflineOperationStore(db)
        val start = OfflineOperation(OfflineOperationType.START_EXECUTION, obligationId = 120)
        val step = OfflineOperation(OfflineOperationType.UPDATE_STEP, executionRef = start.clientOperationId,
            stepId = 701, completed = true, expectedVersion = 0)
        val photo = OfflineOperation(OfflineOperationType.ATTACH_EVIDENCE, executionRef = start.clientOperationId,
            dependsOn = listOf(step.clientOperationId), photoRequirementId = 801, fileKey = "photo.jpg",
            capturedAt = "2026-12-01T15:10:00Z", expectedVersion = 1)
        val qr = OfflineOperation(OfflineOperationType.ATTACH_EVIDENCE, executionRef = start.clientOperationId,
            dependsOn = listOf(photo.clientOperationId), evidenceRequirementId = 901, textValue = "OP-RECEPCION",
            capturedAt = "2026-12-01T15:11:00Z", expectedVersion = 2)
        val report = OfflineOperation(OfflineOperationType.REPORT_EXCEPTION, executionRef = start.clientOperationId,
            evidenceRefs = listOf(photo.clientOperationId, qr.clientOperationId), reason = ExceptionReason.MISSING_SUPPLIES,
            description = "Faltan insumos", stepId = 701, expectedVersion = 3)
        val submit = OfflineOperation(OfflineOperationType.SUBMIT_EXECUTION, executionRef = start.clientOperationId,
            dependsOn = listOf(report.clientOperationId), expectedVersion = 4, notes = "Revisar la recepción")
        // Aquí se persiste la referencia; la captura y comprobación de los bytes se integra en su bloque.
        val file = OfflineFileReference("user-42/execution-local/photo.jpg", EvidenceType.PHOTO, "image/jpeg",
            "a".repeat(64), 120)
        val expected = listOf(store.enqueue(42, 120, start), store.enqueue(42, 120, step),
            store.enqueue(42, 120, photo, file), store.enqueue(42, 120, qr), store.enqueue(42, 120, report),
            store.enqueue(42, 120, submit))
        db.close()
        val restored = RoomOfflineOperationStore(database()).operations(42, 120)
        assertEquals(expected, restored)
        assertEquals(OfflineOperationType.entries.toSet(), restored.map { it.operation.type }.toSet())
        assertEquals(file, restored[2].file)
        assertEquals(listOf(photo.clientOperationId, qr.clientOperationId), restored[4].operation.evidenceRefs)
        assertEquals(listOf(0L, 1L, 2L, 3L, 4L), restored.drop(1).map { it.operation.expectedVersion })
    }

    @Test
    fun retryKeepsItsIdentifierOriginalTimestampAndContentWithoutAddingAnotherRow() = runBlocking {
        val db = database()
        val store = RoomOfflineOperationStore(db)
        val operation = OfflineOperation(OfflineOperationType.UPDATE_STEP, executionId = 310,
            stepId = 701, completed = true, expectedVersion = 7)
        val original = store.enqueue(42, 120, operation)
        assertEquals(original, store.enqueue(42, 120, operation))
        db.close()
        val reopened = RoomOfflineOperationStore(database())
        assertEquals(original, reopened.enqueue(42, 120, operation))
        assertEquals(listOf(original), reopened.operations(42))
    }

    @Test
    fun reusingAnIdentifierWithOtherContentOrAnotherObligationNeverReplacesTheOriginal() = runBlocking {
        val store = RoomOfflineOperationStore(database())
        val operation = OfflineOperation(OfflineOperationType.UPDATE_STEP, executionId = 310,
            stepId = 701, completed = true, expectedVersion = 2)
        val original = store.enqueue(42, 120, operation)
        for ((obligationId, invalid) in listOf(120L to operation.copy(completed = false),
                120L to operation.copy(expectedVersion = 3), 121L to operation)) {
            try {
                store.enqueue(42, obligationId, invalid)
                fail("No debe sobrescribir una operación pendiente")
            } catch (_: IllegalArgumentException) {
                assertEquals(listOf(original), store.operations(42))
            }
        }
    }

    @Test
    fun accountsAndObligationsAreIsolatedEvenWhenTwoAccountsUseTheSameOperationId() = runBlocking {
        val store = RoomOfflineOperationStore(database())
        val first = OfflineOperation(OfflineOperationType.START_EXECUTION, obligationId = 120)
        val own = store.enqueue(42, 120, first)
        val other = store.enqueue(43, 120, first)
        val anotherObligation = store.enqueue(42, 121,
            OfflineOperation(OfflineOperationType.START_EXECUTION, obligationId = 121))
        assertEquals(listOf(own), store.operations(42, 120))
        assertEquals(listOf(other), store.operations(43))
        assertEquals(listOf(anotherObligation), store.operations(42, 121))
        assertTrue(store.operations(44).isEmpty())
    }

    @Test
    fun missingForeignOrWronglyTypedDependenciesAreRejectedWithoutPartialWrites() = runBlocking {
        val store = RoomOfflineOperationStore(database())
        val start = OfflineOperation(OfflineOperationType.START_EXECUTION, obligationId = 120)
        store.enqueue(42, 120, start)
        val step = OfflineOperation(OfflineOperationType.UPDATE_STEP, executionRef = start.clientOperationId,
            stepId = 701, completed = true, expectedVersion = 0)
        store.enqueue(42, 120, step)
        val wrongObligation = store.enqueue(42, 121,
            OfflineOperation(OfflineOperationType.START_EXECUTION, obligationId = 121))
        val baseline = store.operations(42)
        val candidates = listOf(
            Triple(42L, 120L, step.copy(clientOperationId = UUID.randomUUID(), dependsOn = listOf(UUID.randomUUID()))),
            Triple(43L, 120L, step.copy(clientOperationId = UUID.randomUUID())),
            Triple(42L, 120L, step.copy(clientOperationId = UUID.randomUUID(), executionRef = wrongObligation.operation.clientOperationId)),
            Triple(42L, 120L, step.copy(clientOperationId = UUID.randomUUID(), executionRef = step.clientOperationId)),
            Triple(42L, 120L, OfflineOperation(OfflineOperationType.REPORT_EXCEPTION, executionRef = start.clientOperationId,
                evidenceRefs = listOf(step.clientOperationId), reason = ExceptionReason.OTHER,
                description = "Reporte", expectedVersion = 1)))
        for ((userId, obligationId, operation) in candidates) {
            try {
                store.enqueue(userId, obligationId, operation)
                fail("La dependencia no es válida")
            } catch (_: IllegalArgumentException) {
                assertEquals(baseline, store.operations(42))
                assertTrue(store.operations(43).isEmpty())
            }
        }
    }

    @Test
    fun simultaneousInsertsAndRetriesDoNotLoseOrDuplicateOperations() = runBlocking {
        val store = RoomOfflineOperationStore(database())
        val operations = (1..24).map { OfflineOperation(OfflineOperationType.START_EXECUTION, obligationId = 120L + it) }
        coroutineScope {
            (operations + operations).map { operation ->
                async(Dispatchers.IO) { store.enqueue(42, requireNotNull(operation.obligationId), operation) }
            }.awaitAll()
        }
        val restored = store.operations(42)
        assertEquals(24, restored.size)
        assertEquals(operations.map { it.clientOperationId }.toSet(), restored.map { it.operation.clientOperationId }.toSet())
        assertTrue(restored.zipWithNext().all { (a, b) -> a.sequence < b.sequence })
    }

    @Test
    fun oldCapturesAndCallerOwnedListsArePreservedInsteadOfBeingDiscardedOrMutated() = runBlocking {
        val store = RoomOfflineOperationStore(database())
        val start = OfflineOperation(OfflineOperationType.START_EXECUTION, obligationId = 120)
        store.enqueue(42, 120, start)
        val dependencies = mutableListOf(start.clientOperationId)
        val operation = OfflineOperation(OfflineOperationType.ATTACH_EVIDENCE, executionRef = start.clientOperationId,
            dependsOn = dependencies, evidenceRequirementId = 901, textValue = "OP-RECEPCION",
            capturedAt = "2026-11-01T12:00:00Z", expectedVersion = 0)
        val original = store.enqueue(42, 120, operation)
        dependencies.clear()
        assertEquals(original, store.operations(42).last())
        assertEquals(listOf(start.clientOperationId), store.operations(42).last().operation.dependsOn)
        assertEquals("2026-11-01T12:00:00Z", store.operations(42).last().operation.capturedAt)
    }

    @Test
    fun unreferencedOrForeignFilesCannotEnterTheQueue() = runBlocking {
        val store = RoomOfflineOperationStore(database())
        val operation = OfflineOperation(OfflineOperationType.ATTACH_EVIDENCE, executionId = 310,
            photoRequirementId = 801, fileKey = "photo.jpg", capturedAt = "2026-12-01T15:10:00Z", expectedVersion = 0)
        val foreign = OfflineFileReference("user-43/execution-310/photo.jpg", EvidenceType.PHOTO,
            "image/jpeg", "a".repeat(64), 100)
        for (file in listOf(null, foreign)) {
            try {
                store.enqueue(42, 120, operation, file)
                fail("Debe conservar una referencia de archivo de la misma cuenta")
            } catch (_: IllegalArgumentException) {
                assertTrue(store.operations(42).isEmpty())
            }
        }
    }

    @Test
    fun foreignKeysRollBackTheOperationIfADependencyInsertFails() = runBlocking {
        val db = database()
        val store = RoomOfflineOperationStore(db)
        val start = OfflineOperation(OfflineOperationType.START_EXECUTION, obligationId = 120)
        val original = store.enqueue(42, 120, start)
        val row = requireNotNull(db.operations().find(42, start.clientOperationId.toString()))
        val otherId = UUID.randomUUID().toString()
        try {
            db.withTransaction {
                db.operations().insert(row.copy(sequence = 0, clientOperationId = otherId))
                db.operations().insertDependencies(listOf(
                    OfflineDependencyEntity(42, otherId, UUID.randomUUID().toString())))
            }
            fail("La clave foránea debe impedir conservar una operación incompleta")
        } catch (expected: Exception) {
            assertTrue(expected.message.orEmpty().contains("FOREIGN KEY", ignoreCase = true))
        }
        assertEquals(listOf(original), store.operations(42))
        assertNull(db.operations().find(42, otherId))
    }

    private val clock = Clock.fixed(Instant.parse("2026-12-01T15:00:00Z"), ZoneOffset.UTC)

    @Test fun finalSubmissionDependsOnAllLocalWorkAndFreezesFurtherMutationsAcrossRestart() = runBlocking {
        val db = database()
        val store = RoomOfflineOperationStore(db, clock)
        val snapshot = snapshot().let { it.copy(detail = it.detail.copy(evidenceRequirements = emptyList())) }
        store.recordStart(42, snapshot, UUID.randomUUID())
        store.recordStep(42, snapshot, 701, true)
        store.recordStep(42, snapshot, 702, true)
        store.recordException(42, snapshot, OfflineExceptionReport(UUID.randomUUID(), ExceptionReason.OTHER,
            "Impedimento superado", 701, emptyList(), emptyList()))
        val before = store.operations(42, 120)
        val request = OfflineExecutionSubmission(UUID.randomUUID(), "  Revisado  ")
        val saved = store.recordSubmission(42, snapshot, request)
        assertEquals(3L, saved.operation.expectedVersion)
        assertEquals("Revisado", saved.operation.notes)
        assertEquals(before.map { it.operation.clientOperationId }, saved.operation.dependsOn)
        assertNull(saved.operation.executionId)
        assertEquals(before.first().operation.clientOperationId, saved.operation.executionRef)
        try { store.recordStep(42, snapshot, 701, false); fail("No modificar después del envío") }
        catch (_: IllegalArgumentException) { }
        try { store.recordException(42, snapshot, OfflineExceptionReport(UUID.randomUUID(), ExceptionReason.OTHER,
            "Nuevo", null, emptyList(), emptyList())); fail("No agregar reporte tras el envío") }
        catch (_: IllegalArgumentException) { }
        db.close()
        val reopened = RoomOfflineOperationStore(database(), Clock.fixed(Instant.parse(snapshot.detail.obligation.dueAt), ZoneOffset.UTC))
        assertEquals(saved, reopened.recordSubmission(42, snapshot, request))
        assertEquals(saved, reopened.recordSubmission(42, snapshot, request.copy(operationId = UUID.randomUUID())))
        assertEquals(saved, LocalExecutionProgress.from(snapshot, reopened.operations(42))!!.submission)
        try { reopened.recordSubmission(42, snapshot, request.copy(notes = "Distinto")); fail("No cambiar notas") }
        catch (_: IllegalArgumentException) { assertEquals(5, reopened.operations(42).size) }
    }

    @Test fun finalSubmissionRejectsUnknownMetadataMissingStepsAndMissingRequiredEvidence() = runBlocking {
        val store = RoomOfflineOperationStore(database(), clock)
        val snapshot = evidenceSnapshot()
        store.recordStart(42, snapshot, UUID.randomUUID())
        val request = OfflineExecutionSubmission(UUID.randomUUID(), null)
        try { store.recordSubmission(42, snapshot, request); fail("Faltan pasos") }
        catch (_: IllegalArgumentException) { }
        store.recordStep(42, snapshot, 701, true)
        store.recordStep(42, snapshot, 702, true)
        for (state in listOf(snapshot, snapshot.copy(detail = snapshot.detail.copy(evidenceRequirements = null)),
                snapshot.copy(detail = snapshot.detail.copy(evidenceRequirements = emptyList())))) {
            try { store.recordSubmission(42, state, request); fail("Faltan requisitos o metadatos") }
            catch (_: IllegalArgumentException) { assertEquals(3, store.operations(42).size) }
        }
    }

    @Test fun concurrentFinalSubmissionsForTheRealExecutionCreateOneImmutableRow() = runBlocking {
        val store = RoomOfflineOperationStore(database(), clock)
        val base = snapshot(existing = true)
        val snapshot = base.copy(flow = base.flow!!.copy(steps = base.flow!!.steps.map { it.copy(completed = true) }))
        val results = coroutineScope { (1..8).map { async(Dispatchers.IO) {
            store.recordSubmission(42, snapshot, OfflineExecutionSubmission(UUID.randomUUID(), null))
        } }.awaitAll() }
        assertEquals(1, results.distinct().size)
        assertEquals(310L, results.first().operation.executionId)
        assertEquals(7L, results.first().operation.expectedVersion)
        assertNull(results.first().operation.executionRef)
        assertEquals(1, store.operations(42).size)
        assertEquals(ExecutionState.IN_PROGRESS, snapshot.flow!!.state)
    }

    @Test fun deadlineForeignAccountsClosedExecutionsAndOversizedNotesCannotCreateAFinalSubmission() = runBlocking {
        val db = database()
        val store = RoomOfflineOperationStore(db, clock)
        val base = snapshot(existing = true)
        val snapshot = base.copy(flow = base.flow!!.copy(steps = base.flow!!.steps.map { it.copy(completed = true) }))
        val request = OfflineExecutionSubmission(UUID.randomUUID(), null)
        val expired = RoomOfflineOperationStore(db, Clock.fixed(Instant.parse(snapshot.detail.obligation.dueAt), ZoneOffset.UTC))
        for ((writer, state) in listOf(expired to snapshot, store to snapshot.copy(flow = snapshot.flow!!.copy(canEdit = false)))) {
            try {
                writer.recordSubmission(42, state, request)
                fail("No guardar un envío inválido")
            } catch (_: IllegalArgumentException) { assertTrue(store.operations(42).isEmpty()) }
        }
        for ((user, submission) in listOf(43L to request, 42L to request.copy(notes = "x".repeat(2001)))) {
            try { store.recordSubmission(user, snapshot, submission); fail("Cuenta o notas inválidas") }
            catch (_: IllegalArgumentException) { assertTrue(store.operations(42).isEmpty()) }
        }
    }

    private fun evidenceSnapshot(): CachedObligationDetail = snapshot().let { it.copy(detail = it.detail.copy(
        photoRequirements = listOf(ObligationPhotoRequirement(801, "Piso limpio", null, 1)),
        evidenceRequirements = listOf(ExecutionEvidenceRequirement(902, EvidenceType.QR_CODE, true, 1, 1, 1,
            mapOf("expectedPrefix" to "OPER-", "maxAgeMinutes" to "30"), emptyList()),
            ExecutionEvidenceRequirement(903, EvidenceType.LOCATION, true, 1, 1, 2,
                mapOf("maxAccuracyMeters" to "20"), emptyList())))) }

    @Test fun reportKeepsEvidenceDependenciesAndCanBeRecoveredAfterTheDeadlineWithoutBeingReplaced() = runBlocking {
        val db = database()
        val store = RoomOfflineOperationStore(db, clock)
        val snapshot = evidenceSnapshot()
        val start = store.recordStart(42, snapshot, UUID.randomUUID())
        val qr = store.recordEvidence(42, snapshot, OfflineEvidenceCapture(UUID.randomUUID(), PhotoKind.EVIDENCE_REQUIREMENT,
            902, EvidenceType.QR_CODE, clock.instant().toString(), textValue = "OPER-1"))
        val request = OfflineExceptionReport(UUID.randomUUID(), ExceptionReason.MISSING_SUPPLIES, "  Faltan paños  ",
            701, emptyList(), listOf(qr.operation.clientOperationId, qr.operation.clientOperationId))
        val saved = store.recordException(42, snapshot, request)
        assertEquals("Faltan paños", saved.operation.description)
        assertEquals(start.operation.clientOperationId, saved.operation.executionRef)
        assertEquals(listOf(qr.operation.clientOperationId), saved.operation.evidenceRefs)
        assertEquals(listOf(qr.operation.clientOperationId), saved.operation.dependsOn)
        assertEquals(1L, saved.operation.expectedVersion)
        store.recordStep(42, snapshot, 701, true)
        assertEquals(2L, store.operations(42).last().operation.expectedVersion)
        assertTrue(LocalExecutionProgress.from(snapshot, store.operations(42))!!.steps.first().completed)
        db.close()
        val reopened = RoomOfflineOperationStore(database(), Clock.fixed(Instant.parse(snapshot.detail.obligation.dueAt), ZoneOffset.UTC))
        assertEquals(saved, reopened.recordException(42, snapshot, request))
        assertEquals(listOf(saved), LocalExecutionProgress.from(snapshot, reopened.operations(42))!!.exceptions)
        for (invalid in listOf(request.copy(description = "Cambiar"), request.copy(operationId = UUID.randomUUID()))) {
            try { reopened.recordException(42, snapshot, invalid); fail("No sobrescribir ni registrar después del plazo") }
            catch (_: IllegalArgumentException) { assertEquals(4, reopened.operations(42).size) }
        }
    }

    @Test fun reportRejectsForeignStepsUnknownEvidenceAndReferencesToAnotherAccountOrOperationType() = runBlocking {
        val store = RoomOfflineOperationStore(database(), clock)
        val snapshot = evidenceSnapshot()
        val start = store.recordStart(42, snapshot, UUID.randomUUID())
        val foreign = store.enqueue(43, 120, OfflineOperation(OfflineOperationType.START_EXECUTION, obligationId = 120))
        val another = store.enqueue(42, 121, OfflineOperation(OfflineOperationType.ATTACH_EVIDENCE, executionId = 311,
            evidenceRequirementId = 902, expectedVersion = 0, capturedAt = clock.instant().toString(), textValue = "OPER-OTHER"))
        val request = OfflineExceptionReport(UUID.randomUUID(), ExceptionReason.OTHER, "Detalle", null, emptyList(), emptyList())
        for (invalid in listOf(request.copy(description = " "), request.copy(description = "x".repeat(2001)),
                request.copy(stepId = 999), request.copy(evidenceIds = listOf(999)),
                request.copy(evidenceRefs = listOf(start.operation.clientOperationId)),
                request.copy(evidenceRefs = listOf(foreign.operation.clientOperationId)),
                request.copy(evidenceRefs = listOf(another.operation.clientOperationId)))) {
            try { store.recordException(42, snapshot, invalid); fail("No vincular datos ajenos o inválidos") }
            catch (_: IllegalArgumentException) { assertEquals(listOf(start), store.operations(42, 120)) }
        }
        try { store.recordException(43, snapshot, request); fail("No consultar otra cuenta") }
        catch (_: IllegalArgumentException) { assertEquals(listOf(start), store.operations(42, 120)) }
    }

    @Test fun simultaneousRetriesProduceOneReportWithTheRealExecutionAndConfirmedEvidenceIds() = runBlocking {
        val store = RoomOfflineOperationStore(database(), clock)
        val base = snapshot(existing = true)
        val snapshot = base.copy(flow = base.flow!!.copy(photoRequirements = listOf(
            ExecutionPhotoRequirement(801, "Piso limpio", null, 1, 901, "/api/v1/evidence/901/content"))))
        val request = OfflineExceptionReport(UUID.randomUUID(), ExceptionReason.SAFETY_RISK, "Cable expuesto", 701, listOf(901), emptyList())
        val results = coroutineScope { (1..8).map { async(Dispatchers.IO) { store.recordException(42, snapshot, request) } }.awaitAll() }
        assertEquals(1, results.distinct().size)
        val saved = results.first()
        assertEquals(310L, saved.operation.executionId)
        assertNull(saved.operation.executionRef)
        assertEquals(listOf(901L), saved.operation.evidenceIds)
        assertEquals(7L, saved.operation.expectedVersion)
        assertEquals(1, store.operations(42, 120).size)
        assertEquals(7L, snapshot.flow!!.version)
        assertTrue(snapshot.flow!!.exceptions.isEmpty())
    }

    @Test fun concurrentEvidenceCannotExceedMaximumAndKeepsTheSameRequestAfterReopening() = runBlocking {
        val db = database()
        val store = RoomOfflineOperationStore(db, clock)
        val snapshot = evidenceSnapshot()
        store.recordStart(42, snapshot, UUID.randomUUID())
        val capture = OfflineEvidenceCapture(UUID.randomUUID(), PhotoKind.EVIDENCE_REQUIREMENT, 902,
            EvidenceType.QR_CODE, clock.instant().toString(), textValue = "OPER-1")
        val result = coroutineScope { (1..8).map { async(Dispatchers.IO) {
            try { store.recordEvidence(42, snapshot, capture.copy(operationId = UUID.randomUUID())) }
            catch (_: IllegalArgumentException) { null }
        } }.awaitAll().filterNotNull() }
        assertEquals(1, result.size)
        val accepted = result.single()
        assertEquals(0L, accepted.operation.expectedVersion)
        db.close()
        val reopened = RoomOfflineOperationStore(database(), Clock.fixed(Instant.parse(snapshot.detail.obligation.dueAt), ZoneOffset.UTC))
        val originalCapture = capture.copy(operationId = accepted.operation.clientOperationId)
        assertEquals(accepted, reopened.recordEvidence(42, snapshot, originalCapture))
        assertEquals(2, reopened.operations(42).size)
        try {
            reopened.recordEvidence(42, snapshot, originalCapture.copy(textValue = "OPER-OTHER"))
            fail("No puede cambiar una solicitud ya guardada")
        } catch (_: IllegalArgumentException) { assertEquals(2, reopened.operations(42).size) }
    }

    @Test fun invalidQrGpsFileOwnershipAndExpiredCapturesNeverAlterPendingWork() = runBlocking {
        val db = database()
        val store = RoomOfflineOperationStore(db, clock)
        val snapshot = evidenceSnapshot()
        store.recordStart(42, snapshot, UUID.randomUUID())
        val qr = OfflineEvidenceCapture(UUID.randomUUID(), PhotoKind.EVIDENCE_REQUIREMENT, 902,
            EvidenceType.QR_CODE, clock.instant().toString(), textValue = "OPER-1")
        val photo = OfflineEvidenceCapture(UUID.randomUUID(), PhotoKind.PHOTO_REQUIREMENT, 801,
            EvidenceType.PHOTO, clock.instant().toString(), file = OfflineFileReference(
                "user-42/obligation-121/photo.jpg", EvidenceType.PHOTO, "image/jpeg", "a".repeat(64), 100))
        for (invalid in listOf(qr.copy(textValue = "OTHER-1"), qr.copy(capturedAt = clock.instant().minusSeconds(1801).toString()),
                qr.copy(capturedAt = clock.instant().plusSeconds(1).toString()), photo,
                qr.copy(requirementId = 903, type = EvidenceType.LOCATION, textValue = null, location = PhotoLocation(-12.1, -77.03, 21.0)),
                qr.copy(requirementId = 903, type = EvidenceType.LOCATION, textValue = null, location = PhotoLocation(91.0, -77.03, 1.0)))) {
            try { store.recordEvidence(42, snapshot, invalid); fail("Debe validar el contrato") }
            catch (_: IllegalArgumentException) { assertEquals(1, store.operations(42).size) }
        }
        val expired = RoomOfflineOperationStore(db, Clock.fixed(Instant.parse(snapshot.detail.obligation.dueAt), ZoneOffset.UTC))
        try { expired.recordEvidence(42, snapshot, qr); fail("No guardar nueva captura vencida") }
        catch (_: IllegalArgumentException) { assertEquals(1, store.operations(42).size) }
    }

    private fun snapshot(existing: Boolean = false): CachedObligationDetail {
        val obligation = AssignedObligation(120, "Recepción", "Limpiar y ordenar", "Centro local", "ASSIGNED", "2026-12-02T04:00:00Z")
        val detail = ObligationDetail(obligation, "2026-12-01T13:00:00Z", "America/Lima",
            listOf(ObligationStep(701, "Preparar", "Señalizar el área", 1), ObligationStep(702, "Limpiar", "Dejar el piso seco", 2)), emptyList())
        val flow = if (existing) ExecutionFlow(310, 120, 42, ExecutionState.IN_PROGRESS, "IN_PROGRESS", null,
            "2026-12-01T13:01:00Z", null, detail.startsAt, obligation.dueAt, detail.timezone, 7, true, null,
            detail.steps.map { ExecutionStep(it.id, it.title, it.instructions, it.position, false) }, emptyList(), emptyList()) else null
        return CachedObligationDetail(42, detail, flow, clock.instant().toString())
    }

    @Test
    fun concurrentLocalStartsCreateOnlyOneExecutionReference() = runBlocking {
        val store = RoomOfflineOperationStore(database(), clock)
        val snapshot = snapshot()
        val starts = coroutineScope {
            (1..16).map { async(Dispatchers.IO) { store.recordStart(42, snapshot, UUID.randomUUID()) } }.awaitAll()
        }
        assertEquals(1, starts.map { it.operation.clientOperationId }.distinct().size)
        assertEquals(1, store.operations(42).size)
        assertNull(starts.first().operation.executionId)
    }

    @Test
    fun localStepsAndUndoUseTheStartReferenceAndSkipDuplicateValues() = runBlocking {
        val db = database()
        val store = RoomOfflineOperationStore(db, clock)
        val snapshot = snapshot()
        val start = store.recordStart(42, snapshot, UUID.randomUUID())
        val first = requireNotNull(store.recordStep(42, snapshot, 701, true))
        assertNull(store.recordStep(42, snapshot, 701, true))
        val undo = requireNotNull(store.recordStep(42, snapshot, 701, false))
        assertEquals(start.operation.clientOperationId, first.operation.executionRef)
        assertNull(first.operation.executionId)
        assertEquals(0L, first.operation.expectedVersion)
        assertEquals(1L, undo.operation.expectedVersion)
        assertEquals(listOf(first.operation.clientOperationId), undo.operation.dependsOn)
        val original = store.operations(42)
        db.close()
        val reopened = RoomOfflineOperationStore(database(), clock)
        assertEquals(original, reopened.operations(42))
        assertFalse(LocalExecutionProgress.from(snapshot, reopened.operations(42))!!.steps.first().completed)
    }

    @Test
    fun simultaneousStepsUseConsecutiveVersionsFromTheConfirmedExecution() = runBlocking {
        val store = RoomOfflineOperationStore(database(), clock)
        val snapshot = snapshot(existing = true)
        coroutineScope {
            listOf(701L, 702L).map { step -> async(Dispatchers.IO) { store.recordStep(42, snapshot, step, true) } }.awaitAll()
        }
        val operations = store.operations(42)
        assertEquals(listOf(7L, 8L), operations.map { it.operation.expectedVersion })
        assertTrue(operations.all { it.operation.executionId == 310L && it.operation.executionRef == null })
        assertEquals(listOf(operations.first().operation.clientOperationId), operations.last().operation.dependsOn)
        assertTrue(LocalExecutionProgress.from(snapshot, operations)!!.steps.all { it.completed })
        assertEquals(7L, snapshot.flow!!.version)
        assertTrue(snapshot.flow!!.steps.none { it.completed })
    }

    @Test
    fun expiredWindowOrChangedServerVersionPreservesPendingWorkAndRejectsNewSteps() = runBlocking {
        val db = database()
        val store = RoomOfflineOperationStore(db, clock)
        val snapshot = snapshot(existing = true)
        store.recordStep(42, snapshot, 701, true)
        val original = store.operations(42)
        val expired = RoomOfflineOperationStore(db, Clock.fixed(Instant.parse(snapshot.detail.obligation.dueAt), ZoneOffset.UTC))
        for ((writer, state) in listOf(expired to snapshot, store to snapshot.copy(flow = snapshot.flow!!.copy(version = 12)))) {
            try {
                writer.recordStep(42, state, 702, true)
                fail("No debe guardar sobre una ventana cerrada o una versión distinta")
            } catch (_: IllegalArgumentException) {
                assertEquals(original, store.operations(42))
            }
        }
    }

    @Test
    fun invalidStepsForeignAccountsAndFutureStartsCannotCreateLocalWork() = runBlocking {
        val store = RoomOfflineOperationStore(database(), clock)
        val snapshot = snapshot()
        for (state in listOf(snapshot.copy(userId = 43), snapshot.copy(detail = snapshot.detail.copy(startsAt = "2026-12-01T16:00:00Z")),
                snapshot.copy(detail = snapshot.detail.copy(startsAt = null)))) {
            try {
                store.recordStart(42, state, UUID.randomUUID())
                fail("El detalle no permite un inicio local")
            } catch (_: IllegalArgumentException) {
                assertTrue(store.operations(42).isEmpty())
            }
        }
        store.recordStart(42, snapshot, UUID.randomUUID())
        try {
            store.recordStep(42, snapshot, 999, true)
            fail("El paso debe pertenecer a la obligación")
        } catch (_: IllegalArgumentException) {
            assertEquals(1, store.operations(42).size)
        }
    }
}
