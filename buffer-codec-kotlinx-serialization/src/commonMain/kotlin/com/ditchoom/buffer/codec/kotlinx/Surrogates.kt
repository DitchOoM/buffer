package com.ditchoom.buffer.codec.kotlinx

import com.ditchoom.buffer.MalformedTextException
import com.ditchoom.buffer.Utf8
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The check [SurrogateScan] runs on every string: an unpaired UTF-16 surrogate, the one input
 * kotlinx-io's own UTF-8 encoder would silently turn into `?`, fails with
 * [MalformedTextException.UnpairedSurrogate] (the index within the string). Text without one
 * costs a scan and allocates nothing.
 *
 * The scan is the buffer library's: [Utf8.Strict] sizes the string and fails at the first
 * unpaired surrogate.
 */
internal object Surrogates {
    fun check(value: String) {
        Utf8.Strict.size(value)
    }

    fun check(value: Char) {
        if (value.isSurrogate()) throw MalformedTextException.UnpairedSurrogate(0)
    }

    /** Every string value and object key in [element]. */
    fun check(element: JsonElement) {
        when (element) {
            is JsonObject ->
                for ((key, item) in element) {
                    check(key)
                    check(item)
                }
            is JsonArray -> for (item in element) check(item)
            is JsonPrimitive -> if (element.isString) check(element.content)
        }
    }
}
