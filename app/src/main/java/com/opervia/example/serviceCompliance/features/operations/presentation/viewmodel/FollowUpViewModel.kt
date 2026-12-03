package com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveAction
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveActionState
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveActionStatus
import com.opervia.example.serviceCompliance.features.operations.domain.model.NotificationTypes
import com.opervia.example.serviceCompliance.features.operations.domain.model.OperatorNotification
import com.opervia.example.serviceCompliance.features.operations.domain.model.OperatorNotificationPage
import com.opervia.example.serviceCompliance.features.operations.domain.model.OperationsFailure
import com.opervia.example.serviceCompliance.features.operations.domain.model.OperationsFailureKind
import com.opervia.example.serviceCompliance.features.operations.domain.repository.FollowUpRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class FollowUpSection { INBOX, CORRECTIVE_ACTIONS }

enum class NotificationFilter { ALL, UNREAD, CORRECTIVE }

data class FollowUpState(
    val section: FollowUpSection = FollowUpSection.INBOX,
    val filter: NotificationFilter = NotificationFilter.ALL,
    val notifications: List<OperatorNotification> = emptyList(),
    val unreadCount: Long = 0,
    val notificationLoading: Boolean = false,
    val notificationLoaded: Boolean = false,
    val notificationLoadingMore: Boolean = false,
    val notificationError: String? = null,
    val notificationNextCursor: String? = null,
    val notificationHasMore: Boolean = false,
    val notificationAsOf: String? = null,
    val correctiveActions: List<CorrectiveAction> = emptyList(),
    val correctiveLoading: Boolean = false,
    val correctiveLoaded: Boolean = false,
    val correctiveError: String? = null,
    val correctiveHasMore: Boolean = false,
    val correctiveNextCursor: String? = null,
    val correctiveAsOf: String? = null,
    val correctiveLoadingMore: Boolean = false,
    val sessionExpired: Boolean = false
)

/**
 * Bandeja del operario y descubrimiento de acciones correctivas.
 *
 * El listado autorizado es independiente de los avisos y conserva las asignaciones anteriores a V28.
 */
class FollowUpViewModel(
    private val repository: FollowUpRepository,
    private val userId: Long
) : ViewModel() {
    private val mutable = MutableStateFlow(FollowUpState())
    val state = mutable.asStateFlow()
    private var notificationRequest: Job? = null
    private var notificationGeneration = 0L
    private var confirmedFilter: NotificationFilter? = null
    private val readRequests = mutableSetOf<String>()

    init {
        refreshInbox()
    }

    fun selectSection(section: FollowUpSection) {
        if (mutable.value.section == section) return
        mutable.value = mutable.value.copy(section = section)
        when (section) {
            FollowUpSection.INBOX -> if (!mutable.value.notificationLoaded && !mutable.value.notificationLoading) refreshInbox()
            FollowUpSection.CORRECTIVE_ACTIONS ->
                if (!mutable.value.correctiveLoaded && !mutable.value.correctiveLoading) refreshCorrectiveActions()
        }
    }

    fun setFilter(filter: NotificationFilter) {
        if (mutable.value.filter == filter) return
        mutable.value = mutable.value.copy(filter = filter)
        refreshInbox()
    }

    fun refreshInbox() {
        notificationRequest?.cancel()
        val identity = ++notificationGeneration
        val filter = mutable.value.filter
        val keepPrevious = confirmedFilter == filter && mutable.value.notificationAsOf != null
        mutable.value = mutable.value.copy(
            notificationLoading = true,
            notificationLoadingMore = false,
            notificationError = null,
            notificationNextCursor = if (keepPrevious) mutable.value.notificationNextCursor else null,
            notificationHasMore = keepPrevious && mutable.value.notificationHasMore,
            notificationAsOf = if (keepPrevious) mutable.value.notificationAsOf else null,
            notifications = if (keepPrevious) mutable.value.notifications else emptyList()
        )
        notificationRequest = viewModelScope.launch {
            try {
                val page = repository.notifications(filter.types(), filter.readFilter(), null, PAGE_SIZE)
                val unreadCount = if (filter == NotificationFilter.CORRECTIVE) {
                    repository.notifications(emptySet(), false, null, 1).unreadCount
                } else page.unreadCount
                if (identity != notificationGeneration) return@launch
                confirmedFilter = filter
                applyNotificationPage(page, emptyList(), unreadCount)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (identity == notificationGeneration) applyNotificationFailure(error, keepPrevious)
            } finally {
                if (identity == notificationGeneration) {
                    mutable.value = mutable.value.copy(notificationLoading = false)
                }
            }
        }
    }

    fun loadMoreInbox() {
        val current = mutable.value
        if (current.notificationLoading || current.notificationLoadingMore || current.sessionExpired ||
            !current.notificationHasMore || current.notificationAsOf == null
        ) return
        val cursor = current.notificationNextCursor ?: return
        val filter = current.filter
        if (confirmedFilter != filter) return
        val identity = notificationGeneration
        mutable.value = current.copy(notificationLoadingMore = true, notificationError = null)
        notificationRequest = viewModelScope.launch {
            try {
                val page = repository.notifications(filter.types(), filter.readFilter(), cursor, PAGE_SIZE)
                if (identity != notificationGeneration) return@launch
                require(page.asOf == current.notificationAsOf) {
                    "La bandeja cambió de consulta. Actualiza para continuar."
                }
                require(!page.hasMore || page.nextCursor != cursor) {
                    "El servidor repitió la misma página de notificaciones."
                }
                applyNotificationPage(page, mutable.value.notifications,
                    if (filter == NotificationFilter.CORRECTIVE) mutable.value.unreadCount else page.unreadCount)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (identity == notificationGeneration) applyNotificationFailure(error, keepPrevious = true)
            } finally {
                if (identity == notificationGeneration) {
                    mutable.value = mutable.value.copy(notificationLoadingMore = false)
                }
            }
        }
    }

    fun markRead(notification: OperatorNotification) {
        if (notification.read || mutable.value.sessionExpired ||
            mutable.value.notifications.none { it.id == notification.id && !it.read } ||
            !readRequests.add(notification.id)) return
        viewModelScope.launch {
            try {
                val result = repository.setNotificationRead(notification.id, true)
                require(result.id == notification.id && result.read) {
                    "El servidor no confirmó la lectura de esta notificación."
                }
                val current = mutable.value
                val wasUnread = current.notifications.any { it.id == notification.id && !it.read }
                val visible = if (current.filter == NotificationFilter.UNREAD) {
                    current.notifications.filterNot { it.id == notification.id }
                } else current.notifications.map {
                    if (it.id == notification.id) it.copy(read = result.read, readAt = result.readAt)
                    else it
                }
                mutable.value = current.copy(
                    notifications = visible,
                    unreadCount = (current.unreadCount - if (wasUnread) 1 else 0).coerceAtLeast(0)
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val failure = error as? OperationsFailure
                mutable.value = mutable.value.copy(
                    notifications = if (failure?.kind in setOf(OperationsFailureKind.UNAUTHENTICATED,
                            OperationsFailureKind.FORBIDDEN)) emptyList() else mutable.value.notifications,
                    notificationError = if (failure?.kind == OperationsFailureKind.UNAUTHENTICATED) {
                        sessionExpiredMessage()
                    } else "No se pudo marcar la notificación como leída. Inténtalo de nuevo.",
                    sessionExpired = mutable.value.sessionExpired ||
                        failure?.kind == OperationsFailureKind.UNAUTHENTICATED
                )
            } finally {
                readRequests.remove(notification.id)
            }
        }
    }

    fun refreshCorrectiveActions() = loadCorrectiveActions(append = false)

    fun loadMoreCorrectiveActions() = loadCorrectiveActions(append = true)

    private fun loadCorrectiveActions(append: Boolean) {
        val current = mutable.value
        if (current.correctiveLoading || current.correctiveLoadingMore) return
        if (append && (!current.correctiveHasMore || current.correctiveNextCursor == null || current.sessionExpired)) return
        val cursor = if (append) current.correctiveNextCursor else null
        mutable.value = current.copy(correctiveLoading = !append, correctiveLoadingMore = append, correctiveError = null)
        viewModelScope.launch {
            try {
                val page = repository.assignedCorrectiveActions(cursor, PAGE_SIZE)
                require(!append || page.asOf == current.correctiveAsOf) {
                    "La consulta de correctivas cambió. Actualiza para continuar."
                }
                require(page.items.all { it.assigneeId == userId }) {
                    "El servidor devolvió correctivas de otra cuenta."
                }
                require(!page.hasMore || !page.nextCursor.isNullOrBlank() && page.nextCursor != cursor) {
                    "El servidor no indicó una nueva página de correctivas."
                }
                mutable.value = mutable.value.copy(
                    correctiveActions = ((if (append) current.correctiveActions else emptyList()) + page.items)
                        .distinctBy { it.id }.sortedWith(correctiveOrder),
                    correctiveLoaded = true,
                    correctiveNextCursor = page.nextCursor,
                    correctiveHasMore = page.hasMore,
                    correctiveAsOf = page.asOf,
                    sessionExpired = false
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val failure = error as? OperationsFailure
                val denied = failure?.kind in setOf(OperationsFailureKind.UNAUTHENTICATED, OperationsFailureKind.FORBIDDEN)
                mutable.value = mutable.value.copy(
                    correctiveError = when (failure?.kind) {
                        OperationsFailureKind.UNAUTHENTICATED -> sessionExpiredMessage()
                        OperationsFailureKind.FORBIDDEN -> "Tu cuenta no tiene acceso a las acciones correctivas."
                        else -> error.message ?: "No se pudieron consultar las acciones correctivas."
                    },
                    correctiveActions = if (denied) emptyList() else current.correctiveActions,
                    correctiveHasMore = !denied && current.correctiveHasMore,
                    sessionExpired = failure?.kind == OperationsFailureKind.UNAUTHENTICATED
                )
            } finally {
                mutable.value = mutable.value.copy(correctiveLoading = false, correctiveLoadingMore = false)
            }
        }
    }
    private fun applyNotificationPage(
        page: OperatorNotificationPage,
        previous: List<OperatorNotification>,
        unreadCount: Long = page.unreadCount
    ) {
        mutable.value = mutable.value.copy(
            notifications = (previous + page.items).distinctBy { it.id },
            unreadCount = unreadCount,
            notificationNextCursor = page.nextCursor,
            notificationHasMore = page.hasMore,
            notificationAsOf = page.asOf,
            notificationLoaded = true,
            notificationError = null,
            sessionExpired = false
        )
    }

    private fun applyNotificationFailure(error: Exception, keepPrevious: Boolean) {
        val failure = error as? OperationsFailure
        val denied = failure?.kind in setOf(
            OperationsFailureKind.UNAUTHENTICATED, OperationsFailureKind.FORBIDDEN
        )
        val keep = keepPrevious && !denied
        mutable.value = mutable.value.copy(
            notificationError = when (failure?.kind) {
                OperationsFailureKind.UNAUTHENTICATED -> sessionExpiredMessage()
                OperationsFailureKind.FORBIDDEN -> "Tu cuenta no tiene acceso a la bandeja del operario."
                OperationsFailureKind.NOT_FOUND -> "La bandeja no está disponible en este servidor."
                else -> error.message ?: "No se pudo consultar la bandeja. Comprueba tu conexión."
            },
            notifications = if (keep) mutable.value.notifications else emptyList(),
            notificationNextCursor = if (keep) mutable.value.notificationNextCursor else null,
            notificationHasMore = keep && mutable.value.notificationHasMore,
            notificationAsOf = if (keep) mutable.value.notificationAsOf else null,
            sessionExpired = mutable.value.sessionExpired ||
                failure?.kind == OperationsFailureKind.UNAUTHENTICATED
        )
    }

    private fun sessionExpiredMessage() =
        "La sesión venció. Inicia sesión nuevamente para consultar tus avisos."

    private fun NotificationFilter.types(): Set<String> = when (this) {
        NotificationFilter.ALL, NotificationFilter.UNREAD -> emptySet()
        NotificationFilter.CORRECTIVE -> NotificationTypes.corrective
    }

    private fun NotificationFilter.readFilter(): Boolean? = when (this) {
        NotificationFilter.UNREAD -> false
        NotificationFilter.ALL, NotificationFilter.CORRECTIVE -> null
    }

    private companion object {
        const val PAGE_SIZE = 20

        val correctiveOrder: Comparator<CorrectiveAction> =
            compareBy<CorrectiveAction> {
                when {
                    it.state == CorrectiveActionState.RETURNED -> 0
                    it.status == CorrectiveActionStatus.OVERDUE -> 1
                    it.state == CorrectiveActionState.ASSIGNED -> 2
                    it.state == CorrectiveActionState.ATTENTION_SUBMITTED -> 3
                    else -> 4
                }
            }.thenBy { it.targetDate }.thenByDescending { it.updatedAt ?: it.createdAt }
    }
}
