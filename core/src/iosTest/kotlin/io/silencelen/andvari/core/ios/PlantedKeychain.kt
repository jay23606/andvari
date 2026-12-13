@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package io.silencelen.andvari.core.ios

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.pointed
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFRetain
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFTypeRefVar
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Foundation.NSNumber
import platform.Security.errSecDuplicateItem
import platform.Security.errSecItemNotFound
import platform.Security.errSecMissingEntitlement
import platform.Security.errSecParam
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessGroup
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlock
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecAttrSynchronizable
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitAll
import platform.Security.kSecReturnAttributes
import platform.Security.kSecReturnData
import platform.Security.kSecValueData

/**
 * Test bed only, no rule: a stand-in Keychain for the session-grade store ([KeychainStateFile]), handed to it through
 * the seam ([KeychainItemCalls]). It keeps generic passwords and models what matters here, as Apple documents it:
 *
 * - The caller holds two access groups: its own ([ownGroup], first) and the App Group it shares with both extensions
 *   ([sharedGroup]).
 * - A query that names no `kSecAttrAccessGroup` matches items in EVERY group the caller holds. A query that names a
 *   group matches that group only; a group the caller does not hold answers `errSecMissingEntitlement`.
 * - `SecItemUpdate` changes every item that matches.
 * - `SecItemCopyMatching` with one result answers the first match in the order the items were stored. The real order is
 *   not specified; a test that plants first gets the worst case.
 * - `SecItemAdd` with no group puts the item in the caller's first group (its own). An item with the same service,
 *   account and group already there is a duplicate.
 * - [locked], when set, is the answer to every call, and nothing is touched (an item there that cannot be read now).
 *
 * Every call is kept in [calls], with its dictionaries decoded.
 */
internal class PlantedKeychain(
    val ownGroup: String = OWN_GROUP,
    val sharedGroup: String = SHARED_GROUP,
) : KeychainItemCalls {
    class Item(
        val service: String,
        val account: String,
        var group: String,
        val accessible: String?,
        var text: String,
        val planted: Boolean,
    ) {
        /** How many updates reached this item. */
        var updates: Int = 0
    }

    enum class Kind { READ, UPDATE, ADD, DELETE }

    /** One dictionary the store handed over, decoded. */
    class Query(
        val genericPassword: Boolean,
        val service: String?,
        val account: String?,
        val group: String?,
        val accessible: String?,
        val text: String?,
        val returnData: Boolean,
        val returnAttributes: Boolean,
        val all: Boolean,
        val synchronizable: Boolean,
        val names: Set<String>,
    )

    class Call(val kind: Kind, val query: Query?, val attributes: Query?, val status: Int)

    val items: MutableList<Item> = mutableListOf()
    val calls: MutableList<Call> = mutableListOf()

    /** Set: every call answers this status and touches nothing. */
    var locked: Int? = null

    val groups: List<String> get() = listOf(ownGroup, sharedGroup)

    /** An item an extension adds: the store's service and account, in the App Group, with a class of its own choosing. */
    fun plant(text: String = PLANTED_TEXT, accessible: String = afterFirstUnlock()): Item =
        Item(SERVICE, ACCOUNT, sharedGroup, accessible, text, planted = true).also { items += it }

    /** The app's own item, as the store would have added it. */
    fun seedOwn(text: String): Item = Item(SERVICE, ACCOUNT, ownGroup, afterFirstUnlockThisDevice(), text, planted = false).also { items += it }

    fun inGroup(group: String): List<Item> = items.filter { it.group == group }

    fun callsOf(kind: Kind): List<Call> = calls.filter { it.kind == kind }

    /**
     * THE one place the store is made: its service and account as shipped, the app's own group, this stand-in as its
     * Keychain, and no pause between tries.
     */
    fun store(tries: Int = 1): KeychainStateFile =
        KeychainStateFile(SERVICE, ACCOUNT, ownGroup = ownGroup, tries = tries, pause = {}, calls = this)

    override fun itemCopyMatching(query: CFDictionaryRef?, result: CPointer<CFTypeRefVar>?): Int {
        val q = decode(query)
        val status = copy(q, result)
        calls += Call(Kind.READ, q, null, status)
        return status
    }

    override fun itemUpdate(query: CFDictionaryRef?, attributes: CFDictionaryRef?): Int {
        val q = decode(query)
        val a = decode(attributes)
        val status = update(q, a)
        calls += Call(Kind.UPDATE, q, a, status)
        return status
    }

    override fun itemAdd(attributes: CFDictionaryRef?, result: CPointer<CFTypeRefVar>?): Int {
        val a = decode(attributes)
        val status = add(a)
        calls += Call(Kind.ADD, a, null, status)
        return status
    }

    override fun itemDelete(query: CFDictionaryRef?): Int {
        val q = decode(query)
        val status = delete(q)
        calls += Call(Kind.DELETE, q, null, status)
        return status
    }

    private fun matching(q: Query?): Pair<Int, List<Item>> {
        if (q == null || !q.genericPassword) return errSecParam to emptyList()
        if (q.group != null && q.group !in groups) return errSecMissingEntitlement to emptyList()
        val found = items.filter {
            (q.service == null || it.service == q.service) &&
                (q.account == null || it.account == q.account) &&
                (q.group == null || it.group == q.group) &&
                (q.accessible == null || it.accessible == q.accessible)
        }
        return errSecSuccess to found
    }

    private fun copy(q: Query?, result: CPointer<CFTypeRefVar>?): Int {
        locked?.let { return it }
        val (status, found) = matching(q)
        if (status != errSecSuccess) return status
        if (found.isEmpty()) return errSecItemNotFound
        val query = q ?: return errSecParam
        val chosen = if (query.all) found else listOf(found.first())
        val answers: List<Any> = chosen.map { item ->
            if (query.returnAttributes) {
                val row = linkedMapOf<Any?, Any?>(
                    name(kSecAttrService) to item.service,
                    name(kSecAttrAccount) to item.account,
                    name(kSecAttrAccessGroup) to item.group,
                )
                item.accessible?.let { row[name(kSecAttrAccessible)] = it }
                if (query.returnData) row[name(kSecValueData)] = item.text.encodeToByteArray().toNSData()
                row
            } else {
                item.text.encodeToByteArray().toNSData()
            }
        }
        if (result != null) result.pointed.value = CFBridgingRetain(if (query.all) answers else answers.first())
        return errSecSuccess
    }

    private fun update(q: Query?, a: Query?): Int {
        locked?.let { return it }
        val (status, found) = matching(q)
        if (status != errSecSuccess) return status
        if (found.isEmpty()) return errSecItemNotFound
        val changes = a ?: return errSecParam
        for (item in found) {
            changes.text?.let { item.text = it }
            changes.group?.let { item.group = it }
            item.updates++
        }
        return errSecSuccess
    }

    private fun add(a: Query?): Int {
        locked?.let { return it }
        if (a == null || !a.genericPassword || a.service == null || a.account == null || a.text == null) return errSecParam
        val group = a.group ?: groups.first()
        if (group !in groups) return errSecMissingEntitlement
        if (items.any { it.service == a.service && it.account == a.account && it.group == group }) return errSecDuplicateItem
        items += Item(a.service, a.account, group, a.accessible, a.text, planted = false)
        return errSecSuccess
    }

    private fun delete(q: Query?): Int {
        locked?.let { return it }
        val (status, found) = matching(q)
        if (status != errSecSuccess) return status
        if (found.isEmpty()) return errSecItemNotFound
        items.removeAll(found)
        return errSecSuccess
    }

    private fun decode(dict: CFDictionaryRef?): Query? {
        if (dict == null) return null
        val map = CFBridgingRelease(CFRetain(dict)) as? Map<*, *> ?: return null
        fun str(key: CFStringRef?): String? = map[name(key)] as? String
        fun flag(key: CFStringRef?): Boolean {
            val v = map[name(key)]
            return v == true || (v as? NSNumber)?.boolValue == true
        }
        return Query(
            genericPassword = str(kSecClass) == name(kSecClassGenericPassword),
            service = str(kSecAttrService),
            account = str(kSecAttrAccount),
            group = str(kSecAttrAccessGroup),
            accessible = str(kSecAttrAccessible),
            text = (map[name(kSecValueData)] as? NSData)?.toByteArray()?.decodeToString(),
            returnData = flag(kSecReturnData),
            returnAttributes = flag(kSecReturnAttributes),
            all = str(kSecMatchLimit) == name(kSecMatchLimitAll),
            synchronizable = flag(kSecAttrSynchronizable),
            names = map.keys.mapNotNull { it as? String }.toSet(),
        )
    }

    companion object {
        /** The app's own access group in these tests: the team prefix is a stand-in, the app id is the shipped one. */
        const val OWN_GROUP: String = "TEAMPREFIX.com.andvaripass.app"

        val SHARED_GROUP: String get() = IosHostChoices.APP_GROUP
        val SERVICE: String get() = IosHostChoices.KEYCHAIN_SERVICE
        val ACCOUNT: String get() = IosAppLayout.SECURE_ACCOUNT

        /** What the extension writes into its planted item. */
        const val PLANTED_TEXT: String = "planted"

        /** A Security constant's text, as a bridged dictionary's key or value reads. */
        fun name(key: CFStringRef?): String = CFBridgingRelease(CFRetain(key)) as String

        fun afterFirstUnlockThisDevice(): String = name(kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)

        fun afterFirstUnlock(): String = name(kSecAttrAccessibleAfterFirstUnlock)
    }
}
