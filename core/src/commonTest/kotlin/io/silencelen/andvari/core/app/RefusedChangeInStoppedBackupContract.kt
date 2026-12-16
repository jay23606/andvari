package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.engine.RestoredStopRig
import io.silencelen.andvari.core.app.engine.answerTheAskForSetup
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.app.engine.RestoredStopRig.writeMark
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * What the backup file holds of a change the server refused, which the device set aside for a later pull to judge it:
 * over a copy stopped at a jump of the server's change counter, which makes no pull, the
 * file holds the change as the version of the item that the change carries, so that what the person made and the server
 * does not have is in the file the person makes before the copy's end. A copy that is not stopped is unchanged: its file
 * holds the items as the server last served them. Run against the engine and against the stand-in engine the screens'
 * tests run on, so that the two cannot drift apart; the cases read only what the app interface hands a screen.
 */
abstract class RefusedChangeInStoppedBackupContract {
    /** A phone's app at an unlocked copy that holds "Bank" and is not stopped, with the hooks a case needs that no screen has. */
    protected abstract class Bed {
        abstract val app: AppApi

        /** The item [name] is changed to the login [newName]; the server refuses the change, and it waits, set aside. */
        abstract suspend fun editRefused(name: String, newName: String)

        /** A new login [name] is saved; the server refuses it, and it waits, set aside. */
        abstract suspend fun newRefused(name: String)

        /** The copy stops at a jump of the server's change counter, and is open. */
        abstract suspend fun stop()

        /** The yes that an export's own ask needs on this app, through its real answer path; nothing where exports ask nothing. */
        open fun answerTheExportsAsk() {}
    }

    protected abstract suspend fun openCopy(): Bed

    private val crypto = createCryptoProvider()
    private val passphrase = "correct horse battery staple"

    /** A backup file made on the open copy, opened again: its items' names, in order. */
    private suspend fun Bed.backupNames(): List<String> {
        val c = assertNotNull(app.content)
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP))
        answerTheExportsAsk()
        val file = assertNotNull(c.backupFile(passphrase, passphrase), "the backup file is made")
        c.closeExport()
        return Backup.open(crypto, passphrase, file.bytes).payload.items.map { it.doc.name }.sorted()
    }

    /**
     * A refused change of an item, over a stopped copy: the file holds the item as the change carries it, once, and not
     * the server's version. The twin, in the same bed first: before the stop, the file holds the server's version.
     */
    @Test fun aStoppedCopysBackupHoldsARefusedEditAsTheChangeCarriesIt() = runBlocking<Unit> {
        val b = openCopy()
        b.editRefused("Bank", "Bank at home")
        assertEquals(listOf("Bank"), b.backupNames(), "twin: before the stop, the server's version")
        b.stop()
        assertEquals(listOf("Bank at home"), b.backupNames(), "the refused change, as the version it carries")
    }

    /**
     * A refused new item, over a stopped copy: one more item of the file. The twin, in the same bed first: before the
     * stop, the file holds "Bank" alone.
     */
    @Test fun aStoppedCopysBackupHoldsARefusedNewItem() = runBlocking<Unit> {
        val b = openCopy()
        b.newRefused("Shop")
        assertEquals(listOf("Bank"), b.backupNames(), "twin: before the stop, Bank alone")
        b.stop()
        assertEquals(listOf("Bank", "Shop"), b.backupNames(), "the refused new item is in the file")
    }

    /**
     * A copy that is not stopped is unchanged: with a refused change of an item and a refused new item set aside, its file
     * holds the items as the server last served them.
     */
    @Test fun aCopyNotStoppedKeepsRefusedChangesOutOfItsBackup() = runBlocking<Unit> {
        val b = openCopy()
        b.editRefused("Bank", "Bank at home")
        b.newRefused("Shop")
        assertTrue(assertNotNull(b.app.content).state.items.none { it.name == "Shop" }, "the refused new item is not on show")
        assertEquals(listOf("Bank"), b.backupNames())
    }
}

/** [RefusedChangeInStoppedBackupContract] on the engine, over [RestoredStopRig]. */
class RefusedChangeInStoppedBackupOnEngineTest : RefusedChangeInStoppedBackupContract() {
    private val crypto = createCryptoProvider()

    override suspend fun openCopy(): Bed {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        return object : Bed() {
            override val app: AppApi get() = e.app

            override fun answerTheExportsAsk() = e.app.answerTheAskForSetup(RestoredStopRig.STRONG)

            /**
             * Every push denied, and from then on no answer to a pull (the one that would judge the denial among them, and
             * the one an export makes first): the change stays set aside, and a copy not stopped exports as offline.
             */
            private suspend fun refused(save: suspend () -> Unit) {
                e.server.denyPushes = true
                e.server.override[WireRoute.SYNC] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                save()
                e.server.denyPushes = false
            }

            override suspend fun editRefused(name: String, newName: String) = refused {
                val c = assertNotNull(e.app.content)
                val id = c.state.items.single { it.name == name }.itemId
                c.saveLogin(id, login(newName), null)
            }

            override suspend fun newRefused(name: String) = refused {
                assertNotNull(e.app.content).saveLogin(null, login(name), null)
            }

            override suspend fun stop() {
                e.app.lock()
                e.writeMark()
                e.unlock()
                assertTrue(assertNotNull(e.app.vault).items.stoppedAtJump, "stopped")
            }
        }
    }
}

/** [RefusedChangeInStoppedBackupContract] on the stand-in engine ([FakeAppApi]), as the screens' tests drive it. */
class RefusedChangeInStoppedBackupOnFakeTest : RefusedChangeInStoppedBackupContract() {
    override suspend fun openCopy(): Bed {
        val f: FakeAppApi = FakeScenes.at(FakeScene.VAULTS)
        val content = assertNotNull(f.fakeContent)
        content.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw-Bank", "https://Bank.test")
        fun doc(name: String) = ItemDoc(type = "login", name = name, login = LoginData(username = "me", password = "pw-$name", uris = listOf("https://$name.test")))
        return object : Bed() {
            override val app: AppApi get() = f

            override suspend fun editRefused(name: String, newName: String) {
                val id = assertNotNull(f.content).state.items.single { it.name == name }.itemId
                content.changeRefused(FakeVaultContent.PERSONAL_VAULT_ID, id, doc(newName))
            }

            override suspend fun newRefused(name: String) {
                content.changeRefused(FakeVaultContent.PERSONAL_VAULT_ID, null, doc(name))
            }

            override suspend fun stop() = f.script.jumpStopsTheCopy()
        }
    }
}
