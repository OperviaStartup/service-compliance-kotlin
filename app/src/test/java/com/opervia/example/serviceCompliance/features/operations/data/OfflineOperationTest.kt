package com.opervia.example.serviceCompliance.features.operations.data

import com.google.gson.Gson
import com.opervia.example.serviceCompliance.features.operations.domain.model.*
import java.time.Instant
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class OfflineOperationTest {
    private val start = UUID.fromString("11111111-1111-4111-8111-111111111111")
    private val photo = UUID.fromString("22222222-2222-4222-8222-222222222222")

    @Test
    fun serializationPreservesIdentifiersVersionsCaptureTimeAndBothPhotoTargets() {
        val gson = Gson()
        val operation = OfflineOperation(OfflineOperationType.ATTACH_EVIDENCE, executionRef = start,
            dependsOn = listOf(start), photoRequirementId = 18, fileKey = "photo.png",
            capturedAt = "2026-12-01T15:10:00.123456Z", expectedVersion = 7)
        for (value in listOf(operation, operation.copy(photoRequirementId = null, evidenceRequirementId = 19))) {
            value.validate()
            val json = gson.toJson(value)
            assertEquals(value, gson.fromJson(json, OfflineOperation::class.java))
            assertTrue(json.contains(value.clientOperationId.toString()))
            assertTrue(json.contains("\"expectedVersion\":7"))
            assertTrue(json.contains("2026-12-01T15:10:00.123456Z"))
        }
    }

    @Test
    fun dependenciesIncludeExecutionAndEvidenceReferencesWithoutDuplicatingThem() {
        val operation = OfflineOperation(OfflineOperationType.REPORT_EXCEPTION, executionRef = start,
            dependsOn = listOf(start, photo), evidenceRefs = listOf(photo),
            reason = ExceptionReason.MISSING_SUPPLIES, description = "Faltan insumos", expectedVersion = 4)
        operation.validate()
        assertEquals(setOf(start, photo), operation.dependencies())
        assertThrows(IllegalArgumentException::class.java) {
            operation.copy(dependsOn = listOf(operation.clientOperationId)).validate()
        }
    }

    @Test
    fun stepsCannotLoseTheirExpectedVersionOrUseTwoExecutionTargets() {
        val step = OfflineOperation(OfflineOperationType.UPDATE_STEP, executionId = 310,
            stepId = 701, completed = false, expectedVersion = 0)
        step.validate()
        for (invalid in listOf(step.copy(expectedVersion = null), step.copy(expectedVersion = -1),
                step.copy(executionRef = start), step.copy(executionId = null))) {
            assertThrows(IllegalArgumentException::class.java) { invalid.validate() }
        }
    }

    @Test
    fun structuredEvidenceKeepsItsActualValueAndDoesNotRejectAnOldCaptureLocally() {
        val qr = OfflineOperation(OfflineOperationType.ATTACH_EVIDENCE, executionRef = start,
            evidenceRequirementId = 20, textValue = "OP-RECEPCION", capturedAt = "2026-11-01T12:00:00Z",
            expectedVersion = 1)
        qr.validate()
        val location = qr.copy(textValue = null, latitude = -12.05, longitude = -77.03, accuracyMeters = 5.0)
        location.validate()
        assertEquals(Instant.parse("2026-11-01T12:00:00Z"), Instant.parse(location.capturedAt))
        assertThrows(IllegalArgumentException::class.java) { location.copy(latitude = Double.NaN).validate() }
        assertThrows(IllegalArgumentException::class.java) { location.copy(longitude = 181.0).validate() }
    }

    @Test
    fun traditionalPhotographsCannotHaveAmbiguousRequirementsOrQrContent() {
        val operation = OfflineOperation(OfflineOperationType.ATTACH_EVIDENCE, executionId = 310,
            photoRequirementId = 18, fileKey = "photo.jpg", capturedAt = "2026-12-01T15:00:00Z", expectedVersion = 2)
        operation.validate()
        for (invalid in listOf(operation.copy(evidenceRequirementId = 19), operation.copy(photoRequirementId = null),
                operation.copy(textValue = "OP-RECEPCION"), operation.copy(fileKey = null))) {
            assertThrows(IllegalArgumentException::class.java) { invalid.validate() }
        }
    }

    @Test
    fun fileReferencesRejectOtherAccountsAbsolutePathsAndTraversal() {
        val file = OfflineFileReference("user-42/execution-310/photo.jpg", EvidenceType.PHOTO, "image/jpeg", "a".repeat(64), 100)
        file.validate(42)
        assertThrows(IllegalArgumentException::class.java) { file.validate(43) }
        for (path in listOf("/user-42/execution-310/photo.jpg", "user-42/../photo.jpg",
                "user-42/execution-310/../../photo.jpg", "C:\\private\\photo.jpg", "https://example.test/photo.jpg")) {
            assertThrows(IllegalArgumentException::class.java) { file.copy(relativePath = path).validate(42) }
        }
    }

    @Test
    fun signatureFilesKeepTheirSpecificFormatAndSizeLimit() {
        val signature = OfflineFileReference("user-42/execution-310/signature.png", EvidenceType.SIGNATURE,
            "image/png", "b".repeat(64), MAX_SIGNATURE_BYTES.toLong())
        signature.validate(42)
        assertThrows(IllegalArgumentException::class.java) { signature.copy(contentType = "image/jpeg").validate(42) }
        assertThrows(IllegalArgumentException::class.java) { signature.copy(byteCount = MAX_SIGNATURE_BYTES + 1L).validate(42) }
        assertThrows(IllegalArgumentException::class.java) { signature.copy(checksum = "").validate(42) }
    }
}
