package com.opervia.example.serviceCompliance.features.operations.data.offline

import android.content.Context
import androidx.work.*
import com.opervia.example.serviceCompliance.core.session.UserSession
import com.opervia.example.serviceCompliance.features.operations.domain.repository.OfflineSyncStore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.retryWhen

class OfflineSyncScheduler(private val context: Context, private val store: OfflineSyncStore, private val session: () -> UserSession?) {
    private val started = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            store.queuedAccounts().distinctUntilChanged().retryWhen { error, attempt ->
                if (error is CancellationException) false else { delay((attempt + 1).coerceAtMost(30) * 1000); true }
            }.collect { accounts ->
                val user = session()
                if (user?.role == "OPERATOR" && accounts.any { it.first == user.userId }) enqueue(user.userId)
            }
        }
    }

    fun requestCurrentUser() {
        val user = session() ?: return
        if (user.role == "OPERATOR") enqueue(user.userId)
    }

    private fun enqueue(userId: Long) {
        val request = OneTimeWorkRequestBuilder<OfflineSyncWorker>()
            .setInputData(workDataOf("userId" to userId))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
        // Una inserción que llega mientras termina el consumidor conserva su siguiente turno.
        WorkManager.getInstance(context).enqueueUniqueWork("operator-offline-sync-$userId", ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }
}
