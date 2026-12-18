package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.KitAfterMovePrompt
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.RecoveryApi
import io.silencelen.andvari.core.app.RecoveryChangeResult
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.UnfinishedVaultMove
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.await
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The card for a recovery kit due after a server's move, the offers to finish an unfinished move of a vault and the
 * prompt to finish a server's setup, drawn above the iPhone's vault pages over the engine's fake as Android draws them.
 */
class IphoneAboveKitAndMoveTest {
    /** The fake, counting each call the card and the offers make, and carrying the case's own prompts where it sets them. */
    private class Calls(val fake: FakeAppApi) : AppApi by fake {
        var opens = 0
        val kits = ArrayList<String>()
        val kitLaters = ArrayList<KitAfterMovePrompt>()
        val finishes = ArrayList<SharedVaultRow>()
        val moveLaters = ArrayList<UnfinishedVaultMove>()
        var prompts: List<AccountPrompt>? = null

        inner class Recovery(private val inner: RecoveryApi) : RecoveryApi by inner {
            override suspend fun openRecovery(): PlainResult {
                opens++
                return inner.openRecovery()
            }

            override suspend fun makeKit(password: String): RecoveryChangeResult {
                kits += password
                return inner.makeKit(password)
            }

            override fun kitAfterMoveLater(prompt: KitAfterMovePrompt) {
                kitLaters += prompt
                inner.kitAfterMoveLater(prompt)
            }
        }

        inner class Vaults(private val inner: SharedVaultsApi) : SharedVaultsApi by inner {
            override suspend fun openMoveEverything(vault: SharedVaultRow): VaultActionResult {
                finishes += vault
                return inner.openMoveEverything(vault)
            }

            override fun unfinishedMoveLater(move: UnfinishedVaultMove) {
                moveLaters += move
                inner.unfinishedMoveLater(move)
            }
        }

        override val recovery: RecoveryApi get() = Recovery(fake.recovery)
        override val vaults: SharedVaultsApi get() = Vaults(fake.vaults)

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                val a = s.account
                val p = prompts
                if (a == null || p == null) return s
                return AppSnapshot(s.phase, s.entry, s.locked, withPrompts(a, p), s.instance, s.oldData, s.busy)
            }
    }

    private class Bed {
        val crashes = Crashes()
        val fake = fake(FakeScene.VAULTS)
        val api = Calls(fake)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = screens.actions

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun account() = assertNotNull(api.snapshot.account, "the bed: signed in")
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun row(id: String): IphoneRow = all().single { it.id == id }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(row(id), id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(row(id), id)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        /** The rows of the vault's pages drawn from this bed's own snapshot, the case's own prompts among them. */
        fun own(): List<IphoneRow> {
            val s = api.snapshot
            val l = IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, actions) { it }
            return ArrayList<IphoneRow>().also { out -> IphoneForm.walk(l.rows) { out += it } }
        }

        fun ownIds(): List<String> = own().map { it.id }

        fun kitIds(): List<String> = ids().filter { it.startsWith("$KIT.") }
        fun moveIds(): List<String> = ids().filter { it.startsWith("$MOVE.") }

        /** Where each offer's rows start, in the order drawn. */
        fun offers(): List<String> = moveIds().filter { it.endsWith(".line") }.map { it.removeSuffix(".line") }

        /** The server this account is on has moved and this device followed: a new kit is due. */
        fun kitDue() {
            val s = assertNotNull(fake.session, "the bed: a session")
            fake.newKitDue += s.server.origin
            fake.publish()
            seen()
            assertNotNull(account().kitAfterMove, "the bed: a kit due")
        }

        /** A move of each of the vaults [names] stopped part-way. */
        fun unfinished(vararg names: String) {
            val s = assertNotNull(fake.session, "the bed: a session")
            for (n in names) s.account.vaults.first { it.name == n }.moveUnfinishedInto = "$n 2"
            fake.publish()
            seen()
            assertEquals(names.size, account().unfinishedMoves.size, "the bed: the moves")
        }

        fun secondVault() {
            assertEquals(VaultActionResult.DONE, await { fake.vaults.createVault("Solo") }, "the bed: a second vault")
            seen()
        }

        fun itemPage() {
            assertNotNull(fake.fakeContent).seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "x")
            seen()
            actions.openItem(assertNotNull(m.contentState.value).items.single().itemId)
            seen()
            assertNotNull(m.itemOnShow.value, "the bed: the item's page")
        }

        fun settings() {
            actions.openSettings()
            seen()
            assertTrue(m.settingsOnShow(), "the bed: Settings")
        }

        fun sharing() {
            actions.openSharing()
            seen()
            assertTrue(m.sharingOnShow(), "the bed: the Sharing page")
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        }
    }

    private enum class Page { LIST, ITEM, SETTINGS, SHARING }

    private companion object {
        const val KIT = "vault.above.kitAfterMove"
        const val MOVE = "vault.above.unfinishedMove"
        const val FINISH = "vault.above.prompts.finishSetup"
        const val TITLE = "vault.above.prompts.title"
        const val CARD_FIELD = "vault.settings.recovery.password"

        fun ph(t: IphoneText): String = assertIs<IphoneText.Ph>(t).placeholder.name

        fun open(b: Bed, page: Page) = when (page) {
            Page.LIST -> Unit
            Page.ITEM -> b.itemPage()
            Page.SETTINGS -> b.settings()
            Page.SHARING -> b.sharing()
        }

        fun withPrompts(a: AccountSnapshot, p: List<AccountPrompt>) = AccountSnapshot(
            email = a.email,
            accountId = a.accountId,
            operatorAccount = a.operatorAccount,
            serverStopped = a.serverStopped,
            prompts = p,
            vaults = a.vaults,
            contacts = a.contacts,
            comparing = a.comparing,
            links = a.links,
            opened = a.opened,
            members = a.members,
            shareWarning = a.shareWarning,
            moving = a.moving,
            devices = a.devices,
            deviceLink = a.deviceLink,
            recovery = a.recovery,
            kit = a.kit,
            deletion = a.deletion,
            quickUnlock = a.quickUnlock,
            policy = a.policy,
            twoStep = a.twoStep,
            kitAfterMove = a.kitAfterMove,
            contentRevision = a.contentRevision,
            signedOutByServer = a.signedOutByServer,
            sessionNotConfirmed = a.sessionNotConfirmed,
            endLine = a.endLine,
            inviteNotUsed = a.inviteNotUsed,
            liveUpdates = a.liveUpdates,
            unfinishedMoves = a.unfinishedMoves,
            movesStoredOutside = a.movesStoredOutside,
            signInNotice = a.signInNotice,
            kitDueAtOpening = a.kitDueAtOpening,
            moveNotes = a.moveNotes,
            waitingNotices = a.waitingNotices,
            restoredStop = a.restoredStop,
        )

        /** The ids of the vault's list and of Settings with nothing due, as drawn before the card and the offers were. */
        val LIST_BEFORE = listOf(
            "vault.title", "vault.sync", "vault.search", "vault.empty.mark", "vault.empty", "vault.syncNow",
            "vault.sortFilter", "vault.sortFilter.sort.name", "vault.sortFilter.sort.recent", "vault.sortFilter.gap.kind",
            "vault.sortFilter.kind.all", "vault.sortFilter.kind.login", "vault.sortFilter.kind.note", "vault.sortFilter.kind.card",
            "vault.settings", "vault.lock", "vault.new", "vault.new.login", "vault.new.card", "vault.new.note",
        )
        val SETTINGS_BEFORE = listOf(
            "vault.settings.back", "vault.settings.title", "vault.settings.pages.sharing", "vault.settings.pages.health",
            "vault.settings.pages.trash", "vault.settings.pages.import", "vault.settings.pages.gap",
            "vault.settings.email", "vault.settings.accountId",
            "vault.settings.accountId.copy", "vault.settings.accountId.line", "vault.settings.server.title",
            "vault.settings.server.instance", "vault.settings.server.origin", "vault.settings.server.keyLabel",
            "vault.settings.server.key", "vault.settings.server.card", "vault.settings.server.hashLabel",
            "vault.settings.server.hash", "vault.settings.server.forget.forget", "vault.settings.appearance.title",
            "vault.settings.appearance.line", "vault.settings.appearance.auto", "vault.settings.appearance.light",
            "vault.settings.appearance.dark", "vault.settings.policy.0",
            "vault.settings.policy.1", "vault.settings.backup.title", "vault.settings.backup.backup",
            "vault.settings.backup.csv", "vault.settings.autofill.title", "vault.settings.autofill.line",
            "vault.settings.quick.title", "vault.settings.quick.line", "vault.settings.quick.turnOff",
            "vault.settings.twoStep.title", "vault.settings.twoStep.open", "vault.settings.devices.open",
            "vault.settings.passChange.open", "vault.settings.recovery.open", IphoneVaultRows.SETTINGS_PRIVACY,
            "vault.settings.deletion.open", "vault.settings.lock", "vault.settings.signOut",
        )
    }

    /** Attack: the card not drawn on a page Android draws it on, drawn when not due, a row missing, out of order or in another look. */
    @Test
    fun theKitCardStandsAboveEveryPageWhileDueWithItsRowsAndNowhereWhenNot() {
        for (page in Page.entries) {
            val idle = Bed()
            open(idle, page)
            assertEquals(emptyList(), idle.kitIds(), "$page: not due")
            idle.crashes.none()

            val b = Bed()
            b.kitDue()
            open(b, page)
            val label = assertNotNull(b.account().kitAfterMove).instance
            val want = ArrayList<String>()
            want += "$KIT.title"
            if (label.name.isNotEmpty()) want += "$KIT.instance"
            want += "$KIT.origin"
            if (label.selfNamed) want += "$KIT.selfNamed"
            want += "$KIT.make"
            want += "$KIT.later"
            assertEquals(want, b.kitIds(), "$page: ${b.ids()}")
            val ids = b.ids()
            val at = ids.indexOf("$KIT.title")
            assertEquals(want, ids.subList(at, at + want.size), "$page: together, in Android's order")
            val title = assertIs<IphoneRow.Title>(b.row("$KIT.title"))
            assertEquals("KIT_AFTER_MOVE", ph(title.text), page.name)
            assertTrue(title.small, page.name)
            assertEquals(IphoneLineLook.MONO, b.line("$KIT.origin").look, page.name)
            if (label.name.isNotEmpty()) assertEquals(label.name, b.line("$KIT.instance").text.shown(), page.name)
            val make = b.press("$KIT.make")
            assertEquals("KIT_AFTER_MOVE_MAKE", ph(make.label), page.name)
            assertEquals(IphonePressStyle.SECOND, make.style, page.name)
            assertEquals(emptyList(), make.sends, page.name)
            val later = b.press("$KIT.later")
            assertEquals("LATER", ph(later.label), page.name)
            assertEquals(IphonePressStyle.QUIET, later.style, page.name)
            assertTrue(later.enabled, page.name)
            assertTrue(b.all().filter { it.id.startsWith("$KIT.") }.none { it is IphoneRow.Input }, "$page: no field above a page")
            if (page == Page.LIST) assertTrue(at < ids.indexOf(IphoneVaultRows.SEARCH), "above the search: $ids")
            assertFalse(IphoneVaultRows.ABOVE_MORE in ids, "$page: $ids")
            b.crashes.none()
        }
    }

    /** Attack: the press asks for a master password above a page, makes a kit itself, or leads nowhere; a second ask at once. */
    @Test
    fun makeANewKitLeadsToSettingsRecoveryCardAndTypesNothing() {
        val b = Bed()
        b.kitDue()
        assertTrue(b.press("$KIT.make").enabled, "free on the list")
        b.tap("$KIT.make")
        assertTrue(b.m.settingsOnShow(), "Settings stands")
        assertEquals(1, b.api.opens, "the recovery card opened once")
        assertNotNull(b.account().recovery, "the card is open")
        assertTrue(CARD_FIELD in b.ids(), "the card's own field: ${b.ids()}")
        assertEquals(emptyList(), b.api.kits, "no kit made from above a page")
        assertEquals(emptyList(), b.api.kitLaters)
        assertEquals(1, b.ids().count { it == "$KIT.title" }, "the card stands while the kit is due")
        val again = b.press("$KIT.make")
        assertFalse(again.enabled, "off while the card is open")
        again.tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.opens, "nothing asked again")
        b.crashes.none()

        // From an item's page the road cannot be taken: the press is off and a kept press asks nothing.
        val c = Bed()
        c.kitDue()
        val kept = c.press("$KIT.make").tap
        c.itemPage()
        assertFalse(c.press("$KIT.make").enabled, "off on an item's page")
        kept.press(emptyMap())
        c.seen()
        assertEquals(0, c.api.opens, "nothing asked")
        assertFalse(c.m.settingsOnShow(), "the item's page stays")
        c.crashes.none()
    }

    /** Attack: Later puts away nothing, more than the card, asks twice, or the card does not come back at the next unlock. */
    @Test
    fun laterPutsTheKitCardAwayOnceUntilTheNextUnlock() {
        val b = Bed()
        b.kitDue()
        val prompt = assertNotNull(b.account().kitAfterMove)
        val kept = b.press("$KIT.later").tap
        b.tap("$KIT.later")
        assertEquals(1, b.api.kitLaters.size, "once")
        assertSame(prompt, b.api.kitLaters.single(), "that very card")
        assertEquals(emptyList(), b.kitIds(), "gone")
        assertNull(b.account().kitAfterMove)
        kept.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.kitLaters.size, "a kept Later asks nothing more")
        assertEquals(0, b.api.opens)
        assertEquals(emptyList(), b.api.kits)

        b.actions.lock()
        b.seen()
        assertEquals(emptyList(), b.kitIds(), "locked")
        b.unlock()
        assertEquals(1, b.ids().count { it == "$KIT.title" }, "back at the next unlock: ${b.ids()}")
        b.crashes.none()
    }

    /** Attack: one offer for two moves, out of the data's order, a press acting on the other vault's move, Later putting both away. */
    @Test
    fun twoUnfinishedMovesStandAsTwoOffersInOrderAndEachPressActsOnItsOwnMove() {
        for (page in Page.entries) {
            val b = Bed()
            b.secondVault()
            b.unfinished("Family", "Solo")
            open(b, page)
            val moves = b.account().unfinishedMoves
            val offers = b.offers()
            assertEquals(2, offers.size, "$page: ${b.ids()}")
            assertEquals(2, offers.toSet().size, "$page: two ids")
            for ((i, at) in offers.withIndex()) {
                assertEquals(listOf("$at.line", "$at.finish", "$at.later"), b.moveIds().filter { it.startsWith("$at.") }, "$page")
                val line = b.line("$at.line")
                assertEquals(IphoneLineLook.ERROR, line.look, "$page")
                assertEquals(IphoneSentences.line(moves[i].line).shown(), line.text.shown(), "$page: the data's order")
                val finish = b.press("$at.finish")
                assertEquals("MOVE_FINISH", ph(finish.label), "$page")
                assertEquals(IphonePressStyle.SECOND, finish.style, "$page")
                assertEquals(emptyList(), finish.sends, "$page")
                val later = b.press("$at.later")
                assertEquals("LATER", ph(later.label), "$page")
                assertEquals(IphonePressStyle.QUIET, later.style, "$page")
                assertTrue(later.enabled, "$page")
            }
            assertFalse(IphoneVaultRows.ABOVE_MORE in b.ids(), "$page")
            b.crashes.none()
        }

        val b = Bed()
        b.secondVault()
        b.unfinished("Family", "Solo")
        val moves = b.account().unfinishedMoves
        val offers = b.offers()
        b.tap("${offers[1]}.later")
        assertEquals(1, b.api.moveLaters.size, "once")
        assertSame(moves[1], b.api.moveLaters.single(), "that very move")
        assertEquals(listOf(offers[0]), b.offers(), "the other offer stands")
        assertEquals(emptyList(), b.api.finishes)

        assertTrue(b.press("${offers[0]}.finish").enabled, "free")
        b.tap("${offers[0]}.finish")
        assertEquals(1, b.api.finishes.size, "once")
        assertEquals(moves[0].vault.vaultId, b.api.finishes.single().vaultId, "its own vault's move")
        assertEquals(moves[0].vault.vaultId, b.account().moving?.vault?.vaultId, "the move's page of that vault")
        assertEquals(1, b.api.moveLaters.size)
        b.crashes.none()
    }

    /** Attack: a press kept from an earlier drawing that acts on the move now standing in its place. */
    @Test
    fun aKeptPressAsksNothingOnceItsMoveWentAndNeverReachesAnotherVaultsMove() {
        val b = Bed()
        b.secondVault()
        b.unfinished("Family", "Solo")
        val moves = b.account().unfinishedMoves
        val offers = b.offers()
        val keptFinish = b.press("${offers[0]}.finish").tap
        val keptLater = b.press("${offers[0]}.later").tap
        b.fake.vaults.unfinishedMoveLater(moves[0])
        b.seen()
        assertEquals(1, b.account().unfinishedMoves.size, "the bed: the first move put away")
        assertEquals(1, b.offers().size)
        assertFalse(offers[0] in b.offers(), "the other offer keeps its own id: ${b.offers()}")
        keptFinish.press(emptyMap())
        b.seen()
        keptLater.press(emptyMap())
        b.seen()
        assertEquals(emptyList(), b.api.finishes, "nothing asked for another vault")
        assertEquals(emptyList(), b.api.moveLaters, "nothing put away")
        assertEquals(1, b.account().unfinishedMoves.size)
        assertNull(b.account().moving)
        b.crashes.none()
    }

    /** Attack: an id that gives away a vault, a person or the server; a line said that is not the move's own. */
    @Test
    fun noIdNamesAVaultAPersonOrTheServer() {
        val b = Bed()
        b.secondVault()
        b.kitDue()
        b.unfinished("Family", "Solo")
        val a = b.account()
        val label = assertNotNull(a.kitAfterMove).instance
        val banned = ArrayList<String>()
        for (m in a.unfinishedMoves) banned.addAll(listOfNotNull(m.vault.vaultId, m.vault.name))
        banned += listOf("Family", "Solo", a.email, label.origin)
        if (label.name.isNotEmpty()) banned += label.name
        val mine = b.ids().filter { it.startsWith("$KIT.") || it.startsWith("$MOVE.") }
        assertTrue(mine.isNotEmpty(), "the bed: drawn")
        for (id in mine) assertTrue(banned.filter { it.isNotEmpty() }.none { id.contains(it) }, id)
        val lines = b.all().filter { it.id.startsWith("$MOVE.") }.filterIsInstance<IphoneRow.Line>().map { it.text.shown() }
        assertEquals(a.unfinishedMoves.map { IphoneSentences.line(it.line).shown() }, lines, "only the moves' own lines")
        b.crashes.none()
    }

    /** Attack: the setup prompt drawn with a press, not drawn, still counted by the quiet line, or the other prompts changed. */
    @Test
    fun finishServerSetupDrawsItsOwnLineWithNoPressAndTheOtherPromptsStandAsBefore() {
        val b = Bed()
        val setup = AccountPrompt.FinishServerSetup("https://setup.example")
        b.api.prompts = listOf(setup)
        b.seen()
        val rows = b.own()
        val ids = rows.map { it.id }
        val mine = ids.filter { it.startsWith("$FINISH.") }
        assertEquals(1, mine.size, "$ids")
        assertEquals(listOf(TITLE, mine.single()), ids.subList(ids.indexOf(TITLE), ids.indexOf(TITLE) + 2), "under the section's title")
        val line = assertIs<IphoneRow.Line>(rows.single { it.id == mine.single() })
        assertEquals(IphoneLineLook.PLAIN, line.look)
        assertEquals(IphoneText.of(setup.label).shown(), line.text.shown())
        assertTrue(rows.filterIsInstance<IphoneRow.Press>().none { it.id.startsWith(FINISH) }, "no press")
        assertFalse(IphoneVaultRows.ABOVE_MORE in ids, "$ids")
        assertTrue(ids.none { it.contains("setup.example") }, "$ids")

        val key = AccountPrompt.KeyChanged("user-k", "Kim")
        val person = AccountPrompt.NewPerson("user-p", "Pat", "Tablet")
        b.api.prompts = listOf(key, person)
        b.seen()
        val others = b.ownIds().filter { it.startsWith("vault.above.prompts.") }
        assertEquals(TITLE, others.first(), "$others")
        b.api.prompts = listOf(key, setup, person)
        b.seen()
        val beside = b.ownIds().filter { it.startsWith("vault.above.prompts.") }
        assertEquals(others, beside.filter { !it.startsWith("$FINISH.") }, "the other prompts as they stood")
        assertEquals(1, beside.count { it.startsWith("$FINISH.") }, "$beside")
        assertTrue(beside.indexOfFirst { it.startsWith("$FINISH.") } in (beside.indexOfFirst { it.startsWith("vault.above.prompts.key.") } + 1) until beside.indexOfFirst { it.startsWith("vault.above.prompts.newPerson.") }, "the data's order: $beside")
        assertFalse(IphoneVaultRows.ABOVE_MORE in b.ownIds())
        b.crashes.none()
    }

    /** Attack: a page that draws more, less or otherwise than before while nothing is due. */
    @Test
    fun withNothingDueTheListAndSettingsDrawAsBefore() {
        val b = Bed()
        val a = b.account()
        assertTrue(a.kitAfterMove == null && a.unfinishedMoves.isEmpty() && a.prompts.isEmpty(), "the bed: nothing due")
        val list = b.ids()
        b.settings()
        assertEquals(LIST_BEFORE to SETTINGS_BEFORE, list to b.ids(), "the list, then Settings")
        b.crashes.none()
    }
}
