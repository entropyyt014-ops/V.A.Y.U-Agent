package com.vayu.agent.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The relay advertises tools from relay/shared/tools.json; the phone must implement exactly those. */
class ToolContractTest {
    @Test fun relayToolsMatchPhoneTools() {
        val json = File("../relay/shared/tools.json").readText()
        val names = Regex("\"name\"\\s*:\\s*\"([a-z_]+)\"").findAll(json).map { it.groupValues[1] }.toList()
        assertEquals(ToolRouter.NAMES.sorted(), names.sorted())
        assertTrue("token diet: at most 15 tools", names.size <= 15)
    }
}
