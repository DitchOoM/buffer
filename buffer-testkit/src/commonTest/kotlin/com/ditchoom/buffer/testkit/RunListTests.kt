package com.ditchoom.buffer.testkit

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.bytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** What a [RunList] forgets when buffers are taken while it is swept, forced by taking them from inside the sweep. */
class RunListTests {
    private val tracker = BufferFactory.Default.tracked()

    private fun run() = RunEntry(16.bytes, Site.Nowhere, tracker)

    private fun RunList.all(): List<RunEntry> = buildList { this@all.forEach { add(it) } }

    @Test
    fun aSweepForgetsWhatWasGivenBackWhileAnotherBufferIsTaken() {
        val runs = RunList()
        val out = run()
        runs.add(out)
        val back = List(8) { run() }
        back.forEach { run ->
            run.owner.close(Site.Nowhere)
            runs.add(run)
        }
        val taken = ArrayList<RunEntry>()
        runs.sweep { run ->
            run().let {
                taken += it
                runs.add(it)
            }
            run.isOpen()
        }
        // The run that was newest when the sweep began is only unlinked by the next sweep: the runs added since point at it.
        assertEquals(taken.reversed() + back.last() + out, runs.all())
        runs.sweep { it.isOpen() }
        assertEquals(taken.reversed() + out, runs.all())
    }

    @Test
    fun aSweepInsideASweepLeavesTheWorkToTheFirst() {
        val runs = RunList()
        val back = List(4) { run() }
        back.forEach { run ->
            run.owner.close(Site.Nowhere)
            runs.add(run)
        }
        val inner = ArrayList<Swept>()
        assertIs<Swept.Kept>(
            runs.sweep { run ->
                if (inner.isEmpty()) inner += runs.sweep { it.isOpen() }
                run.isOpen()
            },
        )
        assertEquals(listOf<Swept>(Swept.Elsewhere), inner)
        assertEquals(listOf(back.last()), runs.all())
    }

    @Test
    fun aReaderInTheMiddleOfASweepMissesNoRunThatIsOut() {
        val runs = RunList()
        val open = ArrayList<RunEntry>()
        repeat(8) { n ->
            val run = run()
            if (n % 2 == 0) open += run else run.owner.close(Site.Nowhere)
            runs.add(run)
        }
        val seen = ArrayList<List<RunEntry>>()
        runs.sweep { run ->
            seen += runs.all().filter { it.isOpen() }
            run.isOpen()
        }
        // Asked of each run but the newest, which a sweep leaves alone.
        assertEquals(List(7) { open.reversed() }, seen.toList())
    }
}
