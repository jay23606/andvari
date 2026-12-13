@file:OptIn(ExperimentalForeignApi::class)

package io.silencelen.andvari.core.ios

import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFTypeRefVar
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.SecItemUpdate

/**
 * The four Keychain item calls the session-grade store ([KeychainStateFile]) makes, behind one interface, so a test can
 * stand in for the Keychain: a simulator test process has none (it answers `errSecMissingEntitlement`), and no real
 * Keychain lets a test plant an item in another access group the way an extension could.
 *
 * The store builds every dictionary itself and hands it over as it is. Nothing here adds, drops or rewrites an
 * attribute: [SystemKeychainItemCalls] forwards each call to the Security framework unchanged, and a stand-in only
 * reads what it is given.
 */
internal interface KeychainItemCalls {
    /** `SecItemCopyMatching(query, result)`. */
    fun itemCopyMatching(query: CFDictionaryRef?, result: CPointer<CFTypeRefVar>?): Int

    /** `SecItemUpdate(query, attributes)`. */
    fun itemUpdate(query: CFDictionaryRef?, attributes: CFDictionaryRef?): Int

    /** `SecItemAdd(attributes, result)`. */
    fun itemAdd(attributes: CFDictionaryRef?, result: CPointer<CFTypeRefVar>?): Int

    /** `SecItemDelete(query)`. */
    fun itemDelete(query: CFDictionaryRef?): Int
}

/** The Security framework itself: what the shipped store is built with. */
internal object SystemKeychainItemCalls : KeychainItemCalls {
    override fun itemCopyMatching(query: CFDictionaryRef?, result: CPointer<CFTypeRefVar>?): Int = SecItemCopyMatching(query, result)

    override fun itemUpdate(query: CFDictionaryRef?, attributes: CFDictionaryRef?): Int = SecItemUpdate(query, attributes)

    override fun itemAdd(attributes: CFDictionaryRef?, result: CPointer<CFTypeRefVar>?): Int = SecItemAdd(attributes, result)

    override fun itemDelete(query: CFDictionaryRef?): Int = SecItemDelete(query)
}
