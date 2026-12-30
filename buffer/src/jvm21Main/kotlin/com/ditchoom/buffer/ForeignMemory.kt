package com.ditchoom.buffer

import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment

/**
 * The only place that makes an [Arena], because an arena must not be the first thing a program uses of `java.lang.foreign`.
 *
 * On JDK 21 the classes behind it initialise each other in a circle: `MemorySegment` needs `MemorySessionImpl`, which needs `GlobalSession`,
 * which needs `MemorySessionImpl` again. A thread that begins with `Arena.ofShared()` enters the circle at another place than one that
 * begins with `MemorySegment`: each then holds the class the other needs, and both wait for ever. No timeout ends that wait.
 *
 * Everything else in this module begins with `MemorySegment`. So an arena waits for `MemorySegment` too: whoever comes first goes round the
 * whole circle, and everybody else waits outside it.
 */
internal object ForeignMemory {
    init {
        check(MemorySegment.NULL.address() == 0L)
    }

    fun sharedArena(): Arena = Arena.ofShared()

    fun confinedArena(): Arena = Arena.ofConfined()
}
