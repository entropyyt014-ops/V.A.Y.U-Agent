package com.vayu.agent.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayAddressTest {
    @Test fun keepsOnlySchemeAndHost() {
        assertEquals("https://vayu-relay-ab12.onrender.com", RelayAddress.find("https://vayu-relay-ab12.onrender.com/mcp/key123"))
        assertEquals("https://vayu-relay-ab12.onrender.com", RelayAddress.find("https://VAYU-relay-ab12.onrender.com/"))
        assertEquals("http://10.0.2.2:10000", RelayAddress.find("http://10.0.2.2:10000"))
    }

    @Test fun findsTheAddressInsideCopiedText() {
        assertEquals("https://x-1.onrender.com", RelayAddress.find("Your service is live at https://x-1.onrender.com."))
        assertEquals("https://x-1.onrender.com", RelayAddress.find("x-1.onrender.com"))
    }

    @Test fun ignoresTextWithoutAnAddress() {
        assertNull(RelayAddress.find("hello"))
        assertNull(RelayAddress.find(""))
        assertNull(RelayAddress.find(null))
    }

    @Test fun recognisesRenderServices() {
        assertTrue(RelayAddress.isRender("https://x-1.onrender.com"))
        assertFalse(RelayAddress.isRender("https://dashboard.render.com"))
    }
}
