package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.ItemDetail
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.PasskeyRecord
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A login's passkey on its own page on the iPhone: the site it is for as a plain field, never a part of the key, and
 * where the item may be changed a press that removes it, asked first in place, made once by the question's yes through
 * the guarded content; a removal not done keeps the passkey with the content's own reason.
 */
class IphoneItemPasskeyTest {
    /** The fake, counting the removals asked of its content, holding them unanswered while [holding], or refusing. */
    private class Holding(val fake: FakeAppApi) : AppApi by fake {
        val removes = ArrayList<String>()
        var holding = false
        var refusal: ActionResult? = null
        val viewOnly = HashSet<String>()
        private var gate: CompletableDeferred<Unit>? = null
        private var handed: Content? = null

        /** The removal held now answers. */
        fun release() {
            val g = assertNotNull(gate, "the bed: a removal is held")
            gate = null
            g.complete(Unit)
        }

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override fun itemDetail(itemId: String): ItemDetail? {
                val d = inner.itemDetail(itemId) ?: return null
                return if (itemId in viewOnly) d.copy(editable = false) else d
            }

            override suspend fun removePasskey(itemId: String): ActionResult {
                removes += itemId
                if (holding) CompletableDeferred<Unit>().also { gate = it }.await()
                refusal?.let { return it }
                return inner.removePasskey(itemId)
            }
        }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }
    }

    private class Bed {
        val crashes = Crashes()
        val clock = HandClock(1_000L)
        val api = Holding(fake(FakeScene.VAULTS))
        val m: IphoneTrustModel = model(api, crashes, clock.read)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = IphoneActions(m)
        var first = ""
        var plain = ""

        init {
            val f = fake()
            val v = FakeVaultContent.PERSONAL_VAULT_ID
            first = f.seed(v, ItemDoc(type = "login", name = "Bank", login = LoginData("rowan-k", "k7-held-word", listOf("https://bank.example"), passkey = record())))
            plain = f.seed(v, ItemDoc(type = "login", name = "Mail", login = LoginData("rowan-m", "k7-other-word", listOf("https://mail.example"))))
            seen()
        }

        fun fake(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
        fun seen() = m.onSnapshot(api.snapshot)
        fun rows(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = screens.rows): List<String> = rows(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun row(id: String, list: IphoneRowList = screens.rows): IphoneRow = rows(list).single { it.id == id }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs(row(id, list), id)

        fun open(id: String): IphoneRowList {
            val many = assertIs<IphoneRow.Many>(row(IphoneVaultRows.ITEMS))
            many.entries.single { it.id == id }.tap.press(emptyMap())
            assertEquals(id, m.itemOnShow.value?.itemId, "the bed: the page of $id")
            return screens.rows
        }

        fun back() {
            assertIs<IphoneRow.Back>(row(IphoneItemRows.BACK)).tap.press(emptyMap())
            assertNull(m.itemOnShow.value, "the bed: back on the items")
        }

        /** A tap of the remove press of [item]'s page: the question opens. */
        fun ask(item: String) {
            press("$REMOVE$item").tap.press(emptyMap())
            assertNotNull(question(), "the bed: the question stands")
        }

        /** The passkey question on show; null for none. */
        fun question(list: IphoneRowList = screens.rows): IphoneRow.Ask? = rows(list).filter { it.id == ASK }.let {
            assertTrue(it.size <= 1, "one question at most")
            it.singleOrNull()?.let { r -> assertIs<IphoneRow.Ask>(r) }
        }

        /** The delete question on show; null for none. */
        fun deleteQuestion(): IphoneRow.Ask? = rows().filter { it.id == IphoneItemRows.DELETE_ASK }.singleOrNull()?.let { assertIs<IphoneRow.Ask>(it) }

        /** The yes of the page on show now, made as a call with its answer kept. */
        fun yesNow(answers: MutableList<ActionResult?>) {
            val page = assertNotNull(m.itemOnShow.value, "the bed: a page on show")
            actions.removePasskey(page.itemId, page.opening) { answers += it }
        }

        /** Every text and id the page on show draws. */
        fun texts(): List<String> = rows().flatMap { r -> textsOf(r) + r.id }

        fun passkeyIds(): List<String> = ids().filter { it.startsWith(ROOT) }
    }

    private companion object {
        const val ROOT = "vault.item.passkey"
        const val FIELD = "vault.item.passkey"
        const val FIELD_VALUE = "vault.item.passkey.value"
        const val REMOVE = "vault.item.passkey.remove."
        const val ASK = "vault.item.passkey.ask"
        const val ASK_LINE = "vault.item.passkey.ask.line"
        const val YES = "vault.item.passkey.remove.yes."
        const val KEEP = "vault.item.passkey.remove.keep."
        const val SAID = "vault.item.passkey.remove.said"
        const val SITE = "sign.bank.example"
        const val KEY_PART = "S0VZLUJZVEVTLU5PVC1QUklOVEVE"
        const val CRED_ID = "Y3JlZC1vbmUtc2l4dGVlbg"
        const val HANDLE = "dXNlci1oYW5kbGU"

        fun record() = PasskeyRecord(
            credentialId = CRED_ID, rpId = SITE, rpName = "Bank", userHandle = HANDLE,
            userName = "rowan@bank.example", userDisplayName = "Rowan", alg = -7, privateKey = KEY_PART,
            createdAt = 1_000L,
        )

        fun textsOf(r: IphoneRow): List<String> = when (r) {
            is IphoneRow.Title -> listOf(r.text.shown())
            is IphoneRow.Line -> listOf(r.text.shown())
            is IphoneRow.Notice -> listOf(r.text.shown())
            is IphoneRow.Press -> listOfNotNull(r.label.shown(), r.under?.shown())
            is IphoneRow.Back -> listOf(r.label.shown())
            is IphoneRow.Field -> listOf(r.label.shown(), r.value.shown(), r.valueId)
            is IphoneRow.Many -> r.entries.flatMap { listOfNotNull(it.id, it.title.shown(), it.detail?.shown(), it.mark?.shown()) }
            is IphoneRow.Header -> listOf(r.line.shown())
            is IphoneRow.Ask -> listOf(r.question.shown(), r.yes.id, r.yes.label.shown(), r.no.id, r.no.label.shown()) + r.body.flatMap { textsOf(it) + it.id }
            else -> emptyList()
        }
    }

    private fun label(p: IphoneRow.Press): IphonePlaceholder = assertIs<IphoneText.Ph>(p.label).placeholder

    // ---- 1. the field, and nothing of the key ----

    /** Attack: the field is missing or misplaced, a part of the key shows, or a login with no passkey shows one. */
    @Test
    fun theFieldShowsTheSiteAndNothingOfTheKey() {
        val b = Bed()
        b.open(b.first)
        val ids = b.ids()
        val field = ids.indexOf(FIELD)
        assertTrue(field > ids.indexOf("${IphoneItemRows.ADDRESS}.0"), "after the login's other fields")
        assertTrue(ids.indexOf("${IphoneItemRows.ADDRESS}.0") >= 0, "the bed: the login's site")
        assertTrue(field > ids.indexOf(IphoneItemRows.USERNAME), "after the user name")
        assertEquals(FIELD_VALUE, assertIs<IphoneRow.Field>(b.row(FIELD)).valueId, "its value under its label")
        assertEquals("$REMOVE${b.first}", ids[field + 1], "the press directly under the field")
        assertTrue(field < ids.indexOf("${IphoneItemEditRows.ROOT}.${b.first}"), "before Edit")
        assertTrue(field < ids.indexOf("${IphoneItemRows.DELETE}.${b.first}"), "before Delete")
        val fieldRow = assertIs<IphoneRow.Field>(b.row(FIELD))
        assertEquals(IphonePlaceholder.ITEM_PASSKEY, assertIs<IphoneText.Ph>(fieldRow.label).placeholder)
        assertEquals(SITE, fieldValue(b.rows(), FIELD_VALUE), "the site id as plain data")
        val p = b.press("$REMOVE${b.first}")
        assertEquals(IphonePressStyle.DANGER, p.style)
        assertEquals(IphonePlaceholder.ITEM_PASSKEY_REMOVE, label(p))
        assertTrue(p.enabled)
        for (t in b.texts()) {
            for (part in listOf(KEY_PART, CRED_ID, HANDLE)) assertFalse(part in t, "no row holds a part of the record")
        }
        b.back()

        b.open(b.plain)
        assertEquals(emptyList(), b.passkeyIds(), "no field and no press without a passkey")
        b.crashes.none()
    }

    // ---- 2. the question, and Keep ----

    /** Attack: the press removes, the question misses a part, or Keep removes. */
    @Test
    fun thePressAsksAndKeepRemovesNothing() {
        val b = Bed()
        b.open(b.first)
        val before = b.ids()
        val pressAt = before.indexOf("$REMOVE${b.first}")
        b.ask(b.first)
        assertTrue(b.api.removes.isEmpty(), "a tap removes nothing")
        assertEquals(pressAt, b.ids().indexOf(ASK), "the question at the press's place")
        val q = assertNotNull(b.question())
        assertFalse(q.over, "in place")
        assertEquals("Bank", q.question.shown(), "the question is the item's name")
        val line = assertIs<IphoneRow.Line>(q.body.single())
        assertEquals(ASK_LINE, line.id)
        assertEquals(IphonePlaceholder.ITEM_PASSKEY_REMOVE_CONFIRM, assertIs<IphoneText.Ph>(line.text).placeholder)
        assertEquals("$YES${b.first}", q.yes.id)
        assertEquals(IphonePressStyle.DANGER, q.yes.style)
        assertEquals(IphonePlaceholder.ITEM_PASSKEY_REMOVE, label(q.yes))
        assertEquals("$KEEP${b.first}", q.no.id)
        assertEquals(IphonePlaceholder.ITEM_KEEP, label(q.no))
        assertTrue(q.yes.enabled && q.no.enabled)

        q.no.tap.press(emptyMap())
        assertNull(b.question(), "Keep closes the question")
        assertEquals(before, b.ids(), "the page as it was")
        assertTrue(b.api.removes.isEmpty(), "Keep removes nothing")
        assertNotNull(assertNotNull(b.fake().itemDetail(b.first)).passkey, "the passkey stays")
        b.crashes.none()
    }

    // ---- 3. yes removes once ----

    /** Attack: a second yes while the first runs asks again, the field outlives the removal, or another field changes. */
    @Test
    fun yesRemovesOnceAndTheFieldGoes() {
        val b = Bed()
        b.open(b.first)
        val others = b.ids().filter { !it.startsWith(ROOT) }
        val otherTexts = b.rows().filter { !it.id.startsWith(ROOT) }.flatMap { textsOf(it) }
        b.ask(b.first)
        b.api.holding = true
        val kept = assertNotNull(b.question()).yes
        kept.tap.press(emptyMap())
        assertEquals(listOf(b.first), b.api.removes, "asked once, for that item")
        val running = assertNotNull(b.question(), "the question stays while the removal runs")
        assertFalse(running.yes.enabled)
        assertFalse(running.no.enabled)
        running.yes.tap.press(emptyMap())
        kept.tap.press(emptyMap())
        val second = ArrayList<ActionResult?>()
        b.yesNow(second)
        assertEquals(listOf<ActionResult?>(null), second, "a second yes launches nothing")
        assertEquals(listOf(b.first), b.api.removes)

        b.api.holding = false
        b.api.release()
        assertEquals(b.first, b.m.itemOnShow.value?.itemId, "the page stays")
        assertNull(assertNotNull(b.fake().itemDetail(b.first)).passkey, "the passkey is removed")
        assertNull(b.question())
        assertEquals(emptyList(), b.passkeyIds(), "no field and no press")
        assertEquals(others, b.ids(), "every other row as it was")
        assertEquals(otherTexts, b.rows().flatMap { textsOf(it) }, "every other field as it was")
        assertEquals(listOf(b.first), b.api.removes, "asked once in all")
        b.crashes.none()
    }

    // ---- 4. view only, a stopped server ----

    /** Attack: the press stands on a view-only login or under a stopped server, or a yes there removes. */
    @Test
    fun thePressStandsOnlyWhereTheItemMayChange() {
        val v = Bed()
        v.api.viewOnly += v.first
        v.open(v.first)
        assertEquals(listOf(FIELD), v.passkeyIds(), "the field, no press")
        assertEquals(FIELD_VALUE, assertIs<IphoneRow.Field>(v.row(FIELD)).valueId)
        assertEquals(SITE, fieldValue(v.rows(), FIELD_VALUE))
        v.actions.askRemovePasskey(v.first)
        assertNull(v.question(), "view only: no question")
        val answers = ArrayList<ActionResult?>()
        v.yesNow(answers)
        assertEquals(listOf<ActionResult?>(null), answers, "view only: nothing launched")
        assertTrue(v.api.removes.isEmpty())

        val s = Bed()
        s.open(s.first)
        s.ask(s.first)
        val keptYes = assertNotNull(s.question()).yes
        s.fake().stopServer()
        s.seen()
        assertTrue(assertNotNull(s.m.content.value).state.serverStopped, "the bed: the server stopped")
        if (s.m.itemOnShow.value != null) {
            assertTrue(s.passkeyIds().none { it.startsWith(REMOVE) || it == ASK }, "stopped server: no press, no question")
        }
        keptYes.tap.press(emptyMap())
        val stopped = ArrayList<ActionResult?>()
        if (s.m.itemOnShow.value != null) s.yesNow(stopped)
        assertTrue(stopped.all { it == null }, "stopped server: nothing launched")
        assertTrue(s.api.removes.isEmpty(), "stopped server: nothing removed")
        for (bed in listOf(v, s)) bed.crashes.none()
    }

    // ---- 5. a refusal ----

    /** Attack: a refusal is lost, leaves the question standing, or takes the field away. */
    @Test
    fun aRefusalClosesTheQuestionAndSaysTheContentsLine() {
        val b = Bed()
        b.open(b.first)
        b.api.refusal = ActionResult.Failed("the bed: the content refuses")
        b.ask(b.first)
        assertNotNull(b.question()).yes.tap.press(emptyMap())
        assertEquals(listOf(b.first), b.api.removes)
        assertNull(b.question(), "the question closes")
        val ids = b.ids()
        val at = ids.indexOf("$REMOVE${b.first}")
        assertTrue(at > 0, "the press stands again")
        assertEquals(SAID, ids[at + 1], "the line right after the press")
        val said = assertIs<IphoneRow.Line>(b.row(SAID))
        assertEquals("the bed: the content refuses", said.text.shown())
        assertEquals(IphoneLineLook.ERROR, said.look)
        assertTrue(FIELD in ids && assertIs<IphoneRow.Field>(b.row(FIELD)).valueId == FIELD_VALUE, "the field stays")
        assertNotNull(assertNotNull(b.fake().itemDetail(b.first)).passkey)

        b.ask(b.first)
        assertFalse(SAID in b.ids(), "a new question lets the line go")
        b.crashes.none()
    }

    // ---- 6. one question at a time ----

    /** Attack: the delete question and the passkey question stand together, or a question outlives its page. */
    @Test
    fun theTwoQuestionsNeverStandTogether() {
        val b = Bed()
        b.open(b.first)
        b.ask(b.first)
        b.actions.askDeleteItem(b.first)
        assertNotNull(b.deleteQuestion(), "the delete question opens")
        assertNull(b.question(), "asking to delete closes the passkey question")
        b.ask(b.first)
        assertNull(b.deleteQuestion(), "asking to remove closes the delete question")
        assertNotNull(b.question())

        b.back()
        b.open(b.first)
        assertNull(b.question(), "leaving the page closes the passkey question")
        assertNull(b.deleteQuestion(), "and the delete question")
        assertTrue(b.api.removes.isEmpty(), "nothing removed")
        assertNotNull(b.fake().itemDetail(b.first), "nothing deleted")
        b.crashes.none()
    }

    // ---- 7. a retired content ----

    /** Attack: a yes through a content the model let go of writes, or the page falls over. */
    @Test
    fun aRetiredContentWritesNothing() {
        val b = Bed()
        b.open(b.first)
        b.ask(b.first)
        val keptYes = assertNotNull(b.question()).yes
        val page = assertNotNull(b.m.itemOnShow.value)
        assertIs<GuardedContent>(b.m.content.value).retire()
        keptYes.tap.press(emptyMap())
        val answers = ArrayList<ActionResult?>()
        b.actions.removePasskey(page.itemId, page.opening) { answers += it }
        assertTrue(answers.all { it == null || it !is ActionResult.Ok }, "nothing done")
        b.screens.rows
        assertTrue(b.api.removes.isEmpty(), "nothing asked of the content under the guard")
        assertNotNull(assertNotNull(b.fake().itemDetail(b.first)).passkey, "the passkey stays")
        b.crashes.none()
    }
}
