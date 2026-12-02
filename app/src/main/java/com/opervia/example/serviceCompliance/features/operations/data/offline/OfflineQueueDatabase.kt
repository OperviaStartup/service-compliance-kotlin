package com.opervia.example.serviceCompliance.features.operations.data.offline

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(entities = [OfflineOperationEntity::class, OfflineDependencyEntity::class, OfflineSyncReceiptEntity::class], version = 2, exportSchema = true)
internal abstract class OfflineQueueDatabase : RoomDatabase() {
    abstract fun operations(): OfflineOperationDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS offline_sync_receipts (userId INTEGER NOT NULL, operationId TEXT NOT NULL, outcome TEXT NOT NULL, code TEXT NOT NULL, resourceType TEXT, resourceId INTEGER, currentVersion INTEGER, updatedAt TEXT NOT NULL, reconciled INTEGER NOT NULL, PRIMARY KEY(userId, operationId), FOREIGN KEY(userId, operationId) REFERENCES offline_operations(userId, clientOperationId) ON UPDATE NO ACTION ON DELETE NO ACTION)")
            }
        }
        @Volatile private var instance: OfflineQueueDatabase? = null

        fun getInstance(context: Context): OfflineQueueDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, OfflineQueueDatabase::class.java,
                "operator-offline-queue.db").addMigrations(MIGRATION_1_2).build().also { instance = it }
        }
    }
}
