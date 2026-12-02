package com.opervia.example.serviceCompliance.features.operations.presentation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel.FieldViewModel
import com.opervia.example.serviceCompliance.features.operations.domain.model.ExecutionRecord
import com.opervia.example.serviceCompliance.features.operations.domain.repository.OperationsRepository
import com.opervia.example.serviceCompliance.features.operations.data.LocalFieldOperationsStore
import com.opervia.example.serviceCompliance.features.operations.domain.repository.OfflineOperationStore
import com.opervia.example.serviceCompliance.features.operations.domain.repository.PhotoFiles
import com.opervia.example.serviceCompliance.features.operations.data.LocalPhotoFiles
import java.io.File

@Composable
fun FieldOperationsRoute(
    repository: OperationsRepository,
    localStore: LocalFieldOperationsStore,
    userId: Long,
    obligationId: Long,
    onExit: () -> Unit,
    existingExecution: ExecutionRecord? = null,
    onExecutionRegistered: (ExecutionRecord) -> Unit = {},
    offlineMode: Boolean = false,
    onReconnect: (() -> Unit)? = null,
    offlineStore: OfflineOperationStore? = null
) {
    require(obligationId > 0) { "The obligation ID must be positive" }
    val context = LocalContext.current.applicationContext
    val files = remember(context) { LocalPhotoFiles(File(context.filesDir, "field-photos")) }
    val factory = remember(repository, localStore, userId, obligationId, existingExecution?.id, offlineMode, offlineStore, files) {
        FieldViewModelFactory(repository, obligationId, existingExecution, localStore, userId, offlineMode, offlineStore, files)
    }
    val model: FieldViewModel = viewModel(key = "field-obligation-$userId-$obligationId-${existingExecution?.id ?: 0}-$offlineMode", factory = factory)
    FieldOperationsFlow(model, onExit, onExecutionRegistered, repository, localStore, userId, obligationId,
        onRefresh = if (offlineMode && onReconnect != null) onReconnect else model::refresh, offlineStore = offlineStore)
}

private class FieldViewModelFactory(
    private val repository: OperationsRepository,
    private val obligationId: Long,
    private val existingExecution: ExecutionRecord?,
    private val localStore: LocalFieldOperationsStore,
    private val userId: Long,
    private val offlineMode: Boolean,
    private val offlineStore: OfflineOperationStore?,
    private val files: PhotoFiles
) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass == FieldViewModel::class.java) { "Unsupported ViewModel type" }
        @Suppress("UNCHECKED_CAST")
        return FieldViewModel(repository, obligationId, existingExecution, localStore, userId, offlineMode, offlineStore, photoFiles = files) as T
    }
}
