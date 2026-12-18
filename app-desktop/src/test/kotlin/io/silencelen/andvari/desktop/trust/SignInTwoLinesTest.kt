package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier as ComposeModifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.KitScreen
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.io.File
import java.lang.reflect.Modifier
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface as SkiaSurface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Every screen that asks for the master password says whose password it is and where it goes in two quiet lines above
 * the field: the account's email, and the server's full address as this device holds it. The server's own name is not
 * shown there: it is the server's word about itself, and the address alone says where the password is sent. Each line
 * is drawn on its own and spoken with what it is ("Account, ..." and "Server, ..."), and the field, labelled
 * "Master password" alone, is described by both. A screen where the email is its own field shows the server line alone.
 * On the lock: the address is never cut and never decoded from its ASCII form, the email is drawn and spoken without
 * direction overrides, zero-width characters or line breaks, and both lines keep the contrast small text needs.
 */
class SignInTwoLinesTest {
    /** Who the screen asks for: the email it names (null where it names none), the address, and the server's own name. */
    private class Who(val email: String?, val origin: String, val name: String)

    /**
     * A window of [width] at [fontScale], light or [dark], that reads what it draws and what it says; with [app], the
     * screen stands on the app's own surface, as the app draws it.
     */
    @OptIn(InternalComposeUiApi::class)
    private class Window(width: Int, height: Int, fontScale: Float, dark: Boolean, app: Boolean, content: @Composable () -> Unit) {
        private val owners = LinkedHashSet<SemanticsOwner>()
        private var hidden: Set<SemanticsOwner> = emptySet()
        private val platform = object : PlatformContext by PlatformContext.Empty {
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
        private val scene = CanvasLayersComposeScene(
            Density(1f, fontScale), LayoutDirection.Ltr, IntSize(width, height), Dispatchers.Unconfined,
            object : ComposeSceneContext {
                override val platformContext: PlatformContext = platform
            },
            {},
        )
        private val surface = SkiaSurface.makeRasterN32Premul(width, height)
        private var t = 0L

        /** The theme's background and surface colours, as the screen was drawn. */
        var background: Color = Color.Unspecified
        var surfaceColour: Color = Color.Unspecified

        init {
            scene.setContent {
                CompositionLocalProvider(LocalFocusLog provides ArrayList()) {
                    AndvariDesktopTheme(if (dark) ThemeMode.Dark else ThemeMode.Light) {
                        background = MaterialTheme.colorScheme.background
                        surfaceColour = MaterialTheme.colorScheme.surface
                        if (app) Surface { Column(ComposeModifier.fillMaxSize()) { content() } } else content()
                    }
                }
            }
            frames()
        }

        fun frames() = repeat(6) {
            t += 50_000_000L
            surface.canvas.clear(0)
            scene.render(surface.canvas.asComposeCanvas(), t)
        }

        fun all(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap { all(it) }

        /** What is on show, without any layer that stood before [clickAndKeepWhatOpens]. */
        fun nodes(): List<SemanticsNode> = owners.filter { it !in hidden }.flatMap { all(it.unmergedRootSemanticsNode) }

        /** The person types [text] into the one field that does not hide what is typed (the email). */
        fun typeEmail(text: String) {
            val f = nodes().first { it.config.getOrNull(SemanticsActions.SetText) != null && it.config.getOrNull(SemanticsProperties.Password) == null }
            assertTrue(assertNotNull(f.config[SemanticsActions.SetText].action)(AnnotatedString(text)))
            frames()
        }

        /** The person clicks the control drawn with [words]; from then on only what that opens is read. */
        fun clickAndKeepWhatOpens(words: String) {
            val b = nodes().first { n -> n.config.getOrNull(SemanticsActions.OnClick) != null && texts(all(n)).any { words in it } }
            hidden = owners.toSet()
            assertTrue(assertNotNull(b.config[SemanticsActions.OnClick].action)())
            frames()
            assertTrue(nodes().isNotEmpty(), "the click opened a step of its own")
        }

        /** The text layout of the first drawn line that holds [part]. */
        fun layoutOf(part: String): TextLayoutResult {
            val n = nodes().firstOrNull { it.config.getOrNull(SemanticsActions.GetTextLayoutResult) != null && part in text(it).bare() }
            val out = ArrayList<TextLayoutResult>()
            assertTrue(assertNotNull(assertNotNull(n, "a drawn line holds $part: ${texts(nodes())}").config[SemanticsActions.GetTextLayoutResult].action)(out))
            return out.single()
        }

        /** Saves what is drawn as [name].png in [PICTURES]. */
        fun save(name: String) {
            PICTURES.mkdirs()
            File(PICTURES, "$name.png").writeBytes(assertNotNull(surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)).bytes)
        }

        fun close() = scene.close()
    }

    @Test
    fun theLockDrawsTheEmailAndTheOriginEachOnALineOfItsOwnAndNotTheServersName() = onLock { w, who ->
        assertLinesDrawn(w.nodes(), who, "lock")
        assertNoSelfNamedMark(w.nodes(), "lock")
    }

    @Test
    fun theLockSpeaksEachLineWithWhatItIs() = onLock { w, who -> assertLinesSpoken(w.nodes(), who, "lock") }

    @Test
    fun theLockFieldIsLabelledMasterPasswordAndDescribedByBothLines() = onLock { w, who -> assertFieldNamed(w.nodes(), who, "lock") }

    @Test
    fun aLockWithNoStoredEmailShowsTheServerLineAlone() = onLock(email = null) { w, who ->
        assertLinesDrawn(w.nodes(), who, "lock with no email")
        assertLinesSpoken(w.nodes(), who, "lock with no email")
        assertFieldNamed(w.nodes(), who, "lock with no email")
    }

    @Test
    fun theSignInDrawsTheOriginAloneBeforeAndAfterAnEmailIsTyped() = onSignIn { w, who ->
        assertLinesDrawn(w.nodes(), who, "sign-in, nothing typed")
        assertNoSelfNamedMark(w.nodes(), "sign-in, nothing typed")
        w.typeEmail(EMAIL)
        assertLinesDrawn(w.nodes(), who, "sign-in, an email typed")
        assertTrue(texts(w.nodes()).none { it == EMAIL }, "sign-in: the typed email is not drawn again above its own field: ${texts(w.nodes())}")
        assertNoSelfNamedMark(w.nodes(), "sign-in, an email typed")
    }

    @Test
    fun theSignInSpeaksTheServerLineAndNoAccountLine() = onSignIn { w, who ->
        w.typeEmail(EMAIL)
        assertLinesSpoken(w.nodes(), who, "sign-in")
    }

    @Test
    fun theSignInFieldIsLabelledMasterPasswordAndDescribedByTheTypedEmailAndTheOrigin() = onSignIn { w, who ->
        w.typeEmail(EMAIL)
        assertFieldNamed(w.nodes(), Who(EMAIL, who.origin, who.name), "sign-in")
    }

    @Test
    fun theSignedInPasswordFieldDrawsTheEmailAndTheOriginEachOnALineOfItsOwnAndNotTheServersName() =
        onSignedInField { w, who -> assertLinesDrawn(w.nodes(), who, "signed-in field") }

    @Test
    fun theSignedInPasswordFieldSpeaksEachLineWithWhatItIs() = onSignedInField { w, who -> assertLinesSpoken(w.nodes(), who, "signed-in field") }

    @Test
    fun theSignedInPasswordFieldIsLabelledMasterPasswordAndDescribedByBothLines() =
        onSignedInField { w, who -> assertFieldNamed(w.nodes(), who, "signed-in field") }

    @Test
    fun theKitPasswordStepDrawsTheEmailAndTheOriginEachOnALineOfItsOwnAndNotTheServersName() =
        onKitStep { w, who -> assertLinesDrawn(w.nodes(), who, "kit") }

    @Test
    fun theKitPasswordStepSpeaksEachLineWithWhatItIs() = onKitStep { w, who -> assertLinesSpoken(w.nodes(), who, "kit") }

    @Test
    fun theKitPasswordStepIsLabelledMasterPasswordAndDescribedByBothLines() = onKitStep { w, who -> assertFieldNamed(w.nodes(), who, "kit") }

    @Test
    fun theServerSetUpPasswordStepDrawsTheOriginOnALineOfItsOwnAndNotTheServersName() =
        onSetupStep { w, who -> assertLinesDrawn(w.nodes(), who, "server set-up step") }

    @Test
    fun theServerSetUpPasswordStepSpeaksEachLineWithWhatItIs() = onSetupStep { w, who -> assertLinesSpoken(w.nodes(), who, "server set-up step") }

    @Test
    fun theServerSetUpPasswordStepIsLabelledMasterPasswordAndDescribedByItsLines() =
        onSetupStep { w, who -> assertFieldNamed(w.nodes(), who, "server set-up step") }

    @Test
    fun theLockNeverCutsALongOriginAtTheNarrowestWindowOrALargeFont() {
        assertEquals(120, LONG_ORIGIN.length, "the long origin's length")
        for (scale in listOf(1f, 2f)) {
            onLock(origin = LONG_ORIGIN, width = NARROWEST, fontScale = scale) { w, _ ->
                val where = "lock at $NARROWEST wide, font x$scale"
                val l = w.layoutOf(LONG_ORIGIN)
                assertFalse(l.hasVisualOverflow, "$where: the origin's line overflows")
                for (i in 0 until l.lineCount) assertFalse(l.isLineEllipsized(i), "$where: line $i of the origin's line is ellipsized")
                assertEquals(l.layoutInput.text.length, l.getLineEnd(l.lineCount - 1), "$where: every character of the origin's line is laid out")
                assertTrue(l.size.width <= NARROWEST, "$where: the origin's line fits the window's width")
                val mono = l.layoutInput.style.fontFamily == FontFamily.Monospace ||
                    l.layoutInput.text.spanStyles.any { it.item.fontFamily == FontFamily.Monospace && it.end - it.start >= LONG_ORIGIN.length }
                assertTrue(mono, "$where: the origin is drawn in the fixed-width face")
            }
        }
        val twoLines = File(SOURCES + "TrustUi.kt").readText().substringAfter("internal fun TwoQuietLines(", "").substringBefore("@Composable")
        assertTrue(twoLines.contains("monospacedOrigin("), "the two lines draw the origin through monospacedOrigin")
        assertTrue(File(SOURCES + "AccountScreens.kt").readText().contains("TwoQuietLines(lockNaming(locked))"), "the lock draws the two lines")
    }

    @Test
    fun theLockShowsAPunycodeOriginExactlyAsHeldNeverDecoded() = onLock(origin = PUNYCODE_ORIGIN) { w, _ ->
        val drawn = texts(w.nodes())
        assertTrue(drawn.any { PUNYCODE_ORIGIN in it.bare() }, "lock: the punycode origin is drawn: $drawn")
        for (t in drawn + said(w.nodes())) {
            if (".example" in t) assertTrue(PUNYCODE_ORIGIN in t.bare(), "lock: the origin is shown and spoken in ASCII exactly as held: $t")
        }
    }

    @Test
    fun theLockDrawsAndSpeaksTheEmailWithoutOverridesZeroWidthCharactersOrLineBreaks() = onLock(email = DIRTY_EMAIL) { w, _ ->
        val drawn = texts(w.nodes())
        val said = said(w.nodes())
        assertTrue(drawn.any { DIRTY_EMAIL_TAIL in it.bare() }, "lock: the email is drawn: $drawn")
        assertTrue(said.any { it.startsWith("$ACCOUNT, ") && DIRTY_EMAIL_TAIL in it }, "lock: the email is spoken: $said")
        for (t in drawn) {
            val kept = t.withoutEmailWrapPoints()
            if (DIRTY_EMAIL_TAIL in kept.bare()) assertTrue(kept.none { it.code in DIRTY_CODES }, "lock: the drawn email holds no override, zero-width character or line break beyond its own wrap points: ${t.map { it.code }}")
        }
        for (t in said) {
            if (DIRTY_EMAIL_TAIL in t) assertTrue(t.none { it.code in DIRTY_CODES }, "lock: the spoken email holds no override, zero-width character or line break: ${t.map { it.code }}")
        }
    }

    @Test
    fun theLockLinesKeepTheContrastSmallTextNeedsInLightAndDark() {
        for (dark in listOf(false, true)) {
            onLock(dark = dark) { w, who ->
                for (part in listOfNotNull(who.origin, who.email)) {
                    val colour = w.layoutOf(part).layoutInput.style.color
                    assertTrue(colour.isSpecified, "the line with $part has its own colour")
                    for (bg in listOf(w.background, w.surfaceColour)) {
                        val ratio = contrast(colour.compositeOver(bg), bg)
                        assertTrue(ratio >= 4.5f, "${if (dark) "dark" else "light"}: the line with $part has $ratio:1 against $bg")
                    }
                }
            }
        }
    }

    @Test
    fun theSignInFieldIsDescribedByTheOriginAloneBeforeAnEmailIsTypedAndByBothAfter() = onSignIn { w, who ->
        assertFieldNamed(w.nodes(), who, "sign-in, nothing typed")
        w.typeEmail(EMAIL)
        assertFieldNamed(w.nodes(), Who(EMAIL, who.origin, who.name), "sign-in, an email typed")
    }

    @Test
    fun theLockEndsEachLineOfALookalikeOriginAfterASlashOrADotAndNeverAfterAHyphen() {
        val bad = ArrayList<String>()
        val firstLines = HashSet<String>()
        for (width in listOf(NARROWEST, 600)) {
            for (step in 0..20) {
                val scale = 1f + step * 0.1f
                onLock(origin = LOOKALIKE_ORIGIN, width = width, fontScale = scale) { w, _ ->
                    assertTrue("$SERVER, $LOOKALIKE_ORIGIN" in said(w.nodes()), "the origin is spoken exactly as held: ${said(w.nodes())}")
                    val l = w.layoutOf(LOOKALIKE_ORIGIN)
                    val drawn = l.layoutInput.text.text
                    val advance = l.getBoundingBox(drawn.indexOf("://") + 3).width
                    // Only where the scheme and the first label fit on one line, so no line has to break inside a label.
                    if (l.layoutInput.constraints.maxWidth >= (LOOKALIKE_ORIGIN.indexOf('.') + 1) * advance) {
                        val lines = (0 until l.lineCount).map { drawn.substring(l.getLineStart(it), l.getLineEnd(it)).bare().trimEnd() }
                        firstLines += lines.first()
                        val where = "$width wide, font x$scale, lines $lines"
                        if (lines.any { it.endsWith("-") }) bad += "$where: a line ends with a hyphen"
                        for (line in lines.dropLast(1)) {
                            val oneLongLabel = line.none { it == '/' || it == '.' }
                            if (!oneLongLabel && !line.endsWith("/") && !line.endsWith(".")) bad += "$where: the line '$line' ends inside a label"
                        }
                    }
                }
            }
        }
        assertTrue(bad.isEmpty(), bad.joinToString("\n"))
        for (first in listOf("https://andvari-pass.com.", "https://andvari-pass.com.evil-site.")) {
            assertTrue(first in firstLines, "some width draws the first line as $first: $firstLines")
        }
    }

    @Test
    fun theLockEndsEachLineOfALongEmailAfterAnAtAnUnderscoreOrADotAndNeverAfterAHyphen() {
        val bad = ArrayList<String>()
        var wrapped = 0
        for (width in listOf(NARROWEST, 600)) {
            for (step in 0..10) {
                val scale = 1f + step * 0.1f
                onLock(email = LONG_EMAIL, width = width, fontScale = scale) { w, who ->
                    assertLinesSpoken(w.nodes(), who, "lock, a long email")
                    assertFieldNamed(w.nodes(), who, "lock, a long email")
                    val l = w.layoutOf(LONG_EMAIL)
                    val drawn = l.layoutInput.text.text
                    // Only where the longest part, from the "@" to "company.", fits on one line, so no line has to break
                    // inside a part.
                    val longest = (drawn.indexOf('@') + 1 until drawn.indexOf("company.") + "company.".length).sumOf { l.getBoundingBox(it).width.toDouble() }
                    if (l.layoutInput.constraints.maxWidth >= longest) {
                        val lines = (0 until l.lineCount).map { drawn.substring(l.getLineStart(it), l.getLineEnd(it)).bare().trimEnd() }
                        if (lines.size > 1) wrapped++
                        val where = "$width wide, font x$scale, lines $lines"
                        if (lines.any { it.endsWith("-") }) bad += "$where: a line ends with a hyphen"
                        for (line in lines.dropLast(1)) {
                            val onePart = line.none { it == '@' || it == '_' || it == '.' }
                            if (!onePart && !line.endsWith("@") && !line.endsWith("_") && !line.endsWith(".")) bad += "$where: the line '$line' ends inside a part"
                        }
                    }
                }
            }
        }
        assertTrue(bad.isEmpty(), bad.joinToString("\n"))
        assertTrue(wrapped > 0, "some width and font size wraps the email")
    }

    @Test
    fun savesAPictureOfEachScreenInLightAndDarkAtTheAppsWindowAndTheNarrowest() {
        val saved = ArrayList<String>()
        for (dark in listOf(false, true)) {
            for (width in listOf(NORMAL_WIDTH, NARROWEST)) {
                val tail = "${if (dark) "dark" else "light"}-$width"
                fun Window.keep(screen: String) {
                    save("$screen-$tail")
                    saved += "$screen-$tail"
                }
                onLock(width = width, height = NORMAL_HEIGHT, dark = dark, app = true) { w, _ -> w.keep("lock") }
                onLock(email = null, width = width, height = NORMAL_HEIGHT, dark = dark, app = true) { w, _ -> w.keep("lock-no-email") }
                onSignIn(width, NORMAL_HEIGHT, dark, true) { w, _ ->
                    w.keep("sign-in")
                    w.typeEmail(EMAIL)
                    w.keep("sign-in-email-typed")
                }
                onSignedInField(width, NORMAL_HEIGHT, dark, true) { w, _ -> w.keep("settings-change-password-field") }
                onSetupStep(width, NORMAL_HEIGHT, dark, true) { w, _ -> w.keep("server-setup-password") }
                onKitStep(width, NORMAL_HEIGHT, dark, true) { w, _ -> w.keep("kit-password") }
            }
        }
        assertEquals(28, saved.toSet().size, "seven screens, light and dark, at two widths: $saved")
        for (name in saved) assertTrue(File(PICTURES, "$name.png").length() > 0, "$name.png is saved")
    }

    private fun at(scene: FakeScene): Pair<TrustModel, AppSnapshot> {
        val api = FakeScenes.desktopAt(scene)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        return m to api.snapshot
    }

    /** [base] held at [origin] under a server name that is not its address, one only the server vouches for. */
    private fun seeded(base: InstanceLabel, origin: String): InstanceLabel = rebuilt(base, "name" to NAME, "origin" to origin, "selfNamed" to true)

    private fun draw(
        width: Int,
        fontScale: Float,
        dark: Boolean,
        who: Who,
        check: (Window, Who) -> Unit,
        height: Int = 1600,
        app: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        val w = Window(width, height, fontScale, dark, app, content)
        try {
            check(w, who)
        } finally {
            w.close()
        }
    }

    private fun onLock(
        email: String? = EMAIL,
        origin: String = ORIGIN,
        width: Int = 600,
        fontScale: Float = 1f,
        dark: Boolean = false,
        height: Int = 1600,
        app: Boolean = false,
        check: (Window, Who) -> Unit,
    ) {
        val (m, s) = at(FakeScene.LOCKED)
        val locked = assertNotNull(s.locked)
        val shown = rebuilt(locked, "prompt" to rebuilt(locked.prompt, "email" to email, "instance" to seeded(locked.prompt.instance, origin)))
        val snapshot = rebuilt(s, "locked" to shown)
        draw(width, fontScale, dark, Who(email, origin, NAME), check, height, app) { LockScreen(m, snapshot, shown) }
    }

    private fun onSignIn(width: Int = 600, height: Int = 1600, dark: Boolean = false, app: Boolean = false, check: (Window, Who) -> Unit) {
        val (m, s) = at(FakeScene.SIGN_IN)
        val screen = assertIs<EntryScreen.SignIn>(s.entry)
        val label = screen.prompt.instance
        heldAsSelfNamed(label)
        val who = Who(null, label.origin, label.name)
        assertTrue(who.name.isNotBlank() && who.name != who.origin, "the server's name is not its address")
        draw(width, 1f, dark, who, check, height, app) { SignInScreen(m, s, screen) }
    }

    /**
     * The shared code's own [label], as its sign-in screen holds it, named [NAME] by nobody but the server (as a server
     * reached through the trust gate is): that screen cannot be copied, so the label it holds is changed where it is.
     */
    private fun heldAsSelfNamed(label: InstanceLabel) {
        for ((field, value) in listOf("name" to NAME, "selfNamed" to true)) {
            val f = label.javaClass.getDeclaredField(field)
            f.isAccessible = true
            f.set(label, value)
        }
        assertTrue(label.selfNamed && label.name == NAME, "the sign-in's server is named by nobody but itself")
    }

    private fun onSignedInField(width: Int = 600, height: Int = 1600, dark: Boolean = false, app: Boolean = false, check: (Window, Who) -> Unit) {
        val (_, s) = at(FakeScene.VAULTS)
        val label = assertNotNull(s.instance, "a signed-in snapshot has its server").label
        val who = Who(assertNotNull(s.account, "a signed-in snapshot has its account").email, label.origin, label.name)
        assertTrue(who.name.isNotBlank() && who.name != who.origin, "the server's name is not its address")
        draw(width, 1f, dark, who, check, height, app) { MasterPasswordField(s, "") {} }
    }

    private fun onKitStep(width: Int = 600, height: Int = 1600, dark: Boolean = false, app: Boolean = false, check: (Window, Who) -> Unit) {
        val (m, s) = at(FakeScene.KIT_REVEAL)
        val kit = kitOf(s)
        val notMade = rebuilt(kit, "step" to KitStep.NOT_MADE, "email" to EMAIL, "instance" to seeded(kit.instance, ORIGIN))
        draw(width, 1f, dark, Who(EMAIL, ORIGIN, NAME), check, height, app) { KitScreenView(m, s, notMade) }
    }

    private fun onSetupStep(width: Int = 600, height: Int = 1600, dark: Boolean = false, app: Boolean = false, check: (Window, Who) -> Unit) {
        val (m, s) = at(FakeScene.SERVER_SETUP_NOT_UPLOADED)
        val screen = assertIs<EntryScreen.ServerSetup>(s.entry)
        val who = Who(s.account?.email, screen.instance.origin, screen.instance.name)
        assertTrue(who.name.isNotBlank() && who.name != who.origin, "the server's name is not its address")
        draw(width, 1f, dark, who, { w, h ->
            w.clickAndKeepWhatOpens(UiText.ph(Placeholder.SETUP_RETRY).shown())
            check(w, h)
        }, height, app) { ServerSetupScreen(m, s, screen) }
    }

    /** The kit on show in [s], wherever the snapshot holds it. */
    private fun kitOf(s: AppSnapshot): KitScreen {
        fun fieldsOf(o: Any): List<Any> = o.javaClass.declaredFields.filter { !Modifier.isStatic(it.modifiers) }.mapNotNull { it.isAccessible = true; it.get(o) }
        val near = fieldsOf(s)
        val deeper = near.filter { it !is KitScreen }.flatMap { runCatching { fieldsOf(it) }.getOrDefault(emptyList()) }
        return assertNotNull((near + deeper).filterIsInstance<KitScreen>().firstOrNull(), "the snapshot holds a kit")
    }

    private companion object {
        const val ACCOUNT = "Account"
        const val SERVER = "Server"
        const val MASTER_PASSWORD = "Master password"
        const val NAME = "Northwind Keep"
        const val EMAIL = "ada@example.org"
        const val ORIGIN = "https://vault.example.net:8443"
        const val PUNYCODE_ORIGIN = "https://xn--vault-ffa.example"

        /** 120 characters: the scheme, a host of dot-joined labels, and a port. */
        const val LONG_ORIGIN = "https://a-really-long-name-for-a-vault-server.records.storage.eu-west.cluster-0042.internal-zone.backup.example.com:8443"

        /** The desktop window's narrowest width. */
        const val NARROWEST = 480

        /** The app's normal window, the size the kit's pictures are drawn at. */
        const val NORMAL_WIDTH = 1600
        const val NORMAL_HEIGHT = 1000

        /** Where the pictures of each screen are saved, under the build's output. */
        val PICTURES = File(System.getProperty("andvari.screens.dir") ?: "build/desktop-screens", "two-lines")

        /** A lookalike: the host starts with a whole other address, and two of its labels hold a "-". */
        const val LOOKALIKE_ORIGIN = "https://andvari-pass.com.evil-site.example"

        /** A long email whose parts are joined by "_", "-", "." and "@". */
        const val LONG_EMAIL = "first_middle-last.name@an-example-company.example.org"
        const val SOURCES = "src/main/kotlin/io/silencelen/andvari/desktop/trust/"

        /** A direction override, a zero-width space and a line break. */
        val DIRTY_CODES = setOf(0x202E, 0x200B, 0x0A)
        val DIRTY_EMAIL = "ad" + Char(0x202E) + "a@exa" + Char(0x200B) + "mp" + Char(0x0A) + "le.org"
        const val DIRTY_EMAIL_TAIL = "le.org"

        fun text(n: SemanticsNode): String = n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }

        fun texts(nodes: List<SemanticsNode>): List<String> = nodes.map { text(it) }.filter { it.isNotEmpty() }

        fun said(nodes: List<SemanticsNode>): List<String> = nodes.flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }

        /** A line as read, without the zero-width marks a wrap point or a kept hyphen may add. */
        fun String.bare(): String = filterNot { it.code == 0x200B || it.code == 0x2060 }

        /** A drawn email without its own wrap points (a zero-width space right after "@", "_", "." or "/"); any other mark stays. */
        fun String.withoutEmailWrapPoints(): String = filterIndexed { i, c -> !(c.code == 0x200B && i > 0 && this[i - 1] in "@_./") }

        fun contrast(a: Color, b: Color): Float {
            val la = a.luminance() + 0.05f
            val lb = b.luminance() + 0.05f
            return maxOf(la, lb) / minOf(la, lb)
        }

        /** The address and the email each on a line of their own; no long line; the server's own name nowhere. */
        fun assertLinesDrawn(nodes: List<SemanticsNode>, who: Who, where: String) {
            val drawn = texts(nodes)
            assertTrue(drawn.any { it.bare() == who.origin }, "$where: the origin is a line of its own: $drawn")
            for (t in drawn) if (who.origin in t.bare()) assertEquals(who.origin, t.bare(), "$where: the origin is drawn alone, never inside a longer line")
            who.email?.let { email -> assertTrue(drawn.any { it.bare() == email }, "$where: the email is a line of its own: $drawn") }
            assertTrue(drawn.none { it.startsWith("$MASTER_PASSWORD for") }, "$where: the old long line is not drawn: $drawn")
            assertTrue(drawn.none { who.name in it.bare().replace(who.origin, "") }, "$where: the server's own name '${who.name}' is not drawn: $drawn")
        }

        fun assertNoSelfNamedMark(nodes: List<SemanticsNode>, where: String) {
            val mark = UiText.of(CopyKey.AS_THE_SERVER_NAMES_ITSELF).shown()
            assertTrue(texts(nodes).none { it == mark }, "$where: the self-named mark is not drawn")
        }

        /** "Account, {email}" where an email is named, and "Server, {origin}" always. */
        fun assertLinesSpoken(nodes: List<SemanticsNode>, who: Who, where: String) {
            val said = said(nodes)
            assertTrue("$SERVER, ${who.origin}" in said, "$where: the server line is spoken: $said")
            val email = who.email
            if (email != null) {
                assertTrue("$ACCOUNT, $email" in said, "$where: the account line is spoken: $said")
            } else {
                assertTrue(said.none { it.startsWith("$ACCOUNT, ") && !it.contains("$SERVER, ") }, "$where: no account line is spoken: $said")
            }
        }

        /** The one password field: labelled "Master password" alone, and described by the lines. */
        fun assertFieldNamed(nodes: List<SemanticsNode>, who: Who, where: String) {
            assertTrue(texts(nodes).any { it == MASTER_PASSWORD }, "$where: the field's label is '$MASTER_PASSWORD': ${texts(nodes)}")
            val fields = nodes.filter { it.config.getOrNull(SemanticsProperties.Password) != null && it.config.getOrNull(SemanticsActions.SetText) != null }
            assertEquals(1, fields.size, "$where: one master password field")
            val described = fields.single().config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString(" ")
            val wanted = who.email?.let { "$ACCOUNT, $it, $SERVER, ${who.origin}" } ?: "$SERVER, ${who.origin}"
            assertEquals(wanted, described, "$where: the field's description")
        }
    }
}
