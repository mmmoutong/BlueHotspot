package io.github.mouse233.bluehotspot.server.ble

import java.util.UUID
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class BleProtocolTest {
    @Test
    fun `round trips fragmented frame`() {
        val id = UUID.randomUUID()
        val encoded = BleFrameCodec.encode(BleFrame(BleMessage.START_HOTSPOT, id, ""))
        val decoder = BleFrameDecoder()
        val frames = encoded.toList().chunked(3).flatMap { decoder.append(it.toByteArray()) }

        assertEquals(listOf(BleFrame(BleMessage.START_HOTSPOT, id, "")), frames)
    }

    @Test
    fun `decodes multiple frames from one stream`() {
        val first = BleFrameCodec.encode(BleFrame(BleMessage.PING, UUID.randomUUID(), ""))
        val second = BleFrameCodec.encode(BleFrame(BleMessage.STATUS, UUID.randomUUID(), "ACTIVE"))
        val decoder = BleFrameDecoder()

        val frames = decoder.append(first + second)

        assertEquals(2, frames.size)
        assertEquals(BleMessage.PING, frames[0].type)
        assertEquals(BleMessage.STATUS, frames[1].type)
        assertEquals("ACTIVE", frames[1].payload)
    }

    @Test
    fun `rejects oversized payload`() {
        assertFailsWith<IllegalArgumentException> {
            BleFrameCodec.encode(BleFrame(BleMessage.STATUS, UUID.randomUUID(), "x".repeat(513)))
        }
    }

    @Test
    fun `battery messages keep the v1 wire format`() {
        val id = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff")
        val request = BleFrameCodec.encode(BleFrame(BleMessage.GET_BATTERY, id, ""))
        assertEquals(20, request.size)
        assertEquals(BleMessage.GET_BATTERY.code, request[3].toInt())
        val roundTripped = BleFrameDecoder().append(request)
        assertEquals(listOf(BleFrame(BleMessage.GET_BATTERY, id, "")), roundTripped)

        val reply = BleFrameCodec.encode(BleFrame(BleMessage.BATTERY, id, "87"))
        assertEquals(
            listOf(BleFrame(BleMessage.BATTERY, id, "87")),
            BleFrameDecoder().append(reply),
        )
    }
}


