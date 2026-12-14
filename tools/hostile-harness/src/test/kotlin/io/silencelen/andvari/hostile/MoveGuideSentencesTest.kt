package io.silencelen.andvari.hostile

import io.silencelen.andvari.cli.Host
import io.silencelen.andvari.cli.SavedSessions
import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.cli.e2e.doc
import io.silencelen.andvari.cli.e2e.synced
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.account.CardChangeResult
import io.silencelen.andvari.core.client.devicelink.ExistingStep
import io.silencelen.andvari.core.client.devicelink.NewStep
import io.silencelen.andvari.core.client.link.CreateOutcome
import io.silencelen.andvari.core.client.link.RecipientStep
import io.silencelen.andvari.core.client.onboard.SignIn
import io.silencelen.andvari.core.client.pin.CardStatus
import io.silencelen.andvari.core.client.pin.FirstPin
import io.silencelen.andvari.core.client.pin.GateEntry
import io.silencelen.andvari.core.client.pin.PinState
import io.silencelen.andvari.core.client.pin.TrustGateWording
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.hostile.proxy.Frames
import io.silencelen.andvari.server.HostCli
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What the self-hosting guide tells an operator about giving the server a new address, run over the real server with
 * devices of the shared code. The server answers at two addresses at once: its own (the address of its setting, which
 * the proxy answers as `old`) and a second one (the proxy's listener `new`), both reaching the same server, as a front
 * that sends the old and the new name to one server does. The operator account signs the move through the shared code's
 * card path, the one the desktop's operator console takes ([Host.operatorCards]).
 *
 * The member's device is the command-line tool's host over the shared engines, dialing each address itself. It keeps its
 * session the way the tool does, in its secure store ([SavedSessions]); a followed move carries that saved session to the
 * new address, and the tool reopens it there with the master password and no new sign-in.
 */
class MoveGuideSentencesTest {
    private val password get() = Steps.PASSWORD.toCharArray()
    private val email = "alice@example.org"

    /** A device that dials every address itself; the proxy listens at both of the server's addresses. */
    private fun World.directDevice(name: String): Host = Host(MemoryDeviceState(), MemoryDeviceState(), server::now, deviceName = name)

    /** The operator, and a member's device signed in at the server's own address with its session saved as the tool saves it. */
    private suspend fun World.memberAtTheOldAddress(): Pair<Host, Host> {
        val oh = operator()
        originListener("old")
        val ah = directDevice("alice")
        Steps.registerThrough(ah, origin, Steps.enrolLink(server), email, trustGate = true)
        SavedSessions(ah.secure).save(assertNotNull(ah.session(origin), "the member is signed in at the old address"))
        return oh to ah
    }

    /** The operator account signs a card that names [to]; the server stores it, and the operator's own device is offered it. */
    private suspend fun World.signTheMove(oh: Host, to: String) {
        val r = assertIs<CardChangeResult.Stored>(oh.operatorCards(assertNotNull(oh.session(origin))).move(to, password), "the move is signed and stored")
        assertEquals(to, assertIs<CardStatus.Moved>(r.status, "the operator's own device is offered the move like any other").newest.origin)
    }

    /** The member's device follows the move it is offered at the old address, and reopens its saved session at [to]. */
    private suspend fun World.follow(ah: Host, to: String) {
        val offered = assertIs<CardStatus.Moved>(ah.trust.refresh(origin), "the old address serves the move")
        assertEquals(to, offered.newest.origin)
        assertEquals(to, assertIs<CardStatus.Ok>(ah.trust.followMove(offered), "the device follows").pin.origin)
        assertEquals(SavedSessions.Reopen.Reopened, SavedSessions(ah.secure).reopen(ah, to, email, password), "the saved session reopens at the new address")
    }

    /** The origin a link's fragment names, as its second part carries it. */
    private fun namedOrigin(url: String): String = url.substringAfter('#').split('.')[1]

    private fun b64(origin: String): String = Frames.b64(origin.encodeToByteArray())

    /**
     * The device follows: it learns of the move at its next contact with the old address, is offered it, follows it,
     * keeps its session (the same device, no sign-in sent), and what it saves afterwards reaches the server, where a
     * second device of the member, signed in at the new address, reads it beside what was saved before the move.
     */
    @Test fun aDeviceLearnsOfTheMoveAtTheOldAddressFollowsItKeepsItsSessionAndItsSavesReachTheNewAddress() = world {
        val (oh, ah) = memberAtTheOldAddress()
        val to = proxy.dial("new")
        val a = account(ah)
        val v = assertNotNull(a.personalVaultId)
        assertNull(a.putItem(v, doc("before the move")).second)
        a.synced()
        val deviceId = assertNotNull(ah.session(origin)).session.deviceId

        signTheMove(oh, to)

        // The next contact is with the old address, and it reads the chain there.
        var mark = proxy.mark()
        a.sync()
        assertTrue(proxy.requests(WireRoute.INSTANCE, "old", mark).isNotEmpty(), "the device read the card chain at the old address")
        assertTrue(proxy.requests(tag = "new").isEmpty(), "nothing went to the new address before the device followed")

        mark = proxy.mark()
        follow(ah, to)
        assertEquals(PinState.None, ah.trust.pinState(origin), "the device no longer holds the old address")
        val kept = assertNotNull(ah.session(to), "a session at the new address")
        assertEquals(deviceId, kept.session.deviceId, "the same device session, carried")
        assertTrue(proxy.requests(WireRoute.LOGIN, since = mark).isEmpty(), "no sign-in was sent")

        val moved = assertNotNull(ah.account(to))
        mark = proxy.mark()
        moved.synced()
        assertEquals(setOf("before the move"), itemNames(moved.items(v)), "what the server held before the move is read at the new address")
        assertNull(moved.putItem(v, doc("after the move")).second)
        moved.synced()
        assertTrue(proxy.requests(WireRoute.PUSH, "new", mark).isNotEmpty(), "the save went to the new address")
        assertTrue(proxy.requests(tag = "old", since = mark).isEmpty(), "and nothing to the old one")

        // The guide's next step after the signed move: the server's canonical origin is set to the new address and the
        // server restarts, so a sign-in signed over the new address is checked against it.
        server.restart(mapOf("ANDVARI_CANONICAL_ORIGIN" to to))
        val bh = directDevice("alice2")
        val gate = assertIs<FirstPin.NeedsTrustGate>(bh.trust.beginTrustGate(to, TrustGateWording.TYPED_ADDRESS), "the new address passes the Trust Gate")
        assertIs<FirstPin.Pinned>(bh.trust.confirmTrustGate(gate.confirm))
        assertIs<SignIn.SignedIn>(bh.onboarding(to).signIn(email, password), "a second device signs in at the new address")
        val b = assertNotNull(bh.account(to))
        b.synced()
        assertEquals(setOf("before the move", "after the move"), itemNames(b.items(v)), "the second device reads the save made after the move")
    }

    /**
     * Nothing by itself: after the move is signed and the device has synced, its pinned address is still the old one, it
     * holds nothing for the new address and sent it nothing, and the old address still offers it the move.
     */
    @Test fun beforeTheDeviceFollowsItKeepsTheOldAddressAndIsStillOfferedTheMove() = world {
        val (oh, ah) = memberAtTheOldAddress()
        val to = proxy.dial("new")
        val before = assertNotNull(ah.trust.pinFor(origin))

        signTheMove(oh, to)
        val mark = proxy.mark()
        account(ah).sync()
        account(ah).sync()
        assertTrue(proxy.requests(WireRoute.INSTANCE, "old", mark).isNotEmpty(), "the syncs read the card chain at the old address")

        assertEquals(before, ah.trust.pinFor(origin), "the pin still names the old address, at the same card")
        assertEquals(PinState.None, ah.trust.pinState(to), "nothing is held for the new address")
        assertNotNull(ah.session(origin), "the session stays at the old address")
        assertNull(ah.session(to))
        assertTrue(proxy.requests(tag = "new").isEmpty(), "the new address was never dialed")
        val offered = assertIs<CardStatus.Moved>(ah.trust.refresh(origin), "the move is still offered")
        assertEquals(to, offered.newest.origin)
        assertEquals(before, ah.trust.pinFor(origin))
    }

    /**
     * Old links: a link for adding a device that the member's device made before it followed names the old address, and
     * a new device refuses it once the move is signed (the card the old address serves names another address). A link
     * the member's device makes after it followed names the new address, and a new device takes it.
     */
    @Test fun aDeviceLinkMadeBeforeFollowingIsRefusedOnceTheMoveIsSignedAndOneMadeAfterIsTaken() = world {
        val (oh, ah) = memberAtTheOldAddress()
        val to = proxy.dial("new")
        val early = assertIs<ExistingStep.Shown>(ah.deviceLinks.create(), "a link made before the move")
        assertEquals(origin, early.origin)
        assertEquals(b64(origin), namedOrigin(early.url))

        signTheMove(oh, to)

        val n1 = directDevice("n1")
        val refused = assertIs<NewStep.OriginMismatch>(n1.deviceLinks.start(early.url, GateEntry.LINK_DEVICE_SCREEN), "the old link is refused")
        assertEquals(origin, refused.mismatch.dialedOrigin)
        assertEquals(to, refused.mismatch.cardOrigin)
        assertEquals(PinState.None, n1.trust.pinState(origin), "nothing was pinned")
        assertEquals(PinState.None, n1.trust.pinState(to))

        follow(ah, to)
        val late = assertIs<ExistingStep.Shown>(ah.deviceLinks.create(), "a link made after following")
        assertEquals(to, late.origin)
        assertEquals(b64(to), namedOrigin(late.url))

        val n2 = directDevice("n2")
        val gate = assertIs<NewStep.TrustGate>(n2.deviceLinks.start(late.url, GateEntry.LINK_DEVICE_SCREEN), "the new link is taken to its Trust Gate")
        val claimed = assertIs<NewStep.Claimed>(n2.deviceLinks.afterTrustGate(gate, true), "and claimed")
        assertEquals(to, claimed.origin)
        assertTrue(proxy.requests(WireRoute.DEVICE_LINK_CLAIM, "new").isNotEmpty(), "the claim went to the new address")
    }

    /**
     * A backup from before the move: restored after the device followed, the server shows an older card than the one the
     * device holds. The device says so, stays at the new address, does not go back to the old one, and keeps everything
     * of its vault without sending any of it.
     */
    @Test fun aBackupFromBeforeTheMoveShowsTheFollowedDeviceAnOlderCardAndItStaysWhereItIs() = world {
        val (oh, ah) = memberAtTheOldAddress()
        val to = proxy.dial("new")
        val a = account(ah)
        val v = assertNotNull(a.personalVaultId)
        assertNull(a.putItem(v, doc("before the backup")).second)
        a.synced()
        val snapshot = takeSnapshot()

        signTheMove(oh, to)
        follow(ah, to)
        val moved = assertNotNull(ah.account(to))
        moved.synced()
        assertNull(moved.putItem(v, doc("after the move")).second)
        moved.synced()
        val pinned = assertNotNull(ah.trust.pinFor(to))
        assertEquals(1L, pinned.seq, "the device holds the card that names the new address")
        val held = itemNames(moved.items(v))
        assertEquals(setOf("before the backup", "after the move"), held)

        restoreFrom(snapshot) { env -> adminRestored(env) }

        val mark = proxy.mark()
        val withheld = assertIs<CardStatus.Withheld>(ah.trust.refresh(to), "the restored server shows an older card than the device holds")
        assertEquals(0L, withheld.servedSeq, "it serves the card from before the move")
        moved.sync()
        assertEquals(pinned, ah.trust.pinFor(to), "the device keeps the card it holds")
        assertEquals(PinState.None, ah.trust.pinState(origin), "it does not go back to the old address")
        assertTrue(proxy.requests(tag = "old", since = mark).isEmpty(), "the old address is not dialed")
        assertEquals(held, itemNames(moved.items(v)), "nothing of the vault is lost on the device")
        assertTrue(proxy.requests(WireRoute.PUSH, since = mark).isEmpty(), "nothing of it is sent")
    }

    /**
     * The setting: after the move is signed, a link the server makes still names the address of the server's own setting,
     * not the address the card now names.
     */
    @Test fun afterTheMoveALinkTheServerMakesStillNamesTheAddressOfItsSetting() = world {
        val (oh, ah) = memberAtTheOldAddress()
        val to = proxy.dial("new")
        signTheMove(oh, to)
        assertEquals(to, assertIs<CardStatus.Moved>(ah.trust.refresh(origin)).newest.origin, "the card the server serves names the new address")

        val setting = HostCli.configFrom(server.envFile).canonicalOrigin
        assertEquals(origin, setting, "the server's setting still names the old address")
        val link = Steps.enrolLink(server)
        assertEquals(b64(setting), namedOrigin(link), "the server's link names the address of its setting")
        assertNotEquals(b64(to), namedOrigin(link), "not the address the card names")
    }

    /**
     * An enrolment link the server makes between the signed move and the change of its setting names the old address, and
     * a new device refuses it: nothing is pinned, no account is made, nothing is claimed. Once the setting names the new
     * address, a fresh enrolment link is taken by a new device at the new address.
     */
    @Test fun aNewDeviceRefusesAnEnrolmentLinkThatNamesTheOldAddressOnceTheMoveIsSignedAndTakesOneMadeAfterTheSettingChanges() = world {
        val (oh, _) = memberAtTheOldAddress()
        val to = proxy.dial("new")
        signTheMove(oh, to)

        val stale = Steps.enrolLink(server)
        assertEquals(b64(origin), namedOrigin(stale), "the link names the address of the setting, the old one")

        val n1 = directDevice("n1")
        val mark = proxy.mark()
        val refused = assertIs<RecipientStep.OriginMismatch>(n1.links.open(stale, GateEntry.PASTE_INVITE), "the old link is refused")
        assertEquals(origin, refused.dialedOrigin)
        assertEquals(to, refused.cardOrigin)
        assertEquals(PinState.None, n1.trust.pinState(origin), "nothing was pinned")
        assertEquals(PinState.None, n1.trust.pinState(to))
        assertNull(n1.session(origin))
        assertNull(n1.session(to))
        assertTrue(proxy.requests(WireRoute.REGISTER, since = mark).isEmpty(), "no account was made and nothing was claimed")
        assertTrue(proxy.requests(tag = "new", since = mark).isEmpty(), "the new address was not dialed")

        server.restart(mapOf("ANDVARI_CANONICAL_ORIGIN" to to))
        val fresh = Steps.enrolLink(server)
        assertEquals(b64(to), namedOrigin(fresh), "the link now names the new address")

        val n2 = directDevice("n2")
        Steps.registerThrough(n2, to, fresh, "bob@example.org", trustGate = true)
        assertNotNull(n2.session(to), "the new device is signed in at the new address")
        assertTrue(proxy.requests(WireRoute.REGISTER, "new", mark).isNotEmpty(), "the account was made at the new address")
    }

    /**
     * An invitation the member at the old address makes between the signed move and the change of the server's setting
     * names the old address, and a new device refuses it with the same six holds.
     */
    @Test fun aNewDeviceRefusesAnInvitationLinkThatNamesTheOldAddressOnceTheMoveIsSigned() = world {
        val (oh, ah) = memberAtTheOldAddress()
        val to = proxy.dial("new")
        signTheMove(oh, to)

        val stale = assertIs<CreateOutcome.Created>(ah.links.create("register", 3_600_000L, emptyList()), "the member makes an invitation").link.url
        assertEquals(b64(origin), namedOrigin(stale), "the invitation names the old address")

        val n1 = directDevice("n1")
        val mark = proxy.mark()
        val refused = assertIs<RecipientStep.OriginMismatch>(n1.links.open(stale, GateEntry.PASTE_INVITE), "the old invitation is refused")
        assertEquals(origin, refused.dialedOrigin)
        assertEquals(to, refused.cardOrigin)
        assertEquals(PinState.None, n1.trust.pinState(origin), "nothing was pinned")
        assertEquals(PinState.None, n1.trust.pinState(to))
        assertNull(n1.session(origin))
        assertNull(n1.session(to))
        assertTrue(proxy.requests(WireRoute.REGISTER, since = mark).isEmpty(), "no account was made and nothing was claimed")
        assertTrue(proxy.requests(tag = "new", since = mark).isEmpty(), "the new address was not dialed")
    }
}
