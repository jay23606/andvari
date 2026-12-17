package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.PendingSaveView
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import java.lang.reflect.Modifier
import java.util.IdentityHashMap
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The base a sheet's list carries holds no secret of the page under the sheet: no shown password, card number or
 * one-time code, and no captured login's shown password, in any value of any row (not only in the words drawn), and no
 * mask whose length is a secret's. Proven by walking the base field by field by reflection: every row, every row inside a
 * row, every entry, press, tap and text, and what a tap's own code holds.
 */
class IphoneSheetBaseHiddenTest {
    /**
     * The fake with its ask, its open content listing one captured login whose password the vault's list can show, read
     * through the ask alone.
     */
    private class Captured(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake {
        private var handed: Content? = null

        override fun requestPendingSavePassword(saveId: String, use: SecretUse, onResult: (String?) -> Unit) =
            fake.useSecret(null, use) { onResult(if (saveId == CAPTURED_ID) CAPTURED_WORD else null) }

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState get() = inner.state.withCaptured()

            override fun observe(listener: (ContentState) -> Unit) = inner.observe { listener(it.withCaptured()) }

            override fun pendingSavePassword(id: String): String? = if (id == CAPTURED_ID) CAPTURED_WORD else null
        }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }
    }

    /**
     * One walk over the fields of a root, by reflection, with bounds: every text it meets, with where; a list of texts also
     * as one text, so that a secret drawn in groups is met whole. The engine's side (the app, the content and its state),
     * the form and the model that a tap reaches, and the running coroutines are not walked. A walk that met its bound on
     * objects says so in [cut].
     */
    private class Walk {
        private val seen = IdentityHashMap<Any, Boolean>()
        val texts = ArrayList<Pair<String, String>>()
        val reached = HashSet<String>()
        var cut = false

        fun of(root: Any?): Walk {
            visit(root, 0, "base")
            return this
        }

        private fun skipped(o: Any): Boolean =
            o is AppApi || o is VaultContent || o is ContentState || o is IphoneForm || o is IphoneTrustModel || o is IphoneActions ||
                o is IphoneScreens || o is CoroutineScope || o is Job || o is CoroutineContext || o is Continuation<*>

        private fun visit(o: Any?, depth: Int, path: String) {
            if (o == null || depth > DEPTH) return
            if (seen.size > LIMIT) {
                cut = true
                return
            }
            if (o is String) {
                texts += path to o
                return
            }
            if (o is CharArray) {
                texts += path to o.concatToString()
                return
            }
            if (o is ByteArray) {
                texts += path to o.decodeToString()
                return
            }
            if (o is Number || o is Boolean || o is Char || o is Enum<*> || skipped(o)) return
            if (seen.put(o, true) != null) return
            reached += o.javaClass.name
            if (o is Map<*, *>) {
                for ((k, v) in o) {
                    visit(k, depth + 1, "$path[k]")
                    visit(v, depth + 1, "$path[v]")
                }
                return
            }
            if (o is Collection<*>) {
                if (o.isNotEmpty() && o.all { it is String }) texts += "$path(whole)" to o.joinToString("")
                for (e in o) visit(e, depth + 1, "$path[e]")
                return
            }
            if (o is Array<*>) {
                for (e in o) visit(e, depth + 1, "$path[a]")
                return
            }
            if (o.javaClass.name.startsWith("java.")) return
            var c: Class<*>? = o.javaClass
            while (c != null && c != Any::class.java) {
                for (fl in c.declaredFields) {
                    if (Modifier.isStatic(fl.modifiers) || !fl.trySetAccessible()) continue
                    visit(fl.get(o), depth + 1, "$path.${fl.name}")
                }
                c = c.superclass
            }
        }
    }

    /** [s] with nothing but letters and digits. */
    private fun bare(s: String): String = s.filter { it.isLetterOrDigit() }

    /**
     * Where the texts of [w] hold one of [secrets] (whole, or with its marks and spaces taken out), or stand for its
     * length: a mask of exactly its length, or one mark repeated to its length.
     */
    private fun leaks(w: Walk, secrets: Map<String, String>): List<String> {
        val out = ArrayList<String>()
        for ((path, s) in w.texts) {
            for ((what, secret) in secrets) {
                val whole = bare(secret)
                if (secret in s || (whole.length >= 6 && whole in bare(s))) out += "$what at $path"
                val marks = s.filter { !it.isWhitespace() }
                if (marks.isNotEmpty() && marks.all { it in MASKS } && marks.length == secret.length) out += "a mask of $what's length at $path"
                if (s.length == secret.length && s.toSet().size == 1) out += "one mark repeated to $what's length at $path"
            }
        }
        return out
    }

    /** The keys of the sheets whose base a case of this class walked whole ([walked]). */
    private val walkedSheets = LinkedHashSet<String>()

    /** The base [l] carries, walked whole: not cut short, and its rows reached; its sheet is kept in [walkedSheets]. */
    private fun walked(l: IphoneRowList, what: String): Walk {
        val base = assertNotNull(sheetBaseOf(l), "$what: the sheet's list carries its base")
        val w = Walk().of(base)
        assertFalse(w.cut, "$what: the walk was not cut short")
        assertTrue(w.reached.contains(IphoneRowList::class.java.name), "$what: the walk reached the list")
        assertTrue(w.reached.any { it.startsWith(IphoneRow::class.java.name + "$") }, "$what: the walk reached its rows")
        walkedSheets += assertNotNull(sheetOf(l), "$what: drawn in a sheet")
        return w
    }

    /**
     * Attack: a sheet the rows can name whose base no case of this class walks, so that a secret that base keeps is never
     * looked for. The cases that walk a base run again here, and the sheets they walked are every sheet a build can name.
     */
    @Test
    fun theWalksTakeEverySheetTheRowsCanName() {
        theBaseUnderAnEditorHoldsNoSecretItsPageShowed()
        theListUnderSettingsAndUnderANewItemHoldsNoSecret()
        assertEquals<List<String>>(IphoneSheet.entries.map { it.key }.sorted(), walkedSheets.sorted(), "every sheet the rows can name is walked")
    }

    /** The one-time code of the page on show, shown by its Show press through the ask, as the page draws it, whole. */
    private fun codeOn(b: SheetBed): String {
        b.showCode()
        val code = assertIs<IphoneRow.Code>(b.row("${IphoneItemRows.CODE}.value"), "the bed: the page draws its code")
        return code.groups.joinToString("").also { assertTrue(it.length >= 6, "the bed: a code: $it") }
    }

    /** No press of [l]'s base hands a text to copy. */
    private fun noCopyFrom(b: SheetBed, l: IphoneRowList, what: String) {
        val base = assertNotNull(sheetBaseOf(l), "$what: the base")
        for (r in b.rows(base)) {
            if (r is IphoneRow.Press && r.givesClip) assertNull(r.tap.clip(), "$what ${r.id}: the base gives nothing to copy")
        }
    }

    /** Attack: the walker or the bed missing a secret the page does hold, so that every other case of this class passes for nothing. */
    @Test
    fun theWalkFindsEachSecretWhereThePageShowsIt() {
        val b = SheetBed()
        b.openItem(b.login)
        b.reveal(IphoneItemRows.PASSWORD_ROW)
        val code = codeOn(b)
        val page = Walk().of(b.list())
        assertFalse(page.cut, "the walk was not cut short")
        assertTrue(leaks(page, mapOf("the password" to SheetKeys.PASSWORD)).isNotEmpty(), "the walk finds the shown password")
        assertTrue(leaks(page, mapOf("the code" to code)).isNotEmpty(), "the walk finds the code")
        b.openItem(b.card)
        b.reveal(IphoneItemRows.CARD_NUMBER)
        assertTrue(leaks(Walk().of(b.list()), mapOf("the card's number" to SheetKeys.CARD_NUMBER)).isNotEmpty(), "the walk finds the card's number")

        var captured: Captured? = null
        val c = SheetBed { f -> Captured(f).also { captured = it } }
        assertNotNull(captured)
        c.tapThroughTheAsk(c.ids().single { it.startsWith("${IphoneVaultRows.PENDING}.") && it.endsWith(".0.show") })
        assertTrue(leaks(Walk().of(c.list()), mapOf("the captured password" to CAPTURED_WORD)).isNotEmpty(), "the walk finds the captured login's password")
        b.crashes.none()
        c.crashes.none()
    }

    /**
     * Attack: the base under an item's editor keeps the password, the card's number or the one-time code its page showed,
     * in a drawn word or in any other value of a row (a copy press's text, a hidden field's value, a mask of the secret's
     * length); or a copy press of the base still gives a text.
     */
    @Test
    fun theBaseUnderAnEditorHoldsNoSecretItsPageShowed() {
        val b = SheetBed()
        b.openItem(b.login)
        b.reveal(IphoneItemRows.PASSWORD_ROW)
        val code = codeOn(b)
        b.tap(SheetKeys.EDIT_ROOT + b.login)
        val login = b.list()
        assertEquals(SheetKeys.EDIT, sheetOf(login), "the login's editor: the sheet's key")
        val secrets = mapOf("the password" to SheetKeys.PASSWORD, "the code" to code)
        assertEquals(emptyList(), leaks(walked(login, "the login's editor"), secrets), "the login's editor: the base holds no secret")
        noCopyFrom(b, login, "the login's editor")
        b.leave(SheetKeys.EDIT_ROOT + assertNotNull(b.m.itemOnShow.value?.editor, "the bed: the editor").number)

        b.openItem(b.card)
        b.reveal(IphoneItemRows.CARD_NUMBER)
        b.tap(SheetKeys.EDIT_ROOT + b.card)
        val card = b.list()
        assertEquals(SheetKeys.EDIT, sheetOf(card), "the card's editor: the sheet's key")
        val number = mapOf("the card's number" to SheetKeys.CARD_NUMBER)
        assertEquals(emptyList(), leaks(walked(card, "the card's editor"), number), "the card's editor: the base holds no secret")
        noCopyFrom(b, card, "the card's editor")
        b.crashes.none()
    }

    /**
     * Attack: the vault's list under Settings or under a new item keeps a captured login's password the list showed, or a
     * secret an item's page showed before, in any value of a row.
     */
    @Test
    fun theListUnderSettingsAndUnderANewItemHoldsNoSecret() {
        var captured: Captured? = null
        val b = SheetBed { f -> Captured(f).also { captured = it } }
        assertNotNull(captured)
        b.openItem(b.card)
        b.reveal(IphoneItemRows.CARD_NUMBER)
        b.openItem(b.login)
        b.reveal(IphoneItemRows.PASSWORD_ROW)
        val code = codeOn(b)
        b.back(IphoneItemRows.BACK)
        val secrets = mapOf(
            "the password" to SheetKeys.PASSWORD,
            "the code" to code,
            "the card's number" to SheetKeys.CARD_NUMBER,
            "the captured password" to CAPTURED_WORD,
        )
        fun showCaptured() {
            b.ids().singleOrNull { it.startsWith("${IphoneVaultRows.PENDING}.") && it.endsWith(".0.show") }?.let { b.tapThroughTheAsk(it) }
            assertTrue(sheetWords(b.rows()).any { CAPTURED_WORD in it }, "the bed: the list shows the captured password")
        }

        showCaptured()
        b.tap(IphoneVaultRows.SETTINGS)
        val settings = b.list()
        assertEquals(SheetKeys.SETTINGS, sheetOf(settings), "Settings: the sheet's key")
        assertEquals(emptyList(), leaks(walked(settings, "Settings"), secrets), "Settings: the base holds no secret")
        noCopyFrom(b, settings, "Settings")
        b.back(IphoneVaultRows.SETTINGS_BACK)

        showCaptured()
        b.tap("${IphoneVaultRows.NEW}.login")
        val adding = b.list()
        assertEquals(SheetKeys.NEW, sheetOf(adding), "a new item: the sheet's key")
        assertEquals(emptyList(), leaks(walked(adding, "a new item"), secrets), "a new item: the base holds no secret")
        noCopyFrom(b, adding, "a new item")
        b.crashes.none()
    }

    private companion object {
        const val LIMIT = 200_000
        const val DEPTH = 24
        const val CAPTURED_ID = "k11-captured-one"
        const val CAPTURED_WORD = "k11-captured-Word-shown"

        /** The marks a hidden value is drawn with. */
        val MASKS = setOf('•', '●', '∙', '◦', '*', '·')

        val CAPTURED = listOf(
            PendingSaveView(CAPTURED_ID, "k11-host.example", "k11-captured-user", replaces = null, plainHttp = false, reason = null, detail = "k11-captured-detail"),
        )

        /** [this] listing [CAPTURED] as its captured logins. */
        fun ContentState.withCaptured(): ContentState = ContentState(
            revision = revision, items = items, query = query, vaults = vaults, vaultNotices = vaultNotices, sync = sync,
            queued = queued, serverStopped = serverStopped, syncing = syncing, busy = busy, error = error, notice = notice,
            trash = trash, history = history, attachmentDraft = attachmentDraft, upload = upload, held = held, copying = copying,
            csvImport = csvImport, exporting = exporting, health = health, pendingSaves = CAPTURED, appliedSaves = appliedSaves,
            deletedVaults = deletedVaults, space = space, storage = storage, noticeKind = noticeKind, lockCut = lockCut,
            noticeToken = noticeToken, removingLine = removingLine,
        )
    }
}
