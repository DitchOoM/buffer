package com.ditchoom.buffer.flow

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.codec.test.protocols.simple.Command
import com.ditchoom.buffer.codec.test.protocols.simple.CommandCodec
import com.ditchoom.buffer.counting
import com.ditchoom.buffer.managed
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class TypedSendAllocationTest {
    @Test
    fun aTypedSenderEncodesEveryMessageIntoOneKeptBuffer() =
        runTest {
            val counting = BufferFactory.managed().counting()
            val outbound = Channel<ReadBuffer>(Channel.UNLIMITED)
            val sender = ChannelByteSink(outbound).typed(CommandCodec, counting)

            repeat(10) { sender.send(Command.Echo(msg = "message $it")) }
            sender.send(Command.Ping(ts = 1L))

            assertEquals(1L, counting.allocationCount)
        }
}
