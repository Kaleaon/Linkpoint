package app.linkpoint.core.mcp

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory

class McpAppFunctionsSchemaTest {

    @Test
    fun generatedXmlIsWellFormedAndExcludesForbiddenTools() {
        val xml = McpAppFunctionsSchema.generateXml()
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)))
        doc.documentElement.normalize()

        assertEquals("appfunctions", doc.documentElement.tagName)
        val nodes = doc.getElementsByTagName("appfunction")
        val ids = (0 until nodes.length).map { idx ->
            val el = nodes.item(idx) as Element
            el.getElementsByTagName("id").item(0).textContent
        }

        val expectedSafeTools = McpCatalog.TOOLS.filter { tool ->
            QuickRoutineRunner.isToolAllowedInRoutine(tool.name) && tool.name != "run_app_test_suite"
        }
        assertEquals(expectedSafeTools.size + 1, ids.size)

        for (tool in expectedSafeTools) {
            assertTrue(
                "Expected safe tool '${tool.name}' in generated AppFunctions XML",
                McpAppFunctionsSchema.functionIdForTool(tool.name) in ids,
            )
        }
        assertTrue(
            "Expected dynamic run_quick_routine function in generated AppFunctions XML",
            McpAppFunctionsSchema.RUN_QUICK_ROUTINE_FUNCTION_ID in ids,
        )

        // Forbidden tools must never appear in the generated schema
        assertFalse(McpAppFunctionsSchema.functionIdForTool("rez_prim") in ids)
        assertFalse(McpAppFunctionsSchema.functionIdForTool("rename_object") in ids)
        assertFalse(McpAppFunctionsSchema.functionIdForTool("run_app_test_suite") in ids)
        assertFalse(xml.contains("rez_prim"))
        assertFalse(xml.contains("rename_object"))
        assertFalse(xml.contains("run_app_test_suite"))
    }

    @Test
    fun addingNewSafeToolAutomaticallyIncludesItInGeneratedSchema() {
        val customTool = McpToolDefinition(
            name = "get_windlight_sun_angle",
            title = "Windlight Sun Angle",
            description = "Inspect the current EEP sun azimuth & elevation.",
            category = McpToolCategory.CREATIVE,
            defaultPermission = McpToolPermission.ALLOW,
            inputSchema = buildJsonObject {
                put("type", "object")
                put(
                    "properties",
                    buildJsonObject {
                        put("includeWater", buildJsonObject { put("type", "boolean") })
                    },
                )
            },
        )
        val xml = McpAppFunctionsSchema.generateXml(McpCatalog.TOOLS + customTool)
        assertTrue(xml.contains("<id>app.linkpoint.viewer.mcp.get_windlight_sun_angle</id>"))
        assertTrue(xml.contains("<name>includeWater</name>"))
        assertTrue(xml.contains("Inspect the current EEP sun azimuth &amp; elevation."))
    }

    @Test
    fun toolNameFromFunctionIdRejectsExcludedAndUnknownTools() {
        assertEquals(
            "get_avatar_status",
            McpAppFunctionsSchema.toolNameFromFunctionId("app.linkpoint.viewer.mcp.get_avatar_status"),
        )
        assertEquals(
            McpAppFunctionsSchema.RUN_QUICK_ROUTINE_TOOL_NAME,
            McpAppFunctionsSchema.toolNameFromFunctionId(McpAppFunctionsSchema.RUN_QUICK_ROUTINE_FUNCTION_ID),
        )
        assertNull(McpAppFunctionsSchema.toolNameFromFunctionId("app.linkpoint.viewer.mcp.rez_prim"))
        assertNull(McpAppFunctionsSchema.toolNameFromFunctionId("app.linkpoint.viewer.mcp.rename_object"))
        assertNull(McpAppFunctionsSchema.toolNameFromFunctionId("app.linkpoint.viewer.mcp.run_app_test_suite"))
        assertNull(McpAppFunctionsSchema.toolNameFromFunctionId("app.linkpoint.viewer.mcp.nonexistent_tool"))
    }
}
