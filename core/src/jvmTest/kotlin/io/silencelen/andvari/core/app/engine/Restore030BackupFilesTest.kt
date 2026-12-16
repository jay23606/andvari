package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.BackupException
import io.silencelen.andvari.core.client.restore.RestoreOpening
import io.silencelen.andvari.core.client.restore.RestoreResult
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The two backup files the released 0.30.0 apps wrote (spec/test-vectors/backups: one by the web app, one by the desktop
 * app) come back whole with this version's code: the shared reader opens each with its passphrase and finds the account's
 * vault, the login with its attached file, the note and the card; the shared restore stores all of it into an account
 * over the test server, where the vault's content shows every field and the attached file's bytes. A wrong passphrase
 * opens neither file and sends nothing.
 */
class Restore030BackupFilesTest {
    private val crypto = createCryptoProvider()

    private class Fixture(val name: String, val sha256: String, val phrase: String, val otherPhrase: String)

    private val web = Fixture(
        "web-0.30.0-andvari-backup-2026-12-07.andvari",
        "7c8888d83b7db671bc87ad07be06c497826feefa8c9d3eb504a3921fed7588a4",
        WEB_PHRASE, DESKTOP_PHRASE,
    )
    private val desktop = Fixture(
        "desktop-0.30.0-andvari-backup-2026-12-07.andvari",
        "c6a1825af60745f8ce219b96219c2a30f25a77fb167df49987df16ff4ef04aeb",
        DESKTOP_PHRASE, WEB_PHRASE,
    )

    private fun sha(bytes: ByteArray): String = Bytes.toHexLower(crypto.sha256(bytes))

    private fun bytesOf(f: Fixture): ByteArray {
        val dir = System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")
        val bytes = File(dir, "backups/${f.name}").readBytes()
        assertEquals(f.sha256, sha(bytes), "${f.name} is the file 0.30.0 wrote, byte for byte")
        return bytes
    }

    // ---- the shared reader ----

    private fun readsWhole(f: Fixture) {
        val opened = Backup.open(crypto, f.phrase, bytesOf(f))
        val p = opened.payload
        assertEquals(1, p.v)
        assertEquals(ORIGIN, p.origin)
        assertTrue(p.userId.isNotBlank(), "the account's id is in the file")
        val vault = p.vaults.single()
        assertEquals(listOf("Personal", "personal", "owner"), listOf(vault.name, vault.type, vault.role))
        assertEquals(3, p.items.size)
        assertTrue(p.items.all { it.vaultId == vault.vaultId }, "every item is in the personal vault")
        assertTrue(p.skipped.undecryptable.isEmpty() && p.skipped.attachmentsOverCap.isEmpty() && p.skipped.attachmentFetchFailed.isEmpty())

        val login = p.items.single { it.doc.type == "login" }.also { assertEquals(LOGIN_NAME, it.doc.name) }
        val l = assertNotNull(login.doc.login)
        assertEquals(LOGIN_USER, l.username)
        assertEquals(LOGIN_WORD, l.password)
        assertEquals(listOf(LOGIN_SITE), l.uris)
        assertEquals(LOGIN_NOTE, login.doc.notes)
        val ref = login.doc.attachments.single()
        assertEquals(FILE_NAME to FILE_SIZE, ref.name to ref.size)

        val note = p.items.single { it.doc.type == "note" }
        assertEquals(NOTE_NAME to NOTE_TEXT, note.doc.name to note.doc.notes)

        val card = p.items.single { it.doc.type == "card" }
        assertEquals(CARD_NAME, card.doc.name)
        val c = assertNotNull(card.doc.card)
        assertEquals(
            listOf(CARD_HOLDER, CARD_NUMBER, "12", "2031", CARD_CODE),
            listOf(c.cardholderName, c.number, c.expMonth, c.expYear, c.securityCode),
        )
        assertEquals(CARD_NOTE, card.doc.notes)

        val entry = p.attachments.single()
        assertEquals(listOf(login.itemId, FILE_NAME, FILE_SIZE.toString()), listOf(entry.itemId, entry.name, entry.size.toString()))
        val plain = opened.readAttachment(entry)
        assertEquals(FILE_SIZE, plain.size.toLong())
        assertEquals(FILE_SHA256, sha(plain))
    }

    @Test fun theSharedReaderOpensTheWebAppsFileWhole() = readsWhole(web)

    @Test fun theSharedReaderOpensTheDesktopAppsFileWhole() = readsWhole(desktop)

    // ---- the shared restore, into an account ----

    private fun restoresWhole(f: Fixture) = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto, desktop = true).also { it.server.fileMaxBytes = 1_000_000 }
        e.server.filesAnswer = true
        e.signUp()
        val d = assertIs<EngineDesktopAppApi>(e.app)
        val file = assertIs<RestoreOpening.Opened>(d.restores.open(f.phrase.toCharArray(), bytesOf(f)), "the file opens").file
        val preview = assertNotNull(d.restores.preview(file))
        assertEquals(ORIGIN, preview.origin)
        val line = preview.vaults.single()
        assertEquals(listOf("Personal", "personal", "owner", "3", "3"), listOf(line.name, line.type, line.role, "${line.items}", "${line.left}"))
        assertEquals(1 to FILE_SIZE, preview.attachments to preview.attachmentBytes)
        assertTrue(preview.leftOut.none && preview.undecryptable == 0 && preview.refused.isEmpty())

        val result = assertIs<RestoreResult.Done>(d.restores.restore(file, preview.choose(setOf(line.vaultId))) {}, "the restore ends")
        assertEquals(listOf(3, 1, 0, 0), listOf(result.stored, result.carried, result.refused.size, result.stripped))

        val c = assertNotNull(e.app.content)
        assertEquals(ActionResult.Ok, c.syncQuietly())
        val personal = c.state.vaults.single { it.personal }
        val rows = c.state.items
        assertEquals(listOf(NOTE_NAME, LOGIN_NAME, CARD_NAME), rows.map { it.name }.sorted())

        val login = assertNotNull(c.itemDetail(rows.single { it.name == LOGIN_NAME }.itemId))
        assertEquals(listOf("login", personal.vaultId), listOf(login.type, login.vaultId))
        assertEquals(LOGIN_USER, login.username)
        assertEquals(listOf(LOGIN_SITE), login.uris)
        e.app.showForSetup(login.itemId, SecretField.PASSWORD, RestoredStopRig.STRONG)
        assertEquals(LOGIN_WORD, c.revealSecret(login.itemId, SecretField.PASSWORD))
        assertEquals(LOGIN_NOTE, c.revealSecret(login.itemId, SecretField.NOTES))
        val att = login.attachments.single()
        assertEquals(FILE_NAME to FILE_SIZE, att.name to att.size)
        val content = c.readAttachment(login.itemId, att.id)
        assertEquals(null, content.error)
        assertEquals(FILE_SHA256, sha(assertNotNull(content.bytes, "the attached file reads back")))

        val note = assertNotNull(c.itemDetail(rows.single { it.name == NOTE_NAME }.itemId))
        assertEquals(listOf("note", personal.vaultId), listOf(note.type, note.vaultId))
        assertEquals(NOTE_TEXT, c.revealSecret(note.itemId, SecretField.NOTES))

        val card = assertNotNull(c.itemDetail(rows.single { it.name == CARD_NAME }.itemId))
        assertEquals(listOf("card", personal.vaultId), listOf(card.type, card.vaultId))
        val cd = assertNotNull(card.card)
        assertEquals(listOf(CARD_HOLDER, "12", "2031"), listOf(cd.cardholder, cd.expMonth, cd.expYear))
        assertEquals(CARD_NUMBER, c.revealSecret(card.itemId, SecretField.CARD_NUMBER))
        assertEquals(CARD_CODE, c.revealSecret(card.itemId, SecretField.CARD_CODE))
        assertEquals(CARD_NOTE, c.revealSecret(card.itemId, SecretField.NOTES))
    }

    @Test fun theWebAppsFileRestoresIntoAnAccountWhole() = restoresWhole(web)

    @Test fun theDesktopAppsFileRestoresIntoAnAccountWhole() = restoresWhole(desktop)

    // ---- a wrong passphrase ----

    private fun refusesWrongPhrase(f: Fixture) = runBlocking<Unit> {
        val bytes = bytesOf(f)
        val e = assertFailsWith<BackupException> { Backup.open(crypto, f.otherPhrase, bytes) }
        assertEquals(Backup.ERR_WRONG_PASSPHRASE_OR_CORRUPT, e.code)

        val env = RestoredStopRig.env(crypto, desktop = true).also { it.server.fileMaxBytes = 1_000_000 }
        env.server.filesAnswer = true
        env.signUp()
        val d = assertIs<EngineDesktopAppApi>(env.app)
        val pushes = env.server.pushedIds.size
        val opening = assertIs<RestoreOpening.NotOpened>(d.restores.open(f.otherPhrase.toCharArray(), bytes))
        assertEquals(Backup.ERR_WRONG_PASSPHRASE_OR_CORRUPT, opening.code)
        assertEquals(pushes, env.server.pushedIds.size, "nothing was sent")
        assertTrue(env.server.files.isEmpty(), "no file went up")
    }

    @Test fun aWrongPassphraseOpensNotTheWebAppsFile() = refusesWrongPhrase(web)

    @Test fun aWrongPassphraseOpensNotTheDesktopAppsFile() = refusesWrongPhrase(desktop)

    private companion object {
        // Made-up values, as the 0.30.0 apps were given them when the files were made.
        const val WEB_PHRASE = "web030-tO7j-XpcC-WIB8-MwwD-HwpD"
        const val DESKTOP_PHRASE = "desk030-8I02-UGvt-jkPl-M2jh-2fOI"
        const val ORIGIN = "http://127.0.0.1:23131"
        const val LOGIN_NAME = "Example Garden Club"
        const val LOGIN_USER = "rowan.ashby"
        const val LOGIN_WORD = "Trellis-Marigold-42-Fern"
        const val LOGIN_SITE = "https://garden-club.example.com"
        const val LOGIN_NOTE = "Made-up test login for the andvari 0.30.0 backup files."
        const val FILE_NAME = "garden-notes.txt"
        const val FILE_SIZE = 135L
        const val FILE_SHA256 = "aec1b6cfb1288d0ae675122af41fb9a5ed032b763c799a2d79e7342a09f458e7"
        const val NOTE_NAME = "Allotment plan"
        const val NOTE_TEXT = "Plot 14: tomatoes, runner beans, marigolds. Made-up test note for the andvari 0.30.0 backup files."
        const val CARD_NAME = "Test Visa"
        const val CARD_HOLDER = "Rowan Ashby"
        const val CARD_NUMBER = "4111111111111111"
        const val CARD_CODE = "123"
        const val CARD_NOTE = "The standard test card number; made-up test card for the andvari 0.30.0 backup files."
    }
}
