@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package io.silencelen.andvari.core.ios

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.pointed
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFRetain
import platform.CoreFoundation.CFTypeRefVar
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSNumber
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import platform.Security.errSecInteractionNotAllowed
import platform.Security.errSecItemNotFound
import platform.Security.errSecParam
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessGroup
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecReturnAttributes
import platform.Security.kSecReturnData
import platform.Security.kSecValueData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The probe that learns the app's own Keychain group ([KeychainOwnGroup]), against a stand-in Keychain whose add
 * reports a group of the test's choosing. Kotlin/Native simulator tests (the Mac).
 */
class KeychainOwnGroupProbeTest {
    /** Test bed only: keeps the probe's items, answers an add with the attributes of the item, reporting [reports]. */
    private class ProbeKeychain(
        /** The group the add reports; null: the answer has no group. */
        val reports: String?,
        val addStatus: Int = errSecSuccess,
    ) : KeychainItemCalls {
        class Call(val kind: String, val entries: Map<String, Any?>)

        val calls = ArrayList<Call>()
        val held = ArrayList<Map<String, Any?>>()

        private fun decode(dict: CFDictionaryRef?): Map<String, Any?> =
            (CFBridgingRelease(CFRetain(dict)) as? Map<*, *>).orEmpty().entries.associate { (k, v) -> k.toString() to v }

        override fun itemCopyMatching(query: CFDictionaryRef?, result: CPointer<CFTypeRefVar>?): Int {
            calls += Call("read", decode(query))
            return errSecParam
        }

        override fun itemUpdate(query: CFDictionaryRef?, attributes: CFDictionaryRef?): Int {
            calls += Call("update", decode(query))
            return errSecParam
        }

        override fun itemAdd(attributes: CFDictionaryRef?, result: CPointer<CFTypeRefVar>?): Int {
            val a = decode(attributes)
            calls += Call("add", a)
            if (addStatus != errSecSuccess) return addStatus
            held += a
            val answer = linkedMapOf<Any?, Any?>(service to a[service], account to a[account])
            reports?.let { answer[group] = it }
            if (flag(a[name(kSecReturnAttributes)]) && result != null) result.pointed.value = CFBridgingRetain(answer)
            return errSecSuccess
        }

        override fun itemDelete(query: CFDictionaryRef?): Int {
            val q = decode(query)
            calls += Call("delete", q)
            val gone = held.filter { it[service] == q[service] && it[account] == q[account] }
            held.removeAll(gone)
            return if (gone.isEmpty()) errSecItemNotFound else errSecSuccess
        }
    }

    private companion object {
        fun name(key: platform.CoreFoundation.CFStringRef?): String = PlantedKeychain.name(key)

        val service get() = name(kSecAttrService)
        val account get() = name(kSecAttrAccount)
        val group get() = name(kSecAttrAccessGroup)

        fun flag(v: Any?): Boolean = v == true || (v as? NSNumber)?.boolValue == true
    }

    // ---- 1: the group comes from the add's own answer

    @Test
    fun theAddAsksForItsAttributesAndTheGroupComesFromThatAnswer() {
        val keychain = ProbeKeychain(reports = PlantedKeychain.OWN_GROUP)
        assertEquals(PlantedKeychain.OWN_GROUP, KeychainOwnGroup.learn(keychain, log = {}))
        assertEquals(listOf("add", "delete"), keychain.calls.map { it.kind }, "only an add and a delete: no read")
        val add = keychain.calls.first().entries
        assertTrue(flag(add[name(kSecReturnAttributes)]), "the add asks for the item's attributes")
        assertFalse(name(kSecReturnData) in add, "and for no data")
        assertFalse(group in add, "the add names no group: the item goes to the app's default group")
    }

    // ---- 2: a throwaway item of its own service, no secret, deleted at once

    @Test
    fun theProbeIsAThrowawayItemOfItsOwnServiceWithNoSecretDeletedAtOnce() {
        val keychain = ProbeKeychain(reports = PlantedKeychain.OWN_GROUP)
        KeychainOwnGroup.learn(keychain, log = {})
        KeychainOwnGroup.learn(keychain, log = {})
        val adds = keychain.calls.filter { it.kind == "add" }.map { it.entries }
        assertEquals(2, adds.size)
        for (add in adds) {
            assertEquals(IosHostChoices.KEYCHAIN_SERVICE + ".group-probe", add[service])
            assertNotEquals(IosHostChoices.KEYCHAIN_SERVICE, add[service], "never the session store's service")
            assertEquals(PlantedKeychain.afterFirstUnlockThisDevice(), add[name(kSecAttrAccessible)])
            assertFalse(name(kSecValueData) in add, "no value: nothing secret is in it")
        }
        val accounts = adds.map { it[account] as String }
        assertTrue(accounts.all { it.isNotBlank() })
        assertNotEquals(accounts[0], accounts[1], "a new random account each time")
        val deletes = keychain.calls.filter { it.kind == "delete" }.map { it.entries }
        assertEquals(adds.map { it[service] to it[account] }, deletes.map { it[service] to it[account] }, "each deleted by its own service and account")
        assertTrue(deletes.all { it[group] == PlantedKeychain.OWN_GROUP }, "and the group it reported")
        assertTrue(keychain.held.isEmpty(), "nothing is left")
    }

    // ---- 3: fail closed

    @Test
    fun anAddThatReportsTheSharedGroupBuildsNoStoreAndLogsNoValue() {
        val keychain = ProbeKeychain(reports = IosHostChoices.APP_GROUP)
        val logged = ArrayList<String>()
        assertNull(KeychainOwnGroup.learn(keychain, log = { logged += it }))
        assertEquals(1, logged.size)
        assertTrue(logged.single().contains("SHARED_GROUP"), logged.single())
        assertFalse(logged.single().contains(IosHostChoices.APP_GROUP), "the group itself is never logged")
        assertFalse(logged.single().contains(keychain.calls.first().entries[account] as String), "nor the account")
        assertTrue(keychain.held.isEmpty(), "the probe's item is deleted all the same")

        // The seam: nothing is built, as for a first start that cannot be settled yet.
        val root = NSTemporaryDirectory() + "andvari-probe-" + NSUUID().UUIDString
        try {
            val layout = IosAppLayout.under(root, null, "io.silencelen.andvari.test.${NSUUID().UUIDString}")
            IosFiles.touch(layout.installMarker)
            val seam = IosAppSeam.build(
                layout,
                keyWrap = { null },
                oldStores = IosHostChoices.oldStores,
                bakedSpec = null,
                protectedDataAvailable = { true },
                deviceName = "iPhone",
                ownKeychainGroup = { KeychainOwnGroup.learn(ProbeKeychain(reports = IosHostChoices.APP_GROUP), log = {}) },
            )
            assertNull(seam, "a refused group builds nothing")
            assertFalse(IosFiles.exists("${layout.deviceStateDir}/device-state.json"), "and opens no device state")
        } finally {
            IosFiles.remove(root)
        }
    }

    @Test
    fun everyOtherGroupItMustNotTakeFailsClosedToo() {
        val cases = listOf(
            ProbeKeychain(reports = "") to "EMPTY",
            ProbeKeychain(reports = null) to "NO_GROUP",
            ProbeKeychain(reports = "group.com.silencelen.andvari") to "EXTENSION_GROUP",
            ProbeKeychain(reports = "TEAMPREFIX.com.andvaripass.app.autofill") to "EXTENSION_GROUP",
            ProbeKeychain(reports = PlantedKeychain.OWN_GROUP, addStatus = errSecInteractionNotAllowed) to "NO_ANSWER",
        )
        for ((keychain, why) in cases) {
            val logged = ArrayList<String>()
            assertNull(KeychainOwnGroup.learn(keychain, log = { logged += it }), why)
            assertTrue(logged.single().endsWith("($why)"), logged.single())
            assertTrue(keychain.held.isEmpty(), "$why: nothing is left")
            assertTrue(keychain.calls.none { it.kind == "read" || it.kind == "update" }, "$why: no read, no update")
        }
    }
}
