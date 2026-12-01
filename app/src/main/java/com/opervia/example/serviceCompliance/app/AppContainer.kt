package com.opervia.example.serviceCompliance.app

import android.content.Context
import com.opervia.example.serviceCompliance.core.network.ApiClient
import com.opervia.example.serviceCompliance.core.session.SessionStore
import com.opervia.example.serviceCompliance.features.iam.data.AuthRepositoryImpl
import com.opervia.example.serviceCompliance.features.iam.presentation.login.LoginViewModelFactory
import com.opervia.example.serviceCompliance.features.operations.data.FieldRepository
import com.opervia.example.serviceCompliance.features.operations.data.LocalFieldOperationsStore
import com.opervia.example.serviceCompliance.features.operations.domain.repository.OperationsRepository
import com.opervia.example.serviceCompliance.features.operations.domain.repository.OfflineOperationStore
import com.opervia.example.serviceCompliance.features.operations.data.offline.*
import com.opervia.example.serviceCompliance.features.operations.data.LocalPhotoFiles
import com.opervia.example.serviceCompliance.features.operations.domain.repository.OperatorSynchronizer
import com.opervia.example.serviceCompliance.features.operations.domain.repository.OfflineSyncStore
import java.io.File
import com.opervia.example.serviceCompliance.features.iam.domain.AuthRepository
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class AppContainer(context: Context, baseUrl: String) {
    val sessionStore = SessionStore(context)
    val localFieldOperationsStore = LocalFieldOperationsStore(context)
    private val queue by lazy {
        RoomOfflineOperationStore(OfflineQueueDatabase.getInstance(context))
    }
    val offlineOperationStore: OfflineOperationStore get() = queue
    val offlineSyncStore: OfflineSyncStore get() = queue
    val offlineSyncScheduler by lazy { OfflineSyncScheduler(context.applicationContext, queue, sessionStore::read) }
    val operatorSynchronizer: OperatorSynchronizer by lazy {
        OfflineSyncEngine(queue, queue, localFieldOperationsStore, LocalPhotoFiles(File(context.filesDir, "field-photos")),
            connection = { userId -> OfflineSyncRemote(baseUrl, userId, sessionStore::read).let { OfflineSyncConnection(it, it.repository) } },
            isCurrentUser = { userId -> sessionStore.read()?.let { it.userId == userId && it.role == "OPERATOR" } == true },
            validateSession = { userId -> authMutex.withLock {
                val owner = sessionStore.read()
                if (owner?.userId != userId || owner.role != "OPERATOR") false
                else originalAuthRepository.validateSession()?.let { it.userId == userId && it.role == "OPERATOR" } == true
            } })
    }
    private val apiClient = ApiClient(baseUrl, sessionStore)
    private val authMutex = Mutex()
    private val originalAuthRepository = AuthRepositoryImpl(apiClient.authApi, sessionStore)
    // El recorrido y endpoints de autenticación se conservan; se evita la rotación simultánea del refresh token.
    val authRepository: AuthRepository = object : AuthRepository by originalAuthRepository {
        override suspend fun login(identifier: String, password: String) = authMutex.withLock { originalAuthRepository.login(identifier, password) }
        override suspend fun validateSession() = authMutex.withLock { originalAuthRepository.validateSession() }
        override suspend fun cachedSession() = authMutex.withLock { originalAuthRepository.cachedSession() }
        override suspend fun logout() = authMutex.withLock { originalAuthRepository.logout() }
    }
    val operationsRepository: OperationsRepository = FieldRepository(apiClient.operationsApi)
    val loginViewModelFactory = LoginViewModelFactory(authRepository)
}
