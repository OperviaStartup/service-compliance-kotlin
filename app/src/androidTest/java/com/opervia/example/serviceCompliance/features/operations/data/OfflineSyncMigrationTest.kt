package com.opervia.example.serviceCompliance.features.operations.data

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.Gson
import com.opervia.example.serviceCompliance.features.operations.data.offline.*
import com.opervia.example.serviceCompliance.features.operations.domain.model.*
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfflineSyncMigrationTest {
    @Test fun upgradingPopulatedVersionOnePreservesOperationsDependenciesFilesAndOwnerIsolation() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "offline-sync-migration-test-${UUID.randomUUID()}.db"
        val start = OfflineOperation(OfflineOperationType.START_EXECUTION, obligationId = 120)
        val photo = OfflineOperation(OfflineOperationType.ATTACH_EVIDENCE, executionRef = start.clientOperationId,
            photoRequirementId = 801, expectedVersion = 0, fileKey = "photo.png", capturedAt = "2026-12-01T15:00:00Z")
        val file = OfflineFileReference("user-42/obligation-120/${UUID.randomUUID()}.jpg", EvidenceType.PHOTO, "image/png", "a".repeat(64), 100)
        val gson = Gson()
        val old = SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name), null)
        // DDL del esquema 1 exportado; no utiliza una base o archivos del usuario.
        old.execSQL("CREATE TABLE offline_operations (sequence INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, userId INTEGER NOT NULL, obligationId INTEGER NOT NULL, clientOperationId TEXT NOT NULL, type TEXT NOT NULL, payloadJson TEXT NOT NULL, fileJson TEXT, queuedAt TEXT NOT NULL)")
        old.execSQL("CREATE UNIQUE INDEX index_offline_operations_userId_clientOperationId ON offline_operations(userId,clientOperationId)")
        old.execSQL("CREATE INDEX index_offline_operations_userId_obligationId_sequence ON offline_operations(userId,obligationId,sequence)")
        old.execSQL("CREATE TABLE offline_operation_dependencies (userId INTEGER NOT NULL, operationId TEXT NOT NULL, dependencyId TEXT NOT NULL, PRIMARY KEY(userId,operationId,dependencyId), FOREIGN KEY(userId,operationId) REFERENCES offline_operations(userId,clientOperationId) ON UPDATE NO ACTION ON DELETE NO ACTION, FOREIGN KEY(userId,dependencyId) REFERENCES offline_operations(userId,clientOperationId) ON UPDATE NO ACTION ON DELETE NO ACTION)")
        old.execSQL("CREATE INDEX index_offline_operation_dependencies_userId_dependencyId ON offline_operation_dependencies(userId,dependencyId)")
        old.execSQL("INSERT INTO offline_operations(userId,obligationId,clientOperationId,type,payloadJson,fileJson,queuedAt) VALUES(?,?,?,?,?,?,?)",
            arrayOf<Any?>(42,120,start.clientOperationId.toString(),start.type.name,gson.toJson(start),null,"2026-12-01T15:00:00Z"))
        old.execSQL("INSERT INTO offline_operations(userId,obligationId,clientOperationId,type,payloadJson,fileJson,queuedAt) VALUES(?,?,?,?,?,?,?)",
            arrayOf<Any?>(42,120,photo.clientOperationId.toString(),photo.type.name,gson.toJson(photo),gson.toJson(file),"2026-12-01T15:01:00Z"))
        old.execSQL("INSERT INTO offline_operation_dependencies VALUES(?,?,?)", arrayOf<Any?>(42,photo.clientOperationId.toString(),start.clientOperationId.toString()))
        old.version = 1; old.close()
        val database = Room.databaseBuilder(context, OfflineQueueDatabase::class.java, name).addMigrations(OfflineQueueDatabase.MIGRATION_1_2).build()
        try {
            val store = RoomOfflineOperationStore(database)
            val restored = store.operations(42,120)
            assertEquals(listOf(start,photo),restored.map { it.operation })
            assertEquals(file,restored.last().file)
            assertTrue(store.receipts(42).isEmpty())
            assertTrue(store.operations(43).isEmpty())
            assertEquals(2,database.openHelper.readableDatabase.version)
            database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM offline_operation_dependencies").use {
                assertTrue(it.moveToFirst());assertEquals(1,it.getInt(0))
            }
        } finally {
            database.close();check(name.startsWith("offline-sync-migration-test-"));context.deleteDatabase(name)
        }
    }
}
