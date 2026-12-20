package com.ditchoom.buffer.codec.test.protocols

import com.ditchoom.buffer.codec.test.protocols.mqttv5.MqttV5PropertyCodec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The generated first-byte routing surface, on one `@PacketType` and one `@DispatchOn` dispatcher. */
class DispatchValuesRuntimeTest {
    @Test
    fun packetTypeDispatcherListsItsValues() {
        assertEquals(3, CommandPayloadCodec.dispatchValueCount)
        assertEquals(listOf(0x22, 0x23, 0x24), (0 until 3).map { CommandPayloadCodec.dispatchValueAt(it) })
        assertTrue(CommandPayloadCodec.isDispatchValue(CommandPayloadCodec.dispatchValueOf(0x22)))
        assertFalse(CommandPayloadCodec.isDispatchValue(CommandPayloadCodec.dispatchValueOf(0x25)))
        assertFalse(CommandPayloadCodec.isDispatchValue(CommandPayloadCodec.dispatchValueOf(0x1FF22)))
    }

    @Test
    fun dispatchOnDispatcherBuildsTheDiscriminatorFromOneByte() {
        for (byte in 0..255) {
            assertEquals(byte, MqttV5PropertyCodec.dispatchValueOf(byte))
        }
        assertTrue(MqttV5PropertyCodec.isDispatchValue(MqttV5PropertyCodec.dispatchValueOf(0x01)))
        assertTrue(MqttV5PropertyCodec.isDispatchValue(0x2A))
        assertFalse(MqttV5PropertyCodec.isDispatchValue(0x04))
        assertEquals(0x01, MqttV5PropertyCodec.dispatchValueAt(0))
    }

    @Test
    fun indexOutOfRangeThrows() {
        var thrown = false
        try {
            CommandPayloadCodec.dispatchValueAt(3)
        } catch (_: IndexOutOfBoundsException) {
            thrown = true
        }
        assertTrue(thrown)
    }
}
