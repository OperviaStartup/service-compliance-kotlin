package com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveAction
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveActionState
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveActionStatus
import com.opervia.example.serviceCompliance.features.operations.domain.model.NotificationResourceTypes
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
    val correctiveTruncated: Boolean = false,
    val sessionExpired: Boolean = false
)

/**
 * Bandeja del operario y descubrimiento de acciones correctivas.
 *
 * El backend no expone un listado de acciones correctivas para el operario: su origen son las
 * notificaciones CORRECTIVE_ACTION_ASSIGNED / CORRECTIVE_ACTION_RETURNED. Cada referencia se
 * resuelve con el detalle autorizado y se descartan referencias ajenas o ya retiradas.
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
    private var correctiveRequest: Job? = null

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
                if (identity != notificationGeneration) return@launch
                confirmedFilter = filter
                applyNotificationPage(page, emptyList())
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
                applyNotificationPage(page, current.notifications)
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
        if (notification.read) return
        viewModelScope.launch {
            try {
                repository.setNotificationRead(notification.id, true)
                val current = mutable.value
                val visible = if (current.filter == NotificationFilter.UNREAD) {
                    current.notifications.filterNot { it.id == notification.id }
                } else current.notifications.map {
                    if (it.id == notification.id) it.copy(read = true)
                    else it
                }
                mutable.value = current.copy(
                    notifications = visible,
                    unreadCount = (current.unreadCount - 1).coerceAtLeast(0)
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val failure = error as? OperationsFailure
                mutable.value = mutable.value.copy(
                    notificationError = if (failure?.kind == OperationsFailureKind.UNAUTHENTICATED) {
                        sessionExpiredMessage()
                    } else "No se pudo marcar la notificación como leída. Inténtalo de nuevo.",
                    sessionExpired = mutable.value.sessionExpired ||
                        failure?.kind == OperationsFailureKind.UNAUTHENTICATED
                )
            }
        }
    }

    fun refreshCorrectiveActions() {
        if (mutable.value.correctiveLoading) return
        correctiveRequest?.cancel()
        mutable.value = mutable.value.copy(correctiveLoading = true, correctiveError = null)
        correctiveRequest = viewModelScope.launch {
            try {
                val sources = linkedMapOf<Long, OperatorNotification>()
                var cursor: String? = null
                var pages = 0
                var truncated = false
                while (true) {
                    val page = repository.notifications(
                        NotificationTypes.corrective, null, cursor, CORRECTIVE_PAGE_SIZE
                    )
                    page.items.forEach { notification ->
                        val resource = notification.resource ?: return@forEach
                        if (resource.type != NotificationResourceTypes.CORRECTIVE_ACTION || resource.id <= 0) return@forEach
                        val previous = sources[resource.id]
                        if (previous == null || notification.occurredAt > previous.occurredAt) {
                            sources[resource.id] = notification
                        }
                    }
                    pages++
                    if (!page.hasMore) break
                    if (pages >= MAX_CORRECTIVE_PAGES) {
                        truncated = true
                        break
                    }
                    val next = page.nextCursor ?: break
                    if (next == cursor) break
                    cursor = next
                }

                val actions = mutableListOf<CorrectiveAction>()
                var partialFailure: Exception? = null
                sources.keys.forEach { actionId ->
                    try {
                        val action = repository.correctiveAction(actionId)
                        if (action.assigneeId == userId) actions += action
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: OperationsFailure) {
                        when (error.kind) {
                            OperationsFailureKind.UNAUTHENTICATED -> throw error
                            OperationsFailureKind.FORBIDDEN, OperationsFailureKind.NOT_FOUND -> Unit
                            else -> if (partialFailure == null) partialFailure = error
                        }
                    } catch (error: Exception) {
                        if (error is CancellationException) throw error
                        if (partialFailure == null) partialFailure = error
                    }
                }

                mutable.value = mutable.value.copy(
                    correctiveActions = actions.sortedWith(correctiveOrder),
                    correctiveLoaded = true,
                    correctiveTruncated = truncated,
                    correctiveError = partialFailure?.let {
                        "Algunas acciones no se pudieron actualizar. Vuelve a intentarlo."
                    },
                    sessionExpired = false
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val failure = error as? OperationsFailure
                mutable.value = mutable.value.copy(
                    correctiveError = when (failure?.kind) {
                        OperationsFailureKind.UNAUTHENTICATED -> sessionExpiredMessage()
                        OperationsFailureKind.FORBIDDEN -> "Tu cuenta no tiene acceso a las acciones correctivas."
                        else -> error.message ?: "No se pudieron consultar las acciones correctivas."
                    },
                    correctiveActions = emptyList(),
                    correctiveLoaded = false,
                    sessionExpired = failure?.kind == OperationsFailureKind.UNAUTHENTICATED
                )
            } finally {
                mutable.value = mutable.value.copy(correctiveLoading = false)
            }
        }
    }

    private fun applyNotificationPage(page: OperatorNotificationPage, previous: List<OperatorNotification>) {
        mutable.value = mutable.value.copy(
            notifications = (previous + page.items).distinctBy { it.id },
            unreadCount = page.unreadCount,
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
        const val CORRECTIVE_PAGE_SIZE = 100
        const val MAX_CORRECTIVE_PAGES = 10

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
