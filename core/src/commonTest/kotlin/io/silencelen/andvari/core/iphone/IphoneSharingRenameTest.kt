package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.MembersScreen
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IphoneSharingRenameTest {
    /**
     * The fake, whose snapshot can say busy and can carry the case's own shared vaults, members list and opened link,
     * whose content can be held back, and whose content records each rename asked and answers at once or when a case
     * lets it.
     */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var closed = false
        var rows: List<SharedVaultRow>? = null
        var members: MembersScreen? = null
        var opened: OpenedInvite? = null
        val asked = ArrayList<Pair<String, String>>()
        var gate: CompletableDeferred<ActionResult>? = null
        var answer: ActionResult = ActionResult.Ok
        var throws = false
        private var wrapped: Wrapped? = null

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner {
            override suspend fun renameSharedVault(vaultId: String, name: String): ActionResult {
                asked += vaultId to name
                if (throws) throw IllegalStateException("k9-thrown")
                return gate?.await() ?: answer
            }
        }

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                val a = s.account
                val account = if (a != null) withParts(a, rows ?: a.vaults, members ?: a.members, opened ?: a.opened) else null
                return AppSnapshot(s.phase, s.entry, s.locked, account, s.instance, s.oldData, busy || s.busy)
            }

        override val content: VaultContent?
            get() {
                if (closed) return null
                val c = fake.content ?: return null
                val w = wrapped
                return if (w != null && w.inner === c) w else Wrapped(c).also { wrapped = it }
            }

        /** The next rename waits until the case answers it. */
        fun hold(): CompletableDeferred<ActionResult> = CompletableDeferred<ActionResult>().also { gate = it }
    }

    private class Bed(scene: FakeScene = FakeScene.VAULTS) {
        val crashes = Crashes()
        val api = Api(fake(scene))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(list: IphoneRowList = drawn()): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = drawn()): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun press(id: String, list: IphoneRowList = drawn()): IphoneRow.Press = assertIs<IphoneRow.Press>(all(list).single { it.id == id }, id)
        fun field(vaultId: String): IphoneRow.Input = assertIs<IphoneRow.Input>(all().single { it.id == fieldId(vaultId) }, fieldId(vaultId))

        /** The page drawn from this bed's own snapshot. */
        fun drawn(): IphoneRowList {
            val s = api.snapshot
            return IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, screens.actions) { it }
        }

        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        }

        fun lock() {
            screens.actions.lock()
            seen()
        }

        fun open() {
            screens.actions.openSharing()
            seen()
            assertTrue(m.sharingOnShow(), "the bed: the page")
        }

        fun stand(vararg v: SharedVaultRow) {
            api.rows = v.toList()
            seen()
        }

        /** Save name of [vaultId] pressed with [typed] in that vault's field. */
        fun save(vaultId: String, typed: String) {
            press(saveId(vaultId)).tap.press(mapOf(fieldId(vaultId) to typed))
            seen()
        }

        /** The said line under [vaultId]'s field, or null where none is drawn. */
        fun said(vaultId: String): IphoneRow.Line? = all().singleOrNull { it.id == saidId(vaultId) }?.let { assertIs<IphoneRow.Line>(it) }

        /** The page with vault A owned and vault B owned, both drawn. */
        fun ready() {
            stand(vault(VAULT_A, RoleInVault.OWNER, "Alpha"), vault(VAULT_B, RoleInVault.OWNER, "Beta"))
            open()
        }
    }

    private companion object {
        const val VAULT_A = "vault-a"
        const val VAULT_B = "vault-b"
        const val BOUND = 12

        fun renameId(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, "rename")
        fun fieldId(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, "rename.field")
        fun saidId(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, "rename.said")
        fun saveId(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, "rename.save")
        fun cancelId(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, "rename.cancel")

        fun vault(
            vaultId: String,
            role: RoleInVault?,
            name: String = "Team",
            deleted: Boolean = false,
            writable: Boolean = true,
        ) = SharedVaultRow(
            vaultId = vaultId,
            name = name,
            role = role,
            log = VaultLogState.VERIFIED,
            owner = null,
            sharedBy = null,
            senderToConfirm = null,
            historyHint = false,
            ownerOutOfSpace = false,
            purgeAtMs = 0L,
            heldUntilMs = 0L,
            removedByOwner = false,
            offer = null,
            changeWaiting = false,
            writable = writable,
            canSaveElsewhere = false,
            canRemoveFromDevice = false,
            deleted = deleted,
        )

        fun withParts(a: AccountSnapshot, v: List<SharedVaultRow>, members: MembersScreen?, opened: OpenedInvite?) = AccountSnapshot(
            email = a.email,
            accountId = a.accountId,
            operatorAccount = a.operatorAccount,
            serverStopped = a.serverStopped,
            prompts = a.prompts,
            vaults = v,
            contacts = a.contacts,
            comparing = a.comparing,
            links = a.links,
            opened = opened,
            members = members,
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
    }

    /** Attack: Rename offered without Android's condition, in another look, on while busy, or a direct call that acts. */
    @Test
    fun renameIsOfferedOnlyToTheOwnerOfAWritableVaultThatIsNotDeletedWithTheContentOpen() {
        val b = Bed()
        b.ready()
        val rename = b.press(renameId(VAULT_A))
        assertEquals(IphonePlaceholder.VAULT_RENAME, assertIs<IphoneText.Ph>(rename.label).placeholder)
        assertEquals(IphonePressStyle.QUIET, rename.style)
        assertTrue(rename.enabled && !rename.busy, "free")
        b.api.busy = true
        b.seen()
        assertFalse(b.press(renameId(VAULT_A)).enabled, "off while busy")
        b.api.busy = false
        b.seen()

        val refused = listOf(
            vault(VAULT_A, RoleInVault.WRITER),
            vault(VAULT_A, RoleInVault.READER),
            vault(VAULT_A, RoleInVault.OWNER, deleted = true),
            vault(VAULT_A, RoleInVault.OWNER, writable = false),
        )
        assertTrue(refused.size <= BOUND)
        for (i in 0 until minOf(refused.size, BOUND)) {
            b.stand(refused[i])
            val ids = b.ids()
            assertTrue(ids.none { it.startsWith(renameId(VAULT_A)) }, "case $i: $ids")
            b.screens.actions.openRename(VAULT_A)
            assertNull(b.screens.actions.renameOpen, "case $i: nothing opens")
            b.screens.actions.renameVault(VAULT_A, "New") {}
            assertTrue(b.api.asked.isEmpty(), "case $i: nothing handed")
        }

        // A closed content: no page, no press, and the direct calls act on nothing.
        b.stand(vault(VAULT_A, RoleInVault.OWNER))
        b.api.closed = true
        b.seen()
        assertTrue(b.ids(b.screens.rows).none { it.startsWith(renameId(VAULT_A)) }, "closed content")
        b.screens.actions.openRename(VAULT_A)
        assertNull(b.screens.actions.renameOpen)
        b.screens.actions.renameVault(VAULT_A, "New") {}
        assertTrue(b.api.asked.isEmpty(), "closed content: nothing handed")
        b.crashes.none()
    }

    /** Attack: a field that starts empty, a name altered on its way, a second hand-over while awaited, a blank name handed. */
    @Test
    fun saveNameHandsTheVaultsIdAndTheTypedNameOnce() {
        val b = Bed()
        b.ready()
        b.tap(renameId(VAULT_A))
        assertEquals(VAULT_A, b.screens.actions.renameOpen)
        val field = b.field(VAULT_A)
        assertEquals(IphonePlaceholder.VAULT_NAME_FIELD, assertIs<IphoneText.Ph>(field.label).placeholder)
        assertEquals("Alpha", assertNotNull(field.start, "starts with a text").start())
        val save = b.press(saveId(VAULT_A))
        assertEquals(IphonePlaceholder.VAULT_RENAME_SAVE, assertIs<IphoneText.Ph>(save.label).placeholder)
        assertEquals(listOf(fieldId(VAULT_A)), save.sends)
        assertEquals(IphoneSentences.key(io.silencelen.andvari.core.app.CopyKey.CANCEL).shown(), b.press(cancelId(VAULT_A)).label.shown())
        assertFalse(renameId(VAULT_A) in b.ids(), "the press gives way to the field")

        // Blank names hand nothing, by the press or a direct call.
        b.save(VAULT_A, "   ")
        b.screens.actions.renameVault(VAULT_A, " \t ") {}
        b.screens.actions.renameVault(VAULT_A, "") {}
        assertTrue(b.api.asked.isEmpty(), "blank: ${b.api.asked}")

        val gate = b.api.hold()
        val kept = b.press(saveId(VAULT_A)).tap
        b.save(VAULT_A, "  Gamma ")
        assertEquals(listOf(VAULT_A to "  Gamma "), b.api.asked, "as Android hands it")
        assertFalse(b.press(saveId(VAULT_A)).enabled, "off while awaited")
        b.save(VAULT_A, "Delta")
        kept.press(mapOf(fieldId(VAULT_A) to "Delta"))
        b.seen()
        b.screens.actions.renameVault(VAULT_A, "Delta") {}
        assertEquals(1, b.api.asked.size, "a second tap while awaited hands nothing")
        gate.complete(ActionResult.Ok)
        b.seen()
        b.crashes.none()
    }

    /** Attack: a kept Save name that acts after its field closed, moved, or its vault or page changed. */
    @Test
    fun aKeptSaveNameHandsNothingOnceItsFieldNoLongerStandsAsItWas() {
        val ways = listOf("cancel", "otherField", "gone", "notOwner", "members", "kit", "deviceLink", "opened", "lock")
        assertTrue(ways.size <= BOUND)
        for (i in 0 until minOf(ways.size, BOUND)) {
            val way = ways[i]
            val b = Bed()
            b.ready()
            b.tap(renameId(VAULT_A))
            val kept = b.press(saveId(VAULT_A)).tap
            when (way) {
                "cancel" -> b.tap(cancelId(VAULT_A))
                "otherField" -> b.tap(renameId(VAULT_B))
                "gone" -> b.stand(vault(VAULT_B, RoleInVault.OWNER, "Beta"))
                "notOwner" -> b.stand(vault(VAULT_A, RoleInVault.WRITER, "Alpha"), vault(VAULT_B, RoleInVault.OWNER, "Beta"))
                "members" -> {
                    b.api.members = MembersScreen(vault(VAULT_A, RoleInVault.OWNER, "Alpha"), emptyList(), false, true)
                    b.seen()
                }
                "kit" -> {
                    b.m.run({ recovery.makeKit(FakeScenes.PASSWORD) })
                    b.seen()
                    assertNotNull(b.api.snapshot.account?.kit, "the bed: a kit stands")
                }
                "deviceLink" -> {
                    val devices = b.api.fake.devices
                    b.m.run({ devices.startDeviceLink() })
                    b.seen()
                    assertNotNull(b.api.snapshot.account?.deviceLink, "the bed: a device link runs")
                }
                "opened" -> {
                    val far = InstanceLabel("Far", "https://far.example", ServerKind.PRIVATE_SERVER, false)
                    val near = InstanceLabel("Near", "https://near.example", ServerKind.PRIVATE_SERVER, false)
                    b.api.opened = OpenedInvite.OtherInstance(far, near, false)
                    b.seen()
                }
                "lock" -> {
                    b.lock()
                    b.unlock()
                    b.open()
                }
            }
            kept.press(mapOf(fieldId(VAULT_A) to "Typed A"))
            b.seen()
            b.screens.actions.renameVault(VAULT_A, "Typed A") {}
            assertTrue(b.api.asked.isEmpty(), "$way: ${b.api.asked}")
            if (way == "otherField") {
                kept.press(mapOf(fieldId(VAULT_A) to "Typed A", fieldId(VAULT_B) to "Typed A"))
                b.seen()
                assertTrue(b.api.asked.isEmpty(), "$way: A's kept Save hands nothing for B")
                b.save(VAULT_B, "Typed B")
                assertEquals(listOf(VAULT_B to "Typed B"), b.api.asked, way)
            }
            b.crashes.none()
        }
    }

    /** Attack: an answer said in other words, in another place, or a said line that outlives its field. */
    @Test
    fun theAnswersAreSaidUnderTheFieldByTheRenamesRule() {
        val b = Bed()
        b.ready()
        b.tap(renameId(VAULT_A))
        b.api.answer = ActionResult.NotDone("k9-not-done")
        b.save(VAULT_A, "Gamma")
        assertEquals("k9-not-done", assertNotNull(b.said(VAULT_A)).text.shown())
        assertEquals(VAULT_A, b.screens.actions.renameOpen, "the field stays")
        assertNull(b.m.saidOn(b.api.snapshot), "said under the field only")
        val ids = b.ids()
        assertEquals(ids.indexOf(fieldId(VAULT_A)) + 1, ids.indexOf(saidId(VAULT_A)), "under the field: $ids")

        b.api.answer = ActionResult.NotDone(null)
        b.save(VAULT_A, "Gamma")
        assertEquals(IphonePlaceholder.VAULT_RENAME_NOT_DONE, assertIs<IphoneText.Ph>(assertNotNull(b.said(VAULT_A)).text).placeholder)

        b.api.answer = ActionResult.Failed("k9-failed")
        b.save(VAULT_A, "Gamma")
        assertEquals("k9-failed", assertNotNull(b.said(VAULT_A)).text.shown())

        // Cancel lets the line go; Rename opens afresh with nothing said.
        b.tap(cancelId(VAULT_A))
        assertNull(b.screens.actions.renameOpen)
        assertNull(b.screens.actions.renameSaid)
        b.tap(renameId(VAULT_A))
        assertNull(b.said(VAULT_A), "gone after Cancel")

        // Leaving the page lets it go.
        b.save(VAULT_A, "Gamma")
        assertNotNull(b.said(VAULT_A))
        b.screens.actions.closeSharing()
        b.seen()
        b.open()
        assertNull(b.screens.actions.renameOpen, "closed with the page")
        assertNull(b.screens.actions.renameSaid)

        // A lock lets it go.
        b.tap(renameId(VAULT_A))
        b.save(VAULT_A, "Gamma")
        assertNotNull(b.said(VAULT_A))
        b.lock()
        b.unlock()
        b.open()
        assertNull(b.screens.actions.renameOpen, "after a lock")
        assertNull(b.screens.actions.renameSaid)

        // Ok closes the field and says nothing.
        b.tap(renameId(VAULT_A))
        b.api.answer = ActionResult.Ok
        b.save(VAULT_A, "Gamma")
        assertNull(b.screens.actions.renameOpen, "Ok closes the field")
        assertNull(b.screens.actions.renameSaid)
        assertNull(b.m.said.value, "Ok says nothing")
        assertTrue(renameId(VAULT_A) in b.ids())
        b.crashes.none()
    }

    /** Attack: a way out of the field that stays on while its Save is awaited, so a refusal after it is told nowhere. */
    @Test
    fun cancelIsOffWhileTheSaveIsAwaited() {
        val b = Bed()
        b.ready()
        b.tap(renameId(VAULT_A))
        assertTrue(b.press(cancelId(VAULT_A)).enabled, "on while nothing is awaited")
        val kept = b.press(cancelId(VAULT_A)).tap
        val gate = b.api.hold()
        b.save(VAULT_A, "Gamma")
        assertFalse(b.press(cancelId(VAULT_A)).enabled, "off while the Save is awaited")
        kept.press(emptyMap())
        b.seen()
        b.screens.actions.cancelRename(VAULT_A)
        assertEquals(VAULT_A, b.screens.actions.renameOpen, "the field stays while awaited")
        gate.complete(ActionResult.NotDone("k9-not-done"))
        b.seen()
        assertEquals("k9-not-done", assertNotNull(b.said(VAULT_A)).text.shown(), "the refusal is told under the field")
        assertTrue(b.press(cancelId(VAULT_A)).enabled, "on again")
        b.tap(cancelId(VAULT_A))
        assertNull(b.screens.actions.renameOpen)
        b.crashes.none()
    }

    /** Attack: the model's own contained failure drawn as an empty line under the field instead of above the screen. */
    @Test
    fun aContainedFailureOfTheRenameIsSaidAboveTheScreenAndLeavesNoLineUnderTheField() {
        val b = Bed()
        b.ready()
        b.tap(renameId(VAULT_A))
        b.api.throws = true
        assertNull(b.m.wentWrong.value, "the bed: nothing said yet")
        b.save(VAULT_A, "Gamma")
        assertEquals(1, b.api.asked.size, "the bed: the content was asked")
        assertNotNull(b.m.wentWrong.value, "said above the screen")
        assertNull(b.said(VAULT_A), "no line under the field")
        assertNull(b.screens.actions.renameSaid)
        assertEquals(VAULT_A, b.screens.actions.renameOpen, "the field stays")
        b.crashes.none()
    }

    /** Attack: a lock while the rename is awaited that leaves a field open or an answer said after the unlock. */
    @Test
    fun aLockWhileTheRenameIsAwaitedLeavesNothingOpenAndNothingSaid() {
        val answers = listOf<ActionResult>(ActionResult.Ok, ActionResult.NotDone(null), ActionResult.Failed("k9-failed"))
        for (r in answers) {
            val b = Bed()
            b.ready()
            b.tap(renameId(VAULT_A))
            val gate = b.api.hold()
            b.save(VAULT_A, "Gamma")
            b.lock()
            b.unlock()
            b.open()
            gate.complete(r)
            b.seen()
            assertNull(b.screens.actions.renameOpen, "$r")
            assertNull(b.screens.actions.renameSaid, "$r")
            assertNull(b.m.said.value, "$r: nothing said on any page")
            assertTrue(b.ids().none { it.startsWith(fieldId(VAULT_A)) || it.startsWith(saidId(VAULT_A)) }, "$r")
            b.crashes.none()
        }
    }

    /** Attack: two fields open at once, or one vault's text carried into another's field. */
    @Test
    fun openingVaultBsFieldClosesVaultAs() {
        val b = Bed()
        b.ready()
        b.tap(renameId(VAULT_A))
        b.api.answer = ActionResult.NotDone("k9-not-done")
        b.save(VAULT_A, "Typed A")
        b.tap(renameId(VAULT_B))
        assertEquals(VAULT_B, b.screens.actions.renameOpen)
        val ids = b.ids()
        assertFalse(fieldId(VAULT_A) in ids, "$ids")
        assertFalse(saidId(VAULT_A) in ids, "$ids")
        assertTrue(fieldId(VAULT_B) in ids, "$ids")
        assertNull(b.said(VAULT_B), "nothing said for B")
        assertEquals("Beta", assertNotNull(b.field(VAULT_B).start).start(), "B's field starts with B's name")
        assertEquals(listOf(fieldId(VAULT_B)), b.press(saveId(VAULT_B)).sends)
        b.crashes.none()
    }

    /** Attack: an id that carries a position or the vault's name, or a said message drawn with its direction mark. */
    @Test
    fun theIdsAreTheVaultsOwnAndNoDirectionMarkIsDrawn() {
        val mark = Char(0x202E)
        val b = Bed()
        val named = "Al" + mark + "pha"
        b.stand(vault(VAULT_A, RoleInVault.OWNER, named), vault(VAULT_B, RoleInVault.OWNER, "Beta"))
        b.open()
        b.tap(renameId(VAULT_A))
        b.api.answer = ActionResult.NotDone("no" + mark + "pe")
        b.save(VAULT_A, "Gamma")
        val first = b.ids().filter { it.startsWith(renameId(VAULT_A)) }
        assertEquals(listOf(fieldId(VAULT_A), saidId(VAULT_A), saveId(VAULT_A), cancelId(VAULT_A)), first)
        for (id in b.ids()) {
            assertFalse(mark in id, id)
            assertFalse("Al" in id, id)
            assertFalse("Beta" in id, id)
        }
        val said = assertNotNull(b.said(VAULT_A)).text.shown()
        assertFalse(mark in said, "the said line has no raw mark")
        // The other order: the same ids, so none holds a position.
        b.stand(vault(VAULT_B, RoleInVault.OWNER, "Beta"), vault(VAULT_A, RoleInVault.OWNER, named))
        assertEquals(first, b.ids().filter { it.startsWith(renameId(VAULT_A)) })
        assertEquals(1, faultRows.count { it.name == "actions.renameVault" })
        b.crashes.none()
    }
}
