package com.opervia.example.serviceCompliance.features.operations.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.google.gson.Gson
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveAttentionDraft
import com.opervia.example.serviceCompliance.features.operations.domain.model.PendingCorrectiveAttention
import com.opervia.example.serviceCompliance.features.operations.domain.repository.CorrectiveAttentionStore
import kotlinx.coroutines.flow.first

private val Context.correctiveAttentionDataStore by preferencesDataStore(name = "corrective_attention")

/** Conserva borradores y envíos inciertos por cuenta y acción, sin mezclarlos con la cola offline. */
internal class LocalCorrectiveAttentionStore(
    private val dataStore: DataStore<Preferences>,
    private val gson: Gson = Gson()
) : CorrectiveAttentionStore {
    constructor(context: Context) : this(context.applicationContext.correctiveAttentionDataStore)

    override suspend fun draft(userId: Long, actionId: Long): CorrectiveAttentionDraft? =
        dataStore.data.first()[draftKey(userId, actionId)]?.let { gson.fromJson(it, CorrectiveAttentionDraft::class.java) }

    override suspend fun saveDraft(userId: Long, actionId: Long, draft: CorrectiveAttentionDraft) {
        require(userId > 0 && actionId > 0)
        dataStore.edit { it[draftKey(userId, actionId)] = gson.toJson(draft) }
    }

    override suspend fun clearDraft(userId: Long, actionId: Long) {
        dataStore.edit { it.remove(draftKey(userId, actionId)) }
    }

    override suspend fun pending(userId: Long, actionId: Long): PendingCorrectiveAttention? =
        dataStore.data.first()[pendingKey(userId, actionId)]?.let {
            gson.fromJson(it, PendingCorrectiveAttention::class.java)
        }

    override suspend fun savePending(userId: Long, actionId: Long, pending: PendingCorrectiveAttention) {
        require(userId > 0 && actionId > 0 && pending.expectedVersion >= 0)
        dataStore.edit { it[pendingKey(userId, actionId)] = gson.toJson(pending) }
    }

    override suspend fun clearPending(userId: Long, actionId: Long) {
        dataStore.edit { it.remove(pendingKey(userId, actionId)) }
    }

    private fun draftKey(userId: Long, actionId: Long) =
        stringPreferencesKey("corrective_draft_${userId}_${actionId}")

    private fun pendingKey(userId: Long, actionId: Long) =
        stringPreferencesKey("corrective_pending_${userId}_${actionId}")
}
