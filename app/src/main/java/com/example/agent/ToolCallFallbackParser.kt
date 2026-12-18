package com.example.agent

import com.example.ai.LlmToolCall
import org.json.JSONArray
import org.json.JSONObject

object ToolCallFallbackParser {

    private val thinkBlockRegex = Regex("""(?is)<think>.*?</think>""")
    private val openThinkRegex = Regex("""(?is)<think>.*$""")
    private val toolCallTagRegex = Regex("""(?is)<tool_call>\s*(\{.*?\})\s*</tool_call>""")
    private val fencedToolCallRegex = Regex("""(?is)```(?:tool_call|json)?\s*(\{\s*"name"\s*:.*?\})\s*```""")

    data class ParsedTurn(
        val cleanText: String,
        val toolCalls: List<LlmToolCall>
    )

    fun stripThinkingTags(raw: String): String {
        return raw
            .replace(thinkBlockRegex, "")
            .replace(openThinkRegex, "")
            .trim()
    }

    fun parse(rawText: String, nativeCalls: List<LlmToolCall>): ParsedTurn {
        val cleaned = stripThinkingTags(rawText)
        if (nativeCalls.isNotEmpty()) {
            return ParsedTurn(cleanText = cleaned, toolCalls = nativeCalls)
        }

        val extracted = mutableListOf<LlmToolCall>()
        var working = cleaned

        toolCallTagRegex.findAll(working).forEach { match ->
            parseJsonToolCall(match.groupValues[1])?.let { extracted.add(it) }
        }
        working = working.replace(toolCallTagRegex, "").trim()

        if (extracted.isEmpty()) {
            fencedToolCallRegex.findAll(working).forEach { match ->
                parseJsonToolCall(match.groupValues[1])?.let { extracted.add(it) }
            }
            if (extracted.isNotEmpty()) {
                working = working.replace(fencedToolCallRegex, "").trim()
            }
        }

        return ParsedTurn(cleanText = working, toolCalls = extracted)
    }

    private fun parseJsonToolCall(jsonText: String): LlmToolCall? {
        return runCatching {
            val obj = JSONObject(jsonText)
            val name = obj.optString("name").trim()
            if (name.isBlank()) return null
            val argsObj = obj.optJSONObject("arguments")
                ?: obj.optJSONObject("parameters")
                ?: JSONObject()
            LlmToolCall(name = name, arguments = jsonObjectToMap(argsObj))
        }.getOrNull()
    }

    private fun jsonObjectToMap(obj: JSONObject): Map<String, Any?> {
        val map = linkedMapOf<String, Any?>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            map[key] = jsonValueToKotlin(obj.opt(key))
        }
        return map
    }

    private fun jsonValueToKotlin(value: Any?): Any? {
        return when (value) {
            null, JSONObject.NULL -> null
            is JSONObject -> jsonObjectToMap(value)
            is JSONArray -> buildList {
                for (i in 0 until value.length()) {
                    add(jsonValueToKotlin(value.opt(i)))
                }
            }
            else -> value
        }
    }
}
