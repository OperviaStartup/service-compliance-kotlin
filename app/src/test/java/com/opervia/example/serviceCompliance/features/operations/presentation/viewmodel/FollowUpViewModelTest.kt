package com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel

import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveAction
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveActionState
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveActionStatus
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveAttentionSubmission
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveAttentionUpload
import com.opervia.example.serviceCompliance.features.operations.domain.model.NotificationReadState
import com.opervia.example.serviceCompliance.features.operations.domain.model.NotificationResource
import com.opervia.example.serviceCompliance.features.operations.domain.model.NotificationResourceTypes
import com.opervia.example.serviceCompliance.features.operations.domain.model.NotificationSyncReference
import com.opervia.example.serviceCompliance.features.operations.domain.model.NotificationTypes
import com.opervia.example.serviceCompliance.features.operations.domain.model.OperatorNotification
import com.opervia.example.serviceCompliance.features.operations.domain.model.OperatorNotificationPage
import com.opervia.example.serviceCompliance.features.operations.domain.model.OperationsFailure
import com.opervia.example.serviceCompliance.features.operations.domain.model.OperationsFailureKind
import com.opervia.example.serviceCompliance.features.operations.domain.model.PrivatePhoto
import com.opervia.example.serviceCompliance.features.operations.domain.repository.FollowUpRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FollowUpViewModelTest {
    private lateinit var repository: FakeFollowUpRepository

    @Before fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        repository = FakeFollowUpRepository()
    }

    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun initialLoadOnlyReadsTheInbox() = runTest {
        repository.onNotifications = { _, _, _, _ -> page(notification(31, unread = true)) }
        val model = FollowUpViewModel(repository, USER)
        advanceUntilIdle()
        assertEquals(1, repository.notificationRequests.size)
        assertEquals(emptySet<String>(), repository.notificationRequests.single().types)
        assertEquals(listOf(31L.toString()), model.state.value.notifications.map { it.id.substringAfter(':') })
        assertEquals(1L, model.state.value.unreadCount)
        assertTrue(repository.correctiveRequests.isEmpty())
        assertTrue(model.state.value.notificationLoaded)
        assertFalse(model.state.value.notificationLoading)
    }

    @Test fun filtersAreForwardedAndPaginationAppendsDeduplicatedRows() = runTest {
        repository.onNotifications = { _, _, cursor, _ ->
            if (cursor == null) page(notification(31, unread = true), hasMore = true, nextCursor = "page-2")
            else page(notification(31), notification(32), hasMore = false)
        }
        val model = FollowUpViewModel(repository, USER)
        advanceUntilIdle()
        model.loadMoreInbox()
        advanceUntilIdle()
        assertEquals(listOf(31L, 32L), model.state.value.notifications.map { it.id.substringAfter(':').toLong() })
        assertEquals("page-2", repository.notificationRequests.last().cursor)
        assertFalse(model.state.value.notificationHasMore)

        model.setFilter(NotificationFilter.CORRECTIVE)
        advanceUntilIdle()
        assertEquals(NotificationTypes.corrective, repository.notificationRequests[repository.notificationRequests.lastIndex - 1].types)
        assertEquals(null, repository.notificationRequests[repository.notificationRequests.lastIndex - 1].read)
        assertEquals(1, repository.notificationRequests.last().limit)
    }

    @Test fun unreadFilterRemovesReadRowsAndKeepsCounterConsistent() = runTest {
        repository.onNotifications = { _, read, _, _ ->
            if (read == false) page(notification(31, unread = true))
            else page(notification(31, unread = true))
        }
        val model = FollowUpViewModel(repository, USER)
        advanceUntilIdle()
        model.setFilter(NotificationFilter.UNREAD)
        advanceUntilIdle()
        assertEquals(listOf("operator:31"), model.state.value.notifications.map { it.id })
        model.markRead(model.state.value.notifications.single())
        advanceUntilIdle()
        assertTrue(model.state.value.notifications.isEmpty())
        assertEquals(0L, model.state.value.unreadCount)
        assertEquals("operator:31", repository.readRequests.single())
    }

    @Test fun revokedSessionClearsVisibleRowsAndFlagsExpiration() = runTest {
        repository.onNotifications = { _, _, _, _ -> page(notification(31)) }
        val model = FollowUpViewModel(repository, USER)
        advanceUntilIdle()
        repository.onNotifications = { _, _, _, _ ->
            throw OperationsFailure(OperationsFailureKind.UNAUTHENTICATED, "Sesión vencida")
        }
        model.refreshInbox()
        advanceUntilIdle()
        assertTrue(model.state.value.notifications.isEmpty())
        assertNull(model.state.value.notificationAsOf)
        assertTrue(model.state.value.sessionExpired)
        assertNotNull(model.state.value.notificationError)
    }

    @Test fun openingTheSameUnreadNoticeTwiceSendsOneReadUpdate() = runTest {
        repository.onNotifications = { _, _, _, _ -> page(notification(31, unread = true)) }
        val model = FollowUpViewModel(repository, USER)
        advanceUntilIdle()
        val notice = model.state.value.notifications.single()
        model.markRead(notice)
        model.markRead(notice)
        advanceUntilIdle()
        model.markRead(notice)
        advanceUntilIdle()
        assertEquals(listOf("operator:31"), repository.readRequests)
        assertEquals(0L, model.state.value.unreadCount)
        assertEquals("2026-12-01T16:00:00Z", model.state.value.notifications.single().readAt)
    }

    @Test fun correctiveFilterKeepsTheGlobalUnreadBadge() = runTest {
        repository.onNotifications = { types, _, _, _ ->
            page(notification(31, unread = true)).copy(unreadCount = if (types.isEmpty()) 7 else 1)
        }
        val model = FollowUpViewModel(repository, USER)
        advanceUntilIdle()
        model.setFilter(NotificationFilter.CORRECTIVE)
        advanceUntilIdle()
        assertEquals(7L, model.state.value.unreadCount)
        assertEquals(1, model.state.value.notifications.size)
    }

    @Test fun correctiveListIncludesAssignmentsWithoutNotificationsAndLoadsMore() = runTest {
        repository.onAssigned = { cursor, _ ->
            if (cursor == null) assignedPage(action(77, USER, CorrectiveActionState.RETURNED))
                .copy(hasMore = true, nextCursor = "next-corrective")
            else assignedPage(action(88, USER, CorrectiveActionState.ASSIGNED))
        }
        val model = FollowUpViewModel(repository, USER)
        advanceUntilIdle()
        model.selectSection(FollowUpSection.CORRECTIVE_ACTIONS)
        advanceUntilIdle()
        assertEquals(listOf(77L), model.state.value.correctiveActions.map { it.id })
        assertTrue(model.state.value.correctiveHasMore)
        assertTrue(model.state.value.notifications.isEmpty())
        model.loadMoreCorrectiveActions()
        advanceUntilIdle()
        assertEquals(listOf(77L, 88L), model.state.value.correctiveActions.map { it.id })
        assertFalse(model.state.value.correctiveHasMore)
        assertEquals(listOf(null, "next-corrective"), repository.assignedCursors)
        assertTrue(repository.correctiveRequests.isEmpty())
    }

    @Test fun correctivePageFromAnotherAccountIsRejected() = runTest {
        repository.onAssigned = { _, _ -> assignedPage(action(88, 999, CorrectiveActionState.ASSIGNED)) }
        val model = FollowUpViewModel(repository, USER)
        advanceUntilIdle()
        model.selectSection(FollowUpSection.CORRECTIVE_ACTIONS)
        advanceUntilIdle()
        assertTrue(model.state.value.correctiveActions.isEmpty())
        assertNotNull(model.state.value.correctiveError)
    }

    @Test fun correctivePaginationFromAnotherCutoffIsRejected() = runTest {
        repository.onAssigned = { cursor, _ ->
            if (cursor == null) assignedPage(action(77, USER, CorrectiveActionState.RETURNED))
                .copy(hasMore = true, nextCursor = "next-corrective")
            else assignedPage(action(88, USER, CorrectiveActionState.ASSIGNED)).copy(asOf = "2026-12-04T12:00:00Z")
        }
        val model = FollowUpViewModel(repository, USER)
        advanceUntilIdle()
        model.selectSection(FollowUpSection.CORRECTIVE_ACTIONS)
        advanceUntilIdle()
        model.loadMoreCorrectiveActions()
        advanceUntilIdle()
        assertEquals(listOf(77L), model.state.value.correctiveActions.map { it.id })
        assertNotNull(model.state.value.correctiveError)
    }
    @Test fun pageFromAnotherCutoffIsNotAppended() = runTest {
        repository.onNotifications = { _, _, cursor, _ ->
            if (cursor == null) page(notification(31), hasMore = true, nextCursor = "page-2",
                asOf = "2026-12-01T15:00:00Z")
            else page(notification(32), asOf = "2026-12-01T16:00:00Z")
        }
        val model = FollowUpViewModel(repository, USER)
        advanceUntilIdle()
        model.loadMoreInbox()
        advanceUntilIdle()
        assertEquals(listOf("operator:31"), model.state.value.notifications.map { it.id })
        assertNotNull(model.state.value.notificationError)
        assertTrue(model.state.value.notificationLoaded)
    }

    private class FakeFollowUpRepository : FollowUpRepository {
        data class NotificationRequest(
            val types: Set<String>,
            val read: Boolean?,
            val cursor: String?,
            val limit: Int
        )

        val assignedCursors = mutableListOf<String?>()
        var onAssigned: suspend (String?, Int) -> com.opervia.example.serviceCompliance.features.operations.domain.model.AssignedCorrectiveActionPage = { _, _ -> assignedPage() }
        override suspend fun assignedCorrectiveActions(cursor: String?, limit: Int): com.opervia.example.serviceCompliance.features.operations.domain.model.AssignedCorrectiveActionPage {
            assignedCursors += cursor
            return onAssigned(cursor, limit)
        }

        val notificationRequests = mutableListOf<NotificationRequest>()
        val correctiveRequests = mutableListOf<Long>()
        val readRequests = mutableListOf<String>()
        val actions = mutableMapOf<Long, CorrectiveAction>()
        val submissions = mutableMapOf<Long, List<CorrectiveAttentionSubmission>>()
        var onNotifications: suspend (Set<String>, Boolean?, String?, Int) -> OperatorNotificationPage =
            { _, _, _, _ -> page() }
        var onCorrectiveAction: suspend (Long) -> CorrectiveAction = { actions.getValue(it) }

        override suspend fun notifications(
            types: Set<String>,
            read: Boolean?,
            cursor: String?,
            limit: Int
        ): OperatorNotificationPage {
            notificationRequests += NotificationRequest(types, read, cursor, limit)
            return onNotifications(types, read, cursor, limit)
        }

        override suspend fun setNotificationRead(id: String, read: Boolean): NotificationReadState {
            readRequests += id
            return NotificationReadState(id, read, "2026-12-01T16:00:00Z")
        }

        override suspend fun correctiveAction(id: Long): CorrectiveAction {
            correctiveRequests += id
            return onCorrectiveAction(id)
        }

        override suspend fun correctiveSubmissions(actionId: Long): List<CorrectiveAttentionSubmission> =
            submissions[actionId].orEmpty()

        override suspend fun submitCorrectiveAttention(
            actionId: Long,
            upload: CorrectiveAttentionUpload
        ): CorrectiveAttentionSubmission = error("No usado por la bandeja")

        override suspend fun correctiveEvidenceContent(actionId: Long, evidenceId: Long): PrivatePhoto =
            error("No usado por la bandeja")
    }

    companion object {
        private const val USER = 8L
        private fun assignedPage(vararg actions: CorrectiveAction) =
            com.opervia.example.serviceCompliance.features.operations.domain.model.AssignedCorrectiveActionPage(
                actions.toList(), null, false, "2026-12-03T12:00:00Z")

        private fun notification(
            id: Long,
            unread: Boolean = false,
            type: String = NotificationTypes.OBLIGATION_ASSIGNED,
            resourceId: Long = id,
            resource: NotificationResource? = NotificationResource(NotificationResourceTypes.CORRECTIVE_ACTION, resourceId)
        ) = OperatorNotification(
            id = "operator:$id",
            type = type,
            reasonCode = null,
            title = "Aviso $id",
            resource = resource,
            synchronization = if (type == NotificationTypes.SYNC_REQUIRES_ATTENTION)
                NotificationSyncReference("op-$id", "EXECUTION_SUBMIT") else null,
            occurredAt = "2026-12-01T12:00:00Z",
            createdAt = "2026-12-01T12:00:01Z",
            read = !unread,
            readAt = if (unread) null else "2026-12-01T13:00:00Z"
        )

        private fun page(
            vararg items: OperatorNotification,
            hasMore: Boolean = false,
            nextCursor: String? = null,
            asOf: String = "2026-12-01T15:00:00Z"
        ) = OperatorNotificationPage(items.toList(), items.count { !it.read }.toLong(), nextCursor, hasMore, asOf)

        private fun action(
            id: Long,
            assignee: Long,
            state: CorrectiveActionState
        ) = CorrectiveAction(
            id = id,
            caseId = 10,
            sourceComplianceResultId = null,
            assigneeId = assignee,
            description = "Acción $id",
            targetDate = "2026-12-10",
            timezone = "America/Lima",
            state = state,
            status = when (state) {
                CorrectiveActionState.ASSIGNED -> CorrectiveActionStatus.ASSIGNED
                CorrectiveActionState.ATTENTION_SUBMITTED -> CorrectiveActionStatus.ATTENTION_SUBMITTED
                CorrectiveActionState.RETURNED -> CorrectiveActionStatus.RETURNED
                CorrectiveActionState.CLOSED -> CorrectiveActionStatus.CLOSED
            },
            version = 1,
            createdAt = "2026-12-01T12:00:00Z",
            updatedAt = null,
            closedAt = null,
            events = emptyList()
        )
    }
}
