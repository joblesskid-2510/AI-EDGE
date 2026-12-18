package com.example.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface AegisDao {
    // Command History
    @Query("SELECT * FROM command_history ORDER BY timestampMs DESC LIMIT :limit")
    fun observeHistory(limit: Int = 200): Flow<List<CommandHistoryEntity>>

    @Query("SELECT * FROM command_history WHERE timestampMs >= :sinceMs ORDER BY timestampMs DESC")
    suspend fun getHistorySince(sinceMs: Long): List<CommandHistoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHistory(entry: CommandHistoryEntity): Long

    @Query("DELETE FROM command_history WHERE id = :id")
    suspend fun deleteHistoryItem(id: Long)

    @Query("DELETE FROM command_history WHERE timestampMs < :cutoffMs")
    suspend fun pruneHistoryOlderThan(cutoffMs: Long)

    @Query("DELETE FROM command_history")
    suspend fun clearHistory()

    // App Policies
    @Query("SELECT * FROM app_policies ORDER BY appName COLLATE NOCASE ASC")
    fun observeAppPolicies(): Flow<List<AppPolicyEntity>>

    @Query("SELECT * FROM app_policies")
    suspend fun getAllAppPolicies(): List<AppPolicyEntity>

    @Query("SELECT * FROM app_policies WHERE packageName = :packageName LIMIT 1")
    suspend fun getAppPolicy(packageName: String): AppPolicyEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAppPolicy(policy: AppPolicyEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAppPoliciesIfMissing(policies: List<AppPolicyEntity>)

    // Routines
    @Query("SELECT * FROM routines ORDER BY isPredefined DESC, name COLLATE NOCASE ASC")
    fun observeRoutines(): Flow<List<RoutineEntity>>

    @Query("SELECT * FROM routines")
    suspend fun getAllRoutines(): List<RoutineEntity>

    @Query("SELECT COUNT(*) FROM routines")
    suspend fun countRoutines(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRoutine(routine: RoutineEntity): Long

    @Update
    suspend fun updateRoutine(routine: RoutineEntity)

    @Query("DELETE FROM routines WHERE id = :id")
    suspend fun deleteRoutine(id: Long)

    // Shortcuts
    @Query("SELECT * FROM shortcuts ORDER BY createdAtMs DESC")
    fun observeShortcuts(): Flow<List<ShortcutEntity>>

    @Query("SELECT * FROM shortcuts")
    suspend fun getAllShortcuts(): List<ShortcutEntity>

    @Query("SELECT COUNT(*) FROM shortcuts")
    suspend fun countShortcuts(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertShortcut(shortcut: ShortcutEntity): Long

    @Query("DELETE FROM shortcuts WHERE id = :id")
    suspend fun deleteShortcut(id: Long)

    @Query("DELETE FROM shortcuts")
    suspend fun clearShortcuts()

    // Private Notes
    @Query("SELECT * FROM private_notes ORDER BY updatedAtMs DESC")
    fun observeNotes(): Flow<List<PrivateNoteEntity>>

    @Query("SELECT * FROM private_notes ORDER BY updatedAtMs DESC")
    suspend fun getAllNotes(): List<PrivateNoteEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertNote(note: PrivateNoteEntity): Long

    @Query("DELETE FROM private_notes WHERE id = :id")
    suspend fun deleteNote(id: Long)

    @Query("DELETE FROM private_notes")
    suspend fun clearNotes()

    // Reminders
    @Query("SELECT * FROM reminders ORDER BY isCompleted ASC, triggerAtMs ASC")
    fun observeReminders(): Flow<List<ReminderEntity>>

    @Query("SELECT * FROM reminders WHERE isCompleted = 0 ORDER BY triggerAtMs ASC")
    suspend fun getActiveReminders(): List<ReminderEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertReminder(reminder: ReminderEntity): Long

    @Query("UPDATE reminders SET isCompleted = :completed WHERE id = :id")
    suspend fun setReminderCompleted(id: Long, completed: Boolean)

    @Query("DELETE FROM reminders WHERE id = :id")
    suspend fun deleteReminder(id: Long)

    @Query("DELETE FROM reminders")
    suspend fun clearReminders()

    // Local Models
    @Query("SELECT * FROM local_models ORDER BY isActive DESC, category ASC, displayName ASC")
    fun observeLocalModels(): Flow<List<LocalModelEntity>>

    @Query("SELECT * FROM local_models")
    suspend fun getAllLocalModels(): List<LocalModelEntity>

    @Query("SELECT COUNT(*) FROM local_models")
    suspend fun countLocalModels(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLocalModel(model: LocalModelEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertModelsIfMissing(models: List<LocalModelEntity>)

    @Query("UPDATE local_models SET isActive = CASE WHEN id = :modelId THEN 1 ELSE 0 END WHERE category = :category")
    suspend fun setActiveModelForCategory(category: String, modelId: String)

    @Query("DELETE FROM local_models WHERE id = :id")
    suspend fun deleteLocalModel(id: String)

    // Conversation Memory Messages
    @Query("SELECT * FROM (SELECT * FROM conversation_messages WHERE sessionId = :sessionId ORDER BY id DESC LIMIT :limit) ORDER BY id ASC")
    suspend fun getRecentConversationMessages(sessionId: String, limit: Int): List<ConversationMessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertConversationMessage(message: ConversationMessageEntity): Long

    @Query("DELETE FROM conversation_messages WHERE sessionId = :sessionId")
    suspend fun deleteConversationMessagesForSession(sessionId: String)

    @Query("DELETE FROM conversation_messages")
    suspend fun clearConversationMessages()

    // Memory Facts
    @Query("SELECT * FROM memory_facts ORDER BY updatedAtMs DESC")
    suspend fun getAllMemoryFacts(): List<MemoryFactEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMemoryFact(fact: MemoryFactEntity)

    @Query("DELETE FROM memory_facts")
    suspend fun clearMemoryFacts()
}
