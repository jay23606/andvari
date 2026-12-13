package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.KitScreen
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.RecoveryChangeResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineDesktopAppApi
import io.silencelen.andvari.core.client.JsonDeviceState
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface as SkiaSurface
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pictures of the recovery kit's steps in the desktop's window, light and dark, over the shared code's REAL
 * implementation ([EngineDesktopAppApi] over [AppEngine], on this computer's stores in a temporary directory) and the
 * shared code's own test server ([FakeInstance]), as [RealEngineKitTest] walks them: the fake app interface never comes
 * back to a check after a lock.
 *
 * Every test run draws them under `app-desktop/build/desktop-screens/kit/`, named `<scene>-<theme>.png`, each with
 * `<name>.lines.tsv` beside it listing every line of text in the picture (its top, then its text):
 * - the first kit's reveal, its check, the check after one wrong entry, the step that asks for the master password
 *   after the third wrong entry, the same step after a wrong master password, the new kit's reveal with its notice
 *   above it, and that new kit's check;
 * - a kit made in Settings (the vault open): its reveal, its check, and the same check back after a lock and an unlock
 *   with one wrong entry counted before the lock.
 */
class KitCheckPicturesTest {
    private val outDir = File(System.getProperty("andvari.screens.dir") ?: "build/desktop-screens", "kit")
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    private inline fun <reified T : EntryScreen> DesktopAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.phase} ${snapshot.entry}")

    private fun <R : IntentResult> TrustModel.done(intent: suspend DesktopAppApi.() -> R): R {
        var result: R? = null
        runBlocking { run(intent) { result = it }.join() }
        return assertNotNull(result, "the intent ended without a result: ${said.value?.text?.shown()}")
    }

    /** The kit on show: in the journey, or over the open vault. */
    private fun kitOnShow(api: DesktopAppApi): KitScreen? =
        (api.snapshot.entry as? EntryScreen.Kit)?.kit?.takeIf { api.snapshot.phase == AppPhase.ENTRY } ?: api.snapshot.account?.kit?.takeIf { api.snapshot.phase == AppPhase.UNLOCKED }

    /** One window over a new engine and a new test server, drawn in [mode]; [walk] moves it and draws it. */
    @OptIn(InternalComposeUiApi::class)
    private fun window(mode: ThemeMode, walk: KitWindow.() -> Unit) {
        val server = FakeInstance(crypto)
        val transport = BearerTransport(mapOf(server.origin to server))
        val dir = java.nio.file.Files.createTempDirectory("andvari-kitpictures").toFile()
        val home = DesktopHome(dir, NoKeyStore, log = {}, keyStorePause = {})
        val api = EngineDesktopAppApi(
            AppEngine(
                platform = TrustSeam.desktopPlatform(), deviceName = "test", transport = transport,
                state = JsonDeviceState(home.stateFile()), secure = JsonDeviceState(home.secureFile), requestStore = JsonDeviceState(home.requestFile),
                crypto = crypto, clock = { server.now }, baked = null, storeBuild = false, stores = null,
                main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = home.cacheFiles, contentStores = home.content.stores, keepsAtRest = home::keepsAtRest,
            ),
        )
        val faults = ArrayList<String>()
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, faultLog = { faults += it })
        val owners = LinkedHashSet<SemanticsOwner>()
        val platform = object : PlatformContext by PlatformContext.Empty {
            override val semanticsOwnerListener: PlatformContext.SemanticsOwnerListener = object : PlatformContext.SemanticsOwnerListener {
                override fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) {
                    owners += semanticsOwner
                }

                override fun onSemanticsOwnerRemoved(semanticsOwner: SemanticsOwner) {
                    owners -= semanticsOwner
                }

                override fun onSemanticsChange(semanticsOwner: SemanticsOwner) {}

                override fun onLayoutChange(semanticsOwner: SemanticsOwner, semanticsNodeId: Int) {}
            }
        }
        val scene = CanvasLayersComposeScene(
            Density(1f), LayoutDirection.Ltr, IntSize(WIDTH, HEIGHT), Dispatchers.Unconfined,
            object : ComposeSceneContext {
                override val platformContext: PlatformContext = platform
            },
            {},
        )
        try {
            m.start()
            m.onSnapshot(api.snapshot)
            scene.setContent { AndvariDesktopTheme(mode) { Surface { Column(Modifier.fillMaxSize()) { TrustApp(m, null, "log") } } } }
            val surface = SkiaSurface.makeRasterN32Premul(WIDTH, HEIGHT)
            var t = 0L
            fun frames() = repeat(4) {
                t += 50_000_000L
                surface.canvas.clear(0)
                scene.render(surface.canvas.asComposeCanvas(), t)
            }
            fun shownNow(): List<Pair<Int, String>> = owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                .filter { it.boundsInRoot.let { b -> b.width > 0f && b.height > 0f && b.top < HEIGHT && b.bottom > 0f } }
                .mapNotNull { n -> textOf(n)?.let { n.boundsInRoot.top.toInt() to it } }
                .sortedBy { it.first }
            val w = KitWindow(
                server, api, m, mode.storeValue,
                // The walk's steps change the model outside the scene: the model takes the snapshot as a draw does, then
                // the window is drawn until the step's screen is on show.
                settled = { what, ready ->
                    m.onSnapshot(api.snapshot)
                    Settle.screen(what, ::frames, { shownNow().map { it.second } }, { scene.hasInvalidations() }, ready)
                },
            ) { name ->
                m.onSnapshot(api.snapshot)
                frames()
                outDir.mkdirs()
                File(outDir, "$name.png").writeBytes(assertNotNull(surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)).bytes)
                val lines = shownNow()
                File(outDir, "$name.lines.tsv").writeText(lines.joinToString("") { (top, text) -> "$top\t${text.replace('\n', ' ')}\n" })
                lines.map { it.second }
            }
            w.walk()
            assertEquals(emptyList(), faults, "nothing went wrong on the way")
        } finally {
            scene.close()
            api.close()
        }
    }

    /** A window being walked: [draw] writes `<name>-<theme>.png` and gives the lines drawn. */
    private inner class KitWindow(
        val server: FakeInstance,
        val api: EngineDesktopAppApi,
        val m: TrustModel,
        val theme: String,
        private val settled: (String, (List<String>) -> Boolean) -> Unit,
        private val drawn: (String) -> List<String>,
    ) {
        fun draw(name: String): List<String> = drawn("$name-$theme")

        /** Waits, as [Settle.screen] does, until the window draws the step just taken: until [ready] holds of its lines. */
        fun settle(what: String, ready: (List<String>) -> Boolean) = settled("$theme: $what", ready)

        /** The check's first group field, as the window labels it. */
        fun firstGroupField(): String = UiText.ph(Placeholder.KIT_GROUP_FIELD, kit().groupsToType.first().toString()).shown()

        /** The kit's reveal is on show: its keep-private line is drawn, which no other step draws. */
        fun onReveal(lines: List<String>): Boolean = UiText.of(CopyKey.KIT_KEEP_PRIVATE).shown() in lines

        /** The kit's check is on show: its first group field is drawn. */
        fun onCheck(lines: List<String>): Boolean = firstGroupField().let { f -> lines.any { it.startsWith(f) } }

        /** Ada signs up on the test server; her first kit is on its reveal. */
        fun signUp() {
            m.act { entry.openOwnServer(at()) }
            assertEquals(ServerResult.DONE, m.done { entry.submitServerAddress(at(), "h.example") })
            assertEquals(ServerResult.DONE, m.done { entry.confirmTrustGate(at()) })
            assertEquals(ServerResult.DONE, m.done { entry.createAccountHere(at()) })
            assertEquals(SignUpStartResult.DONE, m.done { entry.startSignUp(at(), "ada@example.com", true) })
            assertEquals(CodeResult.DONE, m.done { entry.verifySignUpCode(at(), server.codes.getValue("ada@example.com")) })
            assertEquals(CreateAccountResult.DONE, m.done { entry.createAccount(at(), NewAccountInput("", "Ada", strong, true)) })
            m.onSnapshot(api.snapshot)
        }

        fun kit(): KitScreen = assertNotNull(kitOnShow(api), "a kit on show: ${api.snapshot.phase} ${api.snapshot.entry}")

        fun toCheck(): KitScreen {
            m.act { kit.proceedToConfirm(kit()) }
            m.onSnapshot(api.snapshot)
            return kit().also { assertEquals(KitStep.CONFIRM, it.step) }
        }

        fun wrong(round: Int) {
            val at = kit()
            assertEquals(KitConfirmResult.MISMATCH, m.done { kit.confirmKit(at, at.groupsToType.map { "Zz" + round + "q" + it }) })
            m.onSnapshot(api.snapshot)
        }
    }

    /**
     * The first kit: its reveal, its check, the check after one wrong entry, the master password asked after the third
     * (and again after a wrong one), the new kit's reveal with its notice above the kit, and the new kit's check, where the notice is gone.
     */
    @Test
    fun theFirstKitThroughThreeWrongEntriesToTheNewKitLightAndDark() {
        for (mode in listOf(ThemeMode.Light, ThemeMode.Dark)) window(mode) {
            signUp()
            assertEquals(KitStep.REVEAL, kit().step)
            settle("the first kit's reveal") { onReveal(it) }
            draw("1-kit-reveal")
            toCheck()
            settle("the first kit's check") { onCheck(it) }
            draw("2-kit-check")
            wrong(1)
            assertEquals(1, kit().failedTries)
            val tries = UiText.ph(Placeholder.KIT_FAILED_TRIES, "1").shown()
            val wrongLine = UiText.ph(Placeholder.KIT_WRONG_ENTRY).shown()
            val generic = UiText.ph(Placeholder.REFUSAL).shown()
            settle("the check after one wrong entry") { tries in it }
            val oneWrong = draw("2-kit-check-one-wrong")
            assertTrue(oneWrong.any { it == tries }, "the tries line after one wrong entry")
            assertTrue(oneWrong.any { it == wrongLine }, "the wrong entry's own line after one wrong entry")
            assertTrue(oneWrong.none { it == generic }, "no generic failure line after one wrong entry")
            val firstField = UiText.ph(Placeholder.KIT_GROUP_FIELD, kit().groupsToType.first().toString()).shown()
            val fieldAt = oneWrong.indexOfFirst { it.startsWith(firstField) }
            assertTrue(oneWrong.indexOf(tries) < oneWrong.indexOf(wrongLine) && oneWrong.indexOf(wrongLine) < fieldAt, "the line under the tries line, above the fields: $oneWrong")
            wrong(2)
            wrong(3)
            val void = kit()
            assertEquals(KitStep.NOT_MADE, void.step)
            assertTrue(void.checkFailed)
            settle("the password step after the third wrong entry") { UiText.ph(Placeholder.KIT_RETRY).shown() in it }
            assertTrue(draw("5-kit-three-wrong-password").none { it == wrongLine || it == generic }, "no wrong entry line and no failure line on the password step")
            // A wrong master password on that step: its own line, and still no kit.
            assertEquals(KitConfirmResult.WRONG_PASSWORD, m.done { kit.retryKit(void, "pw-no") })
            m.onSnapshot(api.snapshot)
            assertEquals(KitStep.NOT_MADE, kit().step)
            val wrongPw = UiText.ph(Placeholder.KIT_NEW_WRONG_PASSWORD).shown()
            settle("the wrong master password's line") { wrongPw in it }
            val newWrongPw = draw("5-kit-new-wrong-password")
            assertTrue(newWrongPw.any { it == wrongPw }, "the wrong master password's line on the password step")
            assertTrue(newWrongPw.none { it == UiText.ph(Placeholder.DISMISS).shown() }, "a line, with no panel to close: $newWrongPw")
            val pwField = newWrongPw.indexOfFirst { it.startsWith(UiText.ph(Placeholder.PASSWORD_FIELD).shown()) }
            assertTrue(pwField in 0 until newWrongPw.indexOf(wrongPw), "the line under the field: $newWrongPw")
            assertEquals(KitConfirmResult.DONE, m.done { kit.retryKit(kit(), strong) })
            m.onSnapshot(api.snapshot)
            val next = kit()
            assertEquals(KitStep.REVEAL, next.step)
            assertEquals(CopyKey.KIT_NEW_AFTER_THREE_WRONG, next.earlierKitVoidLine)
            val notice = UiText.of(CopyKey.KIT_NEW_AFTER_THREE_WRONG).shown()
            settle("the new kit's reveal with its notice") { onReveal(it) && notice in it }
            assertTrue(draw("4-kit-new-after-three-wrong").any { it == notice }, "the notice above the new kit")
            toCheck()
            settle("the new kit's check") { onCheck(it) && notice !in it }
            assertTrue(draw("4-kit-new-after-three-wrong-check").none { it == notice }, "the notice does not follow to the check")
        }
    }

    /**
     * A kit made in Settings with the vault open: its reveal and its check; one wrong entry, a lock and an unlock bring
     * the same check back, before the vault, with the resumed line as its title and the wrong entry still counted.
     */
    @Test
    fun aSettingsKitAndItsCheckBackAfterALockLightAndDark() {
        for (mode in listOf(ThemeMode.Light, ThemeMode.Dark)) window(mode) {
            signUp()
            val doc = assertNotNull(api.kit.kitDocument(kit()))
            val check = toCheck()
            assertEquals(KitConfirmResult.DONE, m.done { kit.confirmKit(check, check.groupsToType.map { doc.groups[it - 1] }) })
            m.onSnapshot(api.snapshot)
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
            assertEquals(RecoveryChangeResult.DONE, m.done { recovery.makeKit(strong) })
            m.onSnapshot(api.snapshot)
            assertEquals(KitStep.REVEAL, kit().step)
            settle("the Settings kit's reveal") { onReveal(it) }
            draw("6-settings-kit-reveal")
            toCheck()
            settle("the Settings kit's check") { onCheck(it) }
            draw("6-settings-kit-check")
            wrong(1)
            m.lockNow()
            m.onSnapshot(api.snapshot)
            assertEquals(AppPhase.LOCKED, api.snapshot.phase)
            m.done { unlock(assertNotNull(snapshot.locked), strong) }
            m.onSnapshot(api.snapshot)
            assertEquals(AppPhase.ENTRY, api.snapshot.phase)
            val back = kit()
            assertEquals(KitStep.CONFIRM, back.step)
            assertEquals(CopyKey.KIT_CHECK_RESUMED, back.resumedLine)
            assertEquals(1, back.failedTries)
            assertNull(back.earlierKitVoidLine)
            val title = UiText.of(CopyKey.KIT_CHECK_RESUMED).shown()
            settle("the check back after the unlock") { title in it }
            assertTrue(draw("3-kit-check-resumed").any { it == title }, "the resumed line is drawn")
        }
    }

    private companion object {
        const val WIDTH = 1600
        const val HEIGHT = 1000
    }

    private fun textOf(n: SemanticsNode): String? =
        (n.config.getOrNull(SemanticsProperties.Text).orEmpty() + listOfNotNull(n.config.getOrNull(SemanticsProperties.EditableText)))
            .joinToString(" ") { it.text }.takeIf { it.isNotBlank() }
}
