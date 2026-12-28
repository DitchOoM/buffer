@file:OptIn(ExperimentalForeignApi::class)

package com.ditchoom.buffer.crypto

import com.ditchoom.buffer.crypto.cinterop.cryptokit.BCKS_OK
import com.ditchoom.buffer.crypto.cinterop.cryptokit.bcks_keychain_get
import com.ditchoom.buffer.crypto.cinterop.cryptokit.bcks_keychain_put
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDateGetAbsoluteTime
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionaryGetValue
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFTypeRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFAbsoluteTimeIntervalSince1970
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleWhenUnlockedThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrModificationDate
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecReturnAttributes
import kotlin.test.assertEquals

/*
 * One-byte keychain items through the shim's own calls, and items reached past it for what it never does: one under the
 * protection class earlier releases used, and an item's modification time.
 */

internal fun putByte(
    service: String,
    value: Byte,
    account: String = "one",
): Int =
    memScoped {
        val one = allocArray<UByteVar>(1)
        one[0] = value.toUByte()
        bcks_keychain_put(service, account, one, 1.convert())
    }

internal fun getStatus(
    service: String,
    account: String,
): Int =
    memScoped {
        val out = allocArray<UByteVar>(1)
        val len = alloc<platform.posix.size_tVar>()
        bcks_keychain_get(service, account, out, 1.convert(), len.ptr)
    }

internal fun readByte(
    service: String,
    account: String = "one",
): Byte =
    memScoped {
        val out = allocArray<UByteVar>(1)
        val len = alloc<platform.posix.size_tVar>()
        assertEquals(BCKS_OK, bcks_keychain_get(service, account, out, 1.convert(), len.ptr))
        out[0].toByte()
    }

/** Adds an item as an earlier release did, under `WhenUnlockedThisDeviceOnly`; returns the `OSStatus`. */
internal fun addUnderEarlierClass(
    service: String,
    account: String,
): Int =
    withItemQuery(service, account, kSecAttrAccessible, kSecAttrAccessibleWhenUnlockedThisDeviceOnly) { query ->
        SecItemAdd(query, null)
    }

/** The item's modification time, in whole seconds since the epoch. */
internal fun modifiedAt(
    service: String,
    account: String,
): Long =
    withItemQuery(service, account, kSecReturnAttributes, kCFBooleanTrue) { query ->
        memScoped {
            val found = alloc<CFTypeRefVar>()
            assertEquals(errSecSuccess, SecItemCopyMatching(query, found.ptr))
            val attributes: CFDictionaryRef? = found.value?.reinterpret()
            val modified = CFDictionaryGetValue(attributes, kSecAttrModificationDate)
            val sinceReferenceDate = CFDateGetAbsoluteTime(modified?.reinterpret())
            CFRelease(found.value)
            (sinceReferenceDate + kCFAbsoluteTimeIntervalSince1970).toLong()
        }
    }

private fun <T> withItemQuery(
    service: String,
    account: String,
    key: CFStringRef?,
    value: CFTypeRef?,
    use: (CFDictionaryRef?) -> T,
): T {
    val keys = kCFTypeDictionaryKeyCallBacks.ptr
    val query = CFDictionaryCreateMutable(null, 0, keys, kCFTypeDictionaryValueCallBacks.ptr)
    val serviceName = CFStringCreateWithCString(null, service, kCFStringEncodingUTF8)
    val accountName = CFStringCreateWithCString(null, account, kCFStringEncodingUTF8)
    try {
        CFDictionarySetValue(query, kSecClass, kSecClassGenericPassword)
        CFDictionarySetValue(query, kSecAttrService, serviceName)
        CFDictionarySetValue(query, kSecAttrAccount, accountName)
        CFDictionarySetValue(query, key, value)
        return use(query)
    } finally {
        CFRelease(serviceName)
        CFRelease(accountName)
        CFRelease(query)
    }
}
