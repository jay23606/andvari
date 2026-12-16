package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.boundedProbe
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * An end of a vault completes whatever the vault's close throws: the app's own steps after the close (the keeper's lock
 * or sign-out, the phase, what is published) all run, and the close's throw reaches the caller once, after them. When
 * nothing throws, a lock and a sign-out behave as they always did.
 */
class EngineVaultEndCompletesTest {
    private val crypto = createCryptoProvider()

    /** The platform's consent to keep a copy at rest throws when it is read (a settings file that cannot be read). */
    @Volatile
    private var consentThrows = false

    /** The rig's cache files, whose opened caches can be made to throw at their close. */
    private class ClosingFiles(private val inner: RestoredStopRig.Files) : VaultCacheFiles by inner {
        @Volatile
        var closeThrows = false

        override fun open(fileName: String, userId: String): VaultCache {
            val cache = inner.open(fileName, userId)
            return object : VaultCache by cache {
                override fun close() {
                    if (closeThrows) throw IllegalStateException(CACHE_FAULT)
                    cache.close()
                }
            }
        }
    }

    private fun env(): Pair<RestoredStopRig.Env, ClosingFiles> {
        val instance = FakeInstance(crypto)
        val server = RestoredStopRig.Server(instance)
        val files = RestoredStopRig.Files()
        val closing = ClosingFiles(files)
        val state = MemoryDeviceState()
        val secure = MemoryDeviceState()
        val records = RestoredStopRig.Records()
        val queue = InMemorySaveQueue()
        val consent = RestoredStopRig.Consent()
        val engine = AppEngine(AppPlatform.ANDROID, "Device", BearerTransport(mapOf(instance.origin to server)), state, secure, crypto,
            { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = closing, keepsAtRest = { if (consentThrows) throw IllegalStateException(CONSENT_FAULT) else consent.on },
            contentStores = ContentStores(crypto, records, queue))
        val app = EngineAppApi(engine).also { it.start() }
        return RestoredStopRig.Env(instance, server, files, state, secure, records, queue, consent, app) to closing
    }

    /** A copy at rest, synced, with a use recorded since the last flush: a lock's close then reads the consent. */
    private suspend fun openWithAUse(e: RestoredStopRig.Env): EngineVault {
        with(RestoredStopRig) { e.copyAtRest() }
        val v = assertNotNull(e.app.vault, "the vault is open")
        assertEquals(ActionResult.Ok, v.content.syncQuietly())
        val bank = v.content.state.items.single { it.name == "Bank" }.itemId
        e.app.pickForAFillForSetup(bank, RestoredStopRig.STRONG)
        assertNotNull(v.content.fillCredential(bank), "a use is recorded")
        return v
    }

    /** The app's lock while the consent cannot be read, so that the vault's close throws: the throw it reached the caller with. */
    private fun lockWhoseCloseThrows(e: RestoredStopRig.Env): IllegalStateException {
        consentThrows = true
        try {
            return assertFailsWith<IllegalStateException> { e.app.lock() }
        } finally {
            consentThrows = false
        }
    }

    private fun stateOf(e: RestoredStopRig.Env): Pair<Map<String, String?>, Map<String, String?>> =
        e.state.keys().associateWith { e.state.get(it) } to e.secure.keys().associateWith { e.secure.get(it) }

    @Test fun aLockWhoseCloseThrowsStillLocksTheKeeperShowsLockedAndThrowsOnce() = boundedProbe {
        val (e, _) = env()
        val v = openWithAUse(e)
        val open = assertNotNull(e.app.keeper.established, "a session is open")
        val thrown = lockWhoseCloseThrows(e)
        assertEquals(CONSENT_FAULT, thrown.message)
        assertTrue(v.closed, "the vault is closed")
        assertNull(e.app.vault, "the engine holds no vault")
        assertEquals(AppPhase.LOCKED, e.app.phase, "the engine's phase is locked")
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase, "the app shows locked")
        assertNotNull(e.app.snapshot.locked, "the lock screen is published")
        assertNull(e.app.keeper.established, "the keeper holds no open session")
        assertTrue(open.account.isWiped, "the account keys are wiped from memory")
        assertNotNull(e.app.keeper.session, "the session stays kept for the unlock")
    }

    @Test fun aSignOutWhoseCloseThrowsStillSignsOutDeletesTheCopyAndShowsTheFirstScreen() = boundedProbe {
        val (e, files) = env()
        with(RestoredStopRig) { e.copyAtRest() }
        val v = assertNotNull(e.app.vault)
        val name = with(RestoredStopRig) { e.cacheName() }
        val open = assertNotNull(e.app.keeper.established)
        assertNotNull(e.files.caches[name], "the copy is at rest before the sign-out")
        files.closeThrows = true
        val thrown = try {
            assertFailsWith<IllegalStateException> { e.app.signOut() }
        } finally {
            files.closeThrows = false
        }
        assertEquals(CACHE_FAULT, thrown.message)
        assertTrue(v.closed, "the vault is closed")
        assertNull(e.app.vault, "the engine holds no vault")
        assertNull(e.app.keeper.session, "the keeper is signed out")
        assertNull(e.app.keeper.established, "the keeper holds no open session")
        assertTrue(open.account.isWiped, "the account keys are wiped from memory")
        assertNull(e.files.caches[name], "the device's copy went with the sign-out")
        assertTrue(name in e.files.deleted, "the copy's file was deleted")
        assertEquals(AppPhase.ENTRY, e.app.phase, "the engine's phase is the first screen's")
        assertEquals(AppPhase.ENTRY, e.app.snapshot.phase, "the app shows the first screen")
        assertFalse(e.app.snapshot.busy, "nothing is left busy")
    }

    @Test fun theAppsCloseWhoseVaultCloseThrowsStillLocksTheKeeper() = boundedProbe {
        val (e, files) = env()
        with(RestoredStopRig) { e.copyAtRest() }
        val v = assertNotNull(e.app.vault)
        val open = assertNotNull(e.app.keeper.established)
        files.closeThrows = true
        val thrown = try {
            assertFailsWith<IllegalStateException> { e.app.close() }
        } finally {
            files.closeThrows = false
        }
        assertEquals(CACHE_FAULT, thrown.message)
        assertTrue(v.closed, "the vault is closed")
        assertNull(e.app.vault, "the engine holds no vault")
        assertNull(e.app.keeper.established, "the keeper holds no open session")
        assertTrue(open.account.isWiped, "the account keys are wiped from memory")
    }

    @Test fun aSecondLockAfterALockWhoseCloseThrewThrowsNothingAndChangesNothing() = boundedProbe {
        val (e, _) = env()
        openWithAUse(e)
        lockWhoseCloseThrows(e)
        val shown = e.app.snapshot
        val kept = stateOf(e)
        consentThrows = true
        try {
            e.app.lock()
        } finally {
            consentThrows = false
        }
        assertSame(shown, e.app.snapshot, "nothing new is published")
        assertEquals(AppPhase.LOCKED, e.app.phase)
        assertNull(e.app.vault)
        assertEquals(kept, stateOf(e), "nothing kept on the device changed")
    }

    @Test fun anUnlockAfterALockWhoseCloseThrewOpensANewVaultThatWorks() = boundedProbe {
        val (e, _) = env()
        val old = openWithAUse(e)
        lockWhoseCloseThrows(e)
        with(RestoredStopRig) { e.unlock() }
        assertEquals(AppPhase.UNLOCKED, e.app.snapshot.phase)
        val v = assertNotNull(e.app.vault, "a vault is open")
        assertTrue(v !== old, "the unlock opened a new vault")
        assertFalse(v.closed, "the new vault is open")
        assertTrue(old.closed, "the closed vault stays closed")
        val c = assertNotNull(e.app.content)
        assertSame(v.content, c, "the app's content is the new vault's")
        assertEquals(ActionResult.Ok, c.saveLogin(null, RestoredStopRig.login("Mail"), null))
        assertEquals(ActionResult.Ok, c.syncQuietly())
        assertEquals(setOf("Bank", "Mail"), c.state.items.map { it.name }.toSet())
    }

    @Test fun whatWaitedToBeSentAtALockWhoseCloseThrewIsStillKeptAndSentLater() = boundedProbe {
        val (e, _) = env()
        val v = openWithAUse(e)
        e.server.override[WireRoute.PUSH] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        val saved = v.content.saveLogin(null, RestoredStopRig.login("Mail"), null)
        val waiting = v.queued().pending.map { it.mutationId }.toSet()
        assertTrue(waiting.isNotEmpty(), "the save waits to be sent ($saved)")
        lockWhoseCloseThrows(e)
        // The opening's own sending still finds no answer: what the new vault holds to send is read before anything goes.
        with(RestoredStopRig) { e.unlock() }
        val now = assertNotNull(e.app.vault)
        assertEquals(waiting, now.queued().pending.map { it.mutationId }.toSet(), "what waited is still kept")
        e.server.override.remove(WireRoute.PUSH)
        val c = assertNotNull(e.app.content)
        assertEquals(ActionResult.Ok, c.syncQuietly())
        assertTrue(now.queued().pending.isEmpty(), "what waited is sent")
        assertTrue(c.state.items.any { it.name == "Mail" }, "the save is in the vault")
    }

    @Test fun aLockAndASignOutWhoseCloseThrowsNothingBehaveAsBefore() = boundedProbe {
        val (e, _) = env()
        val v = openWithAUse(e)
        val open = assertNotNull(e.app.keeper.established)
        e.app.lock()
        assertTrue(v.closed)
        assertNull(e.app.vault)
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        assertNull(e.app.keeper.established)
        assertTrue(open.account.isWiped)
        with(RestoredStopRig) { e.unlock() }
        val name = with(RestoredStopRig) { e.cacheName() }
        assertEquals(io.silencelen.andvari.core.app.PlainResult.DONE, e.app.signOut())
        assertNull(e.app.vault)
        assertNull(e.app.keeper.session)
        assertNull(e.files.caches[name], "the device's copy went with the sign-out")
        assertEquals(AppPhase.ENTRY, e.app.snapshot.phase)
    }

    private companion object {
        const val CONSENT_FAULT = "the consent to keep a copy cannot be read now"
        const val CACHE_FAULT = "the cache file cannot be closed now"
    }
}
