package com.example.agent.tools

import com.example.ai.LlmToolDefinition
import com.example.engine.AndroidCapabilityBridge
import com.example.engine.PendingClarification
import com.example.engine.PendingConfirmation
import com.example.engine.PermissionRequestKey
import com.example.engine.RecoveryOption
import org.json.JSONArray
import org.json.JSONObject

enum class ToolSensitivity {
    READ_ONLY,
    SAFE_ACTION,
    REQUIRES_CONFIRMATION
}

enum class ToolTierScope {
    CORE,
    EXTENDED
}

data class ToolResult(
    val success: Boolean,
    val verifiedCompleted: Boolean,
    val openedForUser: Boolean,
    val summary: String,
    val data: Map<String, Any?> = emptyMap(),
    val errorCode: String? = null,
    val recoveryOptions: List<RecoveryOption> = emptyList(),
    val pendingClarification: PendingClarification? = null,
    val memoryUpdates: Map<String, String> = emptyMap()
) {
    fun toJsonString(): String {
        val obj = JSONObject()
        obj.put("success", success)
        obj.put("verified_completed", verifiedCompleted)
        obj.put("opened_for_user", openedForUser)
        obj.put("summary", summary)
        if (!errorCode.isNullOrBlank()) obj.put("error_code", errorCode)
        if (data.isNotEmpty()) {
            obj.put("data", toJsonValue(data))
        }
        return obj.toString()
    }

    companion object {
        private fun toJsonValue(value: Any?): Any? {
            return when (value) {
                null -> JSONObject.NULL
                is JSONObject, is JSONArray, is String, is Number, is Boolean -> value
                is Map<*, *> -> JSONObject().apply {
                    value.forEach { (k, v) ->
                        if (k != null) put(k.toString(), toJsonValue(v))
                    }
                }
                is Iterable<*> -> JSONArray().apply {
                    value.forEach { put(toJsonValue(it)) }
                }
                else -> value.toString()
            }
        }
    }
}

data class ToolExecutionContext(
    val bridge: AndroidCapabilityBridge,
    val onPersistReminder: suspend (String, Long) -> Long,
    val onListReminders: suspend () -> List<Pair<String, Long>>,
    val onSaveNote: suspend (String, String) -> Unit,
    val onSearchNotes: suspend (String?) -> List<Pair<String, String>>,
    val isProtectedPackage: suspend (String, String) -> Boolean,
    val nowMs: () -> Long = { System.currentTimeMillis() }
)

interface AgentTool {
    val name: String
    val description: String
    val parametersJson: String
    val sensitivity: ToolSensitivity
    val scope: ToolTierScope get() = ToolTierScope.CORE
    val requiredPermissions: List<PermissionRequestKey> get() = emptyList()
    val requiresNetwork: Boolean get() = false

    fun statusMessage(args: Map<String, Any?>): String = "Working…"
    fun confirmationPrompt(args: Map<String, Any?>): PendingConfirmation? = null
    suspend fun execute(args: Map<String, Any?>, ctx: ToolExecutionContext): ToolResult

    fun toOpenApiJson(): String {
        return """{"name":"$name","description":${JSONObject.quote(description)},"parameters":$parametersJson}"""
    }
}

class ToolRegistry {
    private val tools = linkedMapOf<String, AgentTool>()

    fun register(tool: AgentTool) {
        tools[tool.name] = tool
    }

    fun registerAll(list: Iterable<AgentTool>) {
        list.forEach { register(it) }
    }

    fun get(name: String): AgentTool? = tools[name]

    fun all(includeExtended: Boolean = true): List<AgentTool> {
        return if (includeExtended) {
            tools.values.toList()
        } else {
            tools.values.filter { it.scope == ToolTierScope.CORE }
        }
    }

    fun toLlmDefinitions(includeExtended: Boolean = true): List<LlmToolDefinition> {
        return all(includeExtended).map { LlmToolDefinition(it.name, it.toOpenApiJson()) }
    }
}

fun Map<String, Any?>.argString(key: String): String? {
    val raw = this[key] ?: return null
    val str = raw.toString().trim()
    return str.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
}

fun Map<String, Any?>.argInt(key: String): Int? {
    return when (val raw = this[key]) {
        is Number -> raw.toInt()
        is String -> raw.trim().toDoubleOrNull()?.toInt()
        else -> null
    }
}

fun Map<String, Any?>.argDouble(key: String): Double? {
    return when (val raw = this[key]) {
        is Number -> raw.toDouble()
        is String -> raw.trim().toDoubleOrNull()
        else -> null
    }
}

fun Map<String, Any?>.argBoolean(key: String): Boolean? {
    return when (val raw = this[key]) {
        is Boolean -> raw
        is String -> when (raw.trim().lowercase()) {
            "true", "1", "yes" -> true
            "false", "0", "no" -> false
            else -> null
        }
        is Number -> raw.toInt() != 0
        else -> null
    }
}

fun argsToCompactJson(args: Map<String, Any?>): String {
    val obj = JSONObject()
    args.forEach { (k, v) ->
        if (v != null) obj.put(k, v)
    }
    return obj.toString()
}
