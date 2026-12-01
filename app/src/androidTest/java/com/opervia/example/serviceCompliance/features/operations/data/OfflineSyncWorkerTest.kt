package com.opervia.example.serviceCompliance.features.operations.data

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.*
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.opervia.example.serviceCompliance.features.operations.data.offline.OfflineSyncWorker
import com.opervia.example.serviceCompliance.features.operations.domain.model.OfflineSyncRun
import com.opervia.example.serviceCompliance.features.operations.domain.repository.OperatorSynchronizer
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfflineSyncWorkerTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val calls = AtomicInteger()
    private var result = OfflineSyncRun()
    private lateinit var manager: WorkManager
    @Before fun setup() {
        val engine = object : OperatorSynchronizer {
            override suspend fun synchronize(userId: Long): OfflineSyncRun { assertEquals(42L,userId);calls.incrementAndGet();return result }
        }
        val factory = object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker? {
                if (workerClassName != OfflineSyncWorker::class.java.name) return null
                assertEquals(setOf("userId"),workerParameters.inputData.keyValueMap.keys)
                return OfflineSyncWorker(appContext,workerParameters,engine)
            }
        }
        WorkManagerTestInitHelper.initializeTestWorkManager(context,Configuration.Builder().setExecutor(SynchronousExecutor()).setWorkerFactory(factory).build())
        manager=WorkManager.getInstance(context)
    }
    @After fun cleanup() { manager.cancelAllWork().result.get(10,TimeUnit.SECONDS);WorkManagerTestInitHelper.closeWorkDatabase() }

    private fun waitUntil(id: UUID, predicate: (WorkInfo) -> Boolean): WorkInfo = runBlocking {
        kotlinx.coroutines.withTimeout(10000) {
            var info=requireNotNull(manager.getWorkInfoById(id).get(10,TimeUnit.SECONDS))
            while (!predicate(info)) { kotlinx.coroutines.delay(20);info=requireNotNull(manager.getWorkInfoById(id).get(10,TimeUnit.SECONDS)) }
            info
        }
    }

    @Test fun constrainedWorkWaitsForConnectivityAndCarriesNoSessionSecret() {
        val request=OneTimeWorkRequestBuilder<OfflineSyncWorker>().setInputData(workDataOf("userId" to 42L))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        manager.enqueue(request).result.get(10,TimeUnit.SECONDS)
        assertEquals(0,calls.get())
        requireNotNull(WorkManagerTestInitHelper.getTestDriver(context)).setAllConstraintsMet(request.id)
        assertEquals(WorkInfo.State.SUCCEEDED,waitUntil(request.id) { it.state.isFinished }.state)
        assertEquals(1,calls.get())
    }

    @Test fun transientFailureReturnsToTheQueueWithTheSameWorkerIdentity() {
        result=OfflineSyncRun(retry=true)
        val request=OneTimeWorkRequestBuilder<OfflineSyncWorker>().setInputData(workDataOf("userId" to 42L)).build()
        manager.enqueue(request).result.get(10,TimeUnit.SECONDS)
        val info=waitUntil(request.id) { it.runAttemptCount >= 1 && it.state==WorkInfo.State.ENQUEUED }
        assertEquals(request.id,info.id)
        assertEquals(1,calls.get())
    }

    @Test fun authenticationStopsRetriesAndLeavesTheQueueToItsOwner() {
        result=OfflineSyncRun(authenticationRequired=true)
        val request=OneTimeWorkRequestBuilder<OfflineSyncWorker>().setInputData(workDataOf("userId" to 42L)).build()
        manager.enqueue(request).result.get(10,TimeUnit.SECONDS)
        val info=waitUntil(request.id) { it.state.isFinished }
        assertTrue(info.outputData.getBoolean("authenticationRequired",false))
        assertEquals(1,calls.get())
    }
}
