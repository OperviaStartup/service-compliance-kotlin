package com.opervia.example.serviceCompliance.features.operations.presentation.screens

import com.opervia.example.serviceCompliance.features.operations.domain.model.AssignedObligation
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class TaskExpiryTest {
    private val deadline = Instant.parse("2026-12-04T04:55:00Z")
    private fun task(status: String = "ASSIGNED", dueAt: String = deadline.toString()) =
        AssignedObligation(1, "Recepción", "Limpiar", "Centro", status, dueAt)

    @Test fun cachedWorkExpiresAtTheSameDeadlineAsTheServer() {
        assertFalse(isOverdueForDisplay(task(), deadline.minusSeconds(1)))
        assertTrue(isOverdueForDisplay(task(), deadline))
        assertTrue(isOverdueForDisplay(task("IN_PROGRESS"), deadline.plusSeconds(1)))
    }

    @Test fun submittedWorkIsNotReclassifiedAsOverdueAndServerExpiryIsRespected() {
        assertFalse(isOverdueForDisplay(task("SUBMITTED"), deadline.plusSeconds(1)))
        assertFalse(isOverdueForDisplay(task("COMPLETED"), deadline.plusSeconds(1)))
        assertTrue(isOverdueForDisplay(task("OVERDUE"), deadline.minusSeconds(1)))
    }

    @Test fun anInvalidDateDoesNotInventAnExpiry() {
        assertFalse(isOverdueForDisplay(task(dueAt = ""), deadline))
        assertFalse(isOverdueForDisplay(task(dueAt = "invalid-date"), deadline))
    }
}
