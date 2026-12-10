package com.ditchoom.buffer.codec.kotlinx

import com.ditchoom.buffer.MalformedTextException
import com.ditchoom.buffer.Utf8
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * What the encoder does with a string that holds an unpaired UTF-16 surrogate, the one input
 * kotlinx-io's own UTF-8 encoder would silently turn into `?`. A string without one is returned
 * as it is, with no allocation.
 *
 * The scan is the buffer library's: [Utf8.Strict] sizes the string and fails with
 * [MalformedTextException.UnpairedSurrogate] at the first unpaired surrogate.
 */
internal sealed class Surrogates {
    /** [value], or the string that stands in for it. */
    abstract fun checked(value: String): String

    /** [value], or the character that stands in for it. */
    abstract fun checked(value: Char): Char

    /** An unpaired surrogate is an error: the [Utf8.Strict] failure, with the index within the string. */
    data object Reject : Surrogates() {
        override fun checked(value: String): String {
            Utf8.Strict.size(value)
            return value
        }

        override fun checked(value: Char): Char = if (value.isSurrogate()) throw MalformedTextException.UnpairedSurrogate(0) else value
    }

    /** Each unpaired surrogate becomes U+FFFD, as [Utf8.Lenient] writes it. */
    data object Substitute : Surrogates() {
        override fun checked(value: String): String =
            try {
                Utf8.Strict.size(value)
                value
            } catch (
                @Suppress("SwallowedException") unpaired: MalformedTextException.UnpairedSurrogate,
            ) {
                substituted(value, unpaired.charIndex)
            }

        override fun checked(value: Char): Char = if (value.isSurrogate()) REPLACEMENT else value

        private fun substituted(
            value: String,
            firstUnpaired: Int,
        ): String {
            val out = StringBuilder(value.length)
            out.append(value, 0, firstUnpaired)
            var i = firstUnpaired
            while (i < value.length) {
                val ch = value[i]
                when {
                    ch.isHighSurrogate() && i + 1 < value.length && value[i + 1].isLowSurrogate() -> {
                        out.append(ch).append(value[i + 1])
                        i++
                    }
                    ch.isSurrogate() -> out.append(REPLACEMENT)
                    else -> out.append(ch)
                }
                i++
            }
            return out.toString()
        }

        private const val REPLACEMENT = '�'
    }

    /**
     * [element] with every string value and object key passed through [checked]; the same instance
     * when none changed. Two keys that substitute to the same string collapse into one entry, as a
     * [JsonObject] holds each key once.
     */
    fun checked(element: JsonElement): JsonElement =
        when (element) {
            is JsonObject -> checkedObject(element)
            is JsonArray -> checkedArray(element)
            is JsonPrimitive -> checkedPrimitive(element)
        }

    private fun checkedPrimitive(element: JsonPrimitive): JsonElement {
        if (!element.isString) return element
        val content = element.content
        val checked = checked(content)
        return if (checked === content) element else JsonPrimitive(checked)
    }

    private fun checkedArray(element: JsonArray): JsonElement {
        var rebuilt: ArrayList<JsonElement>? = null
        for ((index, item) in element.withIndex()) {
            val checked = checked(item)
            if (rebuilt == null &&
                checked !== item
            ) {
                rebuilt = ArrayList<JsonElement>(element.size).apply { addAll(element.subList(0, index)) }
            }
            rebuilt?.add(checked)
        }
        return if (rebuilt == null) element else JsonArray(rebuilt)
    }

    private fun checkedObject(element: JsonObject): JsonElement {
        var rebuilt: LinkedHashMap<String, JsonElement>? = null
        var index = 0
        for ((key, item) in element) {
            val checkedKey = checked(key)
            val checkedItem = checked(item)
            if (rebuilt == null && (checkedKey !== key || checkedItem !== item)) {
                rebuilt = LinkedHashMap<String, JsonElement>(element.size)
                for ((earlierKey, earlier) in element) {
                    if (rebuilt.size == index) break
                    rebuilt[earlierKey] = earlier
                }
            }
            rebuilt?.put(checkedKey, checkedItem)
            index++
        }
        return if (rebuilt == null) element else JsonObject(rebuilt)
    }
}
