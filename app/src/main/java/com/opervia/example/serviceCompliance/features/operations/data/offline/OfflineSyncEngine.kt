package com.opervia.example.serviceCompliance.features.operations.data.offline

import com.opervia.example.serviceCompliance.features.operations.domain.model.*
import com.opervia.example.serviceCompliance.features.operations.domain.repository.*
import java.io.IOException
import java.time.Clock
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import retrofit2.HttpException

internal data class OfflineSyncConnection(val transport: OfflineSyncTransport, val repository: OperationsRepository)
private class InvalidSyncFile(val operationId: UUID) : IOException()

/** Un único consumidor comparte la exclusión entre WorkManager y el botón de sincronización. */
internal class OfflineSyncEngine(private val queue: OfflineOperationStore, private val sync: OfflineSyncStore,
    private val cache: FieldOperationsStore, private val files: PhotoFiles,
    private val connection: (Long) -> OfflineSyncConnection, private val isCurrentUser: (Long) -> Boolean,
    private val clock: Clock = Clock.systemUTC(), private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val validateSession: suspend (Long) -> Boolean = { isCurrentUser(it) }) : OperatorSynchronizer {
    private val mutex = Mutex()

    override suspend fun synchronize(userId: Long): OfflineSyncRun = mutex.withLock {
        if (!isCurrentUser(userId)) return@withLock OfflineSyncRun(authenticationRequired = true)
        try {
            if (queue.operations(userId).isEmpty()) return@withLock OfflineSyncRun()
            if (!validateSession(userId)) return@withLock OfflineSyncRun(authenticationRequired = true)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            if ((error as? HttpException)?.code() in setOf(401, 403)) return@withLock OfflineSyncRun(authenticationRequired = true)
            return@withLock OfflineSyncRun(retry = true)
        }
        val remote = connection(userId)
        var retry = false
        var batches = 0
        var renewedAfterUnauthorizedResponse = false
        try {
            val obligationIds = queue.operations(userId).map { it.obligationId }.distinct()
            for (obligationId in obligationIds) {
                while (true) {
                    checkAccount(userId)
                    val rows = queue.operations(userId, obligationId)
                    if (rows.isEmpty()) break
                    if (rows.all { it.sync?.outcome == OfflineSyncOutcome.SYNCED }) {
                        reconcile(userId, obligationId, rows, remote.repository)
                        break
                    }
                    val selected = OfflineBatchPlanner.select(rows, sync.receipts(userId))
                    if (selected.isEmpty()) break
                    if (++batches > 20) return@withLock OfflineSyncRun(retry = true)
                    val attachments = try { attachments(userId, obligationId, selected) }
                    catch (invalid: InvalidSyncFile) {
                        sync.recordResults(userId, listOf(OfflineSyncItemResult(invalid.operationId,
                            OfflineSyncOutcome.REQUIRES_ATTENTION, "LOCAL_FILE_INVALID")))
                        break
                    }
                    val batch = OfflineBatchPlanner.batch(userId, selected)
                    sync.beginAttempt(userId, selected.map { it.operation.clientOperationId })
                    val response = try {
                        checkAccount(userId)
                        remote.transport.send(batch, attachments).also { OfflineBatchPlanner.validate(batch, it) }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (error: Exception) {
                        checkAccount(userId)
                        val authentication = error is OfflineAuthenticationRequired || (error as? HttpException)?.code() in setOf(401, 403)
                        val rejected = error is HttpException && error.code() in 400..499 && error.code() !in setOf(401, 403, 408, 429)
                        val code = when {
                            authentication -> "LOCAL_AUTH_REQUIRED"
                            rejected -> "LOCAL_HTTP_REJECTED"
                            error is IOException -> "LOCAL_CONNECTION_ERROR"
                            else -> "LOCAL_RESPONSE_UNCONFIRMED"
                        }
                        sync.recordResults(userId, selected.map { OfflineSyncItemResult(it.operation.clientOperationId,
                            if (rejected) OfflineSyncOutcome.REQUIRES_ATTENTION else OfflineSyncOutcome.RETRYABLE, code) })
                        if (authentication && !renewedAfterUnauthorizedResponse) {
                            renewedAfterUnauthorizedResponse = true
                            if (validateSession(userId)) continue
                        }
                        if (authentication) return@withLock OfflineSyncRun(authenticationRequired = true)
                        if (rejected) break
                        return@withLock OfflineSyncRun(retry = true)
                    }
                    checkAccount(userId)
                    sync.recordResults(userId, response.items)
                    if (response.items.any { it.outcome == OfflineSyncOutcome.RETRYABLE }) { retry = true; break }
                    if (response.items.any { it.outcome == OfflineSyncOutcome.REQUIRES_ATTENTION }) break
                }
            }
            OfflineSyncRun(retry = retry)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            val failure = error as? OperationsFailure
            if (error is OfflineAuthenticationRequired || failure?.cause is OfflineAuthenticationRequired || failure?.kind in setOf(OperationsFailureKind.UNAUTHENTICATED, OperationsFailureKind.FORBIDDEN))
                OfflineSyncRun(authenticationRequired = true)
            else OfflineSyncRun(retry = true)
        }
    }

    private fun checkAccount(userId: Long) { if (!isCurrentUser(userId)) throw OfflineAuthenticationRequired() }

    private suspend fun attachments(userId: Long, obligationId: Long, rows: List<QueuedOfflineOperation>): List<OfflineSyncFile> = withContext(ioDispatcher) {
        rows.filter { it.file != null }.map { row ->
            try {
                val reference = requireNotNull(row.file)
                reference.validate(userId)
                val operation = row.operation
                val name = reference.relativePath.substringAfterLast('/')
                require(reference.relativePath == "user-$userId/obligation-$obligationId/$name")
                val draft = PhotoDraft(operation.executionId, requireNotNull(operation.photoRequirementId ?: operation.evidenceRequirementId),
                    if (operation.photoRequirementId != null) PhotoKind.PHOTO_REQUIREMENT else PhotoKind.EVIDENCE_REQUIREMENT,
                    name, "offline-${operation.clientOperationId}", capturedAt = operation.capturedAt, obligationId = obligationId)
                val image = files.inspect(userId, draft)
                require(image.checksum == reference.checksum && image.contentType == reference.contentType && image.bytes.size.toLong() == reference.byteCount)
                OfflineSyncFile(requireNotNull(operation.fileKey), image.contentType, image.bytes)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { throw InvalidSyncFile(row.operation.clientOperationId) }
        }
    }

    private suspend fun reconcile(userId: Long, obligationId: Long, rows: List<QueuedOfflineOperation>, repository: OperationsRepository) {
        val detail = repository.obligationDetail(obligationId)
        val flow = requireNotNull(repository.currentExecution(obligationId))
        checkAccount(userId)
        require(detail.obligation.id == obligationId && flow.obligationId == obligationId && flow.operatorId == userId)
        val executionIds = rows.mapNotNull { row -> row.operation.executionId ?: row.sync?.takeIf { it.resourceType == "EXECUTION" }?.resourceId }.distinct()
        require(executionIds == listOf(flow.id))
        require(flow.version >= rows.mapNotNull { it.sync?.currentVersion }.maxOrNull()!!)
        rows.forEach { row ->
            val item = row.operation
            if (item.type == OfflineOperationType.ATTACH_EVIDENCE) {
                val evidenceId = row.sync?.resourceId
                require(if (item.photoRequirementId != null) flow.photoRequirements.any { it.id == item.photoRequirementId && it.evidenceId == evidenceId }
                    else flow.evidenceRequirements.any { it.id == item.evidenceRequirementId && it.evidence.any { evidence -> evidence.id == evidenceId } })
            }
            if (item.type == OfflineOperationType.REPORT_EXCEPTION) require(flow.exceptions.any {
                it.id == row.sync?.resourceId && it.operationId == item.clientOperationId.toString()
            })
        }
        if (rows.any { it.operation.type == OfflineOperationType.SUBMIT_EXECUTION }) require(flow.state == ExecutionState.SUBMITTED)
        cache.saveSynchronizedDetail(userId, CachedObligationDetail(userId, detail, flow, clock.instant().toString()))
        checkAccount(userId)
        sync.reconcile(userId, obligationId, rows.map { it.operation.clientOperationId })
    }
}
