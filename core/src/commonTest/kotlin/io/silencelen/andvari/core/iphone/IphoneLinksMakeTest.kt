package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.LinkCreateResult
import io.silencelen.andvari.core.app.LinksApi
import io.silencelen.andvari.core.app.LinksScreen
import io.silencelen.andvari.core.app.OwnLinkKind
import io.silencelen.andvari.core.app.OwnLinkRow
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.ShareChoice
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.content.ItemText
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.trust.MemberRole
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Making a link on the Links page, as Android makes one: the lifetime as three choices, each vault of the account with a
 * tick and, once ticked, the role it would give and the press that switches it, Make, and the invitation where the
 * server allows them, all between the title and the open links. The choices are the page's own and end with it.
 */
class IphoneLinksMakeTest {
    /** The fake world, whose links screen a case sets, whose vaults a case can thin, and which notes every link asked for. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var screen: LinksScreen? = null
        var busy = false
        val calls = ArrayList<String>()
        var answer = LinkCreateResult.DONE
        var gate: CompletableDeferred<Unit>? = null

        /** The vault of this id has left the account while set. */
        var gone: String? = null

        /** While set, the engine throws once a link was asked for. */
        var fault = false

        /** While set, the snapshot shows the account of this id. */
        var other: String? = null

        inner class Links(val inner: LinksApi) : LinksApi by inner {
            override suspend fun createConnectLink(shares: List<ShareChoice>, minutes: Int): LinkCreateResult {
                calls += "connect/$minutes/" + shares.joinToString(",") { it.vaultId + "=" + it.role.name }
                gate?.await()
                if (fault) throw IllegalStateException()
                return answer
            }

            override suspend fun createInvitation(minutes: Int): LinkCreateResult {
                calls += "invitation/$minutes"
                gate?.await()
                if (fault) throw IllegalStateException()
                return answer
            }
        }

        override val links: LinksApi
            get() = Links(fake.links)

        val shown = MutableStateFlow(fake.snapshot)

        override val snapshots: StateFlow<AppSnapshot>
            get() = shown

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                val a = s.account
                val own = screen
                val account = if (a == null) {
                    null
                } else {
                    val links = if (a.links != null && own != null) own else a.links
                    val vaults = a.vaults.filter { it.vaultId != gone }
                    if (links === a.links && vaults.size == a.vaults.size && other == null) a else withLinks(a, links, vaults, other ?: a.accountId)
                }
                return AppSnapshot(s.phase, s.entry, s.locked, account, s.instance, s.oldData, busy || s.busy)
            }
    }

    private class Bed {
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() {
            api.shown.value = api.snapshot
            m.onSnapshot(api.shown.value)
        }

        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun row(id: String): IphoneRow = all().single { it.id == id }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(row(id), id)
        fun pick(id: String): IphoneRow.Pick = assertIs<IphoneRow.Pick>(row(id), id)

        /** The account's vaults as the snapshot lists them now. */
        fun vaults(): List<SharedVaultRow> = assertNotNull(api.snapshot.account).vaults

        /** The tick of each vault, in the page's order. */
        fun ticks(): List<IphoneRow.Tick> = all().filterIsInstance<IphoneRow.Tick>().filter { it.id.startsWith(VAULT_AT) }

        /** The tick of the vault at [i] of the account's list. */
        fun tickOf(i: Int): IphoneRow.Tick = ticks()[i]

        /** Every row that says a vault's role or switches it. */
        fun roleRows(): List<IphoneRow> = all().filter { it.id.startsWith(VAULT_AT) && it !is IphoneRow.Tick }

        /** Each vault's tick as drawn now: x ticked, - not. */
        fun shownTicks(): String = ticks().joinToString(",") { if (it.on) "x" else "-" }

        /** Answer the open question for the name. */
        fun giveName() {
            all()
            screens.typed(IphoneNameAskRows.FIELD, NAME)
            press(IphoneNameAskRows.GIVE).tap.press(mapOf(IphoneNameAskRows.FIELD to NAME))
            seen()
        }

        /** The lifetime chosen now, by its minutes. */
        fun chosenMinutes(): List<String> = all().filterIsInstance<IphoneRow.Pick>().filter { it.id.startsWith("$LIFE.") && it.chosen }.map { it.id.removePrefix("$LIFE.") }

        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun choose(id: String) {
            pick(id).tap.press(emptyMap())
            seen()
        }

        fun tick(i: Int) {
            val t = tickOf(i)
            t.tap.tick(!t.on)
            seen()
        }

        /** The role line under the tick of the vault at [i]. */
        fun roleLine(i: Int): IphoneRow.Line = assertIs<IphoneRow.Line>(row(tickOf(i).id + ".role"))

        fun switch(i: Int) = tap(tickOf(i).id + ".switch")

        /** The Sharing page, then its press that opens the links: the Links page stands. */
        fun linksPage(vararg links: OwnLinkRow, invitations: Boolean = true) {
            api.screen = LinksScreen(links.toList(), emptyList(), emptyList(), invitations)
            screens.actions.openSharing()
            seen()
            tap(IphoneSharingRows.LINKS)
            assertNotNull(api.snapshot.account?.links, "the bed: the links stand")
            assertTrue(vaults().size >= 2, "the bed: two vaults")
            api.calls.clear()
        }

        fun reopen() {
            tap(IphoneLinksRows.CLOSE)
            assertTrue(IphoneLinksRows.TITLE !in ids(), "the bed: closed: ${ids()}")
            tap(IphoneSharingRows.LINKS)
            assertTrue(IphoneLinksRows.TITLE in ids(), "the bed: open again: ${ids()}")
            api.calls.clear()
        }

        /** This phone keeps no name for the account. */
        fun noName() {
            assertNotNull(api.fake.session).account.nameHere = null
            assertNull(api.links.ownName(), "the bed: no name")
        }

        fun said(): IphoneRow.Line? = all().filterIsInstance<IphoneRow.Line>().singleOrNull { it.id == "frame.said" }
    }

    private companion object {
        const val MAKE = "vault.links.make"
        const val LIFE = "$MAKE.lifetime"
        const val VAULT_AT = "$MAKE.vault."
        const val CREATE = "$MAKE.create"
        const val INVITE = "$MAKE.invitation"
        const val IN_PERSON = "$LIFE.15"
        const val A_DAY = "$LIFE.1440"
        const val LONGEST = "$LIFE.10080"
        const val LINK_A = "link-a"
        const val TRIES = 3
        const val NAME = "Ann"
        const val OTHER_ACCOUNT = "another-account"

        fun own(id: String) = OwnLinkRow(id, OwnLinkKind.CONNECT, emptyList())

        fun withLinks(a: AccountSnapshot, links: LinksScreen?, vaults: List<SharedVaultRow>, accountId: String) = AccountSnapshot(
            a.email, accountId, a.operatorAccount, a.serverStopped, a.prompts, vaults, a.contacts, a.comparing, links, a.opened,
            a.members, a.shareWarning, a.moving, a.devices, a.deviceLink, a.recovery, a.kit, a.deletion, a.quickUnlock, a.policy,
            a.twoStep, a.kitAfterMove, a.contentRevision, a.signedOutByServer, a.sessionNotConfirmed, a.endLine, a.inviteNotUsed,
            a.liveUpdates, a.unfinishedMoves, a.movesStoredOutside, a.signInNotice, a.kitDueAtOpening, a.moveNotes, a.waitingNotices,
            a.restoredStop,
        )

        fun ph(text: IphoneText, what: String): IphoneText.Ph = assertIs<IphoneText.Ph>(text, what)

        fun reader() = IphoneSharingRows.roleWord(RoleInVault.READER)

        fun writer() = IphoneSharingRows.roleWord(RoleInVault.WRITER)

        fun plain(text: IphoneText): String? = (text as? IphoneText.Plain)?.text
    }

    /** Attack: the rows out of Android's order, a choice or a tick drawn chosen at the start, or the invitation drawn where it is not allowed. */
    @Test
    fun theRowsOfMakingALinkStandBetweenTheTitleAndTheOpenLinksInAndroidsOrder() {
        val b = Bed()
        assertTrue(b.ids().none { it.startsWith(MAKE) }, "no links screen, no rows: ${b.ids()}")
        b.linksPage(own(LINK_A))
        val ids = b.ids()
        val n = b.vaults().size
        val ticks = b.ticks()
        assertEquals(n, ticks.size, "a tick per vault: $ids")
        val open = ids.filter { it.startsWith(IphoneLinksRows.OPEN + ".") }
        assertEquals(3, open.size, "the rows that open a link: $ids")
        val expected = listOf(IphoneLinksRows.TITLE) + open + listOf(LIFE, IN_PERSON, A_DAY, LONGEST) + ticks.map { it.id } + listOf(CREATE, INVITE, IphoneLinksRows.linkRowId(LINK_A, IphoneLinksRows.KIND))
        assertEquals(expected, ids.take(expected.size), "the order: $ids")
        assertEquals("LINK_LIFETIME", ph(assertIs<IphoneRow.Line>(b.row(LIFE)).text, "lifetime").placeholder.name)
        assertEquals(listOf("15"), b.chosenMinutes(), "the in-person one is chosen first")
        val inPerson = ph(b.pick(IN_PERSON).label, "in person")
        assertEquals("LINK_LIFETIME_IN_PERSON", inPerson.placeholder.name)
        assertEquals(listOf("15"), inPerson.args)
        assertEquals("LINK_LIFETIME_A_DAY", ph(b.pick(A_DAY).label, "a day").placeholder.name)
        val longest = ph(b.pick(LONGEST).label, "longest")
        assertEquals("LINK_LIFETIME_DAYS", longest.placeholder.name)
        assertEquals(listOf("7"), longest.args)
        for (i in 0 until n) {
            val name = b.vaults()[i].name
            if (name != null) assertEquals(ItemText.label(name), b.tickOf(i).label.shown(), "the vault's name, in the account's order")
            assertFalse(b.tickOf(i).on, "none ticked")
        }
        assertEquals(emptyList(), b.roleRows().map { it.id }, "no role word, no role press")
        assertEquals("LINK_CREATE", ph(b.press(CREATE).label, "make").placeholder.name)
        assertTrue(b.press(CREATE).enabled)
        assertEquals(IphoneText.of(CopyKey.SEND_INVITATION_INSTEAD).shown(), b.press(INVITE).label.shown())
        assertTrue(b.press(INVITE).enabled)
        b.tap(IphoneLinksRows.CLOSE)
        b.api.screen = LinksScreen(listOf(own(LINK_A)), emptyList(), emptyList(), false)
        b.tap(IphoneSharingRows.LINKS)
        assertTrue(CREATE in b.ids(), "the bed: open again")
        assertTrue(INVITE !in b.ids(), "no invitation where it is not allowed: ${b.ids()}")
        assertEquals(emptyList(), b.api.calls, "drawing asks nothing")
        b.crashes.none()
    }

    /** Attack: a choice clearing the ticks, a tick showing a role for another vault, a role that does not switch back, or a tick that comes back as a writer. */
    @Test
    fun aChoiceAndATickChangeOnlyThemselves() {
        val b = Bed()
        b.linksPage()
        b.tick(0)
        b.choose(A_DAY)
        assertEquals(listOf("1440"), b.chosenMinutes())
        assertTrue(b.tickOf(0).on, "the day leaves the tick")
        assertFalse(b.tickOf(1).on)
        assertEquals(reader(), plain(b.roleLine(0).text), "reader first")
        assertEquals("LINK_ROLE_SWITCH", ph(b.press(b.tickOf(0).id + ".switch").label, "switch").placeholder.name)
        assertEquals(listOf(b.tickOf(0).id + ".role", b.tickOf(0).id + ".switch"), b.roleRows().map { it.id }, "nothing for the other vault")
        val order = b.ids()
        assertTrue(order.indexOf(b.tickOf(0).id) < order.indexOf(b.tickOf(0).id + ".role") && order.indexOf(b.tickOf(0).id + ".role") < order.indexOf(b.tickOf(1).id), "under its own tick: $order")
        b.switch(0)
        assertEquals(writer(), plain(b.roleLine(0).text))
        assertEquals(listOf("1440"), b.chosenMinutes(), "the switch leaves the lifetime")
        b.switch(0)
        assertEquals(reader(), plain(b.roleLine(0).text), "and back")
        b.switch(0)
        b.tick(0)
        assertFalse(b.tickOf(0).on)
        assertEquals(emptyList(), b.roleRows().map { it.id })
        b.tick(0)
        assertEquals(reader(), plain(b.roleLine(0).text), "ticked again: reader")
        assertEquals(emptyList(), b.api.calls, "the choices ask nothing")
        b.crashes.none()
    }

    /** Attack: a writer sent as a reader, an unticked vault sent, the first minutes sent after another was chosen, or Make asking twice. */
    @Test
    fun makeAsksOnceWithWhatThePageShowsAndClearsTheTicksAfter() {
        val b = Bed()
        b.linksPage()
        val v = b.vaults().map { it.vaultId }
        b.tick(0)
        b.tick(1)
        b.tick(1)
        b.switch(0)
        b.choose(A_DAY)
        b.choose(LONGEST)
        b.tap(CREATE)
        assertEquals(listOf("connect/10080/${v[0]}=WRITER"), b.api.calls)
        assertTrue(b.ticks().none { it.on }, "the ticks are empty after a made link")
        assertEquals(emptyList(), b.roleRows().map { it.id })
        assertEquals(listOf("10080"), b.chosenMinutes(), "the lifetime stays")
        b.tick(1)
        b.tick(0)
        b.switch(1)
        b.tap(CREATE)
        assertEquals("connect/10080/${v[0]}=READER,${v[1]}=WRITER", b.api.calls.last(), "in the account's order, each with its own role")
        assertEquals(2, b.api.calls.size)
        b.crashes.none()
    }

    /** Attack: a refusal that clears the choices or goes unsaid, or a second tap that asks again while the first runs. */
    @Test
    fun aRefusalKeepsTheChoicesIsSaidAndOneTapAsksOnce() {
        for (refusal in listOf(LinkCreateResult.UNREACHABLE, LinkCreateResult.FAILED, LinkCreateResult.NOT_ALLOWED)) {
            val b = Bed()
            b.linksPage()
            val v = b.vaults().map { it.vaultId }
            val gate = CompletableDeferred<Unit>()
            b.api.gate = gate
            b.api.answer = refusal
            b.tick(1)
            b.switch(1)
            b.choose(A_DAY)
            val make = b.press(CREATE)
            make.tap.press(emptyMap())
            assertEquals(listOf("connect/1440/${v[1]}=WRITER"), b.api.calls, "$refusal")
            assertFalse(b.press(CREATE).enabled, "off while it runs")
            assertFalse(b.press(INVITE).enabled, "off while it runs")
            repeat(TRIES) {
                make.tap.press(emptyMap())
                b.press(INVITE).tap.press(emptyMap())
            }
            assertEquals(1, b.api.calls.size, "nothing more while it runs: ${b.api.calls}")
            gate.complete(Unit)
            assertNotNull(b.said(), "the refusal is said on the page: ${b.ids()}")
            b.seen()
            assertEquals(listOf("1440"), b.chosenMinutes())
            assertTrue(b.tickOf(1).on && !b.tickOf(0).on, "the ticks stay")
            assertEquals(writer(), plain(b.roleLine(1).text), "the role stays")
            assertTrue(b.press(CREATE).enabled, "on again")
            b.crashes.none()
        }
    }

    /** Attack: the link made with no name asked, made although the question was cancelled, or made with choices the question emptied. */
    @Test
    fun withNoNameKeptMakeAsksForItFirstAndMakesTheSameLinkAfter() {
        val b = Bed()
        b.linksPage()
        b.noName()
        val v = b.vaults().map { it.vaultId }
        b.tick(0)
        b.switch(0)
        b.choose(A_DAY)
        b.tap(CREATE)
        assertNotNull(b.m.nameAsk.value, "the question is open")
        assertEquals(emptyList(), b.api.calls, "nothing asked yet")
        b.press(IphoneNameAskRows.CANCEL).tap.press(emptyMap())
        b.seen()
        assertNull(b.m.nameAsk.value, "the question went")
        assertEquals(emptyList(), b.api.calls, "a cancelled question makes nothing")
        assertTrue(b.tickOf(0).on, "the choices stay")
        assertEquals(writer(), plain(b.roleLine(0).text))
        assertEquals(listOf("1440"), b.chosenMinutes())
        b.tap(CREATE)
        assertNotNull(b.m.nameAsk.value, "asked again")
        assertTrue(b.tickOf(0).on, "the question leaves the choices")
        assertEquals(listOf("1440"), b.chosenMinutes())
        b.all()
        b.screens.typed(IphoneNameAskRows.FIELD, "Ann")
        b.press(IphoneNameAskRows.GIVE).tap.press(mapOf(IphoneNameAskRows.FIELD to "Ann"))
        b.seen()
        assertEquals(listOf("connect/1440/${v[0]}=WRITER"), b.api.calls, "the same choices, once")
        assertTrue(b.ticks().none { it.on }, "made: the ticks are empty")
        b.crashes.none()
    }

    /** Attack: a tap kept from an earlier drawing sharing a vault not ticked now, a vault that left the account sent, or an id that holds a vault's id. */
    @Test
    fun aKeptTapSharesNothingNotTickedNowAndAGoneVaultIsNotSent() {
        val b = Bed()
        b.linksPage()
        val v = b.vaults().map { it.vaultId }
        val keptTick = b.tickOf(0)
        b.tick(1)
        val keptMake = b.press(CREATE)
        for (r in b.all()) for (id in v) assertFalse(r.id.contains(id), "no vault's id in an id: ${r.id}")
        // Closed and opened again.
        b.reopen()
        assertTrue(b.ticks().none { it.on }, "a new opening starts with nothing ticked")
        assertEquals(listOf("15"), b.chosenMinutes())
        keptTick.tap.tick(true)
        b.seen()
        assertTrue(b.ticks().none { it.on }, "the kept tick ticks nothing")
        keptMake.tap.press(emptyMap())
        b.seen()
        assertTrue(b.api.calls.none { it.contains(v[1]) || it.contains(v[0]) }, "the kept Make shares nothing: ${b.api.calls}")
        b.api.calls.clear()
        // Locked and unlocked.
        b.tick(0)
        val beforeLock = b.tickOf(1)
        b.m.lock()
        b.seen()
        runBlocking { b.api.fake.unlock(assertNotNull(b.api.fake.snapshot.locked), FakeScenes.PASSWORD) }
        b.seen()
        b.screens.actions.openSharing()
        b.seen()
        b.tap(IphoneSharingRows.LINKS)
        assertTrue(IphoneLinksRows.TITLE in b.ids(), "the bed: open again: ${b.ids()}")
        assertTrue(b.ticks().none { it.on }, "nothing ticked after the lock")
        beforeLock.tap.tick(true)
        b.seen()
        assertTrue(b.ticks().none { it.on }, "the tick kept from before the lock ticks nothing")
        b.api.calls.clear()
        // A vault leaves the account between the drawing and the tap.
        b.tick(0)
        b.tick(1)
        val make = b.press(CREATE)
        b.api.gone = v[1]
        make.tap.press(emptyMap())
        b.seen()
        assertEquals(listOf("connect/15/${v[0]}=READER"), b.api.calls, "the gone vault is not sent")
        b.crashes.none()
    }

    /** Attack: the invitation taking the chosen lifetime or the ticks, asking twice, or either press on while the page is busy. */
    @Test
    fun theInvitationIsOfTheInPersonLifetimeOnceAndNeitherPressIsOnWhileBusy() {
        val b = Bed()
        b.linksPage()
        b.choose(LONGEST)
        b.tick(0)
        b.switch(0)
        val gate = CompletableDeferred<Unit>()
        b.api.gate = gate
        val invite = b.press(INVITE)
        invite.tap.press(emptyMap())
        invite.tap.press(emptyMap())
        assertEquals(listOf("invitation/15"), b.api.calls)
        gate.complete(Unit)
        b.seen()
        assertEquals(listOf("invitation/15"), b.api.calls, "once")
        assertEquals(listOf("10080"), b.chosenMinutes(), "the invitation leaves the lifetime")
        assertTrue(b.tickOf(0).on, "and the ticks")
        b.api.busy = true
        b.seen()
        assertFalse(b.press(CREATE).enabled, "Make off while busy")
        assertFalse(b.press(INVITE).enabled, "the invitation off while busy")
        b.press(CREATE).tap.press(emptyMap())
        b.press(INVITE).tap.press(emptyMap())
        assertEquals(1, b.api.calls.size, "nothing asked while busy")
        b.crashes.none()
    }

    /** Attack: under the open question for the name a tick, a role or a lifetime changed, and the link made with the choices of the first tap. */
    @Test
    fun underTheOpenNameQuestionNothingOfThePageChangesAndTheLinkCarriesWhatItShows() {
        val b = Bed()
        b.linksPage()
        b.noName()
        val v = b.vaults().map { it.vaultId }
        b.tick(0)
        b.switch(0)
        b.choose(A_DAY)
        val keptTick = b.tickOf(1)
        val keptSwitch = b.press(b.tickOf(0).id + ".switch")
        val keptDay = b.pick(LONGEST)
        b.tap(CREATE)
        assertNotNull(b.m.nameAsk.value, "the question is open")
        assertTrue(b.ticks().none { it.enabled }, "the ticks are off under the question")
        assertTrue(b.all().filterIsInstance<IphoneRow.Pick>().filter { it.id.startsWith("$LIFE.") }.none { it.enabled }, "the lifetimes are off")
        assertFalse(b.press(b.tickOf(0).id + ".switch").enabled, "the role press is off")
        assertFalse(b.press(CREATE).enabled, "Make is off")
        assertFalse(b.press(INVITE).enabled, "the invitation is off")
        keptTick.tap.tick(true)
        b.seen()
        b.tickOf(0).tap.tick(false)
        b.seen()
        keptSwitch.tap.press(emptyMap())
        b.seen()
        keptDay.tap.press(emptyMap())
        b.seen()
        b.press(CREATE).tap.press(emptyMap())
        b.seen()
        assertEquals("x,-", b.shownTicks().take(3), "the ticks as they were")
        assertEquals(writer(), plain(b.roleLine(0).text), "the role as it was")
        assertEquals(listOf("1440"), b.chosenMinutes(), "the lifetime as it was")
        assertEquals(emptyList(), b.api.calls, "nothing asked under the question")
        b.giveName()
        assertNull(b.m.nameAsk.value)
        assertEquals(listOf("connect/1440/${v[0]}=WRITER"), b.api.calls, "what the page shows, once")
        b.crashes.none()
    }

    /** Attack: the question outliving the Links page, closed by its press, by a lock or by another account on show, and an answer kept from before making a link. */
    @Test
    fun theQuestionGoesWithThePageAndAnAnswerKeptFromBeforeMakesNothing() {
        for (way in listOf("close", "lock", "account")) {
            val b = Bed()
            b.linksPage()
            b.noName()
            b.tick(0)
            b.tap(CREATE)
            assertNotNull(b.m.nameAsk.value, "$way: the question is open")
            b.all()
            val keptGive = b.press(IphoneNameAskRows.GIVE)
            val keptAsk = assertNotNull(b.m.nameAsk.value)
            when (way) {
                "close" -> {
                    assertTrue(b.press(IphoneLinksRows.CLOSE).enabled, "the page can be left under the question")
                    b.tap(IphoneLinksRows.CLOSE)
                }
                "lock" -> {
                    b.m.lock()
                    b.seen()
                }
                else -> {
                    b.api.other = OTHER_ACCOUNT
                    b.seen()
                }
            }
            assertNull(b.m.nameAsk.value, "$way: the question went with the page")
            keptGive.tap.press(mapOf(IphoneNameAskRows.FIELD to NAME))
            b.seen()
            b.m.giveOwnName(NAME)
            b.seen()
            b.screens.actions.giveOwnName(keptAsk, NAME)
            b.seen()
            if (way == "lock") {
                runBlocking { b.api.fake.unlock(assertNotNull(b.api.fake.snapshot.locked), FakeScenes.PASSWORD) }
                b.seen()
                b.m.giveOwnName(NAME)
                b.seen()
            }
            if (way == "account") {
                b.api.other = null
                b.seen()
                b.m.giveOwnName(NAME)
                b.seen()
            }
            assertEquals(emptyList(), b.api.calls, "$way: nothing made, then or later")
            b.crashes.none()
        }
    }

    /** Attack: once the name is answered, Make or the invitation tapped again while the act runs makes a second link. */
    @Test
    fun afterTheNameTapsWhileTheActRunsAskNothingAndOneLinkIsMade() {
        val b = Bed()
        b.linksPage()
        b.noName()
        val v = b.vaults().map { it.vaultId }
        b.tick(0)
        b.tap(CREATE)
        val keptMake = b.press(CREATE)
        val gate = CompletableDeferred<Unit>()
        b.api.gate = gate
        b.giveName()
        assertEquals(listOf("connect/15/${v[0]}=READER"), b.api.calls)
        assertFalse(b.press(CREATE).enabled, "Make is off while the act runs")
        assertFalse(b.press(INVITE).enabled, "the invitation is off while the act runs")
        assertTrue(b.ticks().none { it.enabled }, "the ticks are off while the act runs")
        repeat(TRIES) {
            b.press(CREATE).tap.press(emptyMap())
            b.press(INVITE).tap.press(emptyMap())
            keptMake.tap.press(emptyMap())
            b.seen()
        }
        assertNull(b.m.nameAsk.value, "no question again")
        gate.complete(Unit)
        b.seen()
        assertEquals(listOf("connect/15/${v[0]}=READER"), b.api.calls, "one link")
        assertTrue(b.press(CREATE).enabled, "free again after")
        b.crashes.none()
    }

    /** Attack: the invitation press leaving the page live under its question, the question outliving the page, or a second invitation after the name. */
    @Test
    fun theInvitationHoldsThePageAsMakeDoes() {
        run {
            val b = Bed()
            b.linksPage()
            b.noName()
            b.tick(0)
            b.tap(INVITE)
            assertNotNull(b.m.nameAsk.value, "the question is open")
            assertTrue(b.ticks().none { it.enabled }, "the ticks are off")
            assertFalse(b.press(CREATE).enabled)
            assertFalse(b.press(INVITE).enabled)
            b.press(CREATE).tap.press(emptyMap())
            b.press(INVITE).tap.press(emptyMap())
            b.seen()
            val gate = CompletableDeferred<Unit>()
            b.api.gate = gate
            b.giveName()
            assertEquals(listOf("invitation/15"), b.api.calls)
            repeat(TRIES) {
                b.press(CREATE).tap.press(emptyMap())
                b.press(INVITE).tap.press(emptyMap())
                b.seen()
            }
            gate.complete(Unit)
            b.seen()
            assertEquals(listOf("invitation/15"), b.api.calls, "one invitation")
            assertTrue(b.tickOf(0).on, "the invitation leaves the ticks")
            b.crashes.none()
        }
        run {
            val b = Bed()
            b.linksPage()
            b.noName()
            b.tap(INVITE)
            b.all()
            val keptGive = b.press(IphoneNameAskRows.GIVE)
            b.tap(IphoneLinksRows.CLOSE)
            assertNull(b.m.nameAsk.value, "the question went with the page")
            keptGive.tap.press(mapOf(IphoneNameAskRows.FIELD to NAME))
            b.m.giveOwnName(NAME)
            b.seen()
            assertEquals(emptyList(), b.api.calls, "nothing made")
            b.crashes.none()
        }
    }

    /** Attack: invitations stop being allowed under the question for the name, and the answer still sends an invitation. */
    @Test
    fun theAnswerMakesNoInvitationOnceTheLinksScreenNoLongerAllowsThem() {
        val b = Bed()
        b.linksPage()
        b.noName()
        b.tap(INVITE)
        assertNotNull(b.m.nameAsk.value, "the question is open")
        b.all()
        val keptGive = b.press(IphoneNameAskRows.GIVE)
        val keptAsk = assertNotNull(b.m.nameAsk.value)
        b.api.screen = LinksScreen(emptyList(), emptyList(), emptyList(), false)
        b.seen()
        assertTrue(INVITE !in b.ids(), "no invitation press is drawn")
        keptGive.tap.press(mapOf(IphoneNameAskRows.FIELD to NAME))
        b.seen()
        b.m.giveOwnName(NAME)
        b.seen()
        b.screens.actions.giveOwnName(keptAsk, NAME)
        b.seen()
        assertEquals(emptyList(), b.api.calls, "nothing made")
        assertNull(b.api.links.ownName(), "nothing asked of the engine")
        assertNull(b.m.nameAsk.value, "the question is closed")
        assertTrue(b.press(CREATE).enabled, "the page is free again")
        assertTrue(b.ticks().all { it.enabled }, "the ticks are on again")
        assertTrue(INVITE !in b.ids(), "still no invitation press")
        b.crashes.none()
    }

    /** Attack: invitations stop being allowed under the question and are allowed again before the answer, which then sends the invitation of the gone question. */
    @Test
    fun theQuestionGoneWithTheInvitationsStaysGoneWhenTheyAreAllowedAgain() {
        val b = Bed()
        b.linksPage()
        b.noName()
        b.tap(INVITE)
        assertNotNull(b.m.nameAsk.value, "the question is open")
        b.all()
        val keptGive = b.press(IphoneNameAskRows.GIVE)
        val keptAsk = assertNotNull(b.m.nameAsk.value)
        b.api.screen = LinksScreen(emptyList(), emptyList(), emptyList(), false)
        b.seen()
        assertNull(b.m.nameAsk.value, "the question went with the invitations")
        b.api.screen = LinksScreen(emptyList(), emptyList(), emptyList(), true)
        b.seen()
        assertNull(b.m.nameAsk.value, "the question does not come back")
        keptGive.tap.press(mapOf(IphoneNameAskRows.FIELD to NAME))
        b.seen()
        b.m.giveOwnName(NAME)
        b.seen()
        b.screens.actions.giveOwnName(keptAsk, NAME)
        b.seen()
        assertEquals(emptyList(), b.api.calls, "nothing made")
        assertNull(b.api.links.ownName(), "nothing asked of the engine")
        assertTrue(b.press(INVITE).enabled, "the invitation press is drawn and free again")
        assertTrue(b.press(CREATE).enabled, "the page is free again")
        b.crashes.none()
    }

    /** Attack: the engine busy at the answer, which the first tap of Make refuses, and the link made after the name all the same, then or later. */
    @Test
    fun theConnectLinkAfterTheNameIsRefusedWhereTheFirstTapIsRefused() {
        val b = Bed()
        b.linksPage()
        b.noName()
        b.tick(0)
        val keptMake = b.press(CREATE)
        b.tap(CREATE)
        assertNotNull(b.m.nameAsk.value, "the question is open")
        b.api.busy = true
        b.seen()
        b.m.giveOwnName(NAME)
        b.seen()
        assertEquals(emptyList(), b.api.calls, "nothing made while busy")
        assertNull(b.m.nameAsk.value, "the question is closed")
        keptMake.tap.press(emptyMap())
        b.seen()
        assertEquals(emptyList(), b.api.calls, "the first tap is refused while busy as well")
        b.api.busy = false
        b.seen()
        b.m.giveOwnName(NAME)
        b.seen()
        assertEquals(emptyList(), b.api.calls, "nothing made later")
        assertTrue(b.press(CREATE).enabled, "the page is free again")
        b.crashes.none()
    }

    /** Attack: a cancelled question, a refusal or a thrown fault after the name leaving the page held, clearing the choices, or going unsaid. */
    @Test
    fun aCancelOrARefusalOrAFaultAfterTheNameFreesThePageWithTheChoicesKept() {
        run {
            val b = Bed()
            b.linksPage()
            b.noName()
            b.tick(1)
            b.switch(1)
            b.choose(A_DAY)
            b.tap(CREATE)
            b.press(IphoneNameAskRows.CANCEL).tap.press(emptyMap())
            b.seen()
            assertNull(b.m.nameAsk.value)
            assertTrue(b.press(CREATE).enabled && b.press(INVITE).enabled, "free again")
            assertTrue(b.ticks().all { it.enabled }, "the ticks are on again")
            assertEquals("-,x", b.shownTicks().take(3))
            assertEquals(writer(), plain(b.roleLine(1).text))
            assertEquals(listOf("1440"), b.chosenMinutes())
            assertEquals(emptyList(), b.api.calls)
            b.crashes.none()
        }
        for (fault in listOf(false, true)) {
            val b = Bed()
            b.linksPage()
            b.noName()
            val v = b.vaults().map { it.vaultId }
            b.tick(1)
            b.switch(1)
            b.choose(A_DAY)
            b.api.answer = LinkCreateResult.FAILED
            b.api.fault = fault
            b.tap(CREATE)
            b.giveName()
            assertEquals(listOf("connect/1440/${v[1]}=WRITER"), b.api.calls, "fault $fault")
            assertNotNull(b.said(), "fault $fault: said on the page: ${b.ids()}")
            assertTrue(b.press(CREATE).enabled, "fault $fault: free again")
            assertTrue(b.ticks().all { it.enabled }, "fault $fault: the ticks are on again")
            assertEquals("-,x", b.shownTicks().take(3), "fault $fault: the ticks stay")
            assertEquals(writer(), plain(b.roleLine(1).text), "fault $fault: the role stays")
            assertEquals(listOf("1440"), b.chosenMinutes(), "fault $fault: the lifetime stays")
            b.crashes.none()
        }
    }

    /** Attack: the vaults drawn as one-of-many marks, a tick not sent or sent without its role, a gone vault sent, an id holding a vault's id, or ticks left after a made link because a vault came meanwhile. */
    @Test
    fun theVaultsAreTickRowsAndMakeSendsExactlyTheTicksReadAtTheTap() {
        val b = Bed()
        b.linksPage()
        val v = b.vaults().map { it.vaultId }
        assertTrue(b.all().filterIsInstance<IphoneRow.Pick>().none { it.id.startsWith(VAULT_AT) }, "no vault drawn as a one-of-many mark")
        b.tick(0)
        b.tick(1)
        b.switch(1)
        val ticked = b.ticks().filter { it.on }
        assertEquals(2, ticked.size, "two ticked Tick rows")
        for (t in b.ticks()) {
            assertNotNull(t.id.removePrefix(VAULT_AT).toLongOrNull(), "the model's own number: ${t.id}")
            for (id in v) assertFalse(t.id.contains(id), "no vault's id: ${t.id}")
        }
        b.tap(CREATE)
        assertEquals(listOf("connect/15/${v[0]}=READER,${v[1]}=WRITER"), b.api.calls, "both, each with its role")
        assertTrue(b.ticks().none { it.on }, "clear after")
        b.api.calls.clear()
        // A vault that left between the drawing and the tap is not sent.
        b.tick(0)
        b.tick(1)
        val make = b.press(CREATE)
        b.api.gone = v[0]
        make.tap.press(emptyMap())
        b.seen()
        assertEquals(listOf("connect/15/${v[1]}=READER"), b.api.calls, "the gone vault is not sent")
        b.api.calls.clear()
        // A vault that comes while a link is made: the ticks are clear after all the same.
        val gate = CompletableDeferred<Unit>()
        b.api.gate = gate
        b.tick(0)
        b.press(CREATE).tap.press(emptyMap())
        b.api.gone = null
        b.seen()
        gate.complete(Unit)
        b.seen()
        assertEquals(1, b.api.calls.size, "${b.api.calls}")
        assertTrue(b.ticks().none { it.on }, "clear after, though a vault came: ${b.shownTicks()}")
        assertEquals(emptyList(), b.roleRows().map { it.id })
        b.crashes.none()
    }
}
