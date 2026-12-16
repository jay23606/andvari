package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ContactRow
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.MemberRow
import io.silencelen.andvari.core.app.MembersScreen
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.RoleInVault.OWNER as TOP_ROLE
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.trust.MemberRole
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The members of a shared vault on the Sharing page, each an entry with a menu: Change role, Remove and the press that
 * hands the vault over, or Remove from the list for a member whose account the operator deleted. Each press that asks
 * today asks in an alert with today's words, and the alert's yes acts on the member the menu was opened for, or on
 * nobody. Remove from the list asks nothing today and gets no new question: its dialog is its step, and it acts at once.
 */
class MemberMenusTest {
    /** The fake, whose snapshot carries the case's shared vaults and members and can say busy, recording every ask of a member. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var rows: List<SharedVaultRow>? = null
        var members: MembersScreen? = null
        val removed = ArrayList<MemberRow>()
        val roles = ArrayList<Pair<MemberRow, MemberRole>>()
        val handed = ArrayList<MemberRow>()

        /** Every other ask of the shared vaults, none of which removes, changes or hands over anything here. */
        val other = ArrayList<String>()

        inner class Vaults(inner: SharedVaultsApi) : SharedVaultsApi by inner {
            override suspend fun removeMember(member: MemberRow): VaultActionResult {
                removed += member
                return VaultActionResult.DONE
            }

            override suspend fun changeRole(member: MemberRow, role: MemberRole): VaultActionResult {
                roles += member to role
                return VaultActionResult.DONE
            }

            override suspend fun offerOwnership(member: MemberRow): VaultActionResult {
                handed += member
                return VaultActionResult.DONE
            }

            override suspend fun addMember(screen: MembersScreen, contact: ContactRow, role: MemberRole): VaultActionResult {
                other += "add"
                return VaultActionResult.DONE
            }

            override suspend fun openMembers(vault: SharedVaultRow): VaultActionResult {
                other += "open"
                return VaultActionResult.DONE
            }

            override fun closeMembers() {
                other += "close"
                members = null
            }

            override suspend fun saveItemsElsewhere(vault: SharedVaultRow, toVaultId: String?): VaultActionResult {
                other += "copy"
                return VaultActionResult.DONE
            }

            override fun removeFromThisDevice(vault: SharedVaultRow) {
                other += "device"
            }
        }

        override val vaults: SharedVaultsApi
            get() = Vaults(fake.vaults)

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                val a = s.account
                val account = if (a != null) EntryMenusSeam.withMembers(a, rows ?: a.vaults, members) else null
                return EntryMenusSeam.snapshotWith(s, account, busy)
            }

        /**
         * The flow the screens draw from (the model's snapshots): this Api's own, so the case's vaults, members and busy
         * reach the drawn list, not only [snapshot]. [hold] sets it from [snapshot]; the bed calls it before every read.
         */
        private val held = MutableStateFlow(fake.snapshot)
        override val snapshots: StateFlow<AppSnapshot> get() = held
        fun hold() {
            held.value = snapshot
        }

        /** How many asks of a member reached the engine. */
        fun asked(): Int = removed.size + roles.size + handed.size
    }

    private class Bed {
        var now = 0L
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS))
        val m = model(api, crashes, { now })
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions: IphoneActions get() = screens.actions

        init {
            seen()
        }

        fun seen() {
            api.hold()
            m.onSnapshot(api.snapshot)
        }

        /** The list of the screen on show, read as Swift reads it (from the model's snapshots, held first). */
        fun list(): IphoneRowList {
            api.hold()
            return screens.rows
        }
        fun entry(label: String): IphoneEntry = MenuRig.entry(list(), label)
        fun item(label: String, words: String): EntryMenusSeam.MenuPress = MenuRig.item(entry(label), words)
        fun alert(): IphoneRow.Ask = MenuRig.alert(list())
        fun noAlert(why: String) = assertEquals(emptyList(), MenuRig.alerts(list()).map { it.id }, why)

        fun push(p: EntryMenusSeam.MenuPress) {
            MenuRig.push(p)
            seen()
        }

        fun pushRow(p: IphoneRow.Press) {
            MenuRig.pushRow(p)
            seen()
        }

        fun put(v: SharedVaultRow, vararg who: MemberRow, manage: Boolean = true) {
            api.members = EntryMenusSeam.members(v, who.toList(), manage)
            seen()
        }

        /** The Sharing page with the vault's members [who] listed, managed by this account unless [manage] says otherwise. */
        fun ready(vararg who: MemberRow, manage: Boolean = true): SharedVaultRow {
            EntryMenusSeam.openSharing(actions)
            seen()
            assertTrue(m.sharingOnShow(), "the bed: the Sharing page")
            val v = EntryMenusSeam.sharedVault(VAULT, "Team-k9")
            api.rows = listOf(v)
            put(v, *who, manage = manage)
            list()
            return v
        }

        fun lock() {
            actions.lock()
            api.members = null
            seen()
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        }
    }

    private companion object {
        const val VAULT = "vault-k9"
        const val HOLD = IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS
        val CHANGE_ROLE: String = IphoneSentences.placeholder(IphonePlaceholder.LINK_ROLE_SWITCH).shown()
        val REMOVE: String = IphoneSentences.placeholder(IphonePlaceholder.VAULT_REMOVE_MEMBER).shown()
        val HAND_OVER: String = IphoneSentences.placeholder(IphonePlaceholder.VAULT_OFFER_OWNERSHIP).shown()
        val UNLIST: String = IphoneText.of(CopyKey.REMOVE_FROM_THE_LIST).shown()
        val ROLE_YES: String = IphoneSentences.placeholder(IphonePlaceholder.ROLE_CHANGE_CONFIRM).shown()
        val CANCEL: String = IphoneText.of(CopyKey.CANCEL).shown()
        val WARNING: String = IphoneText.of(CopyKey.REMOVE_MEMBER_WARNING).shown()

        /** A member called "[name]-k9", user id "uid-[name]". */
        fun person(name: String, role: RoleInVault = RoleInVault.READER, gone: Boolean = false): MemberRow =
            EntryMenusSeam.member(VAULT, "uid-$name", "$name-k9", role, gone)

        /** This account, holding the vault's top role. */
        fun you(): MemberRow = EntryMenusSeam.member(VAULT, "uid-you", null, TOP_ROLE, false)

        fun line(who: MemberRow): String = IphoneSharingRows.personLine(who.who)
    }

    /** Attack: a menu that offers a press today's member rows would not, or under looser conditions; an entry's own tap that acts. */
    @Test
    fun eachMembersMenuOffersTodaysPressesUnderTodaysConditionsAndNoMore() {
        val b = Bed()
        val ann = person("Ann")
        val bo = person("Bo", RoleInVault.WRITER)
        val cy = person("Cy", TOP_ROLE)
        val gone = person("Gone", gone = true)
        val a = b.ready(ann, bo, you(), cy, gone)
        val three = setOf(CHANGE_ROLE, REMOVE, HAND_OVER)
        fun check(label: String, enabled: Set<String>, drawn: Set<String>, why: String) {
            val e = b.entry(label)
            assertEquals(enabled, MenuRig.enabledWords(e), "$why: $label, the presses that act")
            val shown = MenuRig.drawnWords(e)
            assertTrue(drawn.containsAll(shown), "$why: $label, nothing today's rows do not draw: $shown")
        }
        check("Ann-k9", three, three, "a reader")
        check("Bo-k9", three, three, "a writer")
        check("Cy-k9", setOf(REMOVE), three, "a member holding the top role")
        check("Gone-k9", setOf(UNLIST), setOf(UNLIST), "deleted by the operator")
        val named = listOf("Ann-k9", "Bo-k9", "Cy-k9", "Gone-k9")
        for (e in MenuRig.entries(b.list()).filter { e -> named.none { e.title.shown().contains(it) } }) {
            val shown = MenuRig.drawnWords(e).intersect(three + UNLIST)
            assertEquals(emptySet(), shown, "no member's press on '${e.title.shown()}' (this account's own line among them)")
        }

        // Tapping an entry asks nothing and opens no alert: only a press of its menu does anything.
        for (label in listOf("Ann-k9", "Bo-k9", "Cy-k9", "Gone-k9")) {
            b.now += HOLD * 2
            b.entry(label).tap.press(emptyMap())
            b.seen()
            b.noAlert("the entry's own tap: $label")
        }

        b.put(a, ann, bo, cy, gone, manage = false)
        check("Ann-k9", emptySet(), emptySet(), "not managed by this account")
        check("Cy-k9", emptySet(), emptySet(), "not managed by this account")
        check("Gone-k9", setOf(UNLIST), setOf(UNLIST), "not managed by this account, as today")

        b.put(a, ann, bo, cy, gone)
        b.api.busy = true
        b.seen()
        for (label in listOf("Ann-k9", "Bo-k9", "Cy-k9", "Gone-k9")) assertEquals(emptySet(), MenuRig.enabledWords(b.entry(label)), "busy: $label")
        b.api.busy = false
        b.seen()
        assertEquals(0, b.api.asked(), "drawing and tapping entries ask the engine nothing")
        b.crashes.none()
    }

    /**
     * Attack: a press that asks today acting from the menu (or from the long press, the same list) without its question;
     * a question drawn in place or in other words; a second press that passes the question; a yes inside the hold.
     */
    @Test
    fun everyPressThatAsksTodayAsksInAnAlertWithTodaysWordsNamingTheMember() {
        val b = Bed()
        val ann = person("Ann")
        val bo = person("Bo", RoleInVault.WRITER)
        val cy = person("Cy")
        val gone = person("Gone", gone = true)
        b.ready(ann, bo, cy, gone)
        b.now += HOLD * 2

        // Remove: marked destructive; the press and a second press ask the engine nothing; the yes waits for the hold.
        val remove = b.item("Ann-k9", REMOVE)
        assertTrue(remove.destructive, "Remove is destructive")
        b.push(remove)
        b.push(remove)
        assertEquals(0, b.api.asked(), "the press only asks")
        var q = b.alert()
        assertEquals(IphoneSharingRows.memberRemoveQuestion(line(ann), "w").first.shown(), q.question.shown(), "today's question")
        assertTrue(q.body.any { it is IphoneRow.Line && it.text.shown() == WARNING }, "today's warning under it")
        assertEquals(REMOVE, q.yes.label.shown())
        assertEquals(CANCEL, q.no.label.shown())
        b.pushRow(q.yes)
        assertEquals(0, b.api.asked(), "inside the hold the yes does nothing")
        b.now += HOLD
        b.pushRow(b.alert().yes)
        assertEquals(listOf("uid-Ann"), b.api.removed.map { it.userId }, "the yes removes Ann")

        // The press that hands the vault over: destructive; its question and its yes as today.
        val handOver = b.item("Cy-k9", HAND_OVER)
        assertTrue(handOver.destructive, "handing the vault over is destructive")
        b.push(handOver)
        assertEquals(0, b.api.handed.size, "the press only asks")
        q = b.alert()
        assertTrue(MenuRig.names(q, line(cy)), "the question names Cy: ${q.question.shown()}")
        assertEquals(IphoneText.approved(IphoneApproved.OWNERSHIP_OFFER_ASK, line(cy)).shown(), q.yes.label.shown())
        assertEquals(CANCEL, q.no.label.shown())
        b.now += HOLD
        b.pushRow(q.yes)
        assertEquals(listOf("uid-Cy"), b.api.handed.map { it.userId })

        // Change role of a writer lowers it: destructive; the question names the role Bo would hold, as today.
        val role = b.item("Bo-k9", CHANGE_ROLE)
        assertTrue(role.destructive, "a lower role is destructive")
        b.push(role)
        assertEquals(0, b.api.roles.size, "the press only asks")
        q = b.alert()
        assertEquals(IphoneSharingRows.roleChangeQuestion(line(bo), RoleInVault.READER, "w").first.shown(), q.question.shown())
        assertEquals(ROLE_YES, q.yes.label.shown())
        assertEquals(CANCEL, q.no.label.shown())
        b.now += HOLD
        b.pushRow(q.yes)
        assertEquals(listOf("uid-Bo" to MemberRole.READER), b.api.roles.map { it.first.userId to it.second })

        // Change role of a reader raises it: it asks today, so it still asks, in today's words.
        b.push(b.item("Ann-k9", CHANGE_ROLE))
        assertEquals(1, b.api.roles.size, "the press only asks")
        q = b.alert()
        assertEquals(IphoneSharingRows.roleChangeQuestion(line(ann), RoleInVault.WRITER, "w").first.shown(), q.question.shown())
        assertEquals(ROLE_YES, q.yes.label.shown())
        assertEquals(CANCEL, q.no.label.shown())
        b.now += HOLD
        b.pushRow(q.yes)
        assertEquals("uid-Ann" to MemberRole.WRITER, b.api.roles.last().let { it.first.userId to it.second })
        assertEquals(listOf("uid-Ann"), b.api.removed.map { it.userId }, "nothing else removed")
        assertTrue(b.api.removed.none { it.userId == gone.userId }, "the member deleted by the operator untouched")
        b.crashes.none()
    }

    /**
     * Attack: Remove from the list, which asks nothing today, made to ask a new question, or acting past its dialog in
     * any other way: from the menu it is one destructive press in a dialog titled with the member, and the dialog is
     * its step. It acts at once, with no hold and no alert, on the member the menu was drawn for, or on nobody.
     */
    @Test
    fun removeFromTheListActsAtOnceFromItsDialogOnItsOwnMemberOrOnNobody() {
        val b = Bed()
        val ann = person("Ann")
        val gone = person("Gone", gone = true)
        val hal = person("Hal", gone = true)
        val a = b.ready(ann, gone, hal)

        // Drawn now and pressed now: the dialog is the step, so no hold and no alert.
        val e = b.entry("Gone-k9")
        MenuRig.dialogNames(e, "Gone-k9")
        val unlist = MenuRig.item(e, UNLIST)
        assertTrue(unlist.destructive, "Remove from the list is destructive")
        b.push(unlist)
        b.noAlert("no new question")
        assertEquals(1, b.api.removed.size, "one press removes, with no hold")
        assertSame(gone, b.api.removed.single(), "the member the menu was drawn for")

        // A new order with another member added first: a kept press removes its own member, as it stands now.
        val keptHal = b.item("Hal-k9", UNLIST)
        val hal2 = person("Hal", gone = true)
        b.put(a, person("Dee", gone = true), hal2, ann)
        b.list()
        b.push(keptHal)
        b.noAlert("no new question")
        assertEquals(2, b.api.removed.size)
        assertSame(hal2, b.api.removed.last(), "Hal, as the list stands now")

        // The member of a kept press went and another stands in that place: nobody is removed.
        val keptDee = b.item("Dee-k9", UNLIST)
        b.put(a, person("Eve", gone = true), ann)
        b.list()
        b.push(keptDee)
        assertEquals(2, b.api.removed.size, "Dee went")

        // The newest list no longer draws it deleted: the kept press does nothing.
        val keptEve = b.item("Eve-k9", UNLIST)
        b.put(a, person("Eve"), ann)
        b.list()
        b.push(keptEve)
        assertEquals(2, b.api.removed.size, "Eve is no longer deleted by the operator")
        b.noAlert("nothing asked")
        b.crashes.none()
    }

    /** Attack: a kept menu press or a kept yes acting on whoever now stands where its member stood, or after its press left the menu. */
    @Test
    fun aKeptPressOrYesActsOnItsOwnMemberOrOnNobody() {
        val b = Bed()
        val ann = person("Ann")
        val bo = person("Bo")
        val cy = person("Cy")
        val a = b.ready(ann, bo, cy)
        b.now += HOLD * 2

        // A new order: the kept Remove of Bo opens Bo's question.
        val keptBo = b.item("Bo-k9", REMOVE)
        b.put(a, cy, bo, ann)
        b.list()
        b.push(keptBo)
        val q = b.alert()
        assertEquals(IphoneSharingRows.memberRemoveQuestion(line(bo), "w").first.shown(), q.question.shown(), "Bo's question")

        // Ann went and Dee came first: the kept yes removes Bo, as Bo stands now.
        val dee = person("Dee")
        val bo2 = person("Bo")
        b.put(a, dee, bo2, cy)
        b.list()
        b.now += HOLD
        b.pushRow(q.yes)
        assertEquals(1, b.api.removed.size, "one removal")
        assertSame(bo2, b.api.removed.single(), "Bo, as the list stands now")

        // The member of a kept press went and another stands in that place: nothing is asked for anyone.
        val keptDee = b.item("Dee-k9", REMOVE)
        b.put(a, cy, bo2)
        b.list()
        b.push(keptDee)
        b.noAlert("a kept press of a member who went")

        // The member of an open question went: its kept yes asks nothing.
        b.push(b.item("Cy-k9", REMOVE))
        val cyYes = b.alert().yes
        b.put(a, bo2, dee)
        b.list()
        b.now += HOLD
        b.pushRow(cyYes)
        assertEquals(1, b.api.removed.size, "nobody else removed")

        // The newest list no longer offers the press for that member: the kept press opens nothing.
        val keptHandOver = b.item("Bo-k9", HAND_OVER)
        b.put(a, person("Bo", TOP_ROLE), dee)
        b.list()
        b.push(keptHandOver)
        b.noAlert("Bo holds the top role now")
        val keptRemove = b.item("Dee-k9", REMOVE)
        b.put(a, bo2, dee, manage = false)
        b.list()
        b.push(keptRemove)
        b.noAlert("the list is no longer managed by this account")
        b.now += HOLD
        assertEquals(1, b.api.removed.size)
        assertEquals(0, b.api.handed.size)
        b.crashes.none()
    }

    /** Attack: a menu or an alert that outlives a lock, or a kept press or yes that acts after it. */
    @Test
    fun aLockEndsTheMenuAndTheAlertAndNothingKeptActsAfterIt() {
        val b = Bed()
        val ann = person("Ann")
        val bo = person("Bo")
        val gone = person("Gone", gone = true)
        b.ready(ann, bo, gone)
        b.now += HOLD * 2
        val keptMenu = b.item("Bo-k9", REMOVE)
        val keptUnlist = b.item("Gone-k9", UNLIST)
        b.push(b.item("Ann-k9", REMOVE))
        val keptYes = b.alert().yes
        b.lock()
        assertEquals(emptyList(), MenuRig.alerts(b.list()).map { it.id }, "the locked screen holds no alert")
        b.unlock()
        b.ready(ann, bo, gone)
        b.noAlert("no alert stands after the lock")
        b.now += HOLD * 2
        b.pushRow(keptYes)
        b.push(keptMenu)
        b.push(keptUnlist)
        b.noAlert("a press kept from before the lock opens nothing")
        assertEquals(0, b.api.asked(), "nothing kept from before the lock reaches the engine")
        b.crashes.none()
    }

    /** Control (passes today): the acts behind today's member presses mean their member wherever it stands, after the hold. */
    @Test
    fun controlTodaysMemberActsMeanTheirMemberWhereverItStands() {
        val b = Bed()
        val ann = person("Ann")
        val bo = person("Bo", RoleInVault.WRITER)
        val a = b.ready(ann, bo)
        val n = b.actions.memberNumber(bo)
        b.put(a, person("Dee"), bo, ann)
        b.actions.removeMember(n)
        b.seen()
        assertEquals(n, b.actions.memberRemoveAsked, "the question stands for Bo")
        b.actions.confirmRemoveMember(n) {}
        b.seen()
        assertEquals(0, b.api.removed.size, "inside the hold")
        b.now += HOLD
        b.actions.confirmRemoveMember(n) {}
        b.seen()
        assertEquals(listOf("uid-Bo"), b.api.removed.map { it.userId })
        b.actions.changeRole(n)
        b.seen()
        assertEquals(n to MemberRole.READER, b.actions.roleChangeAsked)
        b.now += HOLD
        b.actions.confirmRoleChange(n) {}
        b.seen()
        assertEquals(listOf("uid-Bo" to MemberRole.READER), b.api.roles.map { it.first.userId to it.second })
        b.crashes.none()
    }
}
