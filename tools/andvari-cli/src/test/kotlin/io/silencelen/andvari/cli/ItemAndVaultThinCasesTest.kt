package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.client.items.ItemFailure
import io.silencelen.andvari.core.client.items.ItemRefusal
import io.silencelen.andvari.core.client.log.VaultLogStatus
import io.silencelen.andvari.core.client.state.VaultRecord
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Items and shared vaults at the command line, against the real server: a card and a note through put, get, list and
 * delete; a login with a one-time key; get and delete of a login; a vault deleted by its owner and restored; and a
 * vault whose history went back (listed with its state, not open in that run of the tool, nothing written to it).
 */
class ItemAndVaultThinCasesTest {
    private val json = Json

    private fun stdin(text: String) = CliRun.lines(text)

    /** The id `item put` printed (`stored <id> (applied)`). */
    private fun storedId(out: String): String =
        Regex("stored (\\S+) \\(").find(out)?.groupValues?.get(1) ?: error("no item id in: $out")

    private fun doc(out: String): JsonObject = json.parseToJsonElement(out.trim()).jsonObject

    private fun sub(o: JsonObject, key: String): JsonObject = o[key]!!.jsonObject

    private fun field(o: JsonObject, key: String): String = o[key]!!.jsonPrimitive.content

    /**
     * Makes the vault [vaultId] a vault whose history went back for the account of [home]: the account's own record of it
     * names another genesis, as a served history that does not continue the one this device holds would.
     */
    private fun freeze(s: TestServer, home: File, email: String, vaultId: String) = runBlocking {
        val secure = CliRun.home(home).secureState()
        val host = Host(CliHome(home).deviceState(), secure, s::now, http = s.httpFor())
        assertEquals(SavedSessions.Reopen.Reopened, SavedSessions(secure).reopen(host, s.origin, email, Steps.PASSWORD.toCharArray()))
        val held = host.session(s.origin)!!
        val account = AccountSession(host, held)
        account.sync()
        account.store.update { d -> d.copy(vaults = d.vaults + (vaultId to VaultRecord(vaultId, "0".repeat(64), 0, "0".repeat(64)))) }
        assertTrue(account.logs.refresh(vaultId, null, null, force = true) is VaultLogStatus.Frozen)
    }

    @Test fun aCardThroughPutGetListAndDelete() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("cards@example.org")
            val card = """{"type":"card","name":"Travel card","card":{"cardholderName":"A Holder","number":"4111111111111111","expMonth":"12","expYear":"2031","securityCode":"123","brand":"visa"}}"""
            val id = storedId(w.run(me, "item", "put", "personal", stdin = stdin(card)).ok())

            val got = doc(w.run(me, "item", "get", "personal", id).ok())
            assertEquals("card", field(got, "type"))
            assertEquals("Travel card", field(got, "name"))
            val c = sub(got, "card")
            assertEquals("A Holder", field(c, "cardholderName"))
            assertEquals("4111111111111111", field(c, "number"))
            assertEquals("12", field(c, "expMonth"))
            assertEquals("2031", field(c, "expYear"))
            assertEquals("123", field(c, "securityCode"))
            assertEquals("visa", field(c, "brand"))

            assertTrue(w.run(me, "item", "list", "personal").ok().lines().any { it.contains(id) && it.contains("Travel card") })

            w.run(me, "item", "delete", "personal", id).ok()
            assertTrue(w.run(me, "item", "list", "personal").ok().lines().none { it.contains(id) })
            val again = w.run(me, "item", "get", "personal", id)
            assertEquals(1, again.code, again.out + again.err)
            assertTrue(again.err.contains("no such item"), again.err)
        }
    }

    @Test fun aNoteThroughPutGetListAndDelete() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("notes@example.org")
            val note = """{"type":"note","name":"Door code","notes":"the spare key is under the blue pot"}"""
            val id = storedId(w.run(me, "item", "put", "personal", stdin = stdin(note)).ok())

            val got = doc(w.run(me, "item", "get", "personal", id).ok())
            assertEquals("note", field(got, "type"))
            assertEquals("Door code", field(got, "name"))
            assertEquals("the spare key is under the blue pot", field(got, "notes"))

            assertTrue(w.run(me, "item", "list", "personal").ok().lines().any { it.contains(id) && it.contains("Door code") })

            w.run(me, "item", "delete", "personal", id).ok()
            assertTrue(w.run(me, "item", "list", "personal").ok().lines().none { it.contains(id) })
            val again = w.run(me, "item", "get", "personal", id)
            assertEquals(1, again.code, again.out + again.err)
            assertTrue(again.err.contains("no such item"), again.err)
        }
    }

    @Test fun aLoginWithAOneTimeKeyComesBackUnchanged() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("otp@example.org")
            val key = "otpauth://totp/Example:me?secret=JBSWY3DPEHPK3PXP&issuer=Example"
            val login = """{"type":"login","name":"With key","login":{"username":"me","password":"pw-1","totp":"$key"}}"""
            val id = storedId(w.run(me, "item", "put", "personal", stdin = stdin(login)).ok())

            val got = doc(w.run(me, "item", "get", "personal", id).ok())
            val l = sub(got, "login")
            assertEquals(key, field(l, "totp"))
            assertEquals("me", field(l, "username"))
            assertEquals("pw-1", field(l, "password"))
        }
    }

    @Test fun getAndDeleteOfALogin() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("logins@example.org")
            val login = """{"type":"login","name":"Router","login":{"username":"admin","password":"pw-rtr"}}"""
            val id = storedId(w.run(me, "item", "put", "personal", stdin = stdin(login)).ok())

            val got = doc(w.run(me, "item", "get", "personal", id).ok())
            assertEquals("Router", field(got, "name"))
            assertEquals("admin", field(sub(got, "login"), "username"))
            assertEquals("pw-rtr", field(sub(got, "login"), "password"))

            w.run(me, "item", "delete", "personal", id).ok()
            val gone = w.run(me, "item", "get", "personal", id)
            assertEquals(1, gone.code, gone.out + gone.err)
            assertTrue(gone.err.contains("no such item"), gone.err)

            // An id that never existed, and the one just deleted: both are said not to be there, and nothing changes.
            val never = "11111111-1111-4111-8111-111111111111"
            val unknown = w.run(me, "item", "delete", "personal", never)
            assertEquals(1, unknown.code, unknown.out + unknown.err)
            assertTrue(unknown.err.contains("no such item"), unknown.err)
            val twice = w.run(me, "item", "delete", "personal", id)
            assertEquals(1, twice.code, twice.out + twice.err)
        }
    }

    @Test fun aVaultDeletedByItsOwnerAndRestoredIsListedAgainWithItsItems() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("restoring@example.org")
            val v = CliWorld.vaultId(w.run(me, "vault", "create", "Family").ok())
            val thing = """{"type":"login","name":"Shared thing","login":{"username":"u","password":"p"}}"""
            val id = storedId(w.run(me, "item", "put", v, stdin = stdin(thing)).ok())
            assertTrue(w.run(me, "vault", "list").ok().lines().any { it.startsWith(v) })

            w.run(me, "vault", "delete", v).ok()
            assertTrue(w.run(me, "vault", "list").ok().lines().none { it.startsWith(v) }, "a deleted vault leaves the list")

            w.run(me, "vault", "restore", v).ok()
            val listed = w.run(me, "vault", "list").ok().lines().firstOrNull { it.startsWith(v) }
            assertTrue(listed != null && listed.contains("Family"), "restored: listed again, $listed")
            val items = w.run(me, "item", "list", v).ok()
            assertTrue(items.contains(id) && items.contains("Shared thing"), items)
            assertEquals("p", field(sub(doc(w.run(me, "item", "get", v, id).ok()), "login"), "password"))
        }
    }

    @Test fun restoringAVaultThatWasNotDeletedIsRefused() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("notdeleted@example.org")
            val v = CliWorld.vaultId(w.run(me, "vault", "create", "Kept").ok())
            val before = w.run(me, "vault", "list").ok()
            val r = w.run(me, "vault", "restore", v)
            assertNotEquals(0, r.code, r.out + r.err)
            assertTrue(r.err.isNotBlank(), "the refusal is said")
            assertEquals(before, w.run(me, "vault", "list").ok(), "nothing changed")
        }
    }

    @Test fun aVaultWhoseHistoryWentBackIsListedWithItsStateAndTakesNoChange() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val email = "frozen@example.org"
            val me = w.account(email)
            val v = CliWorld.vaultId(w.run(me, "vault", "create", "Went back").ok())
            val thing = """{"type":"login","name":"Held thing","login":{"username":"u","password":"p"}}"""
            storedId(w.run(me, "item", "put", v, stdin = stdin(thing)).ok())
            freeze(s, me, email, v)

            // The list says the state, by the word the code takes from the log's status.
            val state = VaultLogStatus.Frozen::class.simpleName!!.lowercase()
            val line = w.run(me, "vault", "list").ok().lines().firstOrNull { it.startsWith(v) }
            assertTrue(line != null && line.trimEnd().endsWith(state), "listed as $state: $line")

            // A change to the vault's membership is refused, with a sentence that is not the generic "not allowed" form
            // (the only other way the same call fails).
            val change = w.run(me, "vault", "delete", v)
            assertEquals(1, change.code, change.out + change.err)
            assertTrue(change.err.isNotBlank())
            assertFalse(change.err.contains("not allowed:"), change.err)
            assertTrue(w.run(me, "vault", "list").ok().lines().any { it.startsWith(v) }, "the vault is still there")
        }
    }

    @Test fun aWriteIntoAVaultWhoseHistoryWentBackIsRefusedAndStoresNothing() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val email = "frozenwrite@example.org"
            val me = w.account(email)
            val v = CliWorld.vaultId(w.run(me, "vault", "create", "Went back").ok())
            val thing = """{"type":"login","name":"Held thing","login":{"username":"u","password":"p"}}"""
            storedId(w.run(me, "item", "put", v, stdin = stdin(thing)).ok())
            freeze(s, me, email, v)

            val before = w.run(me, "item", "list", v).ok()
            val refused = w.run(me, "item", "put", v, stdin = stdin("""{"type":"note","name":"Late","notes":"n"}"""))
            assertEquals(1, refused.code, refused.out + refused.err)
            // The answer is the one the tool gives today for a vault it has no open copy of in this run.
            val why = AccountSession.code(ItemFailure.NotAllowed(ItemRefusal.VAULT_NOT_OPEN))
            assertTrue(refused.err.contains("not stored: $why"), refused.err)
            val after = w.run(me, "item", "list", v).ok()
            assertEquals(before, after, "nothing was stored")
            assertFalse(after.contains("Late"))
        }
    }
}
