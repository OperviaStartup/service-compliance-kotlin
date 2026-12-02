package com.opervia.example.serviceCompliance.features.operations.data

import com.opervia.example.serviceCompliance.features.operations.domain.model.*
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class OfflineSubmissionRequirementsTest {
    private val detail = ObligationDetail(AssignedObligation(120, "Recepción", "Limpiar", "Centro", "ASSIGNED", "2026-12-02T04:00:00Z"),
        "2026-12-01T13:00:00Z", "America/Lima", listOf(ObligationStep(701, "Limpiar", null, 1)),
        listOf(ObligationPhotoRequirement(801, "Área limpia", null, 1)), listOf(
            ExecutionEvidenceRequirement(901, EvidenceType.PHOTO, true, 1, 2, 1, emptyMap(), emptyList()),
            ExecutionEvidenceRequirement(902, EvidenceType.QR_CODE, true, 1, 1, 2, emptyMap(), emptyList()),
            ExecutionEvidenceRequirement(903, EvidenceType.LOCATION, true, 1, 1, 3, emptyMap(), emptyList()),
            ExecutionEvidenceRequirement(904, EvidenceType.SIGNATURE, true, 1, 1, 4, emptyMap(), emptyList()),
            ExecutionEvidenceRequirement(905, EvidenceType.QR_CODE, false, 1, 1, 5, emptyMap(), emptyList())))
    private val snapshot = CachedObligationDetail(42, detail, null, "2026-12-01T15:00:00Z")
    private val start = OfflineOperation(OfflineOperationType.START_EXECUTION, obligationId = 120)
    private fun row(sequence: Long, operation: OfflineOperation, file: OfflineFileReference? = null) =
        QueuedOfflineOperation(sequence, 42, 120, operation, "2026-12-01T15:00:00Z", file)
    private fun evidence(id: Long, type: EvidenceType, photo: Boolean = false): QueuedOfflineOperation {
        val file = if (type in setOf(EvidenceType.PHOTO, EvidenceType.SIGNATURE)) OfflineFileReference(
            "user-42/obligation-120/${UUID.randomUUID()}.jpg", type, "image/png", "a".repeat(64), 100) else null
        return row(id, OfflineOperation(OfflineOperationType.ATTACH_EVIDENCE, executionRef = start.clientOperationId,
            expectedVersion = 0, capturedAt = "2026-12-01T15:00:00Z", photoRequirementId = id.takeIf { photo },
            evidenceRequirementId = id.takeUnless { photo }, fileKey = file?.let { "${UUID.randomUUID()}.png" },
            textValue = "OPER-1".takeIf { type == EvidenceType.QR_CODE }, latitude = (-12.1).takeIf { type == EvidenceType.LOCATION },
            longitude = (-77.03).takeIf { type == EvidenceType.LOCATION }, accuracyMeters = (8.0).takeIf { type == EvidenceType.LOCATION }), file)
    }
    private fun complete() = LocalExecutionProgress(start.clientOperationId, listOf(ExecutionStep(701, "Limpiar", null, 1, true)), 6,
        7, null, listOf(evidence(801, EvidenceType.PHOTO, true), evidence(901, EvidenceType.PHOTO),
            evidence(902, EvidenceType.QR_CODE), evidence(903, EvidenceType.LOCATION), evidence(904, EvidenceType.SIGNATURE)))

    @Test fun allFourTypesAndTraditionalPhotoCountWhileAnOptionalRequirementMayRemainEmpty() {
        assertTrue(snapshot.localRequirementsComplete(complete()))
    }

    @Test fun missingAnyRequiredCaptureOrUndoingAStepPreventsSubmission() {
        val complete = complete()
        complete.evidence.forEach { capture ->
            assertFalse(snapshot.localRequirementsComplete(complete.copy(evidence = complete.evidence - capture)))
        }
        assertFalse(snapshot.localRequirementsComplete(complete.copy(steps = complete.steps.map { it.copy(completed = false) })))
    }

    @Test fun unknownTypedMetadataDoesNotMeanThatThereAreNoRequirements() {
        assertFalse(snapshot.copy(detail = detail.copy(evidenceRequirements = null)).localRequirementsComplete(complete()))
    }

    @Test fun typeMismatchForeignRequirementsAndDuplicateTraditionalPhotoDoNotCompleteCoverage() {
        val complete = complete()
        val photo = complete.evidence.first()
        assertFalse(snapshot.localRequirementsComplete(complete.copy(evidence = complete.evidence + photo)))
        val wrong = complete.evidence.map { if (it.operation.evidenceRequirementId == 904L)
            it.copy(file = it.file!!.copy(type = EvidenceType.PHOTO)) else it }
        assertFalse(snapshot.localRequirementsComplete(complete.copy(evidence = wrong)))
        assertFalse(snapshot.localRequirementsComplete(complete.copy(evidence = complete.evidence + evidence(999, EvidenceType.QR_CODE))))
    }

    @Test fun confirmedAndLocalPhotosCanSatisfyTheSameTypedMinimumWithoutChangingTheSnapshot() {
        val typed = detail.evidenceRequirements!!.first().copy(minimumCount = 2,
            evidence = listOf(RequiredEvidence(500, EvidenceType.PHOTO, "/api/v1/evidence/500/content", null, "2026-12-01T14:00:00Z")))
        val flow = ExecutionFlow(310, 120, 42, ExecutionState.IN_PROGRESS, "IN_PROGRESS", null, "2026-12-01T13:00:00Z", null,
            detail.startsAt, detail.obligation.dueAt, detail.timezone, 1, true, null, complete().steps,
            listOf(ExecutionPhotoRequirement(801, "Área limpia", null, 1, 501, "/api/v1/evidence/501/content")), listOf(typed))
        val downloaded = snapshot.copy(flow = flow)
        val local = complete().copy(evidence = listOf(evidence(901, EvidenceType.PHOTO)))
        assertTrue(downloaded.localRequirementsComplete(local))
        assertFalse(downloaded.localRequirementsComplete(null))
        assertEquals(1, flow.evidenceRequirements.single().evidence.size)
        assertEquals(ExecutionState.IN_PROGRESS, flow.state)
    }
}
