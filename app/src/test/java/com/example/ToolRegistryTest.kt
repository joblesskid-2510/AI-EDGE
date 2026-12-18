package com.example

import com.example.agent.tools.DefaultAndroidTools
import com.example.agent.tools.ToolTierScope
import com.example.agent.tools.argBoolean
import com.example.agent.tools.argInt
import com.example.agent.tools.argString
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ToolRegistryTest {

    @Test
    fun `all registered tools produce valid OpenAPI JSON schemas`() {
        val registry = DefaultAndroidTools.createRegistry()
        val all = registry.toLlmDefinitions(includeExtended = true)
        assertTrue(all.size >= 16)

        all.forEach { def ->
            val obj = JSONObject(def.openApiJson)
            assertEquals(def.name, obj.getString("name"))
            assertTrue(obj.getString("description").isNotBlank())
            assertEquals("object", obj.getJSONObject("parameters").getString("type"))
        }
    }

    @Test
    fun `core scope filters extended tools for smaller context models`() {
        val registry = DefaultAndroidTools.createRegistry()
        val coreOnly = registry.all(includeExtended = false)
        val full = registry.all(includeExtended = true)
        assertTrue(coreOnly.all { it.scope == ToolTierScope.CORE })
        assertTrue(full.size > coreOnly.size)
        assertFalse(coreOnly.any { it.name == "read_screen" })
    }

    @Test
    fun `argument helpers handle Double to Int and String boolean safely`() {
        val args = mapOf<String, Any?>(
            "hour_24" to 7.0,
            "minute" to "30",
            "play" to "true",
            "empty" to "null"
        )
        assertEquals(7, args.argInt("hour_24"))
        assertEquals(30, args.argInt("minute"))
        assertEquals(true, args.argBoolean("play"))
        assertEquals(null, args.argString("empty"))
    }
}
