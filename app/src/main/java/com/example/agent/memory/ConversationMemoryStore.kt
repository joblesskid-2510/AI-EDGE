package com.example.agent.memory

import com.example.data.AegisRepository
import com.example.data.db.ConversationMessageEntity
import com.example.data.db.MemoryFactEntity

data class StoredMessage(
    val id: Long = 0L,
    val role: String,
    val content: String,
    val status: String? = null,
    val statusLabel: String? = null,
    val timestampMs: Long = System.currentTimeMillis()
)

interface ConversationMemoryStore {
    suspend fun getRecentMessages(limit: Int = 20): List<StoredMessage>
    suspend fun appendMessage(
        role: String,
        content: String,
        status: String? = null,
        statusLabel: String? = null
    )
    suspend fun getFacts(): Map<String, String>
    suspend fun setFact(key: String, value: String)
    suspend fun setFacts(updates: Map<String, String>)
    suspend fun clearConversationOnly()
    suspend fun clearAll()
    suspend fun buildPromptSummary(maxChars: Int = 600): String
}

class RoomConversationMemoryStore(
    private val repository: AegisRepository,
    private val sessionIdProvider: () -> String = { "default" }
) : ConversationMemoryStore {

    override suspend fun getRecentMessages(limit: Int): List<StoredMessage> {
        return repository.getRecentConversationMessages(sessionIdProvider(), limit).map {
            StoredMessage(
                id = it.id,
                role = it.role,
                content = it.content,
                status = it.status,
                statusLabel = it.statusLabel,
                timestampMs = it.timestampMs
            )
        }
    }

    override suspend fun appendMessage(
        role: String,
        content: String,
        status: String?,
        statusLabel: String?
    ) {
        if (content.isBlank()) return
        repository.insertConversationMessage(
            ConversationMessageEntity(
                sessionId = sessionIdProvider(),
                role = role,
                content = content,
                status = status,
                statusLabel = statusLabel
            )
        )
    }

    override suspend fun getFacts(): Map<String, String> {
        return repository.getAllMemoryFacts().associate { it.key to it.value }
    }

    override suspend fun setFact(key: String, value: String) {
        if (value.isBlank()) return
        repository.upsertMemoryFact(MemoryFactEntity(key = key, value = value))
    }

    override suspend fun setFacts(updates: Map<String, String>) {
        updates.forEach { (k, v) -> setFact(k, v) }
    }

    override suspend fun clearConversationOnly() {
        repository.deleteConversationMessagesForSession(sessionIdProvider())
    }

    override suspend fun clearAll() {
        repository.clearAllLocalData(
            includeNotes = false,
            includeHistory = true,
            includeReminders = false
        )
    }

    override suspend fun buildPromptSummary(maxChars: Int): String =
        formatMemorySummary(getFacts(), maxChars)
}

class InMemoryConversationMemoryStore : ConversationMemoryStore {
    private val messages = mutableListOf<StoredMessage>()
    private val facts = linkedMapOf<String, String>()
    private var nextId = 1L

    override suspend fun getRecentMessages(limit: Int): List<StoredMessage> =
        messages.takeLast(limit)

    override suspend fun appendMessage(
        role: String,
        content: String,
        status: String?,
        statusLabel: String?
    ) {
        if (content.isBlank()) return
        messages.add(
            StoredMessage(
                id = nextId++,
                role = role,
                content = content,
                status = status,
                statusLabel = statusLabel
            )
        )
    }

    override suspend fun getFacts(): Map<String, String> = facts.toMap()

    override suspend fun setFact(key: String, value: String) {
        if (value.isNotBlank()) {
            facts[key] = value
        }
    }

    override suspend fun setFacts(updates: Map<String, String>) {
        updates.forEach { (k, v) -> setFact(k, v) }
    }

    override suspend fun clearConversationOnly() {
        messages.clear()
    }

    override suspend fun clearAll() {
        messages.clear()
        facts.clear()
    }

    override suspend fun buildPromptSummary(maxChars: Int): String =
        formatMemorySummary(facts, maxChars)
}

internal fun formatMemorySummary(facts: Map<String, String>, maxChars: Int = 600): String {
    if (facts.isEmpty()) return ""
    val orderedKeys = listOf(
        "last_contact_name",
        "last_contact_phone",
        "last_destination",
        "last_search_query",
        "last_action_summary",
        "last_tool_name",
        "last_tool_args_json"
    )
    val sb = StringBuilder("[MEMORY]\n")
    val seen = mutableSetOf<String>()
    for (key in orderedKeys) {
        val value = facts[key]?.takeIf { it.isNotBlank() } ?: continue
        seen.add(key)
        val line = "$key: $value\n"
        if (sb.length + line.length > maxChars) break
        sb.append(line)
    }
    for ((key, value) in facts) {
        if (key in seen || value.isBlank()) continue
        val line = "$key: $value\n"
        if (sb.length + line.length > maxChars) break
        sb.append(line)
    }
    return sb.toString().trim()
}
