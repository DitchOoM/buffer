package com.ditchoom.buffer.codec

import com.ditchoom.buffer.FluentTextPolicy
import com.ditchoom.buffer.Utf8

/**
 * The text policy a protocol sets once for every String field a codec reads or writes without its own `@UseTextPolicy`.
 * Absent means [Utf8.Strict]: ill-formed text fails loudly on every platform. Opt into substitution (or a custom
 * replacement) for a whole protocol with `context.with(TextPolicyKey, Utf8.Lenient)`; one field or message pins its own
 * with `@UseTextPolicy`, which wins over the context.
 */
object TextPolicyKey : CodecKey<FluentTextPolicy>

/** The policy generated and hand-written codecs read text with: the context's [TextPolicyKey], else [Utf8.Strict]. */
fun DecodeContext.textPolicy(): FluentTextPolicy = this[TextPolicyKey] ?: Utf8.Strict

/** The policy generated and hand-written codecs write text with: the context's [TextPolicyKey], else [Utf8.Strict]. */
fun EncodeContext.textPolicy(): FluentTextPolicy = this[TextPolicyKey] ?: Utf8.Strict
