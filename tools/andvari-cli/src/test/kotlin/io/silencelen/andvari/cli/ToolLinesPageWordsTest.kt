package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.BackupAttachmentEntry
import io.silencelen.andvari.core.client.BackupPayload
import io.silencelen.andvari.core.client.BackupVault
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The words of the fixture `proposed-words-tool.tsv` (the wording page's key, a tab, the words), written from the
 * wording page and never retyped: the lines of the tool that carry them, read by that key.
 */
object ToolPageWords {
    val all: Map<String, String> by lazy {
        val text = ToolPageWords::class.java.getResource("/proposed-words-tool.tsv")!!.readText()
        text.split("\n").filter { it.isNotEmpty() }.associate { row ->
            val tab = row.indexOf('\t')
            assertTrue(tab > 0, row)
            row.substring(0, tab) to row.substring(tab + 1)
        }
    }

    fun of(key: String): String = all.getValue(key)
}

/**
 * The restore's lines (what a file leaves out, a file refused for its id, `--vaults` ids the file does not hold), the
 * mailbox question, and the two lines of a run held back because the server shows no identity card, each against the
 * fixture's words.
 */
class ToolLinesPageWordsTest {
    private val env = RestoreFiles.env
    private val crypto = createCryptoProvider()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val p = RestoreFiles.PERSONAL
    private val kinds = listOf("vaultsTwice", "itemsTwice", "itemsUnderNoVault", "filesUnderNoItem", "sectionsUnnamed")

    private fun restore(w: CliWorld, home: File, file: File, vararg more: String) =
        w.run(home, "restore", "--backup", file.path, *more, env = { env[it] })

    /** [payload] sealed as written, with [sections] as given. */
    private fun sealed(payload: BackupPayload, sections: List<Backup.AttachmentSection>): ByteArray {
        val parts = ArrayList<ByteArray>()
        Backup.buildWithPayloadBytes(
            crypto, RestoreFiles.PASS, "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeee7", crypto.randomBytes(16), KdfParams(ops = 1, memBytes = 8 * 1024 * 1024),
            json.encodeToString(BackupPayload.serializer(), payload).encodeToByteArray(), sections, null,
        ) { parts += it.copyOf() }
        return parts.fold(ByteArray(0)) { acc, b -> acc + b }
    }

    /** A file that leaves out [n] of each of the five kinds: vaults and items under a used id, items under no vault, files under no item, sections nothing names. */
    private fun leftOutFile(n: Int): ByteArray {
        val stray = "99999999-9999-4999-8999-999999999999"
        val payload = BackupPayload(
            exportedAt = 1_760_000_000_000L, origin = "https://old.example",
            vaults = listOf(BackupVault(p, "personal", "Personal", "owner")) + List(n) { i -> BackupVault(p, "personal", "Personal ${i + 2}", "owner") },
            items = listOf(RestoreFiles.login(1, p, "Bank"), RestoreFiles.login(2, p, "Mail")) +
                List(n) { i -> RestoreFiles.login(i + 1, p, "Twin ${i + 1}") } +
                List(n) { i -> RestoreFiles.login(i + 11, stray, "Stray ${i + 1}") },
            attachments = List(n) { i ->
                BackupAttachmentEntry(i + 1, "44444444-4444-4444-8444-44444444444${i + 1}", "22222222-2222-4222-8222-99999999999${i + 1}", "stray${i + 1}.pdf", 12, Bytes.toB64(crypto.randomBytes(32)))
            },
        )
        val sections = List(n) { Backup.AttachmentSection(crypto.randomBytes(32)) { "another file".encodeToByteArray() } }
        // Sections of bytes that are no sealed section at all: reading one would fail the restore.
        val junk = ByteArray(5_000) { 0x5A }
        val len = ByteArray(8) { i -> ((junk.size.toLong() ushr (8 * i)) and 0xFF).toByte() }
        return (0 until n).fold(sealed(payload, sections)) { acc, _ -> acc + len + junk }
    }

    @Test fun theFixture_namesEachLineOnce_withWords() {
        val keys = kinds.map { "Restore.kt leftOutLines $it" } + kinds.map { "Restore.kt leftOutLines $it one" } + listOf(
            "Restore.kt FILE_ID_REFUSED", "Restore.kt vaultsNotInFile", "MailboxValue.QUESTION",
            "SavedSession.kt CARD_NOT_SERVED", "Commands.kt signIn CARD_NOT_SERVED", "Host.kt SIGN_IN_CARD_OLDER",
            "MailboxValue.PROMPT", "MailboxValue.SENT", "MailboxValue.NOT_A_VALUE",
            "Commands.kt sync synced", "Commands.kt sync synced one", "Commands.kt sync synced zero",
        )
        assertEquals(keys.toSet(), ToolPageWords.all.keys)
        assertTrue(ToolPageWords.all.values.all { it.isNotBlank() })
    }

    @Test fun whatAFileLeavesOut_takesTheWordsForOne_atOne_andTheWordsForMore_atTwo() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("me@example.org")
            for (n in listOf(1, 2)) {
                val file = RestoreFiles.write(w.tmp, "left-$n.andvari", leftOutFile(n))
                val doc = Json.parseToJsonElement(restore(w, me, file, "--dry-run", "--json").ok()).jsonObject
                assertEquals(kinds.associateWith { n }, doc.getValue("leftOut").jsonObject.mapValues { it.value.jsonPrimitive.int })
                val lines = restore(w, me, file, "--dry-run").ok().lines()
                for (k in kinds) {
                    val one = "  " + ToolPageWords.of("Restore.kt leftOutLines $k one")
                    val more = "  " + fill(ToolPageWords.of("Restore.kt leftOutLines $k"), n)
                    if (n == 1) {
                        assertTrue(one in lines, "$k at 1: $lines")
                        assertFalse(more in lines, "$k at 1: $lines")
                    } else {
                        assertTrue(more in lines, "$k at 2: $lines")
                        assertFalse(one in lines, "$k at 2: $lines")
                    }
                }
            }
        }
    }

    @Test fun vaultsTheFileDoesNotHold_areSaidInTheWords_forOneIdAndForTwo() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("me@example.org")
            val file = RestoreFiles.write(w.tmp, "f.andvari", RestoreFiles.bytes(RestoreFiles.personalOnly(listOf("Bank"))))
            val one = restore(w, me, file, "--vaults", "nope-a")
            assertEquals(2, one.code, one.out + one.err)
            assertTrue(one.err.contains(fill(ToolPageWords.of("Restore.kt vaultsNotInFile"), "“nope-a”")), one.err)
            val two = restore(w, me, file, "--vaults", "personal,nope-a,nope-b")
            assertEquals(2, two.code, two.out + two.err)
            assertTrue(two.err.contains(fill(ToolPageWords.of("Restore.kt vaultsNotInFile"), "“nope-a”, “nope-b”")), two.err)
        }
    }

    @Test fun aFileRefusedForItsId_isSaidInTheWords() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("me@example.org")
            val file = RestoreFiles.write(w.tmp, "f.andvari", RestoreFiles.bytes(RestoreFiles.personalOnly(listOf("Bank")), fileId = "EEEEEEEE-EEEE-4EEE-8EEE-EEEEEEEEEEEE"))
            val run = restore(w, me, file)
            assertEquals(1, run.code, run.out + run.err)
            assertTrue(run.err.contains(ToolPageWords.of("Restore.kt FILE_ID_REFUSED")), run.err)
        }
    }

    @Test fun theMailboxQuestion_isTheWords_withTheAnswerTypedAfterOneSpace() {
        assertEquals(ToolPageWords.of("MailboxValue.QUESTION") + " ", MailboxValue.QUESTION)
    }

    /** The proxy answers the card's read with no card at all. */
    private fun noCard(proxy: LyingProxy) {
        proxy.lie = mapOf(WireRoute.INSTANCE to { o: JsonElement -> JsonObject(o.jsonObject + ("cards" to JsonArray(emptyList()))) })
    }

    @Test fun aSavedSessionHeldBack_isSaidInTheWords_andTheSavedSessionIsUnchanged() {
        TestServer().use { s -> LyingProxy(s).use { proxy ->
            val w = CliWorld(s)
            val me = w.account("me@example.org")
            val saved = File(me, SealedStateFile.SEALED_NAME)
            val before = saved.readBytes()
            noCard(proxy)
            val mark = proxy.seen.size
            val r = w.run(me, "sync", dial = proxy.address)
            assertEquals(1, r.code, r.out + r.err)
            assertTrue(r.err.contains(fill(ToolPageWords.of("SavedSession.kt CARD_NOT_SERVED"), s.origin)), r.err)
            assertTrue(before.contentEquals(saved.readBytes()), "the saved session's file is unchanged")
            val sent = proxy.seen.drop(mark).map { it.substringBefore('?') }
            assertTrue(sent.isNotEmpty() && sent.all { it == "GET /api/v1/instance" }, "only the card is read: $sent")
        } }
    }

    /**
     * A device of [w]'s account "me" that holds a pin of the server and no saved session: its first sign-in passed the
     * Trust Gate and then got no answer to the password's step.
     */
    private fun pinnedWithNoSession(w: CliWorld, proxy: LyingProxy): File {
        w.account("me@example.org")
        val home = w.home("me2@example.org")
        proxy.cut = setOf(WireRoute.LOGIN)
        val first = w.run(home, "sign-in", "--email", "me@example.org", "--trust-card", w.card0, dial = proxy.address)
        assertEquals(1, first.code, first.out + first.err)
        assertTrue(first.err.contains("the server did not answer"), first.err)
        proxy.cut = emptySet()
        return home
    }

    @Test fun aSignInHeldBack_isSaidInTheWords_andNoPreloginLeaves() {
        TestServer().use { s -> LyingProxy(s).use { proxy ->
            val w = CliWorld(s)
            val me = pinnedWithNoSession(w, proxy)
            noCard(proxy)
            val mark = proxy.seen.size
            val r = w.run(me, "sign-in", "--email", "me@example.org", dial = proxy.address)
            assertEquals(1, r.code, r.out + r.err)
            assertTrue(r.err.contains(fill(ToolPageWords.of("Commands.kt signIn CARD_NOT_SERVED"), s.origin)), r.err)
            assertFalse(r.err.contains("the server did not answer"), r.err)
            val sent = proxy.seen.drop(mark).map { it.substringBefore('?') }
            assertFalse(sent.any { it == "POST ${WireRoute.PRELOGIN.path}" }, "no prelogin: $sent")
        } }
    }

    @Test fun aSignInToAServerThatDoesNotAnswerAtAll_keepsItsLine() {
        TestServer().use { s -> LyingProxy(s).use { proxy ->
            val w = CliWorld(s)
            val me = pinnedWithNoSession(w, proxy)
            proxy.cut = WireRoute.entries.toSet()
            val r = w.run(me, "sign-in", "--email", "me@example.org", dial = proxy.address)
            assertEquals(1, r.code, r.out + r.err)
            assertTrue(r.err.contains("the server did not answer"), r.err)
            assertFalse(r.err.contains(fill(ToolPageWords.of("Commands.kt signIn CARD_NOT_SERVED"), s.origin)), r.err)
        } }
    }
}
