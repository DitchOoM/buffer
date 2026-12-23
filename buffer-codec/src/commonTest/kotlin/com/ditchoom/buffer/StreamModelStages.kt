@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ByteSegments
import com.ditchoom.buffer.stream.SegmentSink
import com.ditchoom.buffer.stream.append

/** Runs every one of [actions], and throws what the first of them that threw threw, with the others' in it. */
internal fun inTurn(actions: List<() -> Unit>) {
    val thrown = ArrayList<Throwable>()
    for (action in actions) {
        try {
            action()
        } catch (e: Throwable) {
            thrown += e
        }
    }
    val first = thrown.firstOrNull() ?: return
    for (e in thrown.drop(1)) first.addSuppressed(e)
    throw first
}

/** [Stage.Rechunked]. [passesOn] is told how many bytes go to [next], just before they do. */
internal class Rechunking(
    private val pool: BufferPool,
    private val next: SegmentSink,
    private val passesOn: (Int) -> Unit,
) : SegmentSink {
    private var piece: ReadWriteBuffer = ReadBuffer.EMPTY_BUFFER

    override fun append(segments: ByteSegments) {
        val owned = segments.giveAway()
        owned.forEachRun { run ->
            while (run.hasRemaining()) {
                if (piece === ReadBuffer.EMPTY_BUFFER) piece = pool.acquire(PIECE.bytes).also { it.setLimit(PIECE) }
                piece.writeByte(run.readByte())
                if (!piece.hasRemaining()) passOn()
            }
        }
        owned.close()
    }

    private fun passOn() {
        val full = piece
        piece = ReadBuffer.EMPTY_BUFFER
        full.resetForRead()
        passesOn(full.remaining())
        next.append(full)
    }

    override fun finish() {
        if (piece !== ReadBuffer.EMPTY_BUFFER) passOn()
        next.finish()
    }

    override fun release() {
        val partial = piece
        piece = ReadBuffer.EMPTY_BUFFER
        if (partial !== ReadBuffer.EMPTY_BUFFER) pool.release(partial)
        next.release()
    }

    private companion object {
        const val PIECE = 50
    }
}

/** [Stage.Withheld]. [passesOn] is told how many bytes go to [next], just before they do. */
internal class Withholding(
    private val next: SegmentSink,
    private val passesOn: (Int) -> Unit,
) : SegmentSink {
    private val kept = ArrayDeque<ByteSegments>()

    override fun append(segments: ByteSegments) {
        kept += segments.giveAway()
        if (kept.size == AT_ONCE) passOn()
    }

    private fun passOn() =
        inTurn(
            List(kept.size) {
                {
                    // A give-back that uses the stream may have passed them on already.
                    kept.removeFirstOrNull()?.let {
                        passesOn(it.size.toIntOrThrow())
                        next.append(it)
                    }
                }
            },
        )

    override fun finish() = inTurn(listOf(::passOn, next::finish))

    override fun release() {
        val dropped = kept.toList()
        kept.clear()
        inTurn(listOf(next::release) + dropped.map { { it.close() } })
    }

    private companion object {
        const val AT_ONCE = 3
    }
}
