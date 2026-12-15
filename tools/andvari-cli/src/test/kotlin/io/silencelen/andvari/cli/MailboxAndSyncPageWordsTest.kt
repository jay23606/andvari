package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The mailbox value's prompt, its note once sent and its refusal of a value that cannot be one, and the line after a
 * sync for two or more vaults, for one and for none: each against the fixture's words, where the tool shows it.
 */
class MailboxAndSyncPageWordsTest {
    private val email = "alice@example.org"
    private val pub = TestRecoveryKey.random(createCryptoProvider())

    private fun requests(proxy: LyingProxy, from: Int) = proxy.seen.drop(from).map { it.substringBefore('?') }
        .count { it == "${WireRoute.RECOVERY_REQUEST_CREATE.method} ${WireRoute.RECOVERY_REQUEST_CREATE.path}" }

    @Test fun theValuesPrompt_isTheWords_withTheValueTypedAfterOneSpace() {
        val shown = ArrayList<String>()
        val value = MailboxValue.read(null, { "y" }, { p -> shown += p; "abcd-efgh-jkmn-pqrs".toCharArray() })
        assertEquals("abcd-efgh-jkmn-pqrs", String(value!!))
        assertEquals(listOf(ToolPageWords.of("MailboxValue.PROMPT") + " "), shown)
    }

    @Test fun aRequestWithAValue_isFollowedByTheSentWords() {
        TestServer(extraSetup = pub.setup).use { s -> LyingProxy(s).use { proxy ->
            val w = CliWorld(s)
            val alice = w.account(email)
            w.onceTheOfferComes(alice, "recovery", "operator", "--i-understand").ok()
            val mark = proxy.seen.size
            val r = w.run(File(w.tmp, "alice new"), "recover", "assist", "--email", email, "--trust-card", w.card0,
                env = { if (it == MailboxValue.ENV) "ABCD EFGH JKMN PQRS" else null }, stdin = { "000000" }, dial = proxy.address)
            assertTrue(r.out.contains("request code: "), r.out + r.err)
            assertEquals(1, requests(proxy, mark), "one request: ${proxy.seen.drop(mark)}")
            assertTrue(ToolPageWords.of("MailboxValue.SENT") in r.err.lines(), r.err)
        } }
    }

    @Test fun aValueThatCannotBeOne_isRefusedInTheWords_andNoRequestIsSent() {
        TestServer(extraSetup = pub.setup).use { s -> LyingProxy(s).use { proxy ->
            val home = Files.createTempDirectory("andvari-cli").toFile()
            val r = CliRun.run(s, home, "recover", "assist", "--email", email, "--trust-card", "0".repeat(64),
                env = { if (it == MailboxValue.ENV) "hello" else null }, dial = proxy.address)
            assertEquals(2, r.code, r.out + r.err)
            assertTrue("andvari-cli: " + ToolPageWords.of("MailboxValue.NOT_A_VALUE") in r.err.lines(), r.err)
            assertEquals(0, requests(proxy, 0), "no request: ${proxy.seen}")
            assertFalse(ToolPageWords.of("MailboxValue.SENT") in r.err.lines(), r.err)
        } }
    }

    /** The line `sync` prints at [home], and the count its `--json` form gives. */
    private fun synced(w: CliWorld, home: File, dial: String? = null): Pair<List<String>, Int> {
        val plain = w.run(home, "sync", dial = dial)
        assertEquals(0, plain.code, plain.out + plain.err)
        val json = w.run(home, "sync", "--json", dial = dial)
        assertEquals(0, json.code, json.out + json.err)
        val doc = Json.parseToJsonElement(json.out).jsonObject
        assertEquals(setOf("vaults"), doc.keys, "the --json form is unchanged: $doc")
        return plain.out.lines().filter { it.isNotEmpty() } to doc.getValue("vaults").jsonPrimitive.int
    }

    @Test fun aSyncOfTwoVaults_keepsItsWords_andItsJson() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("me@example.org")
            w.run(me, "vault", "create", "Family").ok()
            val (lines, n) = synced(w, me)
            assertEquals(2, n)
            assertEquals(listOf(fill(ToolPageWords.of("Commands.kt sync synced"), 2)), lines)
        }
    }

    @Test fun aSyncOfOneVault_isSaidInTheWordsForOne_andItsJsonIsUnchanged() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("me@example.org")
            val (lines, n) = synced(w, me)
            assertEquals(1, n)
            assertEquals(listOf(ToolPageWords.of("Commands.kt sync synced one")), lines)
        }
    }

    /**
     * A device that has never seen a vault of its account, signed in through a proxy that answers every sync with no
     * vault and no grant: the device holds none.
     */
    @Test fun aSyncOfNoVault_isSaidInTheWordsForNone_andItsJsonIsUnchanged() {
        TestServer().use { s -> LyingProxy(s).use { proxy ->
            val w = CliWorld(s)
            w.account("me@example.org")
            proxy.lie = mapOf(WireRoute.SYNC to { o: JsonElement ->
                JsonObject(o.jsonObject + ("vaults" to JsonArray(emptyList())) + ("grants" to JsonArray(emptyList())))
            })
            val home = w.home("me2@example.org")
            val first = w.run(home, "sign-in", "--email", "me@example.org", "--trust-card", w.card0, dial = proxy.address)
            assertEquals(0, first.code, first.out + first.err)
            val (lines, n) = synced(w, home, proxy.address)
            assertEquals(0, n)
            assertEquals(listOf(ToolPageWords.of("Commands.kt sync synced zero")), lines)
        } }
    }
}
