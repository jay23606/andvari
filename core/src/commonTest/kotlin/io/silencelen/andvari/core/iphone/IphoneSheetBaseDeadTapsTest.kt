package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NoteInput
import io.silencelen.andvari.core.app.OneTimeCodeAnswer
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The fake with its ask, counting what a tap of a page under a sheet could ask of the engine: a secret, a one-time code,
 * an earlier password or a captured login's password asked for through the ask counts as well.
 */
private class SheetCalls(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake {
    val calls = HashMap<String, Int>()
    private var handed: Content? = null

    fun count(name: String) {
        calls[name] = (calls[name] ?: 0) + 1
    }

    override fun lock() {
        count("lock")
        fake.lock()
    }

    override fun requestSecret(itemId: String, field: SecretField, use: SecretUse, onResult: (String?) -> Unit) {
        count("requestSecret")
        fake.requestSecret(itemId, field, use, onResult)
    }

    override fun requestOneTimeCode(itemId: String, use: SecretUse, onResult: (OneTimeCodeAnswer?) -> Unit) {
        count("requestOneTimeCode")
        fake.requestOneTimeCode(itemId, use, onResult)
    }

    override fun requestHistoryPassword(itemId: String, rev: Long, use: SecretUse, onResult: (String?) -> Unit) {
        count("requestHistoryPassword")
        fake.requestHistoryPassword(itemId, rev, use, onResult)
    }

    override fun requestPendingSavePassword(saveId: String, use: SecretUse, onResult: (String?) -> Unit) {
        count("requestPendingSavePassword")
        fake.requestPendingSavePassword(saveId, use, onResult)
    }

    inner class Content(val inner: VaultContent) : VaultContent by inner {
        override fun revealSecret(itemId: String, field: SecretField): String? {
            count("revealSecret")
            return inner.revealSecret(itemId, field)
        }

        override fun pendingSavePassword(id: String): String? {
            count("pendingSavePassword")
            return inner.pendingSavePassword(id)
        }

        override fun setQuery(query: String) {
            count("setQuery")
            inner.setQuery(query)
        }

        override fun openAttachmentDraft(itemId: String?) {
            count("openAttachmentDraft")
            inner.openAttachmentDraft(itemId)
        }

        override fun openHealth() {
            count("openHealth")
            inner.openHealth()
        }

        override suspend fun openTrash(): ActionResult {
            count("openTrash")
            return inner.openTrash()
        }

        override suspend fun openItemHistory(itemId: String): ActionResult {
            count("openItemHistory")
            return inner.openItemHistory(itemId)
        }

        override suspend fun openExport(kind: ExportKind): ActionResult {
            count("openExport")
            return inner.openExport(kind)
        }

        override suspend fun deleteItem(itemId: String): ActionResult {
            count("deleteItem")
            return inner.deleteItem(itemId)
        }

        override suspend fun saveLogin(itemId: String?, input: LoginInput, vaultId: String?): ActionResult {
            count("saveLogin")
            return inner.saveLogin(itemId, input, vaultId)
        }

        override suspend fun saveCard(itemId: String?, input: CardInput, vaultId: String?): ActionResult {
            count("saveCard")
            return inner.saveCard(itemId, input, vaultId)
        }

        override suspend fun saveNote(itemId: String?, input: NoteInput, vaultId: String?): ActionResult {
            count("saveNote")
            return inner.saveNote(itemId, input, vaultId)
        }
    }

    override val content: VaultContent?
        get() {
            val c = fake.content ?: return null
            val h = handed
            return if (h != null && h.inner === c) h else Content(c).also { handed = it }
        }
}

/**
 * The base a sheet's list carries is drawn and never acted on: no press, way back, choice or entry of it acts, none of
 * its presses copies, opens an address, gives a file or prints, none of its fields starts with a text, takes a typed text
 * or a tick, and the engine is asked nothing; the sheet's own list still acts.
 */
class IphoneSheetBaseDeadTapsTest {
    /** One way to open a sheet, with its key and the way out of it that its own list offers. */
    private class Opens(val key: String, val open: (SheetBed) -> Unit, val out: (SheetBed) -> Unit)

    private val sheets = listOf(
        Opens(SheetKeys.SETTINGS, { it.settings() }, { it.back(IphoneVaultRows.SETTINGS_BACK) }),
        Opens(SheetKeys.EDIT, { b ->
            b.openItem(b.login)
            b.reveal(IphoneItemRows.PASSWORD_ROW)
            passwordShown(b)
            b.edit(b.login)
        }, { b -> b.leave(SheetKeys.EDIT_ROOT + assertNotNull(b.m.itemOnShow.value?.editor, "the bed: the editor").number) }),
        Opens(SheetKeys.NEW, { it.add("login") }, { b -> b.leave(SheetKeys.NEW_ROOT + assertNotNull(b.m.addingItem, "the bed: the new item").number) }),
    )

    /**
     * The password of the page on show is shown there, so the base under the editor stands over a page that showed it:
     * its row draws the password unmasked and the row's eye is the password's Hide press.
     */
    private fun passwordShown(b: SheetBed) {
        val itemId = assertNotNull(b.m.itemOnShow.value, "${SheetKeys.EDIT}: the bed: a page stands").itemId
        val field = assertIs<IphoneRow.Field>(b.row(IphoneItemRows.PASSWORD_ROW), "${SheetKeys.EDIT}: the bed: the password's row")
        assertFalse(field.masked, "${SheetKeys.EDIT}: the bed: the page shows the password unmasked")
        assertEquals(SheetKeys.PASSWORD, field.value.shown(), "${SheetKeys.EDIT}: the bed: the page shows the password")
        assertEquals("${IphoneItemRows.PASSWORD_ROW}.hide.$itemId", field.eyePress?.id, "${SheetKeys.EDIT}: the bed: the password's eye is its Hide press")
    }

    /**
     * What a dead tap must leave as it was: the sheet, the page, the vault, the pages the model holds, the list's sort,
     * kind and vault, the search.
     */
    private fun state(b: SheetBed): List<Any?> {
        val l = b.list()
        val held = b.m.itemOnShow.value
        return listOf(
            sheetOf(l), l.screenKey, l.pageMark, b.api.snapshot.phase, held?.itemId, held?.editor?.number, held?.shown?.keys?.toSet(),
            b.m.addingItem?.number, b.m.settingsOnShow(), b.m.listByRecent, b.m.listKind, b.m.listVault, b.m.content.value?.state?.query,
        )
    }

    /** Every tap [rows] draw: of a press, a way back, a choice, an entry, each with where it stands. */
    private fun taps(rows: List<IphoneRow>): List<Pair<String, IphoneTap>> {
        val out = ArrayList<Pair<String, IphoneTap>>()
        for (r in rows) {
            when (r) {
                is IphoneRow.Press -> out += r.id to r.tap
                is IphoneRow.Back -> out += r.id to r.tap
                is IphoneRow.Pick -> out += r.id to r.tap
                is IphoneRow.Many -> for (e in r.entries) out += "${r.id} ${e.id}" to e.tap
                else -> Unit
            }
        }
        return out
    }

    /** The texts a tap would be handed: each input it sends or may leave empty, filled. */
    private fun filled(tap: IphoneTap): Map<String, String> = (tap.sends + tap.mayBeEmpty).associateWith { TYPED }

    /**
     * Attack: a tap kept from the base acts (a press, a way back, a choice, an entry of the list's items), copies a secret,
     * opens an address, gives a file or a printed page, asks the engine anything; a field of the base starts with a text
     * or takes a typed one, a tick of it takes; the sheet's own list stops acting as well.
     */
    @Test
    fun noTapKeptFromTheBaseActs() {
        // The base's taps do nothing only because the sheet's list does not offer them: every sheet a build can name is walked.
        assertEquals<List<String>>(IphoneSheet.entries.map { it.key }.sorted(), sheets.map { it.key }.sorted(), "every sheet the rows can name is walked")
        for (s in sheets) {
            var calls: SheetCalls? = null
            val b = SheetBed { f -> SheetCalls(f).also { calls = it } }
            val api = assertNotNull(calls)
            s.open(b)
            val base = b.inSheet(s.key, "${s.key}: the bed")
            val rows = b.rows(base)
            val kept = taps(rows)
            assertTrue(kept.isNotEmpty(), "${s.key}: the bed: the base draws taps")
            assertTrue(kept.size < 400, "${s.key}: the bed: a bounded walk")
            for ((what, tap) in kept) {
                val before = state(b)
                val asked = api.calls.toMap()
                tap.press(filled(tap))
                assertNull(tap.clip(), "${s.key} $what: nothing to copy")
                assertNull(tap.address(), "${s.key} $what: no address")
                assertNull(tap.file(filled(tap)), "${s.key} $what: no file")
                assertNull(tap.page(), "${s.key} $what: no page to print")
                assertEquals(0L, tap.fileRoom(), "${s.key} $what: no room for a file")
                assertEquals(asked, api.calls, "${s.key} $what: the engine is asked nothing")
                b.seen()
                assertEquals(before, state(b), "${s.key} $what: nothing changed")
            }
            for (r in rows) {
                val before = state(b)
                val asked = api.calls.toMap()
                when (r) {
                    is IphoneRow.Input -> {
                        assertNull(r.start?.start(), "${s.key} ${r.id}: no start text from the base")
                        r.tap?.typed(TYPED)
                        assertFalse(TYPED in b.screens.form.keptTexts.values, "${s.key} ${r.id}: no typed text taken")
                    }
                    is IphoneRow.Tick -> {
                        val was = b.screens.form.ticked(r.id)
                        r.tap.tick(!was)
                        assertEquals(was, b.screens.form.ticked(r.id), "${s.key} ${r.id}: no tick taken")
                    }
                    is IphoneRow.Scan -> r.read.read(TYPED)
                    else -> continue
                }
                assertEquals(asked, api.calls, "${s.key} ${r.id}: the engine is asked nothing")
                b.seen()
                assertEquals(before, state(b), "${s.key} ${r.id}: nothing changed")
            }
            b.seen()
            b.inSheet(s.key, "${s.key}: the sheet stands")
            // The sheet's own list acts.
            s.out(b)
            b.noSheet("${s.key}: its own way out")
            b.crashes.none()
        }
    }

    private companion object {
        const val TYPED = "k11-typed-under-a-sheet"
    }
}
