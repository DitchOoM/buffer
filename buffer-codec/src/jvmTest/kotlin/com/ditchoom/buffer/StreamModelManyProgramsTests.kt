package com.ditchoom.buffer

import kotlin.test.Test

/** The programs of [StreamModelTests] from the seed where every platform stops up to 5000, where no test runner has a deadline. */
class StreamModelManyProgramsTests {
    @Test
    fun aStreamIsAListOfBytes() = everyProgramAgrees(PROGRAMS_EVERYWHERE + 1..5000)
}
