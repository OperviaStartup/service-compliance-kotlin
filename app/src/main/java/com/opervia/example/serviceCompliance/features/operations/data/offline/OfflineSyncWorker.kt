package com.opervia.example.serviceCompliance.features.operations.data.offline

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.opervia.example.serviceCompliance.app.ServiceComplianceApplication
import com.opervia.example.serviceCompliance.features.operations.domain.repository.OperatorSynchronizer

class OfflineSyncWorker(context: Context, parameters: WorkerParameters, private val synchronizer: OperatorSynchronizer) : CoroutineWorker(context, parameters) {
    constructor(context: Context, parameters: WorkerParameters) : this(context, parameters,
        (context.applicationContext as ServiceComplianceApplication).container.operatorSynchronizer)

    override suspend fun doWork(): Result {
        val userId = inputData.getLong("userId", -1)
        if (userId <= 0) return Result.failure()
        val result = synchronizer.synchronize(userId)
        return if (result.retry) Result.retry() else Result.success(workDataOf("authenticationRequired" to result.authenticationRequired))
    }
}
