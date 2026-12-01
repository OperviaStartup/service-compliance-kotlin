package com.opervia.example.serviceCompliance.features.operations.data

import com.opervia.example.serviceCompliance.core.session.UserSession
import com.opervia.example.serviceCompliance.features.operations.PhotoTestData
import com.opervia.example.serviceCompliance.features.operations.data.offline.*
import com.opervia.example.serviceCompliance.features.operations.domain.model.*
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*

class OfflineSyncRemoteTest {
    private lateinit var server: HttpServer
    private lateinit var remote: OfflineSyncRemote
    private var session: UserSession? = UserSession("test-access", "test-refresh", 42, "Operario", "test@example.test", null, "OPERATOR")
    private var requests = 0
    private var body = ""
    private var authorization: String? = null
    private var status = 200
    private lateinit var batch: OfflineSyncBatch

    @Before fun setup() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/v1/sync/batches") { exchange ->
            requests++; authorization = exchange.requestHeaders.getFirst("Authorization")
            body = exchange.requestBody.readBytes().toString(Charsets.ISO_8859_1)
            val response = JSONObject().put("batchId", batch.batchId.toString()).put("items", org.json.JSONArray().put(
                JSONObject().put("clientOperationId", batch.items.single().clientOperationId.toString()).put("outcome", "SYNCED")
                    .put("code", "SYNCED").put("resourceType", "EVIDENCE").put("resourceId", 901).put("currentVersion", 3)))
                .toString().toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(status, response.size.toLong()); exchange.responseBody.use { it.write(response) }
        }
        server.start()
        remote = OfflineSyncRemote("http://127.0.0.1:${server.address.port}/", 42) { session }
        batch = OfflineSyncBatch(UUID.randomUUID(), listOf(OfflineOperation(OfflineOperationType.ATTACH_EVIDENCE,
            executionId = 310, photoRequirementId = 801, capturedAt = "2026-12-01T15:01:02.123Z", expectedVersion = 2, fileKey = "original.png")))
    }
    @After fun cleanup() { server.stop(0) }

    @Test fun sendsBinaryMultipartAndTheOriginalManifestUsingOnlyTheOwnerSession() = runBlocking {
        val response = remote.send(batch, listOf(OfflineSyncFile("original.png", "image/png", PhotoTestData.png)))
        assertEquals(1, requests)
        assertEquals("Bearer test-access", authorization)
        assertTrue(body.contains("name=\"manifest\""))
        assertTrue(body.contains("name=\"files\"; filename=\"original.png\""))
        assertTrue(body.contains("\"photoRequirementId\":801"))
        assertTrue(body.contains("2026-12-01T15:01:02.123Z"))
        assertTrue(body.contains(PhotoTestData.png.toString(Charsets.ISO_8859_1)))
        assertFalse(body.contains("field-photos"))
        assertEquals(901L, response.items.single().resourceId)
    }

    @Test fun accountSwitchLogoutAndOtherRolesPreventTheHttpRequest() = runBlocking {
        val original = requireNotNull(session)
        for (current in listOf(original.copy(userId = 43), original.copy(role = "SUPERVISOR"), null)) {
            session = current
            try { remote.send(batch, emptyList()); fail("No transmitir la cola con otra identidad") }
            catch (_: OfflineAuthenticationRequired) { }
        }
        assertEquals(0, requests)
    }

    @Test fun unauthorizedResponsesRequireAuthenticationAndNeverBecomeSyncedResults() = runBlocking {
        status = 401
        try { remote.send(batch, emptyList()); fail("No aceptar un fallo de autorización") }
        catch (_: OfflineAuthenticationRequired) { }
        assertEquals(1, requests)
    }

    @Test fun renewedTokenIsReadForTheNextRequestOfTheSameOwner() = runBlocking {
        remote.send(batch,emptyList())
        session=requireNotNull(session).copy(accessToken="test-renewed-access")
        remote.send(batch,emptyList())
        assertEquals("Bearer test-renewed-access",authorization)
        assertEquals(2,requests)
    }
}
