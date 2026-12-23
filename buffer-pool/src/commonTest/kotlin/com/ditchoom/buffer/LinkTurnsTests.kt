@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer

import com.ditchoom.buffer.pool.RunRelease
import com.ditchoom.buffer.pool.SegLink
import com.ditchoom.buffer.pool.SegTable
import com.ditchoom.buffer.pool.SegmentsGone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** A link counts its lends up and is used no more once the count is used up, so no lend of long ago is taken for one of now. */
class LinkTurnsTests {
    @Test
    fun aLinkIsNotUsedPastItsLastTurn() {
        val table = SegTable(firstTurn = Int.MAX_VALUE - 1)
        val memory = BufferFactory.managed().allocate(16.bytes)
        val links = HashSet<SegLink>()
        val kept = ArrayList<ReadBuffer>()
        repeat(300) {
            memory.resetForWrite()
            val slot = table.beginSlot()
            val link = slot.addLink(memory, RunRelease {}.kind)
            slot.run(link, 0, 16)
            assertEquals(true, links.add(link), "the link of an earlier value")
            val handle = table.handleOf(slot)
            kept += table.runView(handle, 0)
            table.close(handle)
        }
        for (run in kept) assertFailsWith<SegmentsGone> { run[0] }
        assertEquals(0, table.openCount())
    }
}
