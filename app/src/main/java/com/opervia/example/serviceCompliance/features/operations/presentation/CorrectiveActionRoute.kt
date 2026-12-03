package com.opervia.example.serviceCompliance.features.operations.presentation

import android.Manifest
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.opervia.example.serviceCompliance.features.operations.domain.repository.CorrectiveAttentionStore
import com.opervia.example.serviceCompliance.features.operations.domain.repository.CorrectiveEvidenceFiles
import com.opervia.example.serviceCompliance.features.operations.domain.repository.FollowUpRepository
import com.opervia.example.serviceCompliance.features.operations.presentation.screens.CorrectiveActionScreen
import com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel.CorrectiveActionViewModel

@Composable
internal fun CorrectiveActionRoute(
    repository: FollowUpRepository,
    store: CorrectiveAttentionStore,
    files: CorrectiveEvidenceFiles,
    userId: Long,
    actionId: Long,
    onBack: () -> Unit,
    onSessionExpired: () -> Unit
) {
    val context = LocalContext.current
    val factory = remember(repository, store, files, userId, actionId) {
        object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass == CorrectiveActionViewModel::class.java) {
                    "Unsupported ViewModel type"
                }
                @Suppress("UNCHECKED_CAST")
                return CorrectiveActionViewModel(repository, store, files, userId, actionId) as T
            }
        }
    }
    val model: CorrectiveActionViewModel =
        viewModel(key = "corrective-$userId-$actionId", factory = factory)
    val state by model.state.collectAsStateWithLifecycle()
    val authority = "${context.packageName}.fieldphotos"
    val contract = remember {
        object : ActivityResultContracts.TakePicture() {
            override fun createIntent(context: Context, input: Uri): Intent =
                super.createIntent(context, input).apply {
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    clipData = ClipData.newRawUri("Atención correctiva", input)
                }
        }
    }
    val camera = rememberLauncherForActivityResult(contract) { success ->
        model.state.value.captureFileName?.let { name ->
            runCatching {
                val uri = FileProvider.getUriForFile(context, authority, files.file(userId, actionId, name))
                context.revokeUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
        }
        model.captureReturned(success)
    }
    val takePhoto = {
        model.prepareCapture { file ->
            try {
                camera.launch(FileProvider.getUriForFile(context, authority, file))
            } catch (_: Exception) {
                model.captureReturned(false, "No se pudo abrir la cámara del dispositivo.")
            }
        }
    }
    val cameraPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) takePhoto()
        else model.captureReturned(false, "Concede el permiso de cámara para tomar una fotografía.")
    }
    val close = {
        model.flushDraft()
        onBack()
    }
    BackHandler { close() }
    CorrectiveActionScreen(
        state = state,
        onBack = close,
        onRefresh = model::refresh,
        onDetailsChange = model::updateDetails,
        onPreviewPhoto = model::previewPhoto,
        onCapture = {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
            ) takePhoto()
            else cameraPermission.launch(Manifest.permission.CAMERA)
        },
        onRemovePhoto = model::removePhoto,
        onSubmit = model::submit,
        onRetryPending = model::retryPending,
        onDiscardPendingAsDraft = model::discardPendingAsDraft,
        onDismissInfo = model::dismissInfo,
        onPreviewEvidence = model::previewEvidence,
        onDismissEvidencePreview = model::dismissEvidencePreview,
        onSessionExpired = onSessionExpired
    )
}
