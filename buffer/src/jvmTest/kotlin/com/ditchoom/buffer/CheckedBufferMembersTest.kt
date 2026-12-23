@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer

import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * [CheckedBuffer] decides every member of a buffer itself. An abstract member that is new in the interfaces does not compile until it is
 * there; one with a body would compile and run on the members beside it, so this asks for it by name. A class that delegates with `by`
 * has neither question.
 */
class CheckedBufferMembersTest {
    /** The members a subclass has to write or that hold no bytes: what is left out here is left out on purpose. */
    private val decidedElsewhere = setOf("slice", "freeNativeMemory", "unwrap")

    @Test
    fun everyMemberOfABufferIsDecidedHere() {
        assertEquals(emptyList(), undecided(PlatformBuffer::class.java, CheckedBuffer::class.java))
    }

    @Test
    fun everyMemberOfAReadBufferIsDecidedHere() {
        assertEquals(emptyList(), undecided(ReadBuffer::class.java, CheckedReadBuffer::class.java))
    }

    /** The check itself: a member that is only inherited from the interface is named. */
    @Test
    fun aMemberThatIsOnlyInheritedIsFound() {
        assertEquals(listOf("inherited()"), undecided(Face::class.java, Base::class.java))
    }

    private fun undecided(
        face: Class<*>,
        base: Class<*>,
    ): List<String> {
        val declared =
            generateSequence(base) { it.superclass }
                .takeWhile { it != Any::class.java }
                .flatMap { it.declaredMethods.toList() }
                .filter { !it.isBridge && !callsTheInterfaceOnly(it.name) }
                .map { it.name + it.parameterTypes.contentToString() }
                .toSet()
        return face.methods
            .filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic && it.name !in decidedElsewhere }
            .filter { it.name + it.parameterTypes.contentToString() !in declared }
            .map { "${it.name}(${it.parameterTypes.joinToString { p -> p.simpleName }})" }
            .distinct()
            .sorted()
    }

    private fun callsTheInterfaceOnly(name: String) = name.endsWith("\$default")

    interface Face {
        fun written(): Int

        fun inherited(): Int = 1
    }

    abstract class Base : Face {
        override fun written(): Int = 2
    }
}
