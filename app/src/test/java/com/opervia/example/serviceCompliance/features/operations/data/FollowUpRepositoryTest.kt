package com.opervia.example.serviceCompliance.features.operations.data

import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveActionState
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveActionStatus
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveAttentionFile
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveAttentionUpload
import com.opervia.example.serviceCompliance.features.operations.domain.model.NotificationTypes
import com.opervia.example.serviceCompliance.features.operations.domain.model.OperationsFailure
import com.opervia.example.serviceCompliance.features.operations.domain.model.OperationsFailureKind
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

class FollowUpRepositoryTest {
    private lateinit var server: HttpServer
    private lateinit var repository: FieldRepository
    private val requests = ConcurrentLinkedQueue<Request>()
    @Volatile private var responder: (Request) -> Response = { Response(200, "application/json", "{}") }

    @Before fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val query = linkedMapOf<String, MutableList<String>>()
            exchange.requestURI.rawQuery.orEmpty().split('&').filter { it.isNotEmpty() }.forEach {
                val pair = it.split('=', limit = 2)
                val key = URLDecoder.decode(pair[0], "UTF-8")
                query.getOrPut(key) { mutableListOf() } += URLDecoder.decode(pair.getOrElse(1) { "" }, "UTF-8")
            }
            val request = Request(
                path = exchange.requestURI.path,
                method = exchange.requestMethod,
                idempotencyKey = exchange.requestHeaders.getFirst("Idempotency-Key"),
                contentType = exchange.requestHeaders.getFirst("Content-Type"),
                query = query,
                bytes = exchange.requestBody.readBytes()
            )
            requests += request
            val response = responder(request)
            exchange.responseHeaders.add("Content-Type", response.mime)
            exchange.sendResponseHeaders(response.status, response.body.toByteArray().size.toLong())
            exchange.responseBody.use { it.write(response.body.toByteArray()) }
            exchange.close()
        }
        server.start()
        repository = FieldRepository(Retrofit.Builder().baseUrl("http://127.0.0.1:${server.address.port}/")
            .addConverterFactory(GsonConverterFactory.create()).build().create(OperationsApi::class.java))
    }

    @After fun tearDown() { server.stop(0) }

    @Test fun notificationsSendRepeatableFiltersAndMapResourceAndSyncReferences() = runBlocking {
        responder = {
            Response(200, "application/json", JSONObject()
                .put("items", JSONArray()
                    .put(JSONObject("""{"id":"operator:31","type":"CORRECTIVE_ACTION_ASSIGNED",
                        "reasonCode":null,"title":"Acción asignada",
                        "resource":{"type":"CORRECTIVE_ACTION","id":77},
                        "synchronization":null,"occurredAt":"2026-12-01T12:00:00Z",
                        "createdAt":"2026-12-01T12:00:01Z","read":false,"readAt":null}"""))
                    .put(JSONObject("""{"id":"operator:32","type":"SYNC_REQUIRES_ATTENTION",
                        "reasonCode":"SYNC","title":"Revisa tu cola",
                        "resource":null,
                        "synchronization":{"clientOperationId":"op-1","operationType":"EXECUTION_SUBMIT"},
                        "occurredAt":"2026-12-01T13:00:00Z","createdAt":"2026-12-01T13:00:01Z",
                        "read":true,"readAt":"2026-12-01T14:00:00Z"}""")))
                .put("unreadCount", 1).put("nextCursor", "opaque-next")
                .put("hasMore", true).put("asOf", "2026-12-01T15:00:00Z").toString())
        }
        val page = repository.notifications(
            setOf(NotificationTypes.CORRECTIVE_ACTION_ASSIGNED, NotificationTypes.CORRECTIVE_ACTION_RETURNED),
            false, "opaque-current", 20
        )
        val request = requests.single()
        assertEquals("/api/v1/notifications", request.path)
        assertEquals("GET", request.method)
        assertEquals(
            listOf(NotificationTypes.CORRECTIVE_ACTION_ASSIGNED, NotificationTypes.CORRECTIVE_ACTION_RETURNED),
            request.query["type"]
        )
        assertEquals(listOf("false"), request.query["read"])
        assertEquals(listOf("opaque-current"), request.query["cursor"])
        assertEquals(listOf("20"), request.query["limit"])
        assertEquals("operator:31", page.items.first().id)
        assertEquals(77L, page.items.first().resource?.id)
        assertEquals("CORRECTIVE_ACTION", page.items.first().resource?.type)
        assertEquals("op-1", page.items[1].synchronization?.clientOperationId)
        assertEquals("EXECUTION_SUBMIT", page.items[1].synchronization?.operationType)
        assertEquals(1L, page.unreadCount)
        assertEquals("opaque-next", page.nextCursor)
        assertTrue(page.hasMore)
        assertEquals("2026-12-01T15:00:00Z", page.asOf)
    }

    @Test fun notificationPaginationRejectsMissingOrRepeatedCursor() = runBlocking {
        responder = {
            Response(200, "application/json", JSONObject()
                .put("items", JSONArray()).put("unreadCount", 0)
                .put("nextCursor", JSONObject.NULL).put("hasMore", true)
                .put("asOf", "2026-12-01T15:00:00Z").toString())
        }
        try { repository.notifications(cursor = null); fail("Falta el cursor siguiente") }
        catch (_: IllegalArgumentException) { }

        responder = {
            Response(200, "application/json", JSONObject()
                .put("items", JSONArray()).put("unreadCount", 0)
                .put("nextCursor", "same-cursor").put("hasMore", true)
                .put("asOf", "2026-12-01T15:00:00Z").toString())
        }
        try { repository.notifications(cursor = "same-cursor"); fail("El cursor no debe repetirse") }
        catch (_: IllegalArgumentException) { }
    }

    @Test fun notificationReadUsesPatchAndMapsServerState() = runBlocking {
        responder = {
            Response(200, "application/json",
                """{"id":"operator:31","read":true,"readAt":"2026-12-01T16:00:00Z"}""")
        }
        val result = repository.setNotificationRead("operator:31", true)
        val request = requests.single()
        assertEquals("PATCH", request.method)
        assertTrue(request.path.endsWith("/api/v1/notifications/operator:31"))
        assertEquals("""{"read":true}""", String(request.bytes, Charsets.UTF_8))
        assertEquals("operator:31", result.id)
        assertTrue(result.read)
        assertEquals("2026-12-01T16:00:00Z", result.readAt)
    }

    @Test fun correctiveActionMapsStateStatusVersionAndEvents() = runBlocking {
        responder = {
            Response(200, "application/json", JSONObject("""{"id":77,"caseId":10,
                "sourceComplianceResultId":5,"assigneeId":8,"description":"Corregir señalización",
                "targetDate":"2026-12-10","timezone":"America/Lima","state":"RETURNED",
                "status":"OVERDUE","version":3,"createdAt":"2026-12-01T12:00:00Z",
                "updatedAt":"2026-12-02T12:00:00Z","closedAt":null,
                "events":[{"id":2,"actionVersion":3,"fromState":"ATTENTION_SUBMITTED",
                "toState":"RETURNED","actorId":4,"reason":"Falta una foto",
                "occurredAt":"2026-12-02T12:00:00Z"},
                {"id":1,"actionVersion":1,"fromState":null,"toState":"ASSIGNED",
                "actorId":4,"reason":null,"occurredAt":"2026-12-01T12:00:00Z"}]}""").toString())
        }
        val action = repository.correctiveAction(77)
        assertEquals("/api/v1/corrective-actions/77", requests.single().path)
        assertEquals(CorrectiveActionState.RETURNED, action.state)
        assertEquals(CorrectiveActionStatus.OVERDUE, action.status)
        assertEquals(3L, action.version)
        assertTrue(action.canSubmitAttention)
        assertEquals(listOf(1L, 2L), action.events.map { it.id })
        assertEquals(CorrectiveActionState.ASSIGNED, action.events.first().toState)
        assertEquals(CorrectiveActionState.RETURNED, action.events.last().toState)
        assertEquals("Falta una foto", action.events.last().reason)
    }

    @Test fun assignedCorrectivesUseTheirOwnPagedContractWithoutNotifications() = runBlocking {
        responder = {
            Response(200, "application/json", """{"items":[{"id":77,"caseId":10,
                "sourceComplianceResultId":5,"assigneeId":8,"description":"Trabajo asignado",
                "targetDate":"2026-12-10","timezone":"America/Lima","state":"ASSIGNED",
                "status":"ASSIGNED","version":0,"createdAt":"2026-12-01T12:00:00Z",
                "events":[]}],"nextCursor":"next","hasMore":true,"asOf":"2026-12-03T12:00:00Z"}""")
        }
        val page = repository.assignedCorrectiveActions(cursor = "previous", limit = 10)
        assertEquals("/api/v1/corrective-actions", requests.single().path)
        assertEquals(listOf("previous"), requests.single().query["cursor"])
        assertEquals(listOf("10"), requests.single().query["limit"])
        assertEquals(77L, page.items.single().id)
        assertEquals("next", page.nextCursor)
        assertTrue(page.hasMore)
        try {
            repository.assignedCorrectiveActions(cursor = "next")
            fail("No debe aceptar un cursor repetido")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun correctiveSubmissionsAreSortedByNumberAndEvidenceOrder() = runBlocking {
        responder = {
            Response(200, "application/json", JSONArray()
                .put(submission(2, 2))
                .put(submission(1, 1)).toString())
        }
        val submissions = repository.correctiveSubmissions(77)
        assertEquals("/api/v1/corrective-actions/77/attention-submissions", requests.single().path)
        assertEquals(listOf(1, 2), submissions.map { it.submissionNumber })
        assertEquals(listOf(1L, 2L), submissions.first().evidence.map { it.id })
        assertEquals("image/jpeg", submissions.first().evidence.first().contentType)
    }

    @Test fun attentionSubmissionSendsIdempotencyCommandAndFiles() = runBlocking {
        responder = {
            Response(201, "application/json", submission(1, 1).toString())
        }
        val upload = CorrectiveAttentionUpload(
            idempotencyKey = "ca-stable-key-01",
            expectedVersion = 3,
            details = "  Se corrigió la señalización  ",
            files = listOf(
                CorrectiveAttentionFile(byteArrayOf(0xff.toByte(), 0xd8.toByte(), 1), "image/jpeg", "2026-12-02T12:00:00Z"),
                CorrectiveAttentionFile(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47), "image/png", "2026-12-02T12:00:05Z")
            )
        )
        val submission = repository.submitCorrectiveAttention(77, upload)
        val request = requests.single()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/corrective-actions/77/attention-submissions", request.path)
        assertEquals("ca-stable-key-01", request.idempotencyKey)
        val raw = String(request.bytes, Charsets.UTF_8)
        assertTrue(raw.contains("name=\"command\""))
        assertTrue(raw.contains("name=\"files\"; filename=\"corrective-1.jpg\""))
        assertTrue(raw.contains("name=\"files\"; filename=\"corrective-2.png\""))
        assertTrue(raw.contains("Content-Type: image/jpeg"))
        assertTrue(raw.contains("Content-Type: image/png"))
        val command = commandJson(raw)
        assertEquals(3L, command.getLong("expectedVersion"))
        assertEquals("Se corrigió la señalización", command.getString("details"))
        assertEquals(
            listOf("2026-12-02T12:00:00Z", "2026-12-02T12:00:05Z"),
            command.getJSONArray("capturedAt").let { values -> (0 until values.length()).map(values::getString) }
        )
        assertEquals(1, submission.submissionNumber)
    }

    @Test fun attentionSubmissionValidatesBeforeAnyRequest() = runBlocking {
        val validFile = CorrectiveAttentionFile(byteArrayOf(1), "image/jpeg", "2026-12-02T12:00:00Z")
        suspend fun expectInvalid(upload: CorrectiveAttentionUpload) {
            try { repository.submitCorrectiveAttention(77, upload); fail("Envío inválido") }
            catch (_: IllegalArgumentException) { }
        }
        expectInvalid(CorrectiveAttentionUpload("ca-key-0001", 1, "Detalle", emptyList()))
        expectInvalid(CorrectiveAttentionUpload("ca-key-0001", 1, "   ", listOf(validFile)))
        expectInvalid(CorrectiveAttentionUpload("ca-key-0001", 1, "Detalle",
            listOf(validFile.copy(contentType = "image/gif"))))
        expectInvalid(CorrectiveAttentionUpload("ca-key-0001", 1, "Detalle",
            listOf(validFile.copy(bytes = ByteArray(0)))))
        assertTrue(requests.isEmpty())
    }

    @Test fun correctiveEvidenceContentRequiresAnImageAndMapsBytes() = runBlocking {
        responder = { Response(200, "image/png", "PNG") }
        val photo = repository.correctiveEvidenceContent(77, 901)
        assertEquals("/api/v1/corrective-actions/77/evidence/901/content", requests.single().path)
        assertEquals("image/png", photo.contentType)
        assertEquals("PNG", String(photo.bytes, Charsets.UTF_8))

        responder = { Response(200, "text/html", "<html>Error</html>") }
        try { repository.correctiveEvidenceContent(77, 901); fail("HTML no es evidencia") }
        catch (_: OperationsFailure) { }

        responder = { Response(403, "application/json", """{"code":"ACCESS_DENIED","message":"No autorizado"}""") }
        try { repository.correctiveEvidenceContent(77, 901); fail("Debe respetar autorización") }
        catch (error: OperationsFailure) { assertEquals(OperationsFailureKind.FORBIDDEN, error.kind) }
    }

    private fun submission(number: Int, version: Long): JSONObject = JSONObject()
        .put("id", 900 + number).put("correctiveActionId", 77)
        .put("submissionNumber", number).put("actionVersion", version)
        .put("details", "Trabajo realizado $number")
        .put("submittedAt", "2026-12-0${number}T12:00:00Z")
        .put("evidence", JSONArray()
            .put(JSONObject().put("id", 2).put("order", 2).put("contentType", "image/png")
                .put("fileSize", 20).put("checksum", "b").put("capturedAt", "2026-12-02T12:00:00Z")
                .put("createdAt", "2026-12-02T12:00:01Z")
                .put("contentPath", "/api/v1/corrective-actions/77/evidence/2/content"))
            .put(JSONObject().put("id", 1).put("order", 1).put("contentType", "image/jpeg")
                .put("fileSize", 10).put("checksum", "a").put("capturedAt", "2026-12-02T11:00:00Z")
                .put("createdAt", "2026-12-02T12:00:01Z")
                .put("contentPath", "/api/v1/corrective-actions/77/evidence/1/content")))

    private fun commandJson(raw: String): JSONObject {
        val commandPart = raw.substringAfter("name=\"command\"").substringAfter("\r\n\r\n")
        return JSONObject(commandPart.substringBefore("\r\n--"))
    }

    private data class Request(
        val path: String,
        val method: String,
        val idempotencyKey: String?,
        val contentType: String?,
        val query: Map<String, List<String>>,
        val bytes: ByteArray
    )

    private data class Response(val status: Int, val mime: String, val body: String)
}
