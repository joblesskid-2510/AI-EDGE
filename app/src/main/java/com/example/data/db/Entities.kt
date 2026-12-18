package com.example.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey
import org.json.JSONArray
import org.json.JSONObject

enum class AppConnectionCategory {
    CONNECTED,
    AVAILABLE,
    PROTECTED
}

enum class CommandSource {
    VOICE,
    TEXT,
    ROUTINE,
    SHORTCUT
}

enum class ExecutionOutcome {
    SUCCESS,
    PARTIAL,
    BLOCKED,
    ERROR
}

enum class LocalModelCategory {
    NLU,
    LLM,
    SPEECH_STT,
    SPEECH_TTS
}

enum class LocalModelStatus {
    READY,
    IMPORTED,
    AVAILABLE,
    DOWNLOADING
}

data class ExecutionStepRecord(
    val title: String,
    val detail: String,
    val targetApp: String? = null,
    val outcome: ExecutionOutcome = ExecutionOutcome.SUCCESS
)

object StepTraceSerializer {
    fun encode(steps: List<ExecutionStepRecord>): String {
        val arr = JSONArray()
        steps.forEach { step ->
            val obj = JSONObject()
            obj.put("title", step.title)
            obj.put("detail", step.detail)
            if (step.targetApp != null) obj.put("targetApp", step.targetApp)
            obj.put("outcome", step.outcome.name)
            arr.put(obj)
        }
        return arr.toString()
    }

    fun decode(raw: String): List<ExecutionStepRecord> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val outcome = runCatching {
                        ExecutionOutcome.valueOf(obj.optString("outcome", ExecutionOutcome.SUCCESS.name))
                    }.getOrDefault(ExecutionOutcome.SUCCESS)
                    add(
                        ExecutionStepRecord(
                            title = obj.optString("title"),
                            detail = obj.optString("detail"),
                            targetApp = obj.optString("targetApp").takeIf { it.isNotBlank() },
                            outcome = outcome
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}

@Entity(tableName = "command_history")
data class CommandHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val utterance: String,
    val source: String = CommandSource.VOICE.name,
    val intentSummary: String,
    val responseText: String,
    val status: String = ExecutionOutcome.SUCCESS.name,
    val stepsJson: String = "[]",
    val involvedApps: String = "",
    val timestampMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "app_policies")
data class AppPolicyEntity(
    @PrimaryKey val packageName: String,
    val appName: String,
    val category: String = AppConnectionCategory.AVAILABLE.name,
    val canLaunch: Boolean = true,
    val canReadNotifications: Boolean = false,
    val canInspectScreen: Boolean = false,
    val isAutoProtected: Boolean = false,
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "routines")
data class RoutineEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val triggerPhrases: String,
    val description: String,
    val stepsSerialized: String,
    val isPredefined: Boolean = false,
    val isEnabled: Boolean = true,
    val iconKey: String = "bolt",
    val lastRunMs: Long = 0L
)

@Entity(tableName = "shortcuts")
data class ShortcutEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val phrase: String,
    val commandExpression: String,
    val description: String = "",
    val createdAtMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "private_notes")
data class PrivateNoteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val encryptedBody: String,
    val ivBase64: String,
    val tag: String = "Personal",
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "reminders")
data class ReminderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val triggerAtMs: Long,
    val isCompleted: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "local_models")
data class LocalModelEntity(
    @PrimaryKey val id: String,
    val displayName: String,
    val category: String,
    val sizeLabel: String,
    val description: String,
    val status: String,
    val localPath: String = "",
    val isActive: Boolean = false,
    val version: String = "1.0"
)

@Entity(tableName = "conversation_messages")
data class ConversationMessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: String,
    val role: String,
    val content: String,
    val status: String? = null,
    val statusLabel: String? = null,
    val timestampMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "memory_facts")
data class MemoryFactEntity(
    @PrimaryKey val key: String,
    val value: String,
    val updatedAtMs: Long = System.currentTimeMillis()
)
