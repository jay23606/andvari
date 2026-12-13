package io.silencelen.andvari.app.autofill

import android.app.assist.AssistStructure
import android.content.res.Resources
import android.os.Build
import android.view.View
import android.view.autofill.AutofillId
import io.silencelen.andvari.core.client.autofill.BrowserCertPins
import io.silencelen.andvari.core.client.autofill.CardForm
import io.silencelen.andvari.core.client.autofill.FieldClassifier
import io.silencelen.andvari.core.client.autofill.FieldKind
import io.silencelen.andvari.core.client.autofill.FieldSignal
import io.silencelen.andvari.core.client.autofill.FormKind
import io.silencelen.andvari.core.client.autofill.RefinedForm
import io.silencelen.andvari.core.client.autofill.isCardKind

/**
 * One classified fillable field. [webDomain] is the nearest ancestor frame's
 * `getWebDomain()` — carried PER FIELD so a cross-origin iframe cannot borrow another
 * frame's domain (binding requirement). Null when no frame domain applies (native app,
 * or a frame that declared none). [signal] is the diagnostic-only "winning signal" label
 * (e.g. "hint:password", "html:type=password", "inputType:0xE1") for the Autofill-status
 * screen — it names WHICH signal classified the field, never a field value.
 * [autofillType] is the node's `View.AUTOFILL_TYPE_*` and [options] a LIST node's choice
 * labels — both METADATA describing the input control (CardFill's type-pinning consumes
 * them: forText only on TEXT nodes, forList only on LIST nodes), never anything typed.
 *
 * Generic over the id type ([FieldOf], [FormOf]) only so the fill rules can be pure functions a JVM test calls with
 * plain ids (an `AutofillId` cannot be built there); the app itself always uses [ParsedField] and [ParsedForm].
 */
typealias ParsedField = FieldOf<AutofillId>

/** See [ParsedField]. */
data class FieldOf<I>(
    val id: I,
    val kind: FieldKind,
    val webDomain: String?,
    val signal: String = "",
    val autofillType: Int = 0, // View.AUTOFILL_TYPE_NONE; TEXT(1)/LIST(3) are the fillable ones
    val options: List<String> = emptyList(),
    /** The control's declared capacity (HTML maxlength / maxTextLength; null = undeclared) —
     *  CardFill's fit-guard consumes it so a LengthFilter can never truncate a fill. */
    val maxLength: Int? = null,
    /** H21: a PASSWORD field the site hints as its NEW password (signup / change-password box).
     *  Metadata only ([NewPasswordSignal]); the fill path uses it to keep the stored password
     *  OUT of new/confirm boxes when a current-password field exists. Default false so every
     *  pre-existing construction and its verdicts stay bit-identical. */
    val isNewPassword: Boolean = false,
    /** The frame's scheme (`getWebScheme`, inherited with [webDomain]); null when the
     *  frame reports none. On an `http` frame only an address saved as http matches ([FillPlan.fieldMatches]). */
    val webScheme: String? = null,
    /** The field is an HTML element (the node carries `htmlInfo`, or sits inside one that does), or a field of a
     *  known browser's page, which a compatibility-mode browser hands over with no HTML details.
     *  In an app that is not a verified browser, such a field with no [webDomain] is a page of unknown address: it is
     *  never filled directly and never matched to the app's own login ([FillPlan.fieldFit]). */
    val isHtml: Boolean = false,
)

/**
 * The classified form. [fields] holds only USERNAME/PASSWORD fields (NONE is dropped) —
 * every existing login consumer is unchanged. [ccFields] holds the CC_* fields of a
 * card/mixed checkout ([formKind] is the form-level verdict), kept SEPARATE so nothing
 * login-shaped ever iterates a card field by accident. [appPackage] is the requesting
 * app; [allIds] is what the locked-path `setAuthentication` covers — login AND card
 * fields, so unlock-and-refill works from a card-only checkout too.
 */
typealias ParsedForm = FormOf<AutofillId>

/** See [ParsedForm]. */
data class FormOf<I>(
    val fields: List<FieldOf<I>>,
    override val appPackage: String,
    val ccFields: List<FieldOf<I>> = emptyList(),
    val formKind: FormKind = FormKind.LOGIN,
    /** The view the fill request is for — the SYSTEM's `FillContext.getFocusedId()`, never a
     *  structure flag the requesting app could set. Null when unknown: card fill then fails closed. */
    val focusedId: I? = null,
) : PackageBound {
    val allIds: List<I> get() = (fields + ccFields).map { it.id }

    /**
     * Security review 2026-10 (root cause E): the ONE frame card values may enter — the frame of the
     * field the user is filling. Card items carry no origin, so the boundary is the focused frame:
     * a processor's card iframe the user taps into fills, a third-party frame beside it that
     * declares its own cc-number gets nothing. Null (focus unknown, or not one of our classified
     * fields) → no card datasets at all.
     *
     * Card rows are offered only when the field in focus is ITSELF a card field, so
     * only [ccFields] are searched: a focused user-name or password field offers no card at all.
     */
    val cardFillFrame: FillFrame? get() = ccFields.firstOrNull { it.id == focusedId }?.let { FillFrame(it.webDomain) }

    /** Anything for the fill path to act on? Login fields, or a PAN-ANCHORED card form —
     *  [formKind] != LOGIN ⟺ some frame cluster holds a CC_NUMBER (CardForm.refine), so a
     *  stray cc-ish field (a lone "expiration" input on a passport form) never wakes the
     *  service where it stayed silent before 0.7.0. */
    val fillable: Boolean get() = fields.isNotEmpty() || formKind != FormKind.LOGIN

    /**
     * The field in focus is one of the parsed fields. The platform shows an answer's row only on a view the answer
     * names, so an answer for a form whose focus is elsewhere (a page the walk did not reach, or a browser's own
     * view) would show nothing where the person is. Unknown focus counts as not parsed.
     */
    val focusParsed: Boolean get() = focusedId != null && focusedId in allIds

    /**
     * The views a request's answer names, or null for no answer. A form with fields is answered with all of them, also
     * when the focus is elsewhere: the platform keeps one answer for its fill session and shows its rows on every view
     * the answer names, while a null answer ends that session for the screen's fields. A form with nothing to fill
     * gets no answer.
     */
    val answerIds: List<I>? get() = if (fillable) allIds else null
}

/** A frame identity for [ParsedForm.cardFillFrame]: [domain] null = native app / a frame with no domain. */
data class FillFrame(val domain: String?)

/**
 * What the structure walk reads of a node. The app reads the platform's node through [PlatformNode]; a JVM test
 * drives the same walk over a plain tree. The walk reads no text and no value.
 */
internal interface WalkNode<N : WalkNode<N, I>, I> {
    val autofillId: I?
    val importantForAutofill: Int
    val webDomain: String?
    val webScheme: String?

    /** Non-null when the node is an HTML element. */
    val htmlInfo: Any?
    val className: String?

    /** The HTML element's tag, when the node is one. */
    val htmlTag: String? get() = null

    /** `View.VISIBLE`, `View.INVISIBLE` or `View.GONE`, as the structure gives it. */
    val visibility: Int get() = View.VISIBLE

    /** The node's size on screen, in pixels, as the structure gives it (an ordinary field's size unless given). */
    val width: Int get() = 48
    val height: Int get() = 48

    /** The node's opacity, 1 unless the structure gives another. */
    val alpha: Float get() = 1f

    /** Where the node sits in its parent, in pixels, as the structure gives it. */
    val left: Int get() = 0
    val top: Int get() = 0

    /** How far the node's own content is scrolled, in pixels: its children sit that much further up and left. */
    val scrollX: Int get() = 0
    val scrollY: Int get() = 0
    val childCount: Int
    fun getChildAt(index: Int): N
}

/** The platform's node, as the walk reads it. */
internal class PlatformNode(val node: AssistStructure.ViewNode) : WalkNode<PlatformNode, AutofillId> {
    override val autofillId: AutofillId? get() = node.autofillId
    override val importantForAutofill: Int get() = node.importantForAutofill
    override val webDomain: String? get() = node.webDomain
    override val webScheme: String? get() = node.webScheme
    override val htmlInfo: Any? get() = node.htmlInfo
    override val className: String? get() = node.className
    override val htmlTag: String? get() = node.htmlInfo?.tag
    override val visibility: Int get() = node.visibility
    override val width: Int get() = node.width
    override val height: Int get() = node.height
    override val alpha: Float get() = node.alpha
    override val left: Int get() = node.left
    override val top: Int get() = node.top
    override val scrollX: Int get() = node.scrollX
    override val scrollY: Int get() = node.scrollY
    override val childCount: Int get() = node.childCount
    override fun getChildAt(index: Int): PlatformNode = PlatformNode(node.getChildAt(index))
}

/** Where a known browser's page field sits, as far as the structure shows it ([StructureParser.walkTree]). */
internal enum class FrameAt {
    /** Under the page's root with no frame between: the top document. */
    TOP,

    /** Inside a nested frame. */
    NESTED,

    /** The structure does not show which frame holds it. */
    UNTOLD,

    /** Its frame reports its own address, which the fill rules match frame by frame. */
    OWN_DOMAIN,
}

/**
 * A node the walk keeps as a candidate field, with the frame's domain and scheme it sits in. [frame] is set for a
 * known browser's page fields only. [shown] is false for a node the person cannot see: it or a node above it is not
 * VISIBLE or is fully see-through, it is smaller than 4 by 4 dp, or it lies wholly outside its page's visible area
 * ([StructureParser.walkTree]).
 */
internal class Kept<N, I>(val node: N, val id: I, val domain: String?, val scheme: String?, val html: Boolean, val frame: FrameAt? = null, val shown: Boolean = true)

/** What a walk kept, and how many nodes it visited (never more than its node cap). */
internal class Walked<N, I>(val kept: List<Kept<N, I>>, val visited: Int)

/**
 * Walks the latest AssistStructure and classifies the WHOLE FORM ONCE via the pure-Kotlin
 * [CardForm.refine] (index-aligned kinds + the frame-cluster CSC demotion + [FormKind]).
 * For card-free forms refine() is bit-identical to the old per-field
 * [FieldClassifier.classify] by construction — the demotion can only run where a
 * CC_NUMBER exists. Reads only field SIGNALS (autofillHints, inputType, htmlInfo,
 * resource id, autofill type/options) — NEVER node text/values (the one value-reading
 * path is [SaveExtractor]). Propagates each field's nearest-frame `getWebDomain()` down
 * the tree so matching and frame clustering are per-frame.
 */
object StructureParser {
    /**
     * How deep the walk goes. A browser that hands its page over through the platform's compatibility mode (Edge,
     * Samsung Internet) hangs the page's accessibility tree under its own view tree, about 15 to 25 levels deep,
     * and a login page's own tree adds tens of levels more: the old limit of 25 never reached the page. 128 leaves
     * room for both while keeping the walk's recursion short on the callback's thread.
     */
    internal const val MAX_DEPTH = 128

    /**
     * How many nodes one walk visits, over every window together. The requesting app decides the structure's size,
     * and the walk runs inside the platform's fill callback: the cap bounds that work. A large page's accessibility
     * tree runs to a few thousand nodes; past the cap the rest of the structure is not read (a field there is not
     * parsed, and no row is shown on it).
     */
    internal const val MAX_NODES = 10_000

    /** The class a browser's web content reports for the root of its page (the platform WebView's class). */
    internal const val WEB_VIEW_CLASS = "android.webkit.WebView"

    private const val CLASS_MASK = 0x0000000f // android.text.InputType.TYPE_MASK_CLASS
    private const val VARIATION_MASK = 0x00000ff0 // android.text.InputType.TYPE_MASK_VARIATION

    /** A walked node's classification inputs — signals + control metadata, no values. */
    private class Candidate(
        val id: AutofillId,
        val signal: FieldSignal,
        val domain: String?,
        val autofillType: Int,
        val options: List<String>,
        val isNewPassword: Boolean,
        val scheme: String?,
        val html: Boolean,
    )

    /** A browser andvari knows by package (the browser table, which holds every compatibility-mode browser it lists). */
    internal fun isKnownBrowser(pkg: String): Boolean = pkg in BrowserCertPins.TABLE

    /**
     * The browsers the service serves through the platform's compatibility mode (the `compatibility-package` entries
     * of its service declaration, kept in lockstep with it). Their page arrives with no frame addresses, so its frames
     * can be told apart only by the structure's nodes.
     */
    internal val COMPAT_BROWSERS: Set<String> = setOf("com.sec.android.app.sbrowser", "com.sec.android.app.sbrowser.beta", "com.microsoft.emmx")

    /**
     * The compatibility-mode browsers whose structure is known to show each nested frame of a page as a node (another
     * root of the WebView class, or an iframe element). A browser enters this set only once a structure taken from it,
     * on a page with an iframe, shows that frame; until then no page field of it is filled, since a field inside a
     * frame could not be told from one of the top document.
     */
    internal val FRAMES_SHOWN: Set<String> = emptySet()

    internal fun isCompatBrowser(pkg: String): Boolean = pkg in COMPAT_BROWSERS

    internal fun framesShownBy(pkg: String): Boolean = pkg in COMPAT_BROWSERS && pkg in FRAMES_SHOWN

    /**
     * The kept nodes a fill may reach. An app's nodes, and a browser's page fields whose frame reports its own address
     * (matched frame by frame, as before), stay. A page field without a frame address of its own stays only when the
     * structure places it in the top document ([FrameAt.TOP]) of a browser whose structure shows its frames
     * ([framesShown]) and no page field of the request sits where its frame cannot be told; otherwise none of them
     * stays. A field inside a nested frame never stays, whatever address it claims.
     */
    internal fun <N, I> fillableFrames(kept: List<Kept<N, I>>, framesShown: Boolean): List<Kept<N, I>> {
        val untold = kept.any { it.frame == FrameAt.UNTOLD }
        return kept.filter {
            when (it.frame) {
                null, FrameAt.OWN_DOMAIN -> true
                FrameAt.TOP -> framesShown && !untold
                FrameAt.NESTED, FrameAt.UNTOLD -> false
            }
        }
    }

    /**
     * The fields a fill may reach and the form is classified from: those [fillableFrames] keeps, and of them only the
     * ones the person can see ([Kept.shown]). A hidden field, in a login form or beside a card's fields in the same
     * frame, gets no value and does not count toward the form, for logins and cards alike.
     */
    internal fun <N, I> fillTargets(kept: List<Kept<N, I>>, framesShown: Boolean): List<Kept<N, I>> =
        fillableFrames(kept, framesShown).filter { it.shown }

    /**
     * Pixels per dp of the screen. The structure gives sizes in pixels and no density of its own, so the screen's
     * density is the scale; a value the system does not give counts as 1.
     */
    internal fun screenDensity(): Float = runCatching { Resources.getSystem().displayMetrics.density }.getOrNull()?.takeIf { it > 0f } ?: 1f

    fun parse(structure: AssistStructure, focusedId: AutofillId?): ParsedForm {
        val appPackage = structure.activityComponent?.packageName ?: ""
        val roots = (0 until structure.windowNodeCount).map { PlatformNode(structure.getWindowNodeAt(it).rootViewNode) }
        val walked = walkTree<PlatformNode, AutofillId>(roots, isKnownBrowser(appPackage), compat = isCompatBrowser(appPackage), density = screenDensity()).kept
        val candidates = fillTargets(walked, framesShownBy(appPackage)).map { k ->
            val node = k.node.node
            Candidate(
                id = k.id,
                signal = signalOf(node, k.domain),
                domain = k.domain,
                autofillType = node.autofillType,
                // LIST nodes' choice labels: metadata describing the picker UI (what COULD
                // be selected), never what the user typed — the walk stays value-blind.
                options = node.autofillOptions?.map(CharSequence::toString) ?: emptyList(),
                isNewPassword = isNewPassword(node),
                scheme = k.scheme,
                html = k.html,
            )
        }
        val refined = refine(candidates.map { it.signal })
        val fields = ArrayList<ParsedField>()
        val ccFields = ArrayList<ParsedField>()
        for ((i, c) in candidates.withIndex()) {
            val kind = refined.kinds[i]
            val target = when {
                kind == FieldKind.USERNAME || kind == FieldKind.PASSWORD -> fields
                kind.isCardKind -> ccFields
                else -> continue // NONE dropped, as before
            }
            target.add(ParsedField(c.id, kind, c.domain, winningSignal(c.signal, kind), c.autofillType, c.options, c.signal.maxLength, c.isNewPassword, c.scheme, c.html))
        }
        return ParsedForm(fields, appPackage, ccFields, refined.formKind, focusedId)
    }

    /**
     * Walks every window's tree, depth first, at most [maxDepth] levels down and [maxNodes] nodes in all, and keeps
     * each node that has an autofill id and does not opt out.
     *
     * In a known browser ([browser]) only the page's nodes are kept, never the browser's own views (its address bar,
     * its search and toolbar fields): a node is the page's when it or a node above it is an HTML element or the
     * page's root (the WebView class, which is how a compatibility-mode browser's page arrives, with no domain and no
     * HTML details on its fields), or when a node above it reports the page's domain. A node that reports a domain
     * for itself alone is not enough: in compatibility mode the platform sets the page's domain on the browser's
     * address bar, which is the browser's own view. The page's fields are marked as page fields ([Kept.html]), so
     * none is ever taken for a login of the browser app itself.
     *
     * Each page field of a known browser gets its [FrameAt]. In a compatibility-mode browser ([compat]) the page's root
     * is the first node of the WebView class with no address on it or above it; a field under it is in the top
     * document unless a frame node lies between: another node of the WebView class (a nested document), an iframe or
     * frame element, or a node that reports an address of its own (the field itself included). A page field outside
     * that root is [FrameAt.UNTOLD]. In another known browser a page field whose frame reports an address is
     * [FrameAt.OWN_DOMAIN], and one with no frame address is [FrameAt.UNTOLD].
     *
     * Each kept node says whether the person can see it ([Kept.shown]): not when it or a node above it is not VISIBLE
     * or has an opacity of 0, not when either side is under [MIN_SIDE_DP] (the structure's pixels divided by
     * [density]), and not when no part of it lies inside its page's visible area. That area is the outermost page node
     * with a size (a web view, or a node that reports an address or is an HTML element), narrowed by any web view
     * inside it; positions add each node's place in its parent less the parent's scroll. An app's own screens, with
     * no page node above, have no such area.
     */
    internal fun <N : WalkNode<N, I>, I> walkTree(
        roots: List<N>,
        browser: Boolean,
        maxDepth: Int = MAX_DEPTH,
        maxNodes: Int = MAX_NODES,
        compat: Boolean = false,
        density: Float = 1f,
    ): Walked<N, I> {
        val budget = Budget(maxNodes)
        val out = ArrayList<Kept<N, I>>()
        val ctx = WalkContext(browser, compat, maxDepth, budget, density)
        for (root in roots) walk(root, Inherited(null, null, false, false, false, false, true), 0, ctx, out)
        return Walked(out, budget.used)
    }

    private class Budget(val max: Int) {
        var used = 0
        val spent: Boolean get() = used >= max
    }

    private class WalkContext(val browser: Boolean, val compat: Boolean, val maxDepth: Int, val budget: Budget, val density: Float)

    /** What a node passes down to its children. */
    private class Inherited(
        val domain: String?,
        val scheme: String?,
        val html: Boolean,
        val page: Boolean,
        /** Under the compatibility-mode page's root. */
        val underRoot: Boolean,
        /** A frame node lies between the page's root and here. */
        val inFrame: Boolean,
        /** Every node above here is VISIBLE and not fully see-through. */
        val visible: Boolean,
        /** Where the children's own positions start, in the window's pixels: the parent's place less its scroll. */
        val originX: Int = 0,
        val originY: Int = 0,
        /** The page's visible area in the window's pixels, once a page node with a size lies above; null before. */
        val area: Box? = null,
    )

    /** A rectangle in the window's pixels, right and bottom excluded. */
    private class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        fun overlaps(o: Box): Boolean = left < o.right && right > o.left && top < o.bottom && bottom > o.top
        fun narrowedTo(o: Box): Box = Box(maxOf(left, o.left), maxOf(top, o.top), minOf(right, o.right), minOf(bottom, o.bottom))
    }

    /** The smallest side a field may have to be a field the person can see, in dp. */
    internal const val MIN_SIDE_DP = 4f

    private fun isFrameNode(node: WalkNode<*, *>): Boolean =
        node.className == WEB_VIEW_CLASS ||
            node.htmlTag.equals("iframe", ignoreCase = true) ||
            node.htmlTag.equals("frame", ignoreCase = true) ||
            !node.webDomain.isNullOrEmpty()

    private fun <N : WalkNode<N, I>, I> walk(
        node: N,
        up: Inherited,
        depth: Int,
        ctx: WalkContext,
        out: MutableList<Kept<N, I>>,
    ) {
        val budget = ctx.budget
        val browser = ctx.browser
        val inheritedDomain = up.domain
        val inheritedScheme = up.scheme
        val inheritedHtml = up.html
        val inheritedPage = up.page
        if (depth > ctx.maxDepth || budget.spent) return
        budget.used++
        val important = node.importantForAutofill
        // A subtree marked NO_EXCLUDE_DESCENDANTS opts itself and its children out entirely.
        if (important == View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS) return

        // This node's frame domain overrides the inherited one for itself + its subtree.
        val domain = node.webDomain?.takeIf { it.isNotEmpty() } ?: inheritedDomain
        // The scheme rides with the domain, from the same node (API 28 getWebScheme), inherited the same way
        // (as the save side takes it: the scheme the browser reported for the very frame that gave the domain).
        val scheme = node.webScheme?.takeIf { it.isNotEmpty() } ?: inheritedScheme
        // An HTML element, or anything inside one, is part of a web page whatever domain it reports
        // (the save side marks the same, SaveExtractor's `node.htmlInfo != null`).
        val html = node.htmlInfo != null || inheritedHtml
        // Part of the page in a browser: see walkTree.
        val page = html || inheritedPage || inheritedDomain != null || node.className == WEB_VIEW_CLASS
        // The compatibility-mode page's root, and whether a frame node lies between it and this node: see walkTree.
        val isRoot = ctx.compat && !up.underRoot && domain == null && node.className == WEB_VIEW_CLASS
        val underRoot = up.underRoot || isRoot
        val inFrame = up.inFrame || (up.underRoot && isFrameNode(node))
        // Hidden or see-through here hides the whole subtree; a size under the minimum hides this node only, so a
        // wrapper the structure gives no size hides none of its fields.
        val visible = up.visible && node.visibility == View.VISIBLE && node.alpha > 0f
        val x = up.originX + node.left
        val y = up.originY + node.top
        val box = Box(x, y, x + node.width, y + node.height)
        val minSide = MIN_SIDE_DP * ctx.density
        val shown = visible && node.width >= minSide && node.height >= minSide && (up.area == null || box.overlaps(up.area))
        // The page's visible area: the outermost page node with a size (a web view, or a node that reports an address
        // or is an HTML element); a web view nested inside it narrows it. A node with no size is no area.
        val pageNode = node.className == WEB_VIEW_CLASS || (up.area == null && (!node.webDomain.isNullOrEmpty() || node.htmlInfo != null))
        val area = if (pageNode && node.width > 0 && node.height > 0) up.area?.narrowedTo(box) ?: box else up.area

        val id = node.autofillId
        if (id != null && important != View.IMPORTANT_FOR_AUTOFILL_NO && (!browser || page)) {
            val frame = when {
                !browser -> null
                ctx.compat && underRoot -> if (inFrame) FrameAt.NESTED else FrameAt.TOP
                ctx.compat -> FrameAt.UNTOLD
                domain != null -> FrameAt.OWN_DOMAIN
                else -> FrameAt.UNTOLD
            }
            out.add(Kept(node, id, domain, scheme, html || browser, frame, shown))
        }
        val down = Inherited(domain, scheme, html, page, underRoot, inFrame, visible, x - node.scrollX, y - node.scrollY, area)
        for (i in 0 until node.childCount) {
            if (budget.spent) break // no child is asked for once the budget is spent
            walk(node.getChildAt(i), down, depth + 1, ctx, out)
        }
    }

    /**
     * Diagnostic label for WHICH signal group won the classification, derived by ablation
     * against the real [FieldClassifier] (never a re-implementation of its rules): replay
     * the classifier with only one signal group at a time, in the classifier's own
     * priority order, and name the first group that alone reproduces [kind]. Values only
     * name signal METADATA (hints, html type/name attr, InputType bits) — never field text.
     */
    private fun winningSignal(s: FieldSignal, kind: FieldKind): String {
        // A verdict the field's own classify() can't reproduce came from the CardForm.refine
        // post-pass — the frame-cluster CSC demotion (CC_CSC) or the G3 anchor-gated postal
        // promotion (CC_POSTAL); no single-signal ablation can name it.
        if (FieldClassifier.classify(s) != kind) {
            return if (kind == FieldKind.CC_POSTAL) "refine:postal-promotion" else "refine:csc-demotion"
        }
        if (s.hints.isNotEmpty() && FieldClassifier.classify(FieldSignal(hints = s.hints)) == kind) {
            return "hint:" + s.hints.joinToString(",") { it.take(32) }
        }
        if (FieldClassifier.classify(FieldSignal(htmlTag = s.htmlTag, htmlType = s.htmlType, htmlNameOrId = s.htmlNameOrId)) == kind) {
            return buildString {
                append("html:")
                s.htmlType?.let { append("type=").append(it.take(32)) }
                s.htmlNameOrId?.let { if (length > 5) append(","); append("name=").append(it.take(32)) }
            }
        }
        if (FieldClassifier.classify(FieldSignal(inputTypeClass = s.inputTypeClass, inputTypeVariation = s.inputTypeVariation)) == kind) {
            return "inputType:0x" + (s.inputTypeClass or s.inputTypeVariation).toString(16).uppercase()
        }
        return "combined" // only the full signal set reproduces the verdict
    }

    /**
     * Field-classification signals (metadata only — never node text/values). `internal` so the
     * save-flow's [SaveExtractor] classifies fields with the exact same signals as the fill path.
     * [frameDomain] is the node's resolved nearest-frame domain (the caller threads it in so
     * both walks resolve inheritance identically); maxLength/inputMode feed only
     * [CardForm.refine]'s CSC demotion — [FieldClassifier.classify] never reads them.
     */
    /**
     * H04/H21: the new-password flag, read from the SAME node metadata [signalOf] reads (the
     * platform/Chrome-mapped hints) plus the raw HTML `autocomplete` attribute — a belt for a
     * structure that carries the attribute without mapping it into hints. `internal` for the
     * same reason as [signalOf]: the save walk must flag exactly what the fill walk flags.
     */
    internal fun isNewPassword(node: AssistStructure.ViewNode): Boolean {
        val autocomplete = node.htmlInfo?.attributes?.firstOrNull { it.first == "autocomplete" }?.second
        return NewPasswordSignal.isNewPassword(node.autofillHints?.toList() ?: emptyList(), autocomplete)
    }

    internal fun signalOf(node: AssistStructure.ViewNode, frameDomain: String?): FieldSignal {
        val attrs = node.htmlInfo?.attributes
        return signalFrom(
            autofillHints = node.autofillHints?.toList() ?: emptyList(),
            inputType = node.inputType,
            htmlTag = node.htmlInfo?.tag,
            attr = { name -> attrs?.firstOrNull { it.first == name }?.second },
            // The Android resource id entry (native apps) is only exposed from API 30.
            idEntry = if (Build.VERSION.SDK_INT >= 30) runCatching { node.idEntry }.getOrNull() else null,
            maxTextLength = node.maxTextLength,
            hint = node.hint,
            frameDomain = frameDomain,
        )
    }

    /**
     * [signalOf]'s mapping over plain values, so it can be tested without a ViewNode. [attr] reads one html
     * attribute of the field (null for a native view). The page's own `autocomplete` attribute is read too: a
     * current-password or new-password token in it counts as that autofill hint even when the browser does not
     * hand it over in autofillHints.
     */
    internal fun signalFrom(
        autofillHints: List<String>,
        inputType: Int,
        htmlTag: String?,
        attr: (String) -> String?,
        idEntry: String?,
        maxTextLength: Int,
        hint: String?,
        frameDomain: String?,
    ): FieldSignal {
        val hints = autofillHints + passwordTokensOf(attr("autocomplete")).filter { it !in autofillHints }
        // Prefer HTML name/id (web forms); fall back to the Android resource id entry (native apps).
        val nameAttr = attr("name")
        val nameOrId = nameAttr ?: attr("id") ?: idEntry
        val inputClass = inputType and CLASS_MASK
        return FieldSignal(
            hints = hints,
            inputTypeClass = inputClass,
            inputTypeVariation = inputType and VARIATION_MASK,
            htmlTag = htmlTag,
            htmlType = attr("type"),
            htmlNameOrId = nameOrId,
            // Declared max length: HTML maxlength attr, else the platform value (-1/0 =
            // undeclared → null). inputMode: the HTML attr, with numeric-class InputType as
            // the native-app equivalent (a numeric 3-4 char password field IS inputmode-numeric).
            maxLength = attr("maxlength")?.trim()?.toIntOrNull()?.takeIf { it > 0 }
                ?: maxTextLength.takeIf { it > 0 },
            inputMode = attr("inputmode") ?: (if (inputClass == FieldSignal.CLASS_NUMBER) "numeric" else null),
            frameDomain = frameDomain,
            // The id rides htmlId ONLY when a name attr exists — even name="" counts (that is
            // precisely the shadowing case: the empty name won the ?: above and buried the id).
            // With no name attr the id already rode htmlNameOrId and must not be fed twice.
            htmlId = if (nameAttr != null) attr("id") else null,
            // Android's ONE label source (§1.2): the node's hint (floating label / placeholder
            // text) — the weakest signal, consulted only in classify()'s step-4 card gap.
            // signalOf never read a placeholder attr, so this is not a double-feed.
            labelText = hint?.takeIf { it.isNotEmpty() },
            // Chrome also hands over the field's label text as the `label` attribute. It is read only to tell a
            // passport or other travel document field, which never gets a card value (FieldClassifier.isDocumentField).
            pageLabel = attr("label")?.takeIf { it.isNotEmpty() },
        )
    }

    /** The password tokens (current-password, new-password) of an html `autocomplete` attribute, as written. */
    private fun passwordTokensOf(autocomplete: String?): List<String> =
        (autocomplete ?: "").trim().lowercase().split(Regex("\\s+"))
            .filter { it.replace("-", "").replace("_", "") in PASSWORD_MARKS }

    private val PASSWORD_MARKS = setOf("currentpassword", "newpassword")
    private val PASSWORD_HINTS = setOf("password", "currentpassword", "newpassword")

    /**
     * True when the field says it holds a password: html type=password, a password input type, or a password
     * autofill hint. Its name, id or label never makes it one: a plain text field named passport, passenger or
     * even password is not a password field, so no stored password is filled into it and nothing typed in it is
     * saved as one.
     */
    internal fun isPasswordField(s: FieldSignal): Boolean {
        if (s.htmlType?.lowercase() == "password") return true
        if (s.inputTypeClass == FieldSignal.CLASS_TEXT && s.inputTypeVariation in TEXT_PASSWORD_VARIATIONS) return true
        if (s.inputTypeClass == FieldSignal.CLASS_NUMBER && s.inputTypeVariation == FieldSignal.NUMBER_VARIATION_PASSWORD) return true
        return s.hints.any { it.lowercase().replace("_", "").replace("-", "") in PASSWORD_HINTS }
    }

    private val TEXT_PASSWORD_VARIATIONS = setOf(
        FieldSignal.VARIATION_PASSWORD, FieldSignal.VARIATION_WEB_PASSWORD, FieldSignal.VARIATION_VISIBLE_PASSWORD,
    )

    /**
     * The form's kinds as the fill walk and the save walk both use them: [CardForm.refine], where a field the
     * classifier called a password only by its name, id or label is no field at all ([isPasswordField]). It is
     * dropped before the card code demotion, so a short numeric passport year or passenger count beside a card number
     * never becomes the card's code. A card form whose only login field was such a field is a card form, not a
     * mixed one.
     */
    internal fun refine(signals: List<FieldSignal>): RefinedForm = CardForm.refine(signals) { isPasswordField(it) }
}
