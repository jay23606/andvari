package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AnsweredLinkRow
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CompareScreen
import io.silencelen.andvari.core.app.ContactRow
import io.silencelen.andvari.core.app.ContactsScreen
import io.silencelen.andvari.core.app.LinksApi
import io.silencelen.andvari.core.app.LinksScreen
import io.silencelen.andvari.core.app.OwnLinkKind
import io.silencelen.andvari.core.app.OwnLinkRow
import io.silencelen.andvari.core.app.PendingShareRow
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.ShareChoice
import io.silencelen.andvari.core.app.UncomparedShareWarning
import io.silencelen.andvari.core.app.VaultActionResult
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
 * The page of the engine's links screen: opened by one press of the Sharing page, drawn in its place while the screen
 * stands, each open link with its kind, its picture, Copy, the time it still lives and Revoke, the answered links and
 * the waiting shares, and Close, which brings the Sharing page back. A press acts for the row it was drawn for, by its
 * id, and is off while anything is busy.
 */
class IphoneLinksListTest {
    /** The fake world, whose links screen a case can replace, whose snapshot can say busy, and which notes every call of the links. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var screen: LinksScreen? = null
        var busy = false
        val texts = HashMap<String, String>()
        val left = HashMap<String, Long>()
        val calls = ArrayList<String>()
        var revokeAnswer = PlainResult.DONE
        var gate: CompletableDeferred<Unit>? = null

        /** A comparison of codes, standing over the links while set. */
        var comparingOver: CompareScreen? = null

        /** The engine's warning before a share, standing while set; Share now raises it instead of sharing while [warnOnRelease]. */
        var warning: UncomparedShareWarning? = null
        var warnOnRelease = false

        inner class Links(val inner: LinksApi) : LinksApi by inner {
            override suspend fun openLinks(): PlainResult {
                calls += "open"
                return inner.openLinks()
            }

            override fun closeLinks() {
                calls += "close"
                inner.closeLinks()
            }

            override fun linkToShare(link: OwnLinkRow): String? = texts[link.linkId]

            override fun linkTimeLeftMs(link: OwnLinkRow): Long = left[link.linkId] ?: 0L

            override suspend fun revokeLink(link: OwnLinkRow): PlainResult {
                calls += "revoke/" + link.linkId
                gate?.await()
                return revokeAnswer
            }

            override suspend fun releaseShare(share: PendingShareRow): VaultActionResult {
                calls += "release/" + share.vaultId + "/" + share.userId + "/" + share.role.name
                gate?.await()
                if (warnOnRelease) {
                    warning = UncomparedShareWarning(share.vaultId, share.vaultName, share.userId, share.label, share.role)
                    return VaultActionResult.NEEDS_UNCOMPARED_WARNING
                }
                return VaultActionResult.DONE
            }
        }

        override val links: LinksApi
            get() = Links(fake.links)

        /** The pictures the bed hands, as Swift is handed them: only when the bed says so. */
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
                    val comparing = comparingOver ?: a.comparing
                    val standing = warning ?: a.shareWarning
                    if (links === a.links && comparing === a.comparing && standing === a.shareWarning) a else withLinks(a, links, a.contacts, standing, comparing)
                }
                return AppSnapshot(s.phase, s.entry, s.locked, account, s.instance, s.oldData, busy || s.busy)
            }
    }

    private class Bed {
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions get() = screens.actions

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
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(row(id), id)
        fun linkPresses(): List<IphoneRow.Press> = all().filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(LINKS_AT) }
        fun sharePresses(): List<IphoneRow.Press> = all().filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(IphoneLinksRows.SHARE + ".") }
        fun shareLines(): List<IphoneRow.Line> = all().filterIsInstance<IphoneRow.Line>().filter { it.id.startsWith(IphoneLinksRows.SHARE + ".") }

        /** The first line of each waiting share. */
        fun shareFirstLines(): List<IphoneRow.Line> = shareLines().filter { it.id.endsWith("." + IphoneLinksRows.SHARE_LINE) }

        /** Every other line of a waiting share: the line that says its role. */
        fun roleLines(): List<IphoneRow.Line> = shareLines().filter { !it.id.endsWith("." + IphoneLinksRows.SHARE_LINE) }

        /** The Share now press of the share whose role line says [role]. */
        fun pressBeside(role: RoleInVault): IphoneRow.Press {
            val line = roleLines().single { plain(it.text) == IphoneSharingRows.roleWord(role) }
            return press(line.id.substringBeforeLast('.'))
        }

        /** The page closed by its Close and opened again by the Sharing page's press. */
        fun reopen() {
            tap(IphoneLinksRows.CLOSE)
            assertTrue(IphoneSharingRows.TITLE in ids() && IphoneLinksRows.TITLE !in ids(), "the bed: closed: ${ids()}")
            tap(IphoneSharingRows.LINKS)
            assertTrue(IphoneLinksRows.TITLE in ids(), "the bed: open again: ${ids()}")
            api.calls.clear()
        }

        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        /** The Sharing page, then its press that opens the links: the Links page stands. */
        fun linksPage(vararg links: OwnLinkRow, answered: List<AnsweredLinkRow> = emptyList(), waiting: List<PendingShareRow> = emptyList()) {
            api.screen = LinksScreen(links.toList(), answered, waiting, false)
            actions.openSharing()
            seen()
            assertTrue(IphoneSharingRows.TITLE in ids(), "the bed: the Sharing page")
            tap(IphoneSharingRows.LINKS)
            assertNotNull(api.snapshot.account?.links, "the bed: the links stand")
            api.calls.clear()
        }
    }

    private companion object {
        const val SHARING = "vault.sharing"
        const val LINKS_AT = "vault.links"
        const val BOUND = 20
        const val LINK_A = "link-a"
        const val LINK_B = "link-b"
        const val LINK_C = "link-c"
        const val TEXT_A = "https://andvaripass.com/l#v2.sample-a"
        const val TEXT_B = "https://andvaripass.com/l#v2.sample-b"

        fun own(id: String, kind: OwnLinkKind = OwnLinkKind.CONNECT, vararg vaults: String) =
            OwnLinkRow(id, kind, vaults.map { ShareChoice(it, MemberRole.READER) })

        fun contact(userId: String, label: String) = ContactRow(userId, label, 0L, true, true, "", false)

        fun withLinks(a: AccountSnapshot, links: LinksScreen?, contacts: ContactsScreen?, warning: UncomparedShareWarning?, comparing: CompareScreen? = a.comparing) = AccountSnapshot(
            a.email, a.accountId, a.operatorAccount, a.serverStopped, a.prompts, a.vaults, contacts, comparing, links, a.opened,
            a.members, warning, a.moving, a.devices, a.deviceLink, a.recovery, a.kit, a.deletion, a.quickUnlock, a.policy,
            a.twoStep, a.kitAfterMove, a.contentRevision, a.signedOutByServer, a.sessionNotConfirmed, a.endLine, a.inviteNotUsed,
            a.liveUpdates, a.unfinishedMoves, a.movesStoredOutside, a.signInNotice, a.kitDueAtOpening, a.moveNotes, a.waitingNotices,
            a.restoredStop,
        )

        fun ph(text: IphoneText, what: String): IphoneText.Ph = assertIs<IphoneText.Ph>(text, what)

        fun plain(text: IphoneText): String? = (text as? IphoneText.Plain)?.text

        fun share(vault: String, role: MemberRole, user: String) = PendingShareRow(vault, "Team", role, user, "Ann")

        fun at(linkId: String, part: String) = IphoneLinksRows.linkRowId(linkId, part)
    }

    /** Attack: a link drawn without one of its rows, under the other's kind, or with its text in an id or a line. */
    @Test
    fun twoOpenLinksOfTwoKindsDrawTheirRowsByTheirOwnIds() {
        val b = Bed()
        b.api.texts[LINK_A] = TEXT_A
        b.api.texts[LINK_B] = TEXT_B
        b.api.left[LINK_A] = 65_000L
        b.api.left[LINK_B] = 600_000L
        b.linksPage(own(LINK_A, OwnLinkKind.CONNECT, "v-1"), own(LINK_B, OwnLinkKind.INVITATION))
        val ids = b.ids()
        assertEquals(IphonePlaceholder.LINKS, ph(assertIs<IphoneRow.Title>(b.row(IphoneLinksRows.TITLE)).text, "title").placeholder)
        val parts = listOf(IphoneLinksRows.KIND, IphoneLinksRows.PICTURE, IphoneLinksRows.COPY, IphoneLinksRows.TIME_LEFT, IphoneLinksRows.REVOKE)
        for (id in listOf(LINK_A, LINK_B)) {
            val mine = ids.filter { it.startsWith(at(id, "")) }.map { it.removePrefix(at(id, "")) }
            assertEquals(parts, mine, "$id: $ids")
        }
        assertTrue(ids.indexOf(at(LINK_A, IphoneLinksRows.REVOKE)) < ids.indexOf(at(LINK_B, IphoneLinksRows.KIND)), "the engine's order: $ids")
        assertEquals(IphonePlaceholder.LINK_KIND_CONNECT_ONE, ph(b.line(at(LINK_A, IphoneLinksRows.KIND)).text, "kind a").placeholder)
        val kindB = ph(b.line(at(LINK_B, IphoneLinksRows.KIND)).text, "kind b")
        assertEquals(IphonePlaceholder.LINK_KIND_INVITATION, kindB.placeholder)
        assertEquals(listOf("0"), kindB.args)
        val pictureA = assertIs<IphoneRow.Picture>(b.row(at(LINK_A, IphoneLinksRows.PICTURE)))
        assertEquals(TEXT_A, pictureA.read()?.decodeToString())
        assertEquals(TEXT_B, assertIs<IphoneRow.Picture>(b.row(at(LINK_B, IphoneLinksRows.PICTURE))).read()?.decodeToString())
        val time = ph(b.line(at(LINK_A, IphoneLinksRows.TIME_LEFT)).text, "time")
        assertEquals(IphonePlaceholder.LINK_TIME_LEFT, time.placeholder)
        assertEquals(listOf("1:05"), time.args)
        assertEquals(listOf("10:00"), ph(b.line(at(LINK_B, IphoneLinksRows.TIME_LEFT)).text, "time b").args)
        assertEquals(IphonePlaceholder.LINK_COPY, ph(b.press(at(LINK_A, IphoneLinksRows.COPY)).label, "copy").placeholder)
        assertEquals(IphonePlaceholder.LINK_REVOKE, ph(b.press(at(LINK_A, IphoneLinksRows.REVOKE)).label, "revoke").placeholder)
        assertTrue(b.press(at(LINK_A, IphoneLinksRows.REVOKE)).enabled)
        for (r in b.all()) {
            assertFalse(r.id.contains(TEXT_A) || r.id.contains(TEXT_B), "no text in an id: ${r.id}")
            if (r is IphoneRow.Line) assertFalse(r.text.shown().contains("sample-"), "no text in a line: ${r.id}")
        }
        // The time line is read again at the model's next second.
        b.api.left[LINK_A] = 4_000L
        b.m.tick()
        assertEquals(listOf("0:04"), ph(b.line(at(LINK_A, IphoneLinksRows.TIME_LEFT)).text, "time after").args)
        b.crashes.none()
    }

    /** Attack: Revoke asking for the other link, twice, while one runs, or a refusal that needs a new picture to be said. */
    @Test
    fun revokeAsksOnceForItsLinkIsOffWhileItRunsAndARefusalIsSaidWithNoNewPicture() {
        val b = Bed()
        b.linksPage(own(LINK_A), own(LINK_B))
        val gate = CompletableDeferred<Unit>()
        b.api.gate = gate
        b.api.revokeAnswer = PlainResult.UNREACHABLE
        val revokeA = b.press(at(LINK_A, IphoneLinksRows.REVOKE))
        revokeA.tap.press(emptyMap())
        assertEquals(listOf("revoke/$LINK_A"), b.api.calls)
        assertTrue(b.linkPresses().filter { !it.id.endsWith(IphoneLinksRows.COPY) }.none { it.enabled }, "off while it runs")
        b.press(at(LINK_B, IphoneLinksRows.REVOKE)).tap.press(emptyMap())
        revokeA.tap.press(emptyMap())
        b.actions.revokeLink(LINK_B) {}
        assertEquals(listOf("revoke/$LINK_A"), b.api.calls, "nothing more while it runs")
        // The answer arrives with no snapshot handed after it: the page is read as Swift reads it on the said part.
        gate.complete(Unit)
        val said = b.all().filterIsInstance<IphoneRow.Line>().singleOrNull { it.id == "frame.said" }
        assertNotNull(said, "the refusal is said on the page: ${b.ids()}")
        assertTrue(IphoneLinksRows.TITLE in b.ids(), "on the Links page")
        assertTrue(b.press(at(LINK_A, IphoneLinksRows.REVOKE)).enabled, "on again")
        b.crashes.none()
    }

    /** Attack: Copy handing another link's text, or the text reaching anything but the clipboard. */
    @Test
    fun copyHandsThatLinkToTheClipboardRoadOnly() {
        val b = Bed()
        b.api.texts[LINK_A] = TEXT_A
        b.api.texts[LINK_B] = TEXT_B
        b.linksPage(own(LINK_A), own(LINK_B))
        val clip = assertNotNull(b.press(at(LINK_B, IphoneLinksRows.COPY)).tap.clip(), "Copy gives a clip")
        assertEquals(TEXT_B, clip.text)
        assertEquals(b.m.clipboardClearMs(), clip.goneAfterMs)
        assertEquals(emptyList(), b.api.calls, "Copy asks the engine nothing else")
        assertNull(b.m.said.value, "nothing said")
        for (r in b.all()) {
            if (r is IphoneRow.Line) assertFalse(r.text.shown().contains(TEXT_B), "no line holds it: ${r.id}")
            if (r is IphoneRow.Press) assertFalse(r.label.shown().contains(TEXT_B), "no press holds it: ${r.id}")
        }
        b.crashes.none()
    }

    /** Attack: a kept press acting on the link that now stands in its place, or on a link that went. */
    @Test
    fun aPressKeptFromAnEarlierListActsForItsOwnLinkOrNotAtAll() {
        val b = Bed()
        b.api.texts[LINK_A] = TEXT_A
        b.api.texts[LINK_B] = TEXT_B
        b.linksPage(own(LINK_A), own(LINK_B))
        val revokeA = b.press(at(LINK_A, IphoneLinksRows.REVOKE))
        val revokeB = b.press(at(LINK_B, IphoneLinksRows.REVOKE))
        val copyA = b.press(at(LINK_A, IphoneLinksRows.COPY))
        val copyB = b.press(at(LINK_B, IphoneLinksRows.COPY))
        b.api.screen = LinksScreen(listOf(own(LINK_C), own(LINK_B)), emptyList(), emptyList(), false)
        b.api.texts.remove(LINK_A)
        b.seen()
        b.ids()
        revokeA.tap.press(emptyMap())
        assertNull(copyA.tap.clip(), "a link that went gives nothing")
        assertEquals(TEXT_B, copyB.tap.clip()?.text, "its own link, in its new place")
        revokeB.tap.press(emptyMap())
        b.seen()
        assertEquals(listOf("revoke/$LINK_B"), b.api.calls)
        b.crashes.none()
    }

    /** Attack: a waiting share without its press, a press that shares twice or another one, an answered link with a press. */
    @Test
    fun aWaitingShareSharesThatOneOnceAndAnAnsweredLinkIsALine() {
        val b = Bed()
        val ann = contact("uid-ann", "Ann")
        val waiting = listOf(PendingShareRow("v-1", "Team", MemberRole.READER, "uid-ann", "Ann"), PendingShareRow("v-2", "Home", MemberRole.WRITER, "uid-bob", "Bob"))
        b.linksPage(answered = listOf(AnsweredLinkRow(LINK_A, ann, true)), waiting = waiting)
        val answered = b.ids().filter { it.startsWith(IphoneLinksRows.ANSWERED) }
        assertEquals(1, answered.size, "${b.ids()}")
        val line = ph(b.line(answered.single()).text, "answered")
        assertEquals(IphonePlaceholder.LINK_ANSWERED_KEY_CHANGED, line.placeholder)
        assertEquals(listOf("Ann"), line.args)
        assertTrue(b.all().filterIsInstance<IphoneRow.Press>().none { it.id.startsWith(IphoneLinksRows.ANSWERED) }, "no press")
        val shares = b.all().filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(IphoneLinksRows.SHARE) }
        assertEquals(2, shares.size, "${b.ids()}")
        assertEquals(2, b.shareFirstLines().size, "a line each: ${b.ids()}")
        for (p in shares) {
            assertEquals(IphonePlaceholder.LINK_RELEASE_SHARE, ph(p.label, "share").placeholder)
            assertFalse(p.id.contains("uid-") || p.id.contains("v-"), "no person or vault in an id: ${p.id}")
        }
        val second = shares[1]
        b.api.screen = LinksScreen(emptyList(), emptyList(), waiting.reversed(), false)
        b.seen()
        second.tap.press(emptyMap())
        b.seen()
        assertEquals(listOf("release/v-2/uid-bob/WRITER"), b.api.calls)
        b.crashes.none()
    }

    /** Attack: the links opened twice or while busy, the Sharing page drawn under them, a Close that leaves them, or a lock that leaves them standing unseen. */
    @Test
    fun theSharingPressOpensTheLinksCloseBringsTheSharingPageBackAndALockClosesThem() {
        val b = Bed()
        b.api.screen = LinksScreen(listOf(own(LINK_A)), emptyList(), emptyList(), false)
        b.actions.openSharing()
        b.seen()
        val ids = b.ids()
        assertTrue(ids.none { it.startsWith("vault.sharing.") && it.endsWith(".notDrawn") }, "no quiet line of the page: $ids")
        val open = b.press(IphoneSharingRows.LINKS)
        assertEquals(IphonePressStyle.QUIET, open.style)
        assertEquals(IphonePlaceholder.LINKS, ph(open.label, "links").placeholder)
        b.api.busy = true
        b.seen()
        assertFalse(b.press(IphoneSharingRows.LINKS).enabled, "off while busy")
        b.press(IphoneSharingRows.LINKS).tap.press(emptyMap())
        assertEquals(emptyList(), b.api.calls, "busy: nothing asked")
        b.api.busy = false
        b.seen()
        b.tap(IphoneSharingRows.LINKS)
        assertEquals(listOf("open"), b.api.calls)
        open.tap.press(emptyMap())
        b.seen()
        assertEquals(listOf("open"), b.api.calls, "once")
        val page = b.ids()
        assertTrue(IphoneLinksRows.TITLE in page && at(LINK_A, IphoneLinksRows.REVOKE) in page, "$page")
        assertTrue(page.none { it.startsWith("$SHARING.") }, "no row of the Sharing page: $page")
        b.tap(IphoneLinksRows.CLOSE)
        assertEquals(listOf("open", "close"), b.api.calls)
        assertTrue(IphoneSharingRows.TITLE in b.ids() && IphoneLinksRows.TITLE !in b.ids(), "${b.ids()}")
        b.tap(IphoneSharingRows.LINKS)
        b.api.calls.clear()
        b.m.lock()
        assertEquals(listOf("close"), b.api.calls, "the model closed them at the lock")
        b.crashes.none()
    }

    /** Attack: a press of the list on while the engine is busy; the Sharing page losing a row or its end. */
    @Test
    fun busyDrawsEveryPressOffAndTheSharingPageKeepsItsRows() {
        val b = Bed()
        b.actions.openSharing()
        b.seen()
        val before = b.ids()
        assertEquals(listOf(IphoneSharingRows.LINKS, IphoneVaultRows.LOCK), before.takeLast(2), "$before")
        assertTrue(IphoneSharingRows.CREATE in before && IphoneSharingRows.CREATE_NAME in before, "$before")
        val waiting = listOf(PendingShareRow("v-1", "Team", MemberRole.READER, "uid-ann", "Ann"))
        b.api.screen = LinksScreen(listOf(own(LINK_A), own(LINK_B)), emptyList(), waiting, false)
        b.tap(IphoneSharingRows.LINKS)
        b.api.calls.clear()
        b.api.busy = true
        b.seen()
        val presses = b.linkPresses().filter { !it.id.endsWith(IphoneLinksRows.COPY) }
        assertTrue(presses.size in 4..BOUND, "${b.ids()}")
        assertTrue(presses.none { it.enabled }, "every press off: ${presses.filter { it.enabled }.map { it.id }}")
        for (i in 0 until minOf(presses.size, BOUND)) {
            presses[i].tap.press(emptyMap())
            b.seen()
        }
        assertEquals(emptyList(), b.api.calls, "a tap calls nothing")
        b.api.busy = false
        b.seen()
        b.tap(IphoneLinksRows.CLOSE)
        assertEquals(before, b.ids(), "the Sharing page as before")
        b.crashes.none()
    }

    /** Attack: two waiting shares of one vault for one person drawn as one, or a kept press of the first sharing the second. */
    @Test
    fun twoRolesOfOneVaultForOnePersonDrawTwoSharesAndTheFirstKeptPressNeverSharesTheSecond() {
        val b = Bed()
        val reader = PendingShareRow("v-1", "Team", MemberRole.READER, "uid-ann", "Ann")
        val writer = PendingShareRow("v-1", "Team", MemberRole.WRITER, "uid-ann", "Ann")
        b.linksPage(waiting = listOf(reader, writer))
        val drawn = b.sharePresses()
        // The counts are asserted after the kept press, so that a number given to the share without its role fails there.
        val lines = b.shareFirstLines().size
        val first = drawn[0]
        first.tap.press(emptyMap())
        b.seen()
        assertEquals(listOf("release/v-1/uid-ann/READER"), b.api.calls)
        b.api.screen = LinksScreen(emptyList(), emptyList(), listOf(writer), false)
        first.tap.press(emptyMap())
        b.seen()
        b.ids()
        first.tap.press(emptyMap())
        b.seen()
        assertEquals(listOf("release/v-1/uid-ann/READER"), b.api.calls, "the kept press shared nothing more")
        b.sharePresses().single().tap.press(emptyMap())
        b.seen()
        assertEquals(listOf("release/v-1/uid-ann/READER", "release/v-1/uid-ann/WRITER"), b.api.calls)
        assertEquals(2, drawn.size, "a press each")
        assertEquals(2, lines, "a line each")
        assertEquals(2, drawn.map { it.id }.toSet().size, "ids of their own")
        b.crashes.none()
    }

    /** Attack: the same two shares the other way round, the writer's kept press sharing the reader's after it went. */
    @Test
    fun theSecondRolesKeptPressSharesNothingOnceItsShareWent() {
        val b = Bed()
        val reader = PendingShareRow("v-1", "Team", MemberRole.READER, "uid-ann", "Ann")
        val writer = PendingShareRow("v-1", "Team", MemberRole.WRITER, "uid-ann", "Ann")
        b.linksPage(waiting = listOf(writer, reader))
        val drawn = b.sharePresses()
        // Drawn first, so that a number given to the share without its role fails at the kept press, not at a count.
        val second = drawn[0]
        second.tap.press(emptyMap())
        b.seen()
        assertEquals(listOf("release/v-1/uid-ann/WRITER"), b.api.calls)
        b.api.screen = LinksScreen(emptyList(), emptyList(), listOf(reader), false)
        second.tap.press(emptyMap())
        b.seen()
        b.ids()
        second.tap.press(emptyMap())
        b.seen()
        assertEquals(listOf("release/v-1/uid-ann/WRITER"), b.api.calls, "the kept press shared nothing more")
        assertEquals(2, drawn.size, "a press each")
        b.crashes.none()
    }

    /** Attack: a press kept from one opening of the page sharing after Close and a new opening, or the share keeping its number. */
    @Test
    fun aKeptShareNowOfAClosedOpeningSharesNothingAndTheShareGetsANewNumber() {
        val b = Bed()
        b.linksPage(waiting = listOf(share("v-1", MemberRole.READER, "uid-ann")))
        val kept = b.sharePresses().single()
        b.reopen()
        kept.tap.press(emptyMap())
        b.seen()
        assertEquals(emptyList(), b.api.calls, "the kept press shared nothing")
        val now = b.sharePresses().single()
        assertTrue(now.id != kept.id, "a number of this opening: ${now.id}")
        now.tap.press(emptyMap())
        b.seen()
        assertEquals(listOf("release/v-1/uid-ann/READER"), b.api.calls)
        b.crashes.none()
    }

    /** Attack: a press kept from before a lock sharing in the page opened after the unlock. */
    @Test
    fun aKeptShareNowFromBeforeALockSharesNothingAfterTheUnlock() {
        val b = Bed()
        b.linksPage(waiting = listOf(share("v-1", MemberRole.READER, "uid-ann")))
        val kept = b.sharePresses().single()
        b.m.lock()
        b.seen()
        assertTrue(IphoneLinksRows.TITLE !in b.ids(), "the bed: locked: ${b.ids()}")
        runBlocking { b.api.fake.unlock(assertNotNull(b.api.fake.snapshot.locked), FakeScenes.PASSWORD) }
        b.seen()
        b.actions.openSharing()
        b.seen()
        b.tap(IphoneSharingRows.LINKS)
        assertTrue(IphoneLinksRows.TITLE in b.ids(), "the bed: open again: ${b.ids()}")
        b.api.calls.clear()
        kept.tap.press(emptyMap())
        b.seen()
        assertEquals(emptyList(), b.api.calls, "the kept press shared nothing")
        val now = b.sharePresses().single()
        assertTrue(now.id != kept.id, "a number of this opening: ${now.id}")
        now.tap.press(emptyMap())
        b.seen()
        assertEquals(listOf("release/v-1/uid-ann/READER"), b.api.calls)
        b.crashes.none()
    }

    /** Attack: a single share drawn without its role, its role line under another share's number, or an id of a person or a vault. */
    @Test
    fun aSingleWaitingShareSaysItsRoleUnderItsLine() {
        val b = Bed()
        b.linksPage(waiting = listOf(share("v-2", MemberRole.WRITER, "uid-bob")))
        for ((role, word) in listOf(MemberRole.WRITER to RoleInVault.WRITER, MemberRole.READER to RoleInVault.READER)) {
            if (role == MemberRole.READER) {
                b.api.screen = LinksScreen(emptyList(), emptyList(), listOf(share("v-1", role, "uid-ann")), false)
                b.reopen()
            }
            val press = b.sharePresses().single()
            val line = b.shareFirstLines().single()
            val roles = b.roleLines()
            assertEquals(1, roles.size, "$role: ${b.ids()}")
            assertEquals(IphoneSharingRows.roleWord(word), plain(roles.single().text), "$role")
            assertTrue(roles.single().id.startsWith(press.id + "."), "$role: of its own number: ${roles.single().id}")
            assertTrue(line.id.startsWith(press.id + "."), "$role: ${line.id}")
            val ids = b.ids()
            assertEquals(ids.indexOf(line.id) + 1, ids.indexOf(roles.single().id), "$role: under its line: $ids")
            assertTrue(ids.none { it.contains("uid-") || it.contains("v-1") || it.contains("v-2") }, "$role: no person or vault in an id: $ids")
        }
        b.crashes.none()
    }

    /** Attack: two roles of one vault for one person drawn alike, a role line of the other share after a new order, or Share now beside the writer sharing the reader. */
    @Test
    fun twoRolesOfOneVaultSayTheirRolesAndShareNowBesideTheWriterSharesTheWriter() {
        val b = Bed()
        val reader = share("v-1", MemberRole.READER, "uid-ann")
        val writer = share("v-1", MemberRole.WRITER, "uid-ann")
        b.linksPage(waiting = listOf(reader, writer))
        val words = b.roleLines().map { plain(it.text) }
        assertEquals(listOf(IphoneSharingRows.roleWord(RoleInVault.READER), IphoneSharingRows.roleWord(RoleInVault.WRITER)), words, "${b.ids()}")
        val before = b.pressBeside(RoleInVault.WRITER).id
        b.api.screen = LinksScreen(emptyList(), emptyList(), listOf(writer, reader), false)
        b.seen()
        assertEquals(listOf(IphoneSharingRows.roleWord(RoleInVault.WRITER), IphoneSharingRows.roleWord(RoleInVault.READER)), b.roleLines().map { plain(it.text) }, "${b.ids()}")
        val writers = b.pressBeside(RoleInVault.WRITER)
        assertEquals(before, writers.id, "the same number in a new order")
        writers.tap.press(emptyMap())
        b.seen()
        assertEquals(listOf("release/v-1/uid-ann/WRITER"), b.api.calls)
        b.crashes.none()
    }

    /** Attack: a role line gone while busy, or a press of a share on. */
    @Test
    fun busyKeepsTheRoleLinesAndEveryPressOff() {
        val b = Bed()
        b.linksPage(waiting = listOf(share("v-1", MemberRole.READER, "uid-ann"), share("v-1", MemberRole.WRITER, "uid-ann")))
        b.api.busy = true
        b.seen()
        assertEquals(listOf(IphoneSharingRows.roleWord(RoleInVault.READER), IphoneSharingRows.roleWord(RoleInVault.WRITER)), b.roleLines().map { plain(it.text) }, "${b.ids()}")
        val presses = b.sharePresses() + b.press(IphoneLinksRows.CLOSE)
        assertTrue(presses.size in 3..BOUND, "${b.ids()}")
        assertTrue(presses.none { it.enabled }, "every press off: ${presses.filter { it.enabled }.map { it.id }}")
        for (i in 0 until minOf(presses.size, BOUND)) {
            presses[i].tap.press(emptyMap())
            b.seen()
        }
        assertEquals(emptyList(), b.api.calls, "a tap calls nothing")
        b.crashes.none()
    }

    /** Attack: a number of an earlier opening given again to any share. */
    @Test
    fun aNumberOfAnEarlierOpeningNeverComesBack() {
        val b = Bed()
        val ann = share("v-1", MemberRole.READER, "uid-ann")
        val bob = share("v-2", MemberRole.WRITER, "uid-bob")
        val cy = share("v-3", MemberRole.READER, "uid-cy")
        b.linksPage(waiting = listOf(ann, bob))
        val given = HashSet<String>()
        val first = b.sharePresses().map { it.id }
        assertEquals(2, first.toSet().size, "${b.ids()}")
        given += first
        b.api.screen = LinksScreen(emptyList(), emptyList(), listOf(cy, ann, bob), false)
        b.reopen()
        val second = b.sharePresses().map { it.id }
        assertEquals(3, second.toSet().size, "${b.ids()}")
        assertTrue(second.none { it in given }, "no number of the first opening: $first, $second")
        given += second
        b.api.screen = LinksScreen(emptyList(), emptyList(), emptyList(), false)
        b.reopen()
        assertEquals(emptyList(), b.sharePresses(), "${b.ids()}")
        b.api.screen = LinksScreen(emptyList(), emptyList(), listOf(bob, ann), false)
        b.reopen()
        val third = b.sharePresses().map { it.id }
        assertEquals(2, third.toSet().size, "${b.ids()}")
        assertTrue(third.none { it in given }, "no number of an earlier opening: $given, $third")
        b.crashes.none()
    }

    /** Attack: a kept press sharing the share that now stands in its place after another one was put before it. */
    @Test
    fun aKeptShareNowAfterAnotherShareCameBeforeItSharesItsOwnShare() {
        val b = Bed()
        val ann = PendingShareRow("v-1", "Team", MemberRole.READER, "uid-ann", "Ann")
        val bob = PendingShareRow("v-2", "Home", MemberRole.WRITER, "uid-bob", "Bob")
        val cy = PendingShareRow("v-3", "Trip", MemberRole.READER, "uid-cy", "Cy")
        b.linksPage(waiting = listOf(ann, bob))
        val drawn = b.sharePresses()
        assertEquals(2, drawn.size, "${b.ids()}")
        b.api.screen = LinksScreen(emptyList(), emptyList(), listOf(cy, ann, bob), false)
        b.seen()
        assertEquals(3, b.sharePresses().size, "${b.ids()}")
        drawn[0].tap.press(emptyMap())
        b.seen()
        assertEquals(listOf("release/v-1/uid-ann/READER"), b.api.calls)
        b.api.screen = LinksScreen(emptyList(), emptyList(), listOf(cy, bob), false)
        b.seen()
        b.ids()
        drawn[0].tap.press(emptyMap())
        b.seen()
        drawn[1].tap.press(emptyMap())
        b.seen()
        assertEquals(listOf("release/v-1/uid-ann/READER", "release/v-2/uid-bob/WRITER"), b.api.calls)
        b.crashes.none()
    }

    /** Attack: a kept picture or Copy reading the link while another screen stands over the Links page. */
    @Test
    fun aKeptPictureAndCopyGiveNothingWhileAnotherScreenHidesTheLinks() {
        val b = Bed()
        b.api.texts[LINK_A] = TEXT_A
        b.linksPage(own(LINK_A))
        val copy = b.press(at(LINK_A, IphoneLinksRows.COPY))
        val picture = assertIs<IphoneRow.Picture>(b.row(at(LINK_A, IphoneLinksRows.PICTURE)))
        assertEquals(TEXT_A, picture.read()?.decodeToString(), "the bed: drawn")
        b.api.comparingOver = CompareScreen.Waiting("uid-ann", "Ann")
        b.seen()
        assertTrue(IphoneLinksRows.TITLE !in b.ids(), "the Links page is hidden: ${b.ids()}")
        assertNull(copy.tap.clip(), "a kept Copy behind another screen")
        assertNull(picture.read(), "a kept picture behind another screen")
        assertNull(b.m.ownLinkText(LINK_A), "the model hands nothing behind another screen")
        assertTrue(b.all().filterIsInstance<IphoneRow.Picture>().none(), "no picture drawn")
        b.api.comparingOver = null
        b.seen()
        assertTrue(IphoneLinksRows.TITLE in b.ids(), "the Links page again: ${b.ids()}")
        assertEquals(TEXT_A, picture.read()?.decodeToString(), "drawn again")
        assertEquals(emptyList(), b.api.calls, "nothing asked of the engine")
        b.crashes.none()
    }

    /** Attack: Share now whose answer raises the warning leaving it unseen behind the links, or sharing before it is seen. */
    @Test
    fun aWarningRaisedBySharingNowClosesTheLinksAndStandsOnTheSharingPage() {
        val b = Bed()
        b.api.warnOnRelease = true
        b.linksPage(waiting = listOf(PendingShareRow("v-1", "Team", MemberRole.READER, "uid-ann", "Ann")))
        b.sharePresses().single().tap.press(emptyMap())
        b.seen()
        assertEquals(listOf("release/v-1/uid-ann/READER", "close"), b.api.calls)
        val ids = b.ids()
        assertTrue(IphoneSharingRows.WARNING_LINE in ids, "the warning is drawn: $ids")
        assertTrue(IphoneLinksRows.TITLE !in ids, "the links closed: $ids")
        b.crashes.none()
    }

    /** Attack: with no Sharing page held under the links, a raised warning left standing with no page to draw it. */
    @Test
    fun aWarningRaisedWithNoSharingPageHeldOpensTheSharingPageThatDrawsIt() {
        val b = Bed()
        b.api.warnOnRelease = true
        b.linksPage(waiting = listOf(PendingShareRow("v-1", "Team", MemberRole.READER, "uid-ann", "Ann")))
        b.m.closeSharing()
        b.seen()
        assertTrue(IphoneLinksRows.TITLE in b.ids(), "the bed: the links still drawn: ${b.ids()}")
        b.sharePresses().single().tap.press(emptyMap())
        b.seen()
        assertEquals(listOf("release/v-1/uid-ann/READER", "close"), b.api.calls)
        val ids = b.ids()
        assertTrue(IphoneSharingRows.WARNING_LINE in ids, "the warning is drawn: $ids")
        assertTrue(IphoneSharingRows.TITLE in ids && IphoneLinksRows.TITLE !in ids, "$ids")
        b.crashes.none()
    }
}
