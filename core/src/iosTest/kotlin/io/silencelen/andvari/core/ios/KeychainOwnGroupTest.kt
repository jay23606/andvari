package io.silencelen.andvari.core.ios

import io.silencelen.andvari.core.ios.PlantedKeychain.Companion.OWN_GROUP
import io.silencelen.andvari.core.ios.PlantedKeychain.Companion.PLANTED_TEXT
import io.silencelen.andvari.core.ios.PlantedKeychain.Companion.SHARED_GROUP
import io.silencelen.andvari.core.ios.PlantedKeychain.Companion.afterFirstUnlockThisDevice
import io.silencelen.andvari.core.ios.PlantedKeychain.Companion.name
import io.silencelen.andvari.core.ios.PlantedKeychain.Kind
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Security.errSecInteractionNotAllowed
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessControl
import platform.Security.kSecAttrSynchronizable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The session-grade store's Keychain item (the session's tokens, a waiting operator-help request key and the sealed
 * vault-key record) belongs to the app alone. Both extensions hold the App Group's access group, and a Keychain query
 * that names no group spans every group the app holds. So the store's read, update and add each name the app's OWN
 * access group, never the shared one: an item an extension plants in the App Group under the same service and account
 * is then never read as the app's, and never receives a token write. The delete may stay broad (it also clears a
 * planted item).
 *
 * Run against a stand-in Keychain ([PlantedKeychain]) through the store's seam ([KeychainItemCalls]): a simulator test
 * process has no Keychain, and no real one lets a test plant an item in another group.
 */
@OptIn(ExperimentalForeignApi::class)
class KeychainOwnGroupTest {
    private val first = """{"t":"one"}"""
    private val second = """{"t":"two"}"""

    // ---- every call names the app's own group

    @Test
    fun everyReadUpdateAndAddTheStoreMakesNamesTheAppsOwnGroup() {
        val keychain = PlantedKeychain()
        val store = keychain.store()
        store.replace(first)
        store.replace(second)
        assertEquals(second, store.read())

        val asked = keychain.calls.filter { it.kind != Kind.DELETE }
        for (kind in listOf(Kind.READ, Kind.UPDATE, Kind.ADD)) {
            assertTrue(asked.any { it.kind == kind }, "the store made a $kind call through the seam")
        }
        for (call in asked) {
            assertEquals(OWN_GROUP, call.query?.group, "the ${call.kind} names the app's own access group")
            assertNotEquals(SHARED_GROUP, call.query?.group, "the ${call.kind} never names the App Group")
        }
    }

    // ---- a planted item in the shared group

    @Test
    fun aPlantedItemInTheSharedGroupNeverReceivesATokenWrite() {
        val keychain = PlantedKeychain()
        val planted = keychain.plant()
        val store = keychain.store()
        store.replace(first)
        store.replace(second)

        assertEquals(PLANTED_TEXT, planted.text, "the planted item still holds only what the extension wrote")
        assertEquals(0, planted.updates, "no update reached the planted item")
        assertEquals(SHARED_GROUP, planted.group, "and it was not moved")
        assertEquals(listOf(second), keychain.inGroup(OWN_GROUP).map { it.text }, "the app's own item holds the session")
        for (item in keychain.items.filter { it.group != OWN_GROUP }) {
            assertFalse(item.text == first || item.text == second, "no session text outside the app's own group")
        }
    }

    @Test
    fun anItemPlantedAfterTheSignInIsNeverUpdated() {
        val keychain = PlantedKeychain()
        keychain.seedOwn(first)
        val planted = keychain.plant()
        val store = keychain.store()
        store.replace(second)

        assertEquals(PLANTED_TEXT, planted.text, "the token rotation did not write into the planted item")
        assertEquals(0, planted.updates)
        assertEquals(listOf(second), keychain.inGroup(OWN_GROUP).map { it.text })
        assertEquals(second, store.read())
    }

    @Test
    fun aReadWithAPlantedItemBesideTheOwnAnswersTheOwn() {
        val keychain = PlantedKeychain()
        keychain.plant() // stored first: a read that spans both groups would answer it
        keychain.seedOwn(first)
        val store = keychain.store()

        assertEquals(first, store.read(), "the read answers the app's own item")
        assertFalse(store.unreadable)
    }

    // ---- with no item of its own

    @Test
    fun withNoItemOfItsOwnTheReadAnswersNoneNotThePlantedItem() {
        val keychain = PlantedKeychain()
        keychain.plant()
        val store = keychain.store(tries = 2)

        assertNull(store.read(), "no item of the app's own reads as nothing")
        assertFalse(store.unreadable, "nothing, not 'cannot be read now'")
        val reads = keychain.callsOf(Kind.READ)
        assertEquals(1, reads.size, "a 'not found' is not asked again")
        assertEquals(errSecItemNotFound, reads.single().status)
        assertEquals(OWN_GROUP, reads.single().query?.group)
    }

    // ---- the add

    @Test
    fun theAddPutsTheItemInTheAppsOwnGroupWithTodaysClass() {
        val keychain = PlantedKeychain()
        val store = keychain.store()
        store.replace(first)

        val adds = keychain.callsOf(Kind.ADD)
        assertEquals(1, adds.size, "one add on an empty Keychain")
        val add = adds.single()
        assertEquals(errSecSuccess, add.status)
        val q = add.query ?: error("the add handed over no dictionary")
        assertTrue(q.genericPassword, "a generic password")
        assertEquals(PlantedKeychain.SERVICE, q.service)
        assertEquals(PlantedKeychain.ACCOUNT, q.account)
        assertEquals(OWN_GROUP, q.group, "the add names the app's own access group")
        assertEquals(afterFirstUnlockThisDevice(), q.accessible, "the class stays after-first-unlock, this device only")
        assertFalse(q.synchronizable, "never synchronizable")
        assertFalse(name(kSecAttrSynchronizable) in q.names, "no synchronizable attribute at all")
        assertFalse(name(kSecAttrAccessControl) in q.names, "no access control is added beside the class")
        assertEquals(first, q.text)

        val item = keychain.items.single()
        assertEquals(OWN_GROUP, item.group)
        assertEquals(afterFirstUnlockThisDevice(), item.accessible)
    }

    // ---- positive controls: the app's own item, as today

    @Test
    fun theAppsOwnItemIsReadAndUpdatedAsToday() {
        val keychain = PlantedKeychain()
        val own = keychain.seedOwn(first)
        val store = keychain.store()

        assertEquals(first, store.read())
        assertFalse(store.unreadable)

        store.replace(second)
        val updates = keychain.callsOf(Kind.UPDATE)
        assertEquals(1, updates.size, "one update")
        assertEquals(errSecSuccess, updates.single().status)
        assertTrue(keychain.callsOf(Kind.ADD).isEmpty(), "an item that is there is updated in place, never added again")
        assertSame(own, keychain.items.single(), "still the one item")
        assertEquals(second, own.text)
        assertEquals(1, own.updates)
        assertEquals(second, store.read())

        assertTrue(store.delete())
        assertTrue(keychain.items.isEmpty(), "the delete removes it")
        assertNull(store.read())
        assertFalse(store.unreadable)
    }

    @Test
    fun anItemThatCannotBeReadNowIsStillUnreadableNeverNothing() {
        val keychain = PlantedKeychain()
        val own = keychain.seedOwn(first)
        val store = keychain.store(tries = 3)
        keychain.locked = errSecInteractionNotAllowed

        assertNull(store.read(), "core is handed nothing")
        assertTrue(store.unreadable, "and the first screen is told it cannot be read now")
        assertEquals(3, keychain.callsOf(Kind.READ).size, "asked again before giving up")
        assertFailsWith<IllegalStateException> { store.replace(second) }
        assertEquals(first, own.text, "nothing was written over it")

        keychain.locked = null
        assertEquals(first, store.read())
        assertFalse(store.unreadable)
    }

    @Test
    fun theDeleteStillClearsTheAppsOwnItemWithAPlantedOneBeside() {
        val keychain = PlantedKeychain()
        keychain.plant()
        keychain.seedOwn(first)
        val store = keychain.store()

        assertTrue(store.delete(), "gone, or never there")
        assertTrue(keychain.inGroup(OWN_GROUP).isEmpty(), "the app's own item is gone")
    }
}
