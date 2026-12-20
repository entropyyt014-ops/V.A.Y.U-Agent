package com.vayu.agent.live

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer

/** The relay (server.js parseFrame) reads exactly this layout. */
class FrameCodecTest {
    @Test fun packsHeaderThenJpeg() {
        val jpeg = byteArrayOf(-1, -40, 1, 2, 3)
        val b = FrameCodec.pack(7, 540 to 1170, 1080, 2340, jpeg)
        assertEquals('F'.code.toByte(), b[0])
        val n = ByteBuffer.wrap(b, 1, 4).int
        assertEquals("""{"seq":7,"w":540,"h":1170,"sw":1080,"sh":2340}""", String(b, 5, n))
        assertArrayEquals(jpeg, b.copyOfRange(5 + n, b.size))
    }
}
