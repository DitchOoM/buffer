package com.ditchoom.buffer

import com.ditchoom.buffer.pool.ForeignRelease
import com.ditchoom.buffer.pool.RunKind
import com.ditchoom.buffer.pool.SegTable
import com.ditchoom.buffer.pool.SegmentsGone
import org.jetbrains.lincheck.datastructures.ModelCheckingOptions
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Validate
import org.jetbrains.lincheck.datastructures.forClasses
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFails
import kotlin.test.assertTrue

/**
 * Model checks a read of a value racing its close on another thread, the read pinned as `ByteSegments.forEachRun` pins it in
 * strict mode. The property: no byte is read after the value's memory went back. Without strict mode the model checker finds
 * the interleaving where the read passes the generation check, the close lands, and the read takes released bytes (the miss
 * the cheap check has by design). In strict mode it finds none: the close either comes first (the read is refused as gone) or
 * sees the pin (and is refused).
 */
@OptIn(InternalBufferApi::class)
abstract class PinnedReadRacingClose(
    strict: Boolean,
) {
    init {
        StrictBorrows.enabled = strict
    }

    private val table =
        object : SegTable() {
            override fun stripeHint(): Int = 0
        }
    private val released = AtomicBoolean(false)
    private val readAfterRelease = AtomicBoolean(false)
    private val raw: Long =
        run {
            val buffer = BufferFactory.managed().allocate(2.bytes)
            buffer.writeByte(1)
            buffer.writeByte(2)
            buffer.resetForRead()
            val handle = table.begin()
            val slot = table.slotOf(handle)
            slot.run(slot.link(buffer, RunKind.Foreign(ForeignRelease { released.set(true) })), 0, 2)
            handle
        }

    /** `ByteSegments.forEachRun`, on this table: pinned (in strict mode) before the generation is checked. */
    @Operation
    fun read() {
        val pinned = StrictBorrows.enabled
        if (pinned) table.pin(raw)
        try {
            val runs = table.runCount(raw)
            for (i in 0 until runs) {
                val run = table.runView(raw, i)
                while (run.hasRemaining()) {
                    run.readByte()
                    if (released.get()) readAfterRelease.set(true)
                }
            }
        } catch (gone: SegmentsGone) {
            // Closed first: refused, nothing read.
        } finally {
            if (pinned) table.unpin(raw)
        }
    }

    @Operation
    fun close() {
        try {
            table.close(raw)
        } catch (refused: ReleasedWhileInUse) {
            // Strict mode: the read was under way, nothing was given back.
        }
    }

    @Validate
    fun noByteWasReadAfterTheMemoryWentBack() {
        check(!readAfterRelease.get()) { "a read took bytes after the close gave their memory back" }
    }

    protected fun options() =
        ModelCheckingOptions()
            .threads(2)
            .iterations(1)
            .invocationsPerIteration(5_000)
            .addGuarantee(forClasses("com.ditchoom.buffer.pool.FreeList").allMethods().treatAsAtomic())
            .addCustomScenario {
                parallel {
                    thread { actor(PinnedReadRacingClose::read) }
                    thread { actor(PinnedReadRacingClose::close) }
                }
            }

    @AfterTest
    fun strictOff() {
        StrictBorrows.enabled = false
        StrictBorrows.takeFailures()
    }
}

class GenerationCheckMissesARacingCloseLincheckTest : PinnedReadRacingClose(strict = false) {
    @Test
    fun theModelCheckerFindsAReadOfReleasedBytes() {
        val found = assertFails { options().check(this::class) }
        // The validation's own failure, not any other: the interleaving where the read took released bytes.
        assertTrue("a read took bytes after the close" in found.message.orEmpty(), found.message)
    }
}

class StrictPinCatchesARacingCloseLincheckTest : PinnedReadRacingClose(strict = true) {
    @Test
    fun noInterleavingReadsReleasedBytes() {
        options().check(this::class)
    }
}
