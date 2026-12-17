package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.ItemDetail
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.OneTimeCode
import io.silencelen.andvari.core.app.OneTimeCodeAnswer
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An item's page on the iPhone when the app comes back to the front: the code's beat and the end of a copy's sign are done
 * at the return itself, with the clock's now and no tick between; a lock that fell due while away is made first.
 */
class IphoneItemReturnTest {
    /** The engine's fake, handing a content that counts its reads of an item; its code read can throw instead. */
    private class Watching(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake {
        var reads = 0
        var codes = 0
        var returns = 0
        var codeThrows = false
        private var handed: Content? = null

        /** The ask inside its grace: it answers at once with the counted content's code, a failing read answering nothing. */
        override fun requestOneTimeCode(itemId: String, use: SecretUse, onResult: (OneTimeCodeAnswer?) -> Unit) {
            val code = try {
                content?.oneTimeCode(itemId)
            } catch (e: IllegalStateException) {
                null
            }
            onResult(code?.let { OneTimeCodeAnswer.Code(it) })
        }

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override fun itemDetail(itemId: String): ItemDetail? {
                reads++
                return inner.itemDetail(itemId)
            }

            override fun revealSecret(itemId: String, field: SecretField): String? {
                reads++
                return inner.revealSecret(itemId, field)
            }

            override fun oneTimeCode(itemId: String): OneTimeCode? {
                reads++
                codes++
                if (codeThrows) throw IllegalStateException("the bed: the engine throws")
                return inner.oneTimeCode(itemId)
            }
        }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }

        override fun returnedToForeground() {
            returns++
            fake.returnedToForeground()
        }
    }

    private class Bed {
        val crashes = Crashes()
        val clock = HandClock(1_000L)
        val api = Watching(fake(FakeScene.VAULTS))
        val parts = ArrayList<IphoneScreenPart>()
        val m: IphoneTrustModel = model(api, crashes, clock.read)
        val screens = IphoneScreens(m, crashes.scope, { parts += it })
        var coded = ""
        var plain = ""

        init {
            val f = fake()
            val v = FakeVaultContent.PERSONAL_VAULT_ID
            coded = f.seed(v, ItemDoc(type = "login", name = "Bank", login = LoginData("rowan-k", "q11-shown-word", listOf("https://bank.example"), KEY_ONE)))
            plain = f.seedLogin(v, "Shop", "rowan-s", "q11-plain-word", "https://shop.example")
            seen()
            assertTrue(m.autoLockMs() > 2 * PERIOD_MS, "the bed: the lock window is longer than the moves of the cases")
        }

        fun fake(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
        fun seen() = m.onSnapshot(api.snapshot)
        fun rows(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun row(id: String, list: IphoneRowList = screens.rows): IphoneRow = rows(list).single { it.id == id }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs(row(id, list), id)
        fun code(list: IphoneRowList = screens.rows): IphoneRow.Code = assertIs(row(VALUE, list), VALUE)

        /** The engine's code of now, read from the fake itself, past the counting content. */
        fun engine(id: String): String = assertNotNull(fake().oneTimeCode(id), "the bed: $id has a code").code

        /** The mark the model holds for the item on show; null for none. */
        fun mark(): String? = m.itemOnShow.value?.copied

        /** How many times [part] was told since the parts were last cleared. */
        fun told(part: IphoneScreenPart): Int = parts.count { it == part }

        /** Both clocks moved on: the engine's wall clock, while a content is open, and the model's own. */
        fun move(ms: Long) {
            api.fake.fakeContent?.let { it.nowMs += ms }
            clock.now += ms
        }

        /** The page of [id] opened and, where it has a code, the code shown by its Show press. */
        fun open(id: String) {
            val many = assertIs<IphoneRow.Many>(row(IphoneVaultRows.ITEMS))
            many.entries.single { it.id == id }.tap.press(emptyMap())
            assertEquals(id, m.itemOnShow.value?.itemId, "the bed: the page of $id")
            showCode(id)
        }

        /** The code of [id] shown by its Show press, where the page offers one. */
        fun showCode(id: String) {
            (rows().singleOrNull { it.id == "vault.item.code.show.$id" } as? IphoneRow.Press)?.tap?.press(emptyMap())
        }

        /** The app leaves the front without locking; what that tells is let go. */
        fun away() {
            m.wentAway()
            parts.clear()
        }

        fun stillOpen() = assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: the vault stays open")
    }

    private companion object {
        const val KEY_ONE = "otpauth://totp/x?secret=JBSWY3DPEHPK3PXP"
        const val VALUE = "vault.item.code.value"
        const val PLAIN_COPY = "vault.item.username.copy"
        const val PERIOD_MS = 30_000L
        const val COPIED_MS = 3_500L
    }

    private fun digits(s: String): String = s.filter { it.isDigit() }

    @Test
    fun aReturnPastThePeriodsTurnTellsTheBeatOnceAndHidesTheCodeUntilAPress() {
        val b = Bed()
        b.open(b.coded)
        b.m.tick()
        val before = b.engine(b.coded)
        b.away()
        b.move(PERIOD_MS)
        val after = b.engine(b.coded)
        assertNotEquals(before, after, "the bed: the period turned")
        val codes = b.api.codes
        b.m.returnedToForeground()
        assertEquals(1, b.told(IphoneScreenPart.CODE_BEAT), "the beat is told once at the return: ${b.parts}")
        b.stillOpen()
        assertEquals(b.coded, b.m.itemOnShow.value?.itemId, "the page stays on show")
        assertEquals(codes, b.api.codes, "nothing asked at the return")
        assertTrue(b.rows().none { it.id == VALUE }, "the code is hidden")
        b.showCode(b.coded)
        assertEquals(digits(after), digits(b.code().groups.joinToString("")), "the press shows the new code")
        b.crashes.none()
    }

    @Test
    fun noBeatAtAReturnWithoutAPageThatHasACode() {
        for (where in listOf("an item with no code", "no page", "a locked vault")) {
            val b = Bed()
            when (where) {
                "an item with no code" -> b.open(b.plain)
                "no page" -> Unit
                else -> {
                    b.m.lock()
                    b.seen()
                    assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, "the bed: locked")
                }
            }
            b.m.tick()
            b.away()
            b.move(PERIOD_MS)
            val codes = b.api.codes
            b.m.returnedToForeground()
            assertEquals(0, b.told(IphoneScreenPart.CODE_BEAT), "$where: the beat is not told: ${b.parts}")
            assertEquals(codes, b.api.codes, "$where: the engine is asked for no code")
            b.crashes.none()
        }
    }

    @Test
    fun aLockDueWhileAwayIsMadeFirstAndNothingOfTheItemIsRead() {
        val b = Bed()
        b.open(b.coded)
        b.m.tick()
        b.away()
        b.move(b.m.autoLockMs() + 1_000L)
        val reads = b.api.reads
        b.m.returnedToForeground()
        assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, "the vault locks at the return")
        assertEquals(0, b.told(IphoneScreenPart.CODE_BEAT), "no beat is told: ${b.parts}")
        assertNull(b.m.itemOnShow.value, "no item is on show")
        assertEquals(reads, b.api.reads, "the engine is asked for nothing of the item")
        b.crashes.none()
    }

    @Test
    fun aCopysSignAtTheReturnStandsBeforeItsTimeAndGoesAtIt() {
        for (gone in listOf(COPIED_MS - 100L, COPIED_MS)) {
            val b = Bed()
            b.open(b.coded)
            b.m.tick()
            assertNotNull(b.press("$PLAIN_COPY.${b.coded}").tap.clip(), "$gone ms: the bed: a clip")
            assertEquals(PLAIN_COPY, b.mark(), "$gone ms: the bed: the sign")
            b.away()
            b.move(gone)
            b.m.returnedToForeground()
            if (gone < COPIED_MS) {
                assertEquals(PLAIN_COPY, b.mark(), "$gone ms: the sign stands")
                assertEquals(0, b.told(IphoneScreenPart.ITEM), "$gone ms: the page is not told: ${b.parts}")
            } else {
                assertNull(b.mark(), "$gone ms: the sign is gone at the return")
                assertEquals(1, b.told(IphoneScreenPart.ITEM), "$gone ms: the page is told once: ${b.parts}")
            }
            b.stillOpen()
            assertEquals(b.coded, b.m.itemOnShow.value?.itemId, "$gone ms: the page stays on show")
            b.crashes.none()
        }
    }

    @Test
    fun aThrowAtTheCodesReadIsQuietAndTheReturnGoesOn() {
        val b = Bed()
        b.open(b.coded)
        b.m.tick()
        b.away()
        b.move(PERIOD_MS)
        val codes = b.api.codes
        val returns = b.api.returns
        b.api.codeThrows = true
        try {
            b.m.returnedToForeground()
            assertEquals(codes, b.api.codes, "nothing asked at the return")
            b.showCode(b.coded)
            assertTrue(b.api.codes > codes, "the bed: the press asked for the code")
        } finally {
            b.api.codeThrows = false
        }
        assertEquals(returns + 1, b.api.returns, "the engine is told of the return")
        b.stillOpen()
        assertTrue(b.rows().none { it.id == VALUE }, "a throw at the ask: no code on the page")
        b.showCode(b.coded)
        assertTrue(b.rows().any { it.id == VALUE }, "a press after it shows the code")
        b.move(1_000L)
        b.parts.clear()
        b.m.tick()
        assertEquals(1, b.told(IphoneScreenPart.CODE_BEAT), "a tick after it beats as before: ${b.parts}")
        b.crashes.none()
    }

    @Test
    fun returnsWithinOneSecondTellTheBeatAtMostOnce() {
        val b = Bed()
        b.open(b.coded)
        b.m.tick()
        b.away()
        b.move(PERIOD_MS)
        b.m.returnedToForeground()
        b.m.wentAway()
        b.move(500L)
        b.m.returnedToForeground()
        assertTrue(b.told(IphoneScreenPart.CODE_BEAT) <= 1, "two returns in one second: at most one beat: ${b.parts}")

        b.m.tick()
        b.away()
        b.m.returnedToForeground()
        assertEquals(0, b.told(IphoneScreenPart.CODE_BEAT), "a return directly after a tick of the same second: no beat: ${b.parts}")
        assertEquals(0, b.told(IphoneScreenPart.ITEM), "a return directly after a tick of the same second: the page is not told: ${b.parts}")
        b.stillOpen()
        b.crashes.none()
    }
}
