@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package io.silencelen.andvari.core.ios

import io.silencelen.andvari.core.ios.KeychainOwnGroupRule.Refusal
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.CoreFoundation.CFRetain
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.Foundation.CFBridgingRelease
import platform.Foundation.NSLog
import platform.Foundation.NSUUID
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessGroup
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecReturnAttributes

/**
 * The app's own Keychain access group, learned at run time, for the session-grade store ([KeychainStateFile]): never
 * written in, and never taken from a build setting (an unsigned simulator build can leave one empty).
 *
 * One throwaway generic password is added with NO access group, so it lands in the app's default group. With no
 * `keychain-access-groups` entitlement that default is the app's own application-identifier group,
 * `<team prefix>.com.andvaripass.app`; an App Group always comes after it (a JVM check reads the entitlements). The add
 * itself hands back the item's attributes (`kSecReturnAttributes`), and the group is read from that answer: there is no
 * separate read, which an item planted in a shared group could answer. The item has the service [PROBE_SERVICE], a new
 * random account each time, no value (nothing secret is in it), and the store's class
 * (`kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`). It is deleted right after by its class, service and account, and
 * the reported group when there is one. Only an add and a delete are made, through [KeychainItemCalls].
 *
 * Fails closed: any status but success, no group in the answer, or a group [KeychainOwnGroupRule] refuses (empty, the
 * shared App Group, a group an extension holds) gives null, and the store is not built ([IosAppSeam.build] returns null,
 * as for a first start it cannot settle yet). The reason is logged by name, with no value in the line.
 *
 * MAC DAY: that on a device the group reported is `<team>.com.andvaripass.app`, and that the add answers its
 * attributes. Before the first unlock since boot the add fails (the class), and the app asks again later.
 */
internal object KeychainOwnGroup {
    /** The probe's own Keychain service: never the session store's. */
    const val PROBE_SERVICE: String = IosHostChoices.KEYCHAIN_SERVICE + ".group-probe"

    sealed class Answer {
        class Own(val group: String) : Answer()

        class Refused(val why: Refusal) : Answer()
    }

    /** The app's own group, or null (logged by [log], by reason only) when it cannot be learned. */
    fun learn(
        calls: KeychainItemCalls = SystemKeychainItemCalls,
        account: String = NSUUID().UUIDString,
        log: (String) -> Unit = { NSLog(it) },
    ): String? = when (val answer = probe(calls, account)) {
        is Answer.Own -> answer.group
        is Answer.Refused -> {
            log("andvari: the saved sign-in store is not opened: the app's own Keychain group could not be learned (" + answer.why.name + ")")
            null
        }
    }

    /** One probe: add the throwaway item, read the group from the add's answer, delete it. */
    fun probe(calls: KeychainItemCalls, account: String): Answer = memScoped {
        val owned = CfOwned()
        try {
            val add = owned.dictionary(
                kSecClass to kSecClassGenericPassword,
                kSecAttrService to owned.retain(PROBE_SERVICE),
                kSecAttrAccount to owned.retain(account),
                kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
                kSecReturnAttributes to kCFBooleanTrue,
            )
            val out = alloc<CFTypeRefVar>()
            val status = calls.itemAdd(add, out.ptr)
            if (status != errSecSuccess) return@memScoped Answer.Refused(Refusal.NO_ANSWER)
            val attributes = CFBridgingRelease(out.value) as? Map<*, *>
            val groupKey = CFBridgingRelease(CFRetain(kSecAttrAccessGroup)) as? String
            val group = groupKey?.let { attributes?.get(it) as? String }
            // The item goes whatever it reported; its account is new, so this matches nothing else.
            calls.itemDelete(
                owned.dictionary(
                    kSecClass to kSecClassGenericPassword,
                    kSecAttrService to owned.retain(PROBE_SERVICE),
                    kSecAttrAccount to owned.retain(account),
                    *owned.group(group?.takeIf { it.isNotEmpty() }),
                ),
            )
            val why = KeychainOwnGroupRule.refusal(group)
            if (why == null && group != null) Answer.Own(group) else Answer.Refused(why ?: Refusal.NO_GROUP)
        } finally {
            owned.release()
        }
    }
}
