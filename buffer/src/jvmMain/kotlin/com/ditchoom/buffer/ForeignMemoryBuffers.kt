package com.ditchoom.buffer

/** Whether [buffer] is one of the classes over the Foreign Function and Memory API, which Java 21 has: the file of this name in `jvm21Main` asks. */
@Suppress("UNUSED_PARAMETER")
internal fun isForeignMemoryBuffer(buffer: WriteBuffer): Boolean = false
