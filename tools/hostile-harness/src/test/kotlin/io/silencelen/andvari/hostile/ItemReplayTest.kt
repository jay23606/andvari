package io.silencelen.andvari.hostile

import io.silencelen.andvari.cli.AccountSession
import io.silencelen.andvari.cli.SyncOutcome
import io.silencelen.andvari.cli.e2e.ItemCounterCliSeam.DELETED
import io.silencelen.andvari.cli.e2e.ItemCounterCliSeam.OLDER
import io.silencelen.andvari.cli.e2e.ItemCounterCliSeam.OLDER_WON
import io.silencelen.andvari.cli.e2e.ItemCounterCliSeam.Told
import io.silencelen.andvari.cli.e2e.ItemCounterCliSeam.told
import io.silencelen.andvari.cli.e2e.synced
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.items.ItemResult
import io.silencelen.andvari.core.client.items.Written
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.hostile.proxy.Req
import io.silencelen.andvari.hostile.proxy.Resp
import io.silencelen.andvari.hostile.proxy.Rule
import io.silencelen.andvari.hostile.proxy.answer
import io.silencelen.andvari.hostile.proxy.arr
import io.silencelen.andvari.hostile.proxy.editEach
import io.silencelen.andvari.hostile.proxy.fullSyncPage
import io.silencelen.andvari.hostile.proxy.long
import io.silencelen.andvari.hostile.proxy.serveVaultRows
import io.silencelen.andvari.hostile.proxy.set
import io.silencelen.andvari.hostile.proxy.str
import io.silencelen.andvari.hostile.proxy.withVaultRowsFrom
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * One item served again as it was (spec 02 §2: an item's seal binds its vault, its id and its format version, not its
 * rev; spec 02 §7: the server keeps the last versions of an item and the last version of a deleted one). The server
 * serves a kept version of an item as the live row under a fresh rev, after a `410` in the whole list, as a deleted item
 * brought back, or with the conflict mark. Each version opens, so only the per-item counter inside the sealed document
 * tells the device what it holds is newer. A device that held the newer version keeps it, or keeps the item deleted,
 * and says so; a row marked as a conflict is the item, and the newer version stays visible as a conflict copy. A device
 * that never held the item takes what it is first served: the stated limit.
 *
 * The lie rides the real server's own answers: the rule puts the item's row into the `/sync` answer when it would not
 * carry it, with the blob of a version the server keeps (asked with the device's own credentials) and the answer's own
 * rev. Each scenario asserts the lie reached the device.
 */
class ItemReplayTest {
    private fun <T> ItemResult<T>.ok(what: String): T = when (this) {
        is ItemResult.Ok -> value
        is ItemResult.Failed -> throw AssertionError("$what: $why")
    }

    private fun passwordAt(n: Long) = "password at $n"

    /** The login as Alice writes it at counter [n]: its password names the version. */
    private fun version(n: Long) = ItemDoc(type = "login", name = "Router", login = LoginData(username = "admin", password = passwordAt(n)))

    private fun AccountSession.password(itemId: String): String? = items.open(itemId)?.doc?.login?.password

    /** The password of every item [vaultId] shows on this device. */
    private fun AccountSession.passwords(vaultId: String): List<String?> =
        items.items().filter { it.vaultId == vaultId }.map { items.open(it.itemId)?.doc?.login?.password }

    /** Alice and Bob share "Family", Bob as a writer. Alice wrote the login [x] three times; Bob holds the third version. */
    private class Family(val a: AccountSession, val b: AccountSession, val v: String, val x: String)

    private suspend fun World.family(): Family {
        operator()
        val ah = member("alice", "alice@example.com")
        val bh = member("bob", "bob@example.com")
        val v = sharedVault(ah, bh)
        val a = account(ah)
        val b = account(bh)
        a.synced()
        val x = a.items.save(null, version(1), v).ok("Alice's new login").itemId
        for (n in 2L..3L) a.items.save(x, version(n), v).ok("Alice's edit to $n")
        b.synced()
        assertEquals(passwordAt(3), b.password(x), "rig: Bob holds the version at 3")
        return Family(a, b, v, x)
    }

    /** Alice writes elsewhere (her personal vault): the server's rev moves on, so the next answer's rev is above Bob's cursor. */
    private suspend fun Family.revMovesOn() {
        a.items.save(null, version(0).copy(name = "Elsewhere")).ok("Alice's write elsewhere")
    }

    /** What a rule served: how many rows it wrote, the rev it wrote them under, and the rule itself. */
    private class Served {
        val rows = AtomicInteger()
        val rev = AtomicLong(-1)
        lateinit var rule: Rule
    }

    private val oldest: (List<JsonObject>) -> JsonObject = { versions -> versions.minBy { assertNotNull(it.long("rev")) } }
    private val newest: (List<JsonObject>) -> JsonObject = { versions -> versions.maxBy { assertNotNull(it.long("rev")) } }

    /**
     * The next [times] `/sync` answers to [tag] that [where] picks (null: every one) carry the row of [f]'s item as a
     * server that keeps versions can write it: the kept version [pick] chooses from the item's versions, live, under the
     * answer's own rev, with [conflict] as its mark. The row is put into the answer when the answer would not carry it.
     */
    private fun World.serveKeptVersion(
        tag: String, f: Family, pick: (List<JsonObject>) -> JsonObject, conflict: Boolean = false, times: Int? = 1, where: (Req) -> Boolean = { true },
    ): Served {
        val served = Served()
        served.rule = proxy.on(WireRoute.SYNC, tag, name = "kept version of ${f.x}@$tag", times = times, where = where) { x ->
            val real = x.forward()
            if (!real.ok) real else {
                val full = assertNotNull(x.fullSyncPage(), "the whole list, as the server would send it")
                val versions = assertNotNull(x.ask(WireRoute.ITEM_VERSIONS, mapOf("itemId" to f.x)).json?.arr("versions"), "the item's kept versions")
                val old = pick(versions.map { it as JsonObject })
                real.withJson { page ->
                    val rev = assertNotNull(page.long("rev"), "the answer's rev")
                    page.withVaultRowsFrom(full, f.v, items = true).editEach("items") { row ->
                        if (row.str("itemId") != f.x) row else {
                            served.rows.incrementAndGet()
                            served.rev.set(rev)
                            row.set("blob", assertNotNull(old.str("blob"))).set("formatVersion", assertNotNull(old.long("formatVersion"))).set("rev", rev)
                                .set("deleted", JsonPrimitive(false)).set("conflict", JsonPrimitive(conflict))
                        }
                    }
                }
            }
        }
        return served
    }

    /**
     * An older version of an item, served under a fresh rev, is never shown: the device keeps the newer version under the
     * served rev, says so once (the vault, one item, its name), and its next edit puts the newer version back on the
     * server with no conflict.
     */
    @Test fun anOlderVersionOfAnItemServedUnderAFreshRevIsNeverShownAndTheDeviceSaysSo() = world {
        val f = family()
        f.revMovesOn()
        val served = serveKeptVersion("bob", f, oldest)
        f.b.synced()
        assertEquals(1, served.rows.get(), "the version at 1 reached the device")
        assertEquals(served.rev.get(), f.b.items.envelopes().single { it.itemId == f.x }.rev, "under the answer's rev")
        assertEquals(passwordAt(3), f.b.password(f.x), "the newer version stays")
        assertTrue(f.b.passwords(f.v).none { it == passwordAt(1) }, "the older version is shown nowhere: ${f.b.passwords(f.v)}")
        assertEquals(listOf(Told(f.v, OLDER, 1, "Router")), told(f.b.items), "the device says so")

        val shown = assertNotNull(f.b.items.open(f.x)).doc
        assertEquals(Written.APPLIED, f.b.items.save(f.x, shown.copy(notes = "edited by Bob"), f.v).ok("Bob's edit").outcome, "applied, not a conflict")
        f.a.synced()
        assertEquals(passwordAt(3), f.a.password(f.x), "the server holds the newer version again")
        assertEquals("edited by Bob", f.a.items.open(f.x)?.doc?.notes)
        assertEquals(1, f.a.passwords(f.v).size, "no conflict copy was made")
    }

    /** The same older version in the whole list after a `410 resync_required`: the rows held are read before the resync replaces them. */
    @Test fun anOlderVersionInTheWholeListAfterAResyncDemandIsNeverShown() = world {
        val f = family()
        f.revMovesOn()
        proxy.on(WireRoute.SYNC, "bob", name = "410@bob", times = 1, where = { it.queryParam("since") != "0" }, handler = answer { Resp.error(410, "resync_required") })
        val served = serveKeptVersion("bob", f, oldest, where = { it.queryParam("since") == "0" })
        val mark = proxy.mark()
        f.b.synced()
        assertTrue(proxy.requests(WireRoute.SYNC, "bob", mark).any { it.queryParam("since") == "0" }, "the device asked for the whole list")
        assertEquals(1, served.rows.get(), "the whole list carried the version at 1")
        assertEquals(passwordAt(3), f.b.password(f.x), "the newer version stays across the resync")
        assertTrue(f.b.passwords(f.v).none { it == passwordAt(1) }, "the older version is shown nowhere: ${f.b.passwords(f.v)}")
        assertEquals(listOf(Told(f.v, OLDER, 1, "Router")), told(f.b.items), "the device says so")
    }

    /**
     * A deleted item served live again with its last version stays deleted on a device that saw it deleted: not listed,
     * not opened, said once. The cursor moves. A restore from the trash (sealed above the item's highest counter) brings
     * it back with nothing more said.
     */
    @Test fun aDeletedItemServedLiveAgainStaysDeletedOnADeviceThatSawItDeleted() = world {
        val f = family()
        assertEquals(Written.APPLIED, f.a.items.remove(f.x).ok("Alice deletes the login"))
        f.b.synced()
        assertNull(f.b.items.item(f.x), "rig: the deletion reached Bob's device")
        f.revMovesOn()
        val served = serveKeptVersion("bob", f, newest)
        val outcome = f.b.sync()
        assertEquals(1, served.rows.get(), "the deleted item's last version reached the device, live")
        assertEquals(SyncOutcome.Synced(served.rev.get()), outcome, "the sync went through at the answer's rev")
        assertNull(f.b.items.item(f.x), "the item stays deleted")
        assertNull(f.b.items.open(f.x), "it is not opened, so it is not filled")
        assertTrue(f.b.passwords(f.v).isEmpty(), "nothing of it is shown: ${f.b.passwords(f.v)}")
        assertEquals(listOf(Told(f.v, DELETED, 1, "Router")), told(f.b.items), "the device says so")

        // The server itself still holds the deletion: Alice's restore from her trash is a newer version.
        val trashed = f.a.items.deletedItems().ok("Alice's trash").single { it.itemId == f.x }
        f.a.items.restoreDeleted(f.x, f.v, assertNotNull(trashed.doc, "the trash names the login")).ok("Alice's restore")
        f.b.synced()
        assertEquals(passwordAt(3), f.b.password(f.x), "the restore is taken")
        assertEquals(listOf(Told(f.v, DELETED, 1, "Router")), told(f.b.items), "nothing more is said")
    }

    /**
     * An older version served again with the conflict mark, and no copy row: the marked row is the item (the server's
     * newest-write rule stands), the newer version this device held is kept as a visible conflict copy, and the device
     * says so. On the other device too both versions are shown: nothing is lost without a word.
     */
    @Test fun anOlderVersionServedWithTheConflictMarkLeavesTheNewerOneAsAVisibleCopy() = world {
        val f = family()
        f.revMovesOn()
        val served = serveKeptVersion("bob", f, oldest, conflict = true)
        f.b.synced()
        f.b.synced()
        assertEquals(1, served.rows.get(), "the version at 1 reached the device, marked as a conflict")
        assertEquals(passwordAt(1), f.b.password(f.x), "the marked row is the item")
        val copies = f.b.items.items().filter { it.vaultId == f.v && it.itemId != f.x }
        assertEquals(1, copies.size, "one conflict copy: ${copies.map { it.doc.name }}")
        val copy = assertNotNull(f.b.items.open(copies.single().itemId)).doc
        assertTrue(copy.name.startsWith("Router (conflict "), copy.name)
        assertEquals(passwordAt(3), copy.login?.password, "the copy holds the newer version this device held")
        assertEquals(listOf(Told(f.v, OLDER_WON, 1, "Router")), told(f.b.items), "the device says so")
        f.a.synced()
        assertEquals(listOf(passwordAt(1), passwordAt(3)), f.a.passwords(f.v).sortedBy { it }, "the other device shows both versions")
    }

    /**
     * A device that never held the item (a new sign-in of Bob's account) takes the version it is first served: the stated
     * limit, with nothing said. The true row, served again, replaces it.
     */
    @Test fun aDeviceThatNeverHeldTheItemTakesTheVersionItIsFirstServed() = world {
        val f = family()
        val n = account(passwordDevice("bob-new", "bob@example.com"))
        val served = serveKeptVersion("bob-new", f, oldest, times = null)
        n.synced()
        assertTrue(served.rows.get() >= 1, "the version at 1 reached the new device")
        assertEquals(passwordAt(1), n.password(f.x), "first sight takes what is served")
        assertTrue(told(n.items).isEmpty(), "with nothing held, nothing is said")
        served.rule.remove()
        proxy.serveVaultRows("bob-new", f.v, items = true)
        n.synced()
        assertEquals(passwordAt(3), n.password(f.x), "the true row, served again, is taken")
        assertTrue(told(n.items).isEmpty())
    }
}
