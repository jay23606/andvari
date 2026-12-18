package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.border
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.width
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.offset
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.LockedScreen
import io.silencelen.andvari.core.app.MasterPasswordPrompt
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Person
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.style.Hyphens
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.client.Strength
import io.silencelen.andvari.desktop.BrandRune
import io.silencelen.andvari.desktop.Wordmark
import io.silencelen.andvari.desktop.andvariCardColors

// The small pieces every screen of the new path is made of, in the desktop's existing visual language (Material 3
// with the andvari treasury theme, the old app's 480 dp auth column, its Enter-to-submit fields). No accent bars;
// state marks in the app's own quiet tones.

/** The house cap for the signed-out family: the same 480 dp as the old desktop's `AUTH_MAX_WIDTH` and Android's. */
internal val TRUST_AUTH_MAX_WIDTH = 480.dp

/** A signed-out (or lock, or kit) screen: top-centred, capped at [TRUST_AUTH_MAX_WIDTH], scrolling when tall. */
@Composable
internal fun AuthColumn(
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            // The current app's sign-in margin.
            Modifier.widthIn(max = TRUST_AUTH_MAX_WIDTH).fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp),
            verticalArrangement = verticalArrangement,
            horizontalAlignment = horizontalAlignment,
            content = content,
        )
    }
}

@Composable
internal fun Centered(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally, content = content)

/**
 * The brand mark, the name and the line under it, as the desktop app's sign-in and lock screens show them. The name is
 * the drawing ([Wordmark]) at the size of the title text it stands in for; the line stays text.
 */
@Composable
internal fun Sigil() {
    BrandRune()
    Wordmark(MaterialTheme.typography.titleLarge.fontSize)
    Text(BRAND_LINE, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** The brand head over a left-aligned sign-in screen, centred, as the current app's sign-in opens. */
@Composable
internal fun BrandHead() {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) { Sigil() }
}

/** The line under the name, carried over word for word from the current desktop app. */
internal const val BRAND_LINE = "the keeper of the hoard"

/**
 * The head of a window that stands alone, as the current desktop app draws its recovery window: the brand mark, the
 * window's own title in the large style, and quiet lines under it (the server it is about, a line of its own), all
 * centred over a left-aligned form.
 */
@Composable
internal fun WindowHead(title: UiText?, instance: InstanceLabel? = null, line: UiText? = null) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        BrandRune()
        title?.let { Say(it, Modifier.fillMaxWidth(), MaterialTheme.typography.titleLarge.copy(textAlign = TextAlign.Center)) }
        instance?.let { QuietInstance(it) }
        line?.let { Say(it, Modifier.fillMaxWidth().padding(top = 4.dp), MaterialTheme.typography.bodySmall.copy(textAlign = TextAlign.Center), MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** An instance named quietly under a head, centred: its name, its origin beside it always (§4.4), the self-named mark. */
@Composable
internal fun QuietInstance(label: InstanceLabel) {
    val tone = MaterialTheme.colorScheme.onSurfaceVariant
    val centred = MaterialTheme.typography.bodyMedium.copy(textAlign = TextAlign.Center)
    if (label.name.isNotEmpty()) Text(label.name, Modifier.fillMaxWidth(), color = tone, style = centred)
    Text(label.origin, Modifier.fillMaxWidth(), color = tone, style = centred.copy(fontFamily = FontFamily.Monospace))
    if (label.selfNamed) Say(CopyKey.AS_THE_SERVER_NAMES_ITSELF, Modifier.fillMaxWidth(), MaterialTheme.typography.bodySmall.copy(textAlign = TextAlign.Center), tone)
}

/**
 * The current app's card for something to write down or read out (its recovery phrase card): the surface-variant
 * container with a 16 dp margin. Nothing at its edge marks a state.
 */
@Composable
internal fun CodeCard(content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), content = content)
    }
}

/**
 * The current app's gate buttons: the way out as a text button first (so the focus reaches it before the action), then
 * the filled action taking the rest of the row.
 */
@Composable
internal fun WayOutThenMain(wayOut: UiText, wayOutEnabled: Boolean, onWayOut: () -> Unit, main: UiText, enabled: Boolean, busy: Boolean, onMain: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Quieter(wayOut, enabled = wayOutEnabled, onClick = onWayOut)
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f)) { Main(main, enabled = enabled, busy = busy, onClick = onMain) }
    }
}

/**
 * Where a test can see the focus walk: each control with a focus mark adds its words here when the focus reaches it.
 * Null (nothing kept) everywhere but in a test.
 */
internal val LocalFocusLog = staticCompositionLocalOf<MutableList<String>?> { null }

/**
 * The visible focus mark of every control of the path: a 2 dp outline in the text tone around the control while the
 * keyboard's focus is on it (Material's own focus tint is too faint to follow on a filled or a text button), or in [tone].
 * Returns the source to hand to the control, and the modifier that draws the mark.
 */
@Composable
internal fun focusMark(words: String, shape: Shape = ButtonDefaults.shape, tone: Color = MaterialTheme.colorScheme.onSurface): Pair<MutableInteractionSource, Modifier> {
    val source = remember { MutableInteractionSource() }
    // The focus as the focus system itself reports it, at the moment it moves: not the control's interaction stream,
    // which only a coroutine started after the control was composed listens to, and which drops what came before it
    // listened; and not an effect run after a later frame, which a quick second Tab cancels before it ran. Through
    // either, a control composed a moment ago (an operator's account panel just opened) could take the focus and show
    // no mark, and the walk below missed it once on a loaded machine.
    var focused by remember { mutableStateOf(false) }
    val log = LocalFocusLog.current
    val seen = Modifier.onFocusChanged { f ->
        if (f.isFocused && !focused) log?.add(words)
        focused = f.isFocused
    }
    val mark = if (focused) seen.border(FOCUS_MARK_WIDTH, tone, shape) else seen
    return source to mark
}

/** The width of the focus mark. */
internal val FOCUS_MARK_WIDTH = 2.dp

/**
 * The room inside the focus mark of a line that takes the focus ([heardOnce], [KitIdleWarningLine]), so the mark does
 * not touch the words. It stands whether the mark is drawn or not, so nothing moves as the focus comes and goes.
 */
private val FOCUS_LINE_ROOM = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)

/**
 * A kit's idle warning line. Compose for desktop hands no live region to the platform's accessibility, so the line is
 * not announced by a mark. Where the window has the focus when the line comes, the line takes the keyboard's focus,
 * which the toolkit reports to assistive technology (a screen reader reads a control that gains the focus); nothing is
 * being typed then, as the warning comes only after the whole idle time. Once each time the line comes: a click or a
 * key puts it away, and the next warning takes the focus again. The operating system's own signals (the taskbar, the
 * alert sound) come from the model ([KitWarningSignal]).
 */
@Composable
internal fun KitIdleWarningLine(text: UiText) {
    val (_, mark) = focusMark(text.shown(), MaterialTheme.shapes.small)
    val requester = remember { FocusRequester() }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    Say(text, Modifier.fillMaxWidth().then(mark).then(FOCUS_LINE_ROOM).focusRequester(requester).focusable(), color = MaterialTheme.colorScheme.error)
    LaunchedEffect(Unit) { if (windowFocused) requester.requestFocus() }
}

/**
 * A line that comes up on its own as a screen opens and must be heard once (the lock screen's line after five wrong
 * answers). Compose for desktop hands no live region to the platform's accessibility, so, as the kit's idle line, the
 * line takes the keyboard's focus when it appears (which the toolkit reports to assistive technology), with the focus
 * mark, where the window has the focus. Once for each appearance: a redraw does not take it again, and Tab goes on from
 * it. It is marked polite as well, for a toolkit that hands live regions on. Only for a line that appears while nothing
 * is being typed: it would take the keys from a field.
 *
 * Where the screen keeps its [HeardLines], the line takes the focus only the first time its words come up in one
 * appearance, so moving between two places of the screen while it stands (the lock screen's own column and the
 * session's end card) does not take the focus again; and never while the screen's password field holds the focus with
 * something typed in it. Only where the line itself held the focus as it moved does the moved line take it again: the
 * drawing that leaves drops the focus, and nothing else would hold it. That holds whether or not the window has the
 * focus: a window in the background keeps its own focus for when the person comes back, and the line had it there.
 */
@Composable
internal fun Modifier.heardOnce(text: UiText): Modifier {
    val words = text.shown()
    val (_, mark) = focusMark(words, MaterialTheme.shapes.small)
    val requester = remember { FocusRequester() }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val heard = LocalHeardLines.current
    // Read while this drawing is composed: the drawing it replaces still stands then, with the focus it held.
    val held = remember(words) { heard?.held == true }
    LaunchedEffect(words) {
        val first = heard?.words != words
        heard?.words = words
        // The first take waits for the window's focus; a focus the line already held is kept whatever the window's.
        if (((first && windowFocused) || held) && heard?.typing?.invoke() != true) requester.requestFocus()
    }
    return then(mark).then(FOCUS_LINE_ROOM).onFocusChanged { heard?.held = it.isFocused }.focusRequester(requester).focusable()
        .semantics { liveRegion = LiveRegionMode.Polite }
}

/**
 * A line that says what one answer was, heard once for that answer ([answer]: the answer itself, a new one each time).
 * As [heardOnce], the line takes the keyboard's focus when the answer comes, with the focus mark, where the window has
 * the focus; a redraw of the same answer does not take it again, and the same words for a new answer (a second wrong
 * password) are heard again. Never while the screen's field holds the focus with something typed in it ([HeardLines]).
 * The line is no control: nothing can be pressed on it, and Enter and Space there do nothing. Where the screen names
 * the field the answer came from ([HeardLines.retry], the lock screen's password field), the first printable key typed
 * while the line holds the focus goes back to that field ([RetryField]); anywhere else a key typed there goes nowhere.
 */
@Composable
internal fun Modifier.heardForAnswer(text: UiText, answer: Any): Modifier {
    val (_, mark) = focusMark(text.shown(), MaterialTheme.shapes.small)
    val requester = remember { FocusRequester() }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val heard = LocalHeardLines.current
    LaunchedEffect(answer) { if (windowFocused && heard?.typing?.invoke() != true) requester.requestFocus() }
    return then(mark).then(FOCUS_LINE_ROOM).then(heard?.retry?.fromTheLine ?: Modifier).focusRequester(requester).focusable()
        .semantics { liveRegion = LiveRegionMode.Polite }
}

/**
 * The password field a wrong answer's line hands a typed key back to ([heardForAnswer]): the lock screen's own field,
 * emptied after the wrong master password. The line takes the focus once to be heard, and a person who types on at
 * once would lose the keys there. So the first printable key typed while the line holds the focus, with no Ctrl, Alt or
 * Meta, moves the focus to this same field as the key goes down, and the field itself then types the key's character,
 * as it types any key: hidden, under its own mask. The line only checks that the key is printable; it neither keeps
 * nor shows it. Enter, Space, Tab and every shortcut are left as they were. Where the field is no longer drawn, nothing
 * takes the focus and the key goes nowhere.
 */
internal class RetryField {
    private val requester = FocusRequester()

    /** On the field, or on a box that holds that field only: the one place the key is handed to. */
    val target: Modifier = Modifier.focusRequester(requester)

    /** On the line, before its own focus: hands the key on. */
    val fromTheLine: Modifier = Modifier.onKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown || e.isCtrlPressed || e.isAltPressed || e.isMetaPressed || !handedBack(e.utf16CodePoint)) false
        // A field that is no longer drawn cannot take the focus: the key then goes nowhere, as before.
        else runCatching { requester.requestFocus() }.isSuccess
    }
}

/**
 * Whether a key typed on a wrong answer's line goes back to its field ([RetryField]): a printable character, as a text
 * field types it, but not Space, which does nothing on the line.
 */
internal fun handedBack(codePoint: Int): Boolean =
    codePoint > ' '.code && codePoint != 0xFFFF && !Character.isISOControl(codePoint) &&
        Character.UnicodeBlock.of(codePoint).let { it != null && it != Character.UnicodeBlock.SPECIALS }

/**
 * The answer the error bar below says, where its sentence is to be heard once for that answer ([heardForAnswer]): the
 * lock screen's wrong master password, a new answer each time. Null everywhere else: the bar is drawn as before.
 */
internal val LocalHeardAnswer = staticCompositionLocalOf<Any?> { null }

/**
 * What one screen knows for its lines heard once ([heardOnce]): the words of the line that has already come up in its
 * current appearance (the screen clears them when no such line stands), whether a drawing of the line holds the focus,
 * and whether the screen's password field holds the focus with something typed in it. The words are a plain field,
 * written by the line's effect and cleared after a composition; [held] follows the line's own focus changes; [typing]
 * reads the field's state at the moment the line's effect runs, as a part of the screen that is not recomposed by a key
 * may hold that state. [retry] is the screen's password field, which a wrong answer's line hands a typed key back to.
 */
internal class HeardLines(val typing: () -> Boolean) {
    var words: String? = null
    var held = false
    val retry = RetryField()
}

/** The [HeardLines] of the screen on show; null where a screen keeps none. */
internal val LocalHeardLines = staticCompositionLocalOf<HeardLines?> { null }

/** A menu's entry, with the focus mark every control of the path has ([words] name it in the focus walk). */
@Composable
internal fun MarkedMenuItem(words: String, onClick: () -> Unit, text: @Composable () -> Unit) {
    val (source, mark) = focusMark(words, RectangleShape)
    androidx.compose.material3.DropdownMenuItem(text = text, onClick = onClick, modifier = mark, interactionSource = source)
}

/**
 * The notices stacked above whatever is on show: they take at most half of the height they are given (the window's,
 * first in its column) and scroll inside it, so however many come at once on a short window, each one's Dismiss can
 * still be reached; the app keeps the rest.
 */
@Composable
internal fun NoticeStack(content: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().heightIn(max = maxHeight / 2).verticalScroll(rememberScrollState()), content = content)
    }
}

/** Text of the new path. A placeholder is italic, in the tertiary tone, and bracketed, so it reads as unfinished. */
@Composable
internal fun Say(
    text: UiText,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    color: Color = Color.Unspecified,
) {
    if (text.isPlaceholder) {
        Text(text.shown(), modifier, style = style.copy(fontStyle = FontStyle.Italic), color = MaterialTheme.colorScheme.tertiary)
    } else {
        Text(text.shown(), modifier, style = style, color = color)
    }
}

@Composable
internal fun Say(key: CopyKey, modifier: Modifier = Modifier, style: TextStyle = MaterialTheme.typography.bodyMedium, color: Color = Color.Unspecified) =
    Say(UiText.of(key), modifier, style, color)

@Composable
internal fun Say(line: CopyLine, modifier: Modifier = Modifier, style: TextStyle = MaterialTheme.typography.bodyMedium, color: Color = Color.Unspecified) =
    Say(UiText.of(line), modifier, style, color)

@Composable
internal fun Say(p: Placeholder, vararg args: String, style: TextStyle = MaterialTheme.typography.bodyMedium) =
    Say(UiText.Ph(p, args.toList()), style = style)

@Composable
internal fun Title(text: UiText) = Say(text, Modifier.padding(bottom = 8.dp), MaterialTheme.typography.titleLarge)

@Composable
internal fun Quiet(text: UiText) = Say(text, Modifier.padding(vertical = 4.dp), MaterialTheme.typography.bodySmall, MaterialTheme.colorScheme.onSurfaceVariant)

/** An origin, always whole and monospaced (§4.4: never a display name alone). */
@Composable
internal fun Origin(origin: String, style: TextStyle = MaterialTheme.typography.bodyMedium) =
    Text(origin, style = style.copy(fontFamily = FontFamily.Monospace))

/** [line] with the last [origin] in it monospaced, as an origin is everywhere; the words are unchanged. */
internal fun monospacedOrigin(line: String, origin: String): AnnotatedString = buildAnnotatedString {
    append(line)
    val at = line.lastIndexOf(origin)
    if (origin.isNotEmpty() && at >= 0) addStyle(SpanStyle(fontFamily = FontFamily.Monospace), at, at + origin.length)
}

/**
 * An instance as the design names it (§4.4, T-R8): the card's name with its origin beside it, always, and the
 * self-named mark where nobody but the server vouches for the name.
 */
@Composable
internal fun InstanceName(label: InstanceLabel, style: TextStyle = MaterialTheme.typography.titleMedium, centered: Boolean = false) {
    // Centred under a centred head (the lock screen), as the current app centres what it names there.
    val place = if (centered) Modifier.fillMaxWidth() else Modifier
    Column(place.padding(vertical = 4.dp), horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start) {
        if (label.name.isNotEmpty()) Text(label.name, style = style)
        Origin(label.origin)
        if (label.selfNamed) Say(CopyKey.AS_THE_SERVER_NAMES_ITSELF, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * The name a screen reader says for the eye button beside a secret ([shown]: the field is shown, so it hides): the
 * field's name is part of it, on a key of its own, so it is not dropped once "Show" and "Hide" hold their words.
 */
internal fun eyeButtonName(shown: Boolean, field: UiText): UiText =
    UiText.ph(if (shown) Placeholder.HIDE_FIELD_NAMED else Placeholder.SHOW_FIELD_NAMED, field.shown())

/**
 * What the last intent answered on this screen, in place (polite live region). A refusal because another account is
 * kept here names that account and offers to sign it out ([KeptAccountRefusal]).
 */
@Composable
internal fun SaidHere(model: TrustModel, s: AppSnapshot) {
    // Read the state here, so a new answer recomposes this very place: a screen whose own inputs did not change (the
    // lock screen, when a lock overtook work and said so after the screen was drawn) is otherwise skipped, and the
    // sentence would wait for the next keystroke there (found in a run against a local server).
    model.said.collectAsState().value
    val said = saidDrawn(model, s)
    if (said != null) {
        // A refusal with a way out on this computer (the kept account's sign-out, the removal of a damaged copy) offers it,
        // except while a kit this computer did not keep is on show: that would go with the sign-out unsaid.
        val way = wayOutOf(said.result, said.text, s)
        if (way != null) KeptAccountRefusal(model, s, way, offered = !showsNotKeptKit(s))
        // A wrong master password's line is heard once for each wrong answer ([LocalHeardAnswer]).
        else if (saidAsTrouble(said.result)) CompositionLocalProvider(LocalHeardAnswer provides said.takeIf { it.result == VaultUnlockResult.WRONG_PASSWORD }) {
            ErrorBar(said.text) { model.clearSaid() }
        }
        // Nothing failed: said in the plain tone, with nothing to dismiss or try again.
        else Text(said.text.shown(), Modifier.fillMaxWidth().padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall)
    }
    // Under the refused answer's line: "Forget the earlier account on this device", where the shared code offers it on this screen.
    EarlierAccountOffer(model, s)
}

/**
 * Whether [SaidHere] draws the line of what an intent answered as a trouble, in the error bar. An accept saved whose
 * vault waits for its read ([io.silencelen.andvari.core.app.VaultActionResult.ACCEPT_WAITS]) is not: nothing failed and
 * nothing is to be tried again. Every other answer is drawn as before.
 */
internal fun saidAsTrouble(result: io.silencelen.andvari.core.app.IntentResult?): Boolean =
    result != io.silencelen.andvari.core.app.VaultActionResult.ACCEPT_WAITS

/**
 * The answer [SaidHere] draws: none where it is a result without wording and the shared code's offer to forget an earlier
 * account stands on the screen, since the offer's own lines say the refusal ([EarlierAccountOffer]).
 */
internal fun saidDrawn(model: TrustModel, s: AppSnapshot): TrustModel.Said? =
    model.saidOn(s)?.takeUnless { s.earlierAccount != null && (it.text as? UiText.Ph)?.placeholder == Placeholder.REFUSAL }?.takeIf { drawnBySaidHere(it) }

/**
 * Whether [SaidHere] draws [said]. Groups that did not match at the kit's check are not: the check draws that line
 * itself, above its fields ([kitWrongEntryLine]), and the password step after the third wrong entry draws none. A wrong
 * master password on the new kit's password step is not either: that step draws it under its field ([kitWrongPasswordLine]).
 */
internal fun drawnBySaidHere(said: TrustModel.Said): Boolean =
    said.result !== io.silencelen.andvari.core.app.KitConfirmResult.MISMATCH &&
        said.result !== io.silencelen.andvari.core.app.KitConfirmResult.WRONG_PASSWORD

/**
 * The current desktop app's error bar: a card in the error container with the sentence and "dismiss" in its own tone
 * (the readable pair; the plain error tone on that container is not). It is marked as an assertive live region, which
 * this version of Compose for desktop hands to no platform's accessibility: nothing announces it. Given the answer it
 * says ([LocalHeardAnswer]), the sentence takes the focus once for that answer instead ([heardForAnswer]).
 */
@Composable
internal fun ErrorBar(text: UiText, onDismiss: () -> Unit) {
    val heardFor = LocalHeardAnswer.current
    val tone = MaterialTheme.colorScheme.onErrorContainer
    Card(
        Modifier.fillMaxWidth().padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Assertive },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            // A placeholder keeps its italics and brackets, in the bar's own tone so it can be read there.
            val style = MaterialTheme.typography.bodySmall.let { if (text.isPlaceholder) it.copy(fontStyle = FontStyle.Italic) else it }
            Text(text.shown(), Modifier.weight(1f).let { if (heardFor != null) it.heardForAnswer(text, heardFor) else it }, style = style, color = tone)
            val (source, mark) = focusMark(UiText.ph(Placeholder.DISMISS).shown())
            TextButton(onClick = guarded(onClick = onDismiss), modifier = mark, interactionSource = source, colors = ButtonDefaults.textButtonColors(contentColor = tone)) {
                Text(UiText.ph(Placeholder.DISMISS).shown(), style = MaterialTheme.typography.labelLarge.copy(fontStyle = FontStyle.Italic))
            }
        }
    }
}

/**
 * The current desktop app's notice bar: a card in the surface's own tone with the sentence in the secondary tone and
 * "dismiss", marked as a polite live region (which, as for [ErrorBar], nothing on the desktop announces). Never for a
 * warning: that is the [ErrorBar].
 */
@Composable
internal fun NoticeBar(text: UiText, onDismiss: () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }, colors = andvariCardColors()) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            val style = MaterialTheme.typography.bodySmall.let { if (text.isPlaceholder) it.copy(fontStyle = FontStyle.Italic) else it }
            Text(text.shown(), Modifier.weight(1f), style = style, color = MaterialTheme.colorScheme.secondary)
            val (source, mark) = focusMark(UiText.ph(Placeholder.DISMISS).shown())
            TextButton(onClick = guarded(onClick = onDismiss), modifier = mark, interactionSource = source, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant)) {
                Text(UiText.ph(Placeholder.DISMISS).shown(), style = MaterialTheme.typography.labelLarge.copy(fontStyle = FontStyle.Italic))
            }
        }
    }
}

/** The screen's main action: filled, full width, a named spinner while busy (the old desktop's `Primary`). */
@Composable
internal fun Main(text: UiText, enabled: Boolean, busy: Boolean, onClick: () -> Unit) {
    // Every control of the path is guarded: what the shared code throws in its click is said in place.
    val (source, mark) = focusMark(text.shown())
    Button(onClick = guarded(onClick = onClick), enabled = enabled, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).then(mark), interactionSource = source) {
        if (busy) {
            CircularProgressIndicator(
                Modifier.size(18.dp).semantics { contentDescription = text.shown(); stateDescription = "working" },
                strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary,
                // A faint full ring under the arc, as the opening page's: a still frame caught it as a dot on the
                // unlock button (seen on the virtual display).
                trackColor = LocalContentColor.current.copy(alpha = 0.3f),
            )
        } else if (text.isPlaceholder) {
            // On the filled button a placeholder keeps its italics and brackets but takes the button's own content tone:
            // the tertiary green on gold could not be read (the first run under a virtual display).
            Text(text.shown(), style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic), color = LocalContentColor.current)
        } else {
            Say(text)
        }
    }
}

/**
 * A group of buttons side by side that wraps onto the next line when the window is narrow. A plain Row squeezed the
 * last button into a column one letter wide at the window's 480 dp (the first run under a virtual display).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Actions(content: @Composable () -> Unit) =
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }

@Composable
internal fun Second(text: UiText, enabled: Boolean = true, onClick: () -> Unit) {
    val (source, mark) = focusMark(text.shown())
    OutlinedButton(onClick = guarded(onClick = onClick), enabled = enabled, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).then(mark), interactionSource = source) { Say(text) }
}

@Composable
internal fun Quieter(text: UiText, enabled: Boolean = true, onClick: () -> Unit) {
    val (source, mark) = focusMark(text.shown())
    TextButton(onClick = guarded(onClick = onClick), enabled = enabled, modifier = mark, interactionSource = source) { Say(text) }
}

/**
 * A press that gives something up (leaving or deleting a vault): a text press like [Quieter] in its own place, with its
 * focus mark, its words in the app's danger colour and no chevron, so every app marks such a press the same way.
 */
@Composable
internal fun GiveUpPress(text: UiText, enabled: Boolean = true, onClick: () -> Unit) {
    val (source, mark) = focusMark(text.shown())
    TextButton(
        onClick = guarded(onClick = onClick), enabled = enabled, modifier = mark, interactionSource = source,
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
    ) { Say(text) }
}

/** A dialog's text button (its way out, its confirm), with the focus mark every control of the path has. */
@Composable
internal fun DialogButton(text: UiText, enabled: Boolean = true, onClick: () -> Unit) {
    val (source, mark) = focusMark(text.shown())
    TextButton(onClick = guarded(onClick = onClick), enabled = enabled, modifier = mark, interactionSource = source) { Say(text) }
}

/** Enter (key-down) in the field runs [submit], as the old desktop's fields did. */
internal fun Modifier.submitOnEnter(submit: (() -> Unit)?): Modifier =
    if (submit == null) this else onPreviewKeyEvent { e ->
        if (e.type == KeyEventType.KeyDown && (e.key == Key.Enter || e.key == Key.NumPadEnter)) { submit(); true } else false
    }

/**
 * In a field of more than one line ([many]), Tab and Shift+Tab move the focus on and back as in every other field,
 * instead of typing a tab: the keyboard walk goes on past the field (and past a kept field's eye) in reading order.
 */
@Composable
internal fun Modifier.tabMovesFocus(many: Boolean): Modifier {
    if (!many) return this
    val focus = LocalFocusManager.current
    return onPreviewKeyEvent { e ->
        val tab = e.key == Key.Tab || e.utf16CodePoint == '\t'.code
        if (tab && e.type == KeyEventType.KeyDown) focus.moveFocus(if (e.isShiftPressed) FocusDirection.Previous else FocusDirection.Next)
        tab
    }
}

/** The notes editor's height in lines (it grows past it). */
internal const val NOTES_LINES = 4

/**
 * A field: one line unless [lines] asks for more, when Enter makes a new line (and [onEnter] must be null). Nothing is
 * focused by itself: the first screen's rule (§12.1) holds on every screen of the path.
 */
@Composable
internal fun Field(
    label: UiText, value: String, mono: Boolean = false, onEnter: (() -> Unit)? = null, lines: Int = 1, maxLines: Int = Int.MAX_VALUE,
    modifier: Modifier = Modifier,
    onChange: (String) -> Unit,
) {
    val enter = onEnter?.let { guarded(onClick = it) }
    // Held kept in an editor: the fixed stand-in, heard as unchanged, and a Show that asks before it fills.
    val kept = LocalKeptField.current?.takeIf { it.kept }
    OutlinedTextField(
        value, guardedChange(onChange = onChange), modifier.fillMaxWidth().padding(vertical = 4.dp).then(labelRoom(label)).submitOnEnter(if (lines > 1) null else enter).tabMovesFocus(lines > 1).keptName(kept, label),
        label = { FieldLabel(label) }, singleLine = lines == 1, minLines = lines, maxLines = if (lines == 1) 1 else maxOf(lines, maxLines),
        textStyle = if (mono) MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace) else MaterialTheme.typography.bodyMedium,
        visualTransformation = if (kept != null) KeptMask else VisualTransformation.None,
        trailingIcon = if (kept == null) null else { { Eye(eyeButtonName(false, label).shown(), Icons.Default.Visibility) { kept.show {} } } },
    )
}

/**
 * Room above a field for a label that wraps. An outlined field draws its label across the top edge of its box, half of
 * it above the edge, and keeps room above the box for half of one line. A label of more lines reaches higher, over
 * whatever stands above the field; this adds half of each further line above the field, so a label of any length
 * stands as clear of the field above as a one-line label does. A one-line label adds nothing: its field stays where it
 * was. The label is measured as [Say] draws it, wrapping at the field's width less the box's [LABEL_INSIDE] at each
 * side. Nothing is drawn by it and nothing is read out: it only moves the field down. In a [FieldRow], the room is the
 * row's tallest label's, so every box of the row starts at one top edge.
 */
@Composable
internal fun labelRoom(label: UiText): Modifier {
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val labels = LocalFieldRow.current + label
    val base = MaterialTheme.typography.bodyMedium
    return Modifier.layout { measurable, constraints ->
        val extra = if (!constraints.hasBoundedWidth) 0 else {
            val width = (constraints.maxWidth - 2 * LABEL_INSIDE.roundToPx()).coerceAtLeast(1)
            labels.maxOf { l ->
                val drawn = measurer.measure(l.shown(), labelStyle(base, l), constraints = androidx.compose.ui.unit.Constraints(maxWidth = width), layoutDirection = layoutDirection, density = this)
                if (drawn.lineCount < 2) 0 else kotlin.math.ceil((drawn.size.height - drawn.getLineBottom(0)) / 2f).toInt()
            }
        }
        val placeable = measurable.measure(constraints.offset(vertical = -extra))
        layout(placeable.width, placeable.height + extra) { placeable.place(0, extra) }
    }
}

/** A label's style as [Say] draws it over [base]. */
private fun labelStyle(base: TextStyle, label: UiText): TextStyle = if (label.isPlaceholder) base.copy(fontStyle = FontStyle.Italic) else base

/** An outlined field's room inside its box at each side, where its label starts and ends. */
private val LABEL_INSIDE = 16.dp

/**
 * Fields side by side, 8 apart, each labelled by one of [labels]. Their boxes share one top edge and one height: every
 * field takes the room ([labelRoom]) and the label height ([FieldLabel]) of the row's tallest label, so a field whose
 * label is shorter moves down to match. Its own label still sits on its own box's edge, and the values stand on one line.
 * [content] is given the same [labels], in order, for its fields to take: each label is written once, so the row's
 * labels and its fields' labels cannot drift apart.
 */
@Composable
internal fun FieldRow(vararg labels: UiText, content: @Composable androidx.compose.foundation.layout.RowScope.(List<UiText>) -> Unit) {
    val row = labels.toList()
    androidx.compose.runtime.CompositionLocalProvider(LocalFieldRow provides row) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) { content(row) }
    }
}

/** The labels of the [FieldRow] a field stands in; none outside a row. */
private val LocalFieldRow = staticCompositionLocalOf<List<UiText>> { emptyList() }

/**
 * A field's label as [Say] draws it. In a [FieldRow] it takes the height of the row's tallest label at its width, its
 * words centred in it, so the box under it is as tall as its neighbours' and the words sit on the box's edge.
 */
@Composable
private fun FieldLabel(label: UiText) {
    val row = LocalFieldRow.current
    if (row.isEmpty()) {
        Say(label)
        return
    }
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val base = MaterialTheme.typography.bodyMedium
    Box(
        Modifier.layout { measurable, constraints ->
            val placeable = measurable.measure(constraints.copy(minHeight = 0))
            val tallest = if (!constraints.hasBoundedWidth) 0 else (row + label).maxOf { l ->
                measurer.measure(l.shown(), labelStyle(base, l), constraints = androidx.compose.ui.unit.Constraints(maxWidth = constraints.maxWidth), layoutDirection = layoutDirection, density = this).size.height
            }
            val height = maxOf(placeable.height, tallest).coerceIn(constraints.minHeight, constraints.maxHeight)
            layout(placeable.width, height) { placeable.place(0, (height - placeable.height) / 2) }
        },
    ) { Say(label) }
}

/**
 * How an editor's secret field draws while it is held kept: opened from a kept form, its stored value neither read nor
 * typed over nor shown. The fixed eight dots stand in its place ([KeptMask]), a screen reader hears [keptHeard], and
 * its Show asks through [show], which calls back once a yes has filled the field. Provided around one field of the
 * editor only ([LocalKeptField]); every other field draws as before.
 */
internal class KeptDraw(val kept: Boolean, private val ask: (filled: () -> Unit) -> Unit) {
    fun show(filled: () -> Unit) = ask(filled)
}

/** The kept state of the one editor field drawn inside it; null for every other field. */
internal val LocalKeptField = androidx.compose.runtime.compositionLocalOf<KeptDraw?> { null }

/** A kept field as a screen reader says it, [label] its name as drawn: that it is unchanged, never its dots. */
internal fun keptHeard(label: String): String = UiText.ph(Placeholder.EDITOR_SECRET_KEPT_HINT, label).shown()

/** Names a kept field by [keptHeard]; a field that is not kept ([kept] null) as before. */
internal fun Modifier.keptName(kept: KeptDraw?, label: UiText): Modifier =
    if (kept == null) this else semantics { contentDescription = keptHeard(label.shown()) }

/** A kept field's stand-in: the fixed eight dots ([MASK]) whatever the field holds, never made from a value. */
internal object KeptMask : VisualTransformation {
    override fun filter(text: AnnotatedString): androidx.compose.ui.text.input.TransformedText =
        androidx.compose.ui.text.input.TransformedText(AnnotatedString(MASK), object : androidx.compose.ui.text.input.OffsetMapping {
            override fun originalToTransformed(offset: Int): Int = MASK.length
            override fun transformedToOriginal(offset: Int): Int = 0
        })
}

/**
 * A field a recovery kit's groups are typed back into ([Field], monospaced): what is typed there cannot be copied out of
 * it. Ctrl+C, Ctrl+X, Ctrl+Insert and Shift+Delete do nothing ([isCopyOrCut]); the field's context menu offers no Copy and
 * no Cut ([withoutCopyOrCut]); and should anything in the field still ask for a copy, the clipboard it is given takes
 * nothing ([TakesNoCopy]). Typing, pasting and selecting work as in any field. (Three groups the
 * person typed must not be copyable, or they would stay on the clipboard after the lock took the kit.)
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun KitGroupField(label: UiText, value: String, onEnter: (() -> Unit)? = null, onChange: (String) -> Unit) {
    val board = androidx.compose.ui.platform.LocalClipboardManager.current
    val menu = androidx.compose.foundation.text.LocalTextContextMenu.current
    val noCopy = remember(board) { TakesNoCopy(board) }
    val noCopyMenu = remember(menu) { withoutCopyOrCut(menu) }
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.ui.platform.LocalClipboardManager provides noCopy,
        androidx.compose.foundation.text.LocalTextContextMenu provides noCopyMenu,
    ) {
        Field(label, value, mono = true, onEnter = onEnter, modifier = Modifier.onPreviewKeyEvent { isCopyOrCut(it) }, onChange = onChange)
    }
}

/** A copy or a cut by the keyboard, as Compose's text fields read them on every platform (Ctrl or ⌘ with C or X, Ctrl+Insert, Shift+Delete). */
internal fun isCopyOrCut(e: androidx.compose.ui.input.key.KeyEvent): Boolean =
    isCopyOrCut(e.key, e.isCtrlPressed, e.isMetaPressed, e.isShiftPressed)

internal fun isCopyOrCut(key: Key, ctrl: Boolean, meta: Boolean, shift: Boolean): Boolean =
    ((ctrl || meta) && (key == Key.C || key == Key.X || key == Key.Insert)) || (shift && key == Key.Delete) || key == Key.Copy || key == Key.Cut

/** The clipboard as a kit's group field sees it: a copy puts nothing there; a paste reads it as usual. */
internal class TakesNoCopy(private val base: androidx.compose.ui.platform.ClipboardManager) : androidx.compose.ui.platform.ClipboardManager {
    override fun setText(annotatedString: AnnotatedString) {}

    override fun getText(): AnnotatedString? = base.getText()

    override fun hasText(): Boolean = base.hasText()
}

/** [menu] with no Copy and no Cut: the text manager it is handed drops both; Paste and Select all stay. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
internal fun withoutCopyOrCut(menu: androidx.compose.foundation.text.TextContextMenu): androidx.compose.foundation.text.TextContextMenu =
    object : androidx.compose.foundation.text.TextContextMenu {
        @Composable
        override fun Area(
            textManager: androidx.compose.foundation.text.TextContextMenu.TextManager,
            state: androidx.compose.foundation.ContextMenuState,
            content: @Composable () -> Unit,
        ) = menu.Area(noCopyOrCut(textManager), state, content)
    }

/** [manager] without its copy and cut. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
internal fun noCopyOrCut(manager: androidx.compose.foundation.text.TextContextMenu.TextManager): androidx.compose.foundation.text.TextContextMenu.TextManager =
    object : androidx.compose.foundation.text.TextContextMenu.TextManager by manager {
        override val cut: (() -> Unit)? get() = null
        override val copy: (() -> Unit)? get() = null
    }

/**
 * The master-password field of a signed-in prompt, under the two quiet lines that say whose password it is and where
 * it is sent ([TwoQuietLines]); the field is described by both.
 */
@Composable
internal fun MasterPasswordField(s: AppSnapshot, value: String, onEnter: (() -> Unit)? = null, onChange: (String) -> Unit) {
    namingLines(s.account?.email, s.instance?.label)?.let { TwoQuietLines(it) }
    SecretField(UiText.ph(Placeholder.PASSWORD_FIELD), value, onEnter = onEnter, named = namingLines(s.account?.email, s.instance?.label), onChange = onChange)
}

/** Characters an email loses before it is shown or spoken: direction controls, zero-width characters, line breaks. */
private val EMAIL_DROPPED: Set<Int> = buildSet {
    addAll(0x202A..0x202E)
    addAll(0x2066..0x2069)
    add(0x200E)
    add(0x200F)
    add(0x061C)
    addAll(0x200B..0x200D)
    add(0x2060)
    add(0xFEFF)
    add(0x000A)
    add(0x000D)
    add(0x2028)
    add(0x2029)
    add(0x0085)
}

/** [email] as a screen shows and says it: without [EMAIL_DROPPED]'s characters, trimmed; null when nothing is left. */
internal fun cleanedEmail(email: String?): String? {
    if (email == null) return null
    val out = StringBuilder(email.length)
    var i = 0
    while (i < email.length) {
        val cp = email.codePointAt(i)
        if (cp !in EMAIL_DROPPED) out.appendCodePoint(cp)
        i += Character.charCount(cp)
    }
    return out.toString().trim().ifEmpty { null }
}

/**
 * Whose master password a screen asks for and where it is sent: the account's email, cleaned ([cleanedEmail]), or
 * null where the screen names none; and the server's full origin exactly as this computer holds it, the address the
 * password goes to. The server's own name is not part of it: it is the server's word about itself.
 */
internal class NamingLines(val account: String?, val origin: String) {
    /** The account line as a screen reader says it: "Account, " and the email. */
    val spokenAccount: String get() = UiText.ph(Placeholder.ACCOUNT_LINE_SPOKEN, account.orEmpty()).shown()

    /** The server line as a screen reader says it: "Server, " and the whole origin, never the drawn text's wrap points. */
    val spokenServer: String get() = UiText.ph(Placeholder.SERVER_LINE_SPOKEN, origin).shown()

    /** The master password field's description: both lines in one, or the server line alone where no account is named. */
    val described: String get() = account?.let { UiText.ph(Placeholder.PASSWORD_FIELD_DESCRIBED, it, origin).shown() } ?: spokenServer
}

/** The lines for [email] on [label]'s server; null only when no server is known. No email, or a blank one, names the server alone. */
internal fun namingLines(email: String?, label: InstanceLabel?): NamingLines? = label?.let { NamingLines(cleanedEmail(email), it.origin) }

/** The lines for a password prompt of the shared code: its account's email where it has one, and its server. */
internal fun promptNaming(prompt: MasterPasswordPrompt): NamingLines = NamingLines(cleanedEmail(prompt.email), prompt.instance.origin)

/** The lock's lines: the kept account and its server. */
internal fun lockNaming(locked: LockedScreen): NamingLines = promptNaming(locked.prompt)

/**
 * The sign-in's lines: the server alone, before and after an email is typed. The email is its own field on that screen,
 * so a line above it would only repeat it; the password field is still described by both ([namingLines]).
 */
@Suppress("UNUSED_PARAMETER")
internal fun signInNaming(screen: EntryScreen.SignIn, typedEmail: String): NamingLines = NamingLines(null, screen.prompt.instance.origin)

/** A zero-width space: a place a line may wrap, drawn as nothing. */
private val WRAP_POINT = Char(0x200B)

/** A word joiner: drawn as nothing, it keeps a line from wrapping on either side of it. */
private val NO_WRAP = Char(0x2060)

/**
 * [text] as drawn, with a [NO_WRAP] after each "-", so no drawn line ever ends with a "-": a line that did would read as a
 * hyphen the wrap added, and a reader would drop it ("andvari-" over "pass.com" reads as andvaripass.com). What is
 * spoken, and what describes a field, is [text] itself.
 */
internal fun hyphensKept(text: String): String = text.replace("-", "-$NO_WRAP")

/** [text] as drawn: a [WRAP_POINT] after each of [marks] from [from] on, and no line ending with a "-" ([hyphensKept]). */
private fun wrapPointsAfter(text: String, from: Int, marks: String): String {
    val out = StringBuilder(text.length + 16).append(text, 0, from)
    for (i in from until text.length) {
        out.append(text[i])
        if (text[i] in marks) out.append(WRAP_POINT)
    }
    return hyphensKept(out.toString())
}

/**
 * [origin] as drawn: a wrap point after each "/" and "." after its scheme, so a long origin wraps there and a line ends
 * with the "/" or "." it wrapped after. A line that ended before a "." could look like a whole address of its own
 * ("https://andvaripass.com" over ".evil.example"). No line ends with one of its "-" ([hyphensKept]). Only the drawn
 * text carries these marks; what is spoken and what describes a field is the origin itself.
 */
internal fun originBreaks(origin: String): String = wrapPointsAfter(origin, origin.indexOf("://").let { if (it < 0) 0 else it + 3 }, "/.")

/**
 * [email] as drawn: a wrap point after each "@", "_", "." and "/", so a long email wraps there and a line ends with the
 * mark it wrapped after; none of them reads as a mark the wrap added or dropped. No line ends with one of its "-"
 * ([hyphensKept]). Only the drawn text carries these marks; what is spoken and what describes a field is the email itself.
 */
internal fun emailBreaks(email: String): String = wrapPointsAfter(email, 0, "@_./")

/**
 * The two quiet lines above a master password field (section 4.4): a person icon and the account's email, then a server icon
 * and the server's full origin in the fixed-width face. Centred, in the quiet colour at the body size, 4 dp apart; never
 * cut, never hyphenated: each line wraps only at its wrap points ([emailBreaks], [originBreaks]), and neither line ends
 * with a "-" ([hyphensKept]). Each line is read with what it is
 * ("Account, ...", "Server, ..."); the icons are not read. Where no account is named, the server line stands alone.
 */
@Composable
internal fun TwoQuietLines(lines: NamingLines) {
    val tone = MaterialTheme.colorScheme.onSurfaceVariant
    val style = MaterialTheme.typography.bodyMedium.copy(textAlign = TextAlign.Center, hyphens = Hyphens.None)
    // 8 dp under the lines and the field's own 4 dp above it: 12 dp from the lines to the field's label.
    Column(
        Modifier.fillMaxWidth().padding(bottom = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        lines.account?.let { QuietLine(Icons.Default.Person, AnnotatedString(emailBreaks(it)), lines.spokenAccount, style, tone) }
        val drawn = originBreaks(lines.origin)
        QuietLine(Icons.Default.Dns, monospacedOrigin(drawn, drawn), lines.spokenServer, style, tone)
    }
}

/** One of [TwoQuietLines]: [icon] at the text's size and colour, set on its first line, then [text], read as [spoken]. */
@Composable
private fun QuietLine(icon: androidx.compose.ui.graphics.vector.ImageVector, text: AnnotatedString, spoken: String, style: TextStyle, tone: Color) {
    val density = LocalDensity.current
    val size = with(density) { style.fontSize.toDp() }
    val line = if (style.lineHeight.isSp) with(density) { style.lineHeight.toDp() } else size
    Row {
        Icon(icon, null, Modifier.padding(top = maxOf(0.dp, (line - size) / 2)).size(size), tint = tone)
        Spacer(Modifier.width(6.dp))
        Text(text, Modifier.weight(1f, fill = false).semantics { contentDescription = spoken }, color = tone, style = style)
    }
}

/**
 * A secret field: hidden until its own toggle shows it; the toggle names the field it belongs to. [revealed], when
 * given, is the shown state's holder, so a caller can show what it filled in (the generator).
 */
@Composable
internal fun SecretField(
    label: UiText,
    value: String,
    onEnter: (() -> Unit)? = null,
    revealed: MutableState<Boolean>? = null,
    description: UiText? = null,
    named: NamingLines? = null,
    onChange: (String) -> Unit,
) {
    val own = remember { mutableStateOf(false) }
    var show by (revealed ?: own)
    val enter = onEnter?.let { guarded(onClick = it) }
    // [description]: a line drawn elsewhere that a screen reader reads with the field, word for word; nothing is drawn.
    // [named]: whose password the field asks for and where it is sent, read with the field after its label.
    val said = listOfNotNull(description?.shown(), named?.described)
    val described = if (said.isNotEmpty()) Modifier.semantics { this[SemanticsProperties.ContentDescription] = said } else Modifier
    // Held kept in an editor: the fixed stand-in, heard as unchanged; its Show asks and shows what a yes fills in.
    val kept = LocalKeptField.current?.takeIf { it.kept }
    OutlinedTextField(
        value, onChange, Modifier.fillMaxWidth().padding(vertical = 4.dp).then(labelRoom(label)).submitOnEnter(enter).then(described).keptName(kept, label),
        label = { FieldLabel(label) }, singleLine = true,
        visualTransformation = if (kept != null) KeptMask else if (show) VisualTransformation.None else PasswordVisualTransformation(),
        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
        trailingIcon = {
            Eye(eyeButtonName(show, label).shown(), if (show) Icons.Default.VisibilityOff else Icons.Default.Visibility) {
                if (kept != null) kept.show { show = true } else show = !show
            }
        },
    )
}

/** A field's eye, named [name]: while the keyboard's focus is on it, the ring in the gold, as its field's own. */
@Composable
private fun Eye(name: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    val (source, mark) = focusMark(name, CircleShape, MaterialTheme.colorScheme.primary)
    IconButton(onClick = onClick, modifier = mark, interactionSource = source) { Icon(icon, name) }
}

@Composable
internal fun Tick(label: UiText, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    val (source, mark) = focusMark(label.shown(), MaterialTheme.shapes.small)
    Row(
        Modifier.fillMaxWidth().then(mark).toggleable(checked, source, LocalIndication.current, enabled = enabled, role = Role.Checkbox, onValueChange = guardedChange(onChange = onChange)).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked, onCheckedChange = null, enabled = enabled)
        Say(label, Modifier.padding(start = 8.dp))
    }
}

@Composable
internal fun Choice(label: UiText, detail: UiText, selected: Boolean, enabled: Boolean, onSelect: () -> Unit) {
    val (source, mark) = focusMark(label.shown(), MaterialTheme.shapes.small)
    Row(
        Modifier.fillMaxWidth().then(mark).selectable(selected, source, LocalIndication.current, enabled = enabled, role = Role.RadioButton, onClick = guarded(onClick = onSelect)).padding(vertical = 6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        RadioButton(selected, onClick = null, enabled = enabled)
        Column(Modifier.padding(start = 8.dp)) {
            Say(label)
            Say(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * The old desktop's strength line under a new master password, carried over word for word (it never gates; the floor
 * is core's [Strength.meetsMasterPasswordFloor]). In a slot of a fixed height, empty or not, so the field under it
 * does not move while the first one is typed in.
 */
@Composable
internal fun MasterPasswordStrengthHints(password: String) {
    FixedSlot(STRENGTH_SLOT) { StrengthLines(password) }
}

@Composable
private fun StrengthLines(password: String) {
    if (password.isEmpty()) return
    val score = Strength.estimateStrength(password)
    val pattern = Strength.patternWarning(password)
    // Each line through its entry, so the release check sees it; the strength word and the pattern sentence are the
    // shared code's own (Strength.label, Strength.patternWarning).
    val label = Strength.label(score)
    when {
        !Strength.meetsMasterPasswordFloor(password) ->
            Text(UiText.ph(Placeholder.STRENGTH_TOO_WEAK, label).shown(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        pattern != null ->
            Text(UiText.ph(Placeholder.STRENGTH_WEAKER_THAN_IT_LOOKS, label).shown(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
        else ->
            Text(UiText.ph(Placeholder.STRENGTH_LABEL, label).shown(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (pattern != null) Text(pattern, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
    if (Strength.masterPasswordHasNonAscii(password)) {
        Text(UiText.ph(Placeholder.STRENGTH_NON_ASCII).shown(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
    }
}

@Composable
internal fun Gap(h: Int = 12) = Spacer(Modifier.height(h.dp))

/**
 * The head of a page of its own, as the current desktop app draws Settings, Sharing and the trash: "back" with its arrow,
 * then the page's name as a large heading.
 */
@Composable
internal fun PageHeader(title: UiText, enabled: Boolean = true, onBack: () -> Unit) {
    val (source, mark) = focusMark(UiText.ph(Placeholder.BACK).shown())
    TextButton(onClick = guarded(onClick = onBack), enabled = enabled, modifier = mark, interactionSource = source) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, null)
        Say(UiText.ph(Placeholder.BACK), Modifier.padding(start = 4.dp))
    }
    Say(title, Modifier.padding(bottom = 8.dp), MaterialTheme.typography.headlineMedium)
}

/**
 * One section of a page, as the current desktop app draws each part of Settings and Sharing: a card of the page's
 * width, its content inside a 16 dp margin, and 16 dp before the next. Nothing at its edge marks a state.
 */
@Composable
internal fun SectionCard(content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth(), colors = andvariCardColors()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), content = content)
    }
    Spacer(Modifier.height(16.dp))
}

/** A section's title inside a [SectionCard], in the current app's large serif style. */
@Composable
internal fun SectionTitle(p: Placeholder) = Say(UiText.ph(p), style = MaterialTheme.typography.titleLarge)

/** A page of its own below its header: the signed-in column's width, scrolling when tall. */
@Composable
internal fun PageColumn(scroll: ScrollState = rememberScrollState(), content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 16.dp, vertical = 12.dp), content = content)
}

/**
 * A slot of a fixed [height] for lines that come and go (a strength line while typing, a line a read adds): what is in
 * it never moves what is below it, so nothing moves under a control a person is about to use (a line that grew under
 * a password field once put an operator's master password into the wrong field). Longer content scrolls inside.
 */
@Composable
internal fun FixedSlot(height: Dp, content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxWidth().height(height).verticalScroll(rememberScrollState())) {
        Column(Modifier.fillMaxWidth(), content = content)
    }
}

/**
 * A slot for lines that come and go that is as tall as what stands in it, and at most [max]: past it, its lines scroll
 * inside. Unlike [FixedSlot] it keeps no room for lines that are not there.
 */
@Composable
internal fun CappedSlot(max: Dp, content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxWidth().heightIn(max = max).verticalScroll(rememberScrollState())) {
        Column(Modifier.fillMaxWidth(), content = content)
    }
}

/**
 * A panel inside a list (an account's actions under its row in the console), as the current app draws a vault's
 * settings: a card of its own with a 16 dp margin, in the page's own tone so it stands out from the card around the
 * list. Nothing at its edge marks a state.
 */
@Composable
internal fun PanelCard(content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), content = content)
    }
}

/**
 * A list in a scroll box of a fixed [height], outlined and with its own scroll bar: a read that adds or drops rows
 * changes nothing below the box. Focus moving into a row brings it into view inside the box.
 */
@Composable
internal fun ListBox(height: Dp, content: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberScrollState()
    Box(Modifier.fillMaxWidth().height(height).border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.small)) {
        Column(Modifier.fillMaxWidth().verticalScroll(scroll).padding(start = 8.dp, end = 16.dp, top = 4.dp, bottom = 4.dp), content = content)
        VerticalScrollbar(rememberScrollbarAdapter(scroll), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
    }
}

/** The height of the slot under a new master password for its strength lines (three lines of small text, and room to wrap). */
internal val STRENGTH_SLOT = 72.dp

/** The slot under the unlock button for "unlocking" and what the unlock answered (the error bar, two lines and its dismiss). */
internal val UNLOCK_SAID_SLOT = 104.dp

/** The slot under a sign-in button for the line that names the wait while the password is checked. */
internal val BUSY_LINE_SLOT = 28.dp

/**
 * A row as the current app draws a vault in its Vaults card and an item in its list: the name's first letter in the
 * brand colour and a serif face, the name, and a quieter second line.
 */
@Composable
internal fun LetterHead(name: String, second: UiText?) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text((name.firstOrNull() ?: '?').uppercase(), color = MaterialTheme.colorScheme.primary, fontFamily = FontFamily.Serif, modifier = Modifier.padding(end = 12.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            second?.let { Say(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

/**
 * A section that opens on request, drawn as the current app draws every section of Settings and Sharing: its title in
 * the card, then the button that opens it (it reads from the server, so it is not opened by itself).
 */
@Composable
internal fun ClosedSection(title: Placeholder, enabled: Boolean, onOpen: () -> Unit) {
    SectionTitle(title)
    Gap(4)
    Second(UiText.ph(Placeholder.OPEN_SECTION), enabled = enabled) { onOpen() }
}

/** The slot under a card number for its warning (two lines). */
internal val CARD_WARNING_SLOT = 44.dp
