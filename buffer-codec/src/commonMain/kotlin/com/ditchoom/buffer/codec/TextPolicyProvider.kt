package com.ditchoom.buffer.codec

import com.ditchoom.buffer.FluentTextPolicy

/**
 * Referenced from `@UseTextPolicy(policy = MyPolicyHolder::class)` for custom policies:
 * annotations cannot hold instances, so a Kotlin `object` implementing this interface names
 * the policy instead — the same pattern as `@UseCodec`'s codec objects. A `String` field with no
 * `@UseTextPolicy` uses `Utf8.Strict`; the choice is fixed at compile time.
 */
interface TextPolicyProvider {
    val policy: FluentTextPolicy
}
