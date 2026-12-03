package com.opervia.example.serviceCompliance.features.operations.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveAttentionDraft
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveAttentionPhoto
import com.opervia.example.serviceCompliance.features.operations.domain.model.PendingCorrectiveAttention
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CorrectiveAttentionPersistenceTest {
    @get:Rule val temporary = TemporaryFolder(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)
    private val jobs = mutableListOf<Job>()

    private fun store(): LocalCorrectiveAttentionStore {
        val job = SupervisorJob().also(jobs::add)
        return LocalCorrectiveAttentionStore(PreferenceDataStoreFactory.create(
            scope = CoroutineScope(Dispatchers.IO + job),
            produceFile = { temporary.root.resolve("attention.preferences_pb") }
        ))
    }

    private suspend fun closeStores() {
        jobs.forEach { it.cancelAndJoin() }
        jobs.clear()
    }

    @After fun tearDown() = runBlocking { closeStores() }

    @Test fun uncertainAttentionSurvivesReopeningWithTheSameIdentityAndAccountScope() = runBlocking {
        val photo = CorrectiveAttentionPhoto("capture.jpg", "image/jpeg", "a".repeat(64),
            "2026-12-03T12:00:00Z", 120)
        val draft = CorrectiveAttentionDraft("Trabajo realizado", listOf(photo))
        val pending = PendingCorrectiveAttention("ca-persistent-attempt", 3, draft.details, draft.photos)
        val initial = store()
        initial.saveDraft(8, 77, draft)
        initial.savePending(8, 77, pending)
        closeStores()

        val reopened = store()
        assertEquals(draft, reopened.draft(8, 77))
        assertEquals(pending, reopened.pending(8, 77))
        assertNull(reopened.pending(9, 77))
        assertNull(reopened.pending(8, 78))
        assertNull(reopened.draft(9, 77))
        reopened.clearDraft(8, 77)
        assertEquals(pending, reopened.pending(8, 77))
        reopened.clearPending(8, 77)
        closeStores()
        assertNull(store().pending(8, 77))
    }

    @Test fun rejectedFileReferencesCannotEscapeThePrivateAccountDirectory() {
        val files = LocalCorrectiveEvidenceFiles(temporary.newFolder("photos"))
        val first = files.create(8, 77)
        assertNotEquals(files.file(8, 77, first), files.file(9, 77, first))
        for (name in listOf("../capture.jpg", "/capture.jpg", "nested/capture.jpg")) {
            try {
                files.file(8, 77, name)
                fail("Debe rechazar una referencia fuera del directorio privado")
            } catch (_: IllegalArgumentException) {
                // El archivo nunca se resuelve fuera de su cuenta y acción.
            }
        }
    }
}
