package io.silencelen.andvari.core.client.onboard

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.OperatorResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineDesktopAppApi
import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.account.Reauth
import io.silencelen.andvari.core.client.account.ReauthSession
import io.silencelen.andvari.core.client.account.Reauthed
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.pin.GatePin
import io.silencelen.andvari.core.client.pin.InstanceTrust
import io.silencelen.andvari.core.client.pin.PinRoot
import io.silencelen.andvari.core.client.session.WireTransport
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.model.wire.PreloginRequest
import io.silencelen.andvari.core.model.wire.PreloginResponse
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.Dispatchers

/*
 * THE SEAM OF THE "FINISH SETTING UP THIS SERVER" PIN TESTS: the one file of these tests whose right-hand sides may be
 * aligned with the product (design section 6.7 Resume; spec 03 section 17.1: a served `setup` block is never a pin).
 *
 * The change these tests pin: SetupResume signs card 0 only on a device that holds NO pin record for the session's
 * origin. A device that pins a card there (in force, forked or damaged) signs nothing, sends nothing and changes no pin,
 * whatever the served instance says, and its prompt is not due.
 *
 * Every entry marked PLACEHOLDER says what it must MEAN, what it is NOW (every entry compiles today), and what it MUST
 * BECOME if the change renames something. Whoever builds the change replaces the RIGHT-HAND SIDE of a placeholder and
 * changes nothing else, in this file or any other. A real API that cannot keep an entry's meaning is a question for a
 * written security review, not an edit.
 *
 * Rules for this file (they are part of the tests):
 * - An entry hands a value over or makes one call. Nothing here decides an outcome a test asserts.
 * - No entry reads or writes a pin, a kept offer or the served instance.
 */
internal object SetupCardPinnedSeam {
    /**
     * PLACEHOLDER.
     * MEANING: what `SetupResume.finish` answers on a device that holds a pin record for the session's origin (in force,
     *   forked or damaged) while the served instance has no card: a refusal, answered with nothing signed or sent.
     * NOW: `Reauthed.Refused(SetupResume.SETUP_DONE)`, which finish answers today only on its stored-card branch.
     * MUST BECOME: the same, or `Reauthed.Refused(<the named code the change adds>)`; then [operatorAnswer] and
     *   [entryAnswer] name what the two engine roads make of that code.
     */
    val refusedHere: Reauthed<String> = Reauthed.Refused(SetupResume.SETUP_DONE)

    /**
     * PLACEHOLDER.
     * MEANING: what `SetupResume.due` answers on that same device: "Finish setting up this server" is not offered.
     * NOW: `SetupDue.No`.
     * MUST BECOME: the same (a new "pinned here" value of SetupDue is allowed only if no screen offers the prompt on it).
     */
    val dueHere: SetupDue = SetupDue.No

    /**
     * PLACEHOLDER.
     * MEANING: the operator console's "Finish setting up this server" (`OperatorApi.finishServerSetup`) on that device.
     * NOW: `OperatorResult.SETUP_ALREADY_DONE` (what it maps `setup_done` to).
     * MUST BECOME: the result the engine maps [refusedHere] to; never DONE, CARD_REFUSED or CARD_MOVED_ON.
     */
    val operatorAnswer: OperatorResult = OperatorResult.SETUP_ALREADY_DONE

    /**
     * PLACEHOLDER.
     * MEANING: the server setup screen's "Try again" after NOT_UPLOADED (`EntryApi.retryServerSetup`) on that device.
     * NOW: `ServerResult.SETUP_ALREADY_DONE` (what it maps `setup_done` to).
     * MUST BECOME: the result the engine maps [refusedHere] to; never DONE or CARD_NOT_ACCEPTED.
     */
    val entryAnswer: ServerResult = ServerResult.SETUP_ALREADY_DONE

    /**
     * PLACEHOLDER.
     * MEANING: a SetupResume for [session] over [client], signing with [crypto], reading this device's pins from [trust]
     *   and its kept offers from [state], proving the password through [reauth].
     * NOW: today's constructor.
     * MUST BECOME: the real constructor or factory with the same inputs; nothing may be added that reads the pin for it.
     */
    fun resume(
        session: EstablishedSession, client: WireClient, crypto: CryptoProvider, state: DeviceState, trust: InstanceTrust, reauth: Reauth, clock: () -> Long,
    ): SetupResume = SetupResume(session, client, crypto, state, trust, reauth, clock)

    /**
     * PLACEHOLDER.
     * MEANING: the one re-authentication for [email] at [server]'s origin as the existing SetupResume tests build it:
     *   the password turned into the current auth key against the server's prelogin answer, the gate given one pin for
     *   the origin, so that the proof itself never decides these tests.
     * NOW: the `deriveCurrentAuthKey` form of SetupResumeTest.
     * MUST BECOME: the form SetupResumeTest uses at the revision (the signing sign-in replaces it with a proof).
     */
    fun reauthFor(crypto: CryptoProvider, server: FakeInstance, email: String): Reauth = Reauth(object : ReauthSession {
        override val origin = server.origin
        override val emailNorm = email
        override suspend fun deriveCurrentAuthKey(password: CharArray): String? {
            val p = (server.call(WireRoute.PRELOGIN, bodyJson = WireJson.json.encodeToString(PreloginRequest.serializer(), PreloginRequest(emailNorm)),
                decode = { WireJson.json.decodeFromString(PreloginResponse.serializer(), it) }) as WireResult.Ok).value
            val k = PasswordKeys.derive(crypto, password.copyOf(), Bytes.fromB64(p.kdfSalt), p.kdfParams, served = true) ?: return null
            return k.authKeyB64.also { k.wipe() }
        }
    }) { listOf(GatePin(server.origin, PinRoot.TRUST_GATE)) }

    /**
     * PLACEHOLDER.
     * MEANING: a desktop app over [transport] and [state], whose engine signs with [crypto] (so a spy sees every
     *   signature), at the time [clock] gives; not started.
     * NOW: the AppEngine construction of EngineServerSetupTest.
     * MUST BECOME: the construction EngineServerSetupTest uses at the revision.
     */
    fun desktopApp(transport: WireTransport, state: MemoryDeviceState, crypto: CryptoProvider, clock: () -> Long): EngineDesktopAppApi =
        EngineDesktopAppApi(
            AppEngine(AppPlatform.LINUX, "Desk", transport, state, MemoryDeviceState(), crypto, clock, baked = null, storeBuild = false, stores = null,
                main = Dispatchers.Unconfined, work = Dispatchers.Unconfined),
        )

    /**
     * PLACEHOLDER.
     * MEANING: the source file that holds "Finish setting up this server", relative to the repository root.
     * NOW: core's SetupResume.kt.
     * MUST BECOME: its path, if it moves.
     */
    const val SOURCE: String = "core/src/commonMain/kotlin/io/silencelen/andvari/core/client/onboard/SetupResume.kt"

    /**
     * PLACEHOLDER.
     * MEANING: the start of the function that signs and uploads card 0 ([FINISH]) and of the function that reads the
     *   values card 0 is signed from ([VALUES]), as written in [SOURCE].
     * NOW: `fun finish(` and `fun values(`.
     * MUST BECOME: their names, if renamed.
     */
    const val FINISH: String = "fun finish("
    const val VALUES: String = "fun values("
}
