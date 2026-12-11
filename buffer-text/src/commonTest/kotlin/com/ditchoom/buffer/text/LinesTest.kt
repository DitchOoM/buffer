package com.ditchoom.buffer.text

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.toReadBuffer
import com.ditchoom.buffer.writeString
import kotlin.test.Test
import kotlin.test.assertEquals

class LinesTest {
    @Test
    fun readLineSingle() {
        val text = "hello"
        val buffer = text.toReadBuffer()
        assertEquals("hello", buffer.readLine().toString())
        assertEquals(buffer.remaining(), 0)
    }

    @Test
    fun readLineDouble() {
        val text = "hello\r\n"
        val buffer = text.toReadBuffer()
        assertEquals("hello", buffer.readLine().toString())
        assertEquals("", buffer.readLine().toString())
        assertEquals(buffer.remaining(), 0)
    }

    @Test
    fun readLineStart() {
        val text = "\r\nhello"
        val buffer = text.toReadBuffer()
        assertEquals("", buffer.readLine().toString())
        assertEquals("hello", buffer.readLine().toString())
        assertEquals(buffer.remaining(), 0)
    }

    @Test
    fun readLineStartN() {
        val text = "\nhello"
        val buffer = text.toReadBuffer()
        assertEquals("", buffer.readLine().toString())
        assertEquals("hello", buffer.readLine().toString())
        assertEquals(buffer.remaining(), 0)
    }

    @Test
    fun readLineMix() {
        val text = "\nhello\r\nhello\nhello\r\n"
        val buffer = text.toReadBuffer()
        assertEquals("", buffer.readLine().toString())
        assertEquals("hello", buffer.readLine().toString())
        assertEquals("hello", buffer.readLine().toString())
        assertEquals("hello", buffer.readLine().toString())
        assertEquals("", buffer.readLine().toString())
        assertEquals(buffer.remaining(), 0)
    }

    @Test
    fun readLineMixMulti() {
        val text = "\nhello\r\n\nhello\n\nhello\r\n"
        val buffer = text.toReadBuffer()
        assertEquals("", buffer.readLine().toString())
        assertEquals("hello", buffer.readLine().toString())
        assertEquals("", buffer.readLine().toString())
        assertEquals("hello", buffer.readLine().toString())
        assertEquals("", buffer.readLine().toString())
        assertEquals("hello", buffer.readLine().toString())
        assertEquals("", buffer.readLine().toString())
        assertEquals(buffer.remaining(), 0)
    }

    @Test
    fun readLine() {
        val stringArray = "yolo swag lyfestyle".split(' ')
        assertEquals(3, stringArray.size)
        val newLineString = stringArray.joinToString("\r\n")
        val stringBuffer = newLineString.toReadBuffer()
        stringArray.forEach {
            val line = stringBuffer.readLine()
            assertEquals(it, line.toString())
        }
    }

    @Test
    fun readLineWithLF() {
        val buffer = BufferFactory.managed().allocate(20.bytes)
        buffer.writeString("Hello\nWorld")
        buffer.resetForRead()

        assertEquals("Hello", buffer.readLine().toString())
        assertEquals("World", buffer.readLine().toString())
    }

    @Test
    fun readLineWithCRLF() {
        val buffer = BufferFactory.managed().allocate(20.bytes)
        buffer.writeString("Hello\r\nWorld")
        buffer.resetForRead()

        assertEquals("Hello", buffer.readLine().toString())
        assertEquals("World", buffer.readLine().toString())
    }

    @Test
    fun readLineNoNewline() {
        val buffer = BufferFactory.managed().allocate(20.bytes)
        buffer.writeString("NoNewline")
        buffer.resetForRead()

        assertEquals("NoNewline", buffer.readLine().toString())
    }

    @Test
    fun readLineEmpty() {
        val buffer = BufferFactory.managed().allocate(10.bytes)
        buffer.writeString("\n\n")
        buffer.resetForRead()

        assertEquals("", buffer.readLine().toString())
        assertEquals("", buffer.readLine().toString())
    }

    @Test
    fun readLineWithCR() {
        val buffer = BufferFactory.managed().allocate(20.bytes)
        buffer.writeString("Hello\rWorld")
        buffer.resetForRead()

        assertEquals("Hello", buffer.readLine().toString())
        assertEquals("World", buffer.readLine().toString())
    }

    @Test
    fun readLineMixedEndings() {
        val buffer = BufferFactory.managed().allocate(50.bytes)
        buffer.writeString("Line1\nLine2\r\nLine3\rLine4")
        buffer.resetForRead()

        assertEquals("Line1", buffer.readLine().toString())
        assertEquals("Line2", buffer.readLine().toString())
        assertEquals("Line3", buffer.readLine().toString())
        assertEquals("Line4", buffer.readLine().toString())
    }
}
