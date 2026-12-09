package com.vayu.agent.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The relay advertises tools from relay/shared/tools.json; the phone must implement exactly those. */
class ToolContractTest {
    private val json = File("../relay/shared/tools.json").readText()

    @Test fun relayToolsMatchPhoneTools() {
        val names = Regex("\"name\"\\s*:\\s*\"([a-z_]+)\"").findAll(json).map { it.groupValues[1] }.toList()
        assertEquals(ToolRouter.NAMES.sorted(), names.sorted())
    }

    /** Every schema is resent with every model request: more buttons must not mean a fat tool list. */
    @Test fun toolListStaysSmall() {
        val minified = json.replace(Regex("\\s*\n\\s*"), "").replace("\": ", "\":").length
        assertTrue("at most 25 tools, got ${ToolRouter.NAMES.size}", ToolRouter.NAMES.size <= 25)
        assertTrue("tool schemas are $minified chars (budget 11000)", minified <= 11000)
    }
}
