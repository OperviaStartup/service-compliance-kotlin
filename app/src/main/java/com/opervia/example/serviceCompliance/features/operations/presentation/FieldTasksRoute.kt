package com.opervia.example.serviceCompliance.features.operations.presentation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.opervia.example.serviceCompliance.features.operations.presentation.screens.FieldTasksScreen
import com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel.FieldTasksViewModel
import com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel.FollowUpViewModel
import com.opervia.example.serviceCompliance.features.operations.domain.model.ExecutionRecord
import com.opervia.example.serviceCompliance.features.operations.domain.repository.CorrectiveAttentionStore
import com.opervia.example.serviceCompliance.features.operations.domain.repository.CorrectiveEvidenceFiles
import com.opervia.example.serviceCompliance.features.operations.domain.repository.FollowUpRepository
import com.opervia.example.serviceCompliance.features.operations.domain.repository.OperationsRepository
import com.opervia.example.serviceCompliance.features.operations.data.LocalFieldOperationsStore
import com.opervia.example.serviceCompliance.features.operations.domain.repository.OfflineOperationStore
import com.opervia.example.serviceCompliance.features.operations.domain.repository.OfflineSyncStore
import com.opervia.example.serviceCompliance.features.operations.domain.repository.OperatorSynchronizer

@Composable
fun FieldTasksRoute(
    repository: OperationsRepository,
    localStore: LocalFieldOperationsStore,
    userId: Long,
    fullName: String,
    executionHistory: List<ExecutionRecord>,
    localHistoryWarning: String?,
    onOpenObligation: (Long) -> Unit,
    onLogout: () -> Unit,
    offlineStore: OfflineOperationStore? = null,
    syncStore: OfflineSyncStore? = null,
    synchronizer: OperatorSynchronizer? = null,
    followUpRepository: FollowUpRepository? = null,
    correctiveAttentionStore: CorrectiveAttentionStore? = null,
    correctiveEvidenceFiles: CorrectiveEvidenceFiles? = null
) {
    val factory = remember(repository, localStore, userId, offlineStore, syncStore, synchronizer) {
        FieldTasksViewModelFactory(repository, localStore, userId, offlineStore, syncStore, synchronizer)
    }
    val model: FieldTasksViewModel = viewModel(key = "field-tasks-$userId", factory = factory)
    val followUp = if (followUpRepository != null && correctiveAttentionStore != null && correctiveEvidenceFiles != null) {
        val followUpFactory = remember(followUpRepository, userId) {
            object : ViewModelProvider.Factory {
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    require(modelClass == FollowUpViewModel::class.java) { "Unsupported ViewModel type" }
                    @Suppress("UNCHECKED_CAST")
                    return FollowUpViewModel(followUpRepository, userId) as T
                }
            }
        }
        val followUpModel: FollowUpViewModel =
            viewModel(key = "follow-up-$userId", factory = followUpFactory)
        val followUpState by followUpModel.state.collectAsStateWithLifecycle()
        FollowUpHost(
            model = followUpModel,
            unreadCount = followUpState.unreadCount,
            repository = followUpRepository,
            store = correctiveAttentionStore,
            files = correctiveEvidenceFiles,
            userId = userId,
            onOpenObligation = onOpenObligation,
            onLogout = onLogout
        )
    } else null
    FieldTasksScreen(
        model,
        fullName,
        executionHistory,
        localHistoryWarning,
        onOpenObligation,
        onLogout,
        model::synchronize,
        historyContent = { HistoryRoute(repository, userId, onLogout) },
        unreadCount = followUp?.unreadCount ?: 0,
        followUpContent = followUp?.content
    )
}

private class FollowUpHost(
    val model: FollowUpViewModel,
    val unreadCount: Long,
    private val repository: FollowUpRepository,
    private val store: CorrectiveAttentionStore,
    private val files: CorrectiveEvidenceFiles,
    private val userId: Long,
    private val onOpenObligation: (Long) -> Unit,
    private val onLogout: () -> Unit
) {
    val content: @Composable (onClose: () -> Unit, onOpenSynchronization: () -> Unit) -> Unit = { onClose, onOpenSynchronization ->
        FollowUpRoute(
            model = model,
            repository = repository,
            correctiveStore = store,
            correctiveFiles = files,
            userId = userId,
            onBack = onClose,
            onSessionExpired = onLogout,
            onOpenObligation = onOpenObligation,
            onOpenSynchronization = onOpenSynchronization
        )
    }
}

private class FieldTasksViewModelFactory(
    private val repository: OperationsRepository,
    private val localStore: LocalFieldOperationsStore,
    private val userId: Long,
    private val offlineStore: OfflineOperationStore?,
    private val syncStore: OfflineSyncStore?,
    private val synchronizer: OperatorSynchronizer?
) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass == FieldTasksViewModel::class.java) { "Unsupported ViewModel type" }
        @Suppress("UNCHECKED_CAST")
        return FieldTasksViewModel(repository, localStore, userId, offlineStore, syncStore, synchronizer) as T
    }
}
