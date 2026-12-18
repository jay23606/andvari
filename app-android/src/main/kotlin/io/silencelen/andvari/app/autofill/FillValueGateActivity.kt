package io.silencelen.andvari.app.autofill

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.view.autofill.AutofillManager
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.fragment.app.FragmentActivity
import io.silencelen.andvari.app.AndvariTheme
import io.silencelen.andvari.app.trust.TrustModel
import io.silencelen.andvari.app.trust.TrustSeam
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.FillCredential
import io.silencelen.andvari.core.app.FillOnePick
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.VaultItem

/**
 * andvari's value gate: the authentication behind every row the platform fills on a pick (a vetted app's own login,
 * a verified browser's login or card), in the service's answer and in an unlock's result. The platform keeps a whole
 * answer for its fill session and shows its rows again when the person moves between the fields, without asking
 * andvari; a lock, a sign-out or a wipe in between would not reach values handed over with the answer. So those rows
 * hold no value, and a pick fires this window instead.
 *
 * It reads the form the service baked into the row ([FillBinding], never the structure that arrives with the launch)
 * and the item the row names. For a login or a card that still fills a row on this form while the vault is open, it
 * asks the app for that one item's values through the one pick ([FillOnePick]), naming the form as the one asking for
 * them. When no ask is due (a fill unlock for this same form, or the 30 seconds after a yes), the values come at once:
 * the window shows nothing and finishes. When the ask to fill is due, the window shows that ask and nothing else
 * ([FillAsk]): the master password dialog or the fingerprint prompt. A yes hands back that one item's values
 * ([DatasetBuilder.valueGateResult]); a cancel, Back, or leaving the window cancels the ask and hands back nothing.
 * Locked, signed out, or another account's vault open where the item is not: it hands back nothing. Only andvari can
 * start it (not exported).
 */
class FillValueGateActivity : FragmentActivity() {
    private val model: TrustModel by lazy { TrustSeam.model(applicationContext) }

    /** Whether a dropped touch has been told about once ([FillWindow]). */
    private val obscuredTold = BooleanArray(1)

    private var form: ParsedForm? = null
    private var itemId: String? = null

    /** True while the one pick waits on its answer; the answer is taken once. */
    private var waiting = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The window may show the master password dialog: keep it out of screen recordings and casts.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        // Other apps' overlays are hidden while the window is shown (API 31+).
        if (Build.VERSION.SDK_INT >= 31) window.setHideOverlayWindows(true)
        // Touches through another window are dropped here too ([FillWindow]).
        window.decorView.filterTouchesWhenObscured = true
        // Default result is CANCELED: anything but a yes hands back nothing.
        setResult(RESULT_CANCELED)

        val form = FillBinding.resolve(intent)
        val itemId = intent.getStringExtra(EXTRA_ITEM)?.takeIf { it.isNotEmpty() }
        val open = ContentFillSession.access(applicationContext) as? ContentFillSession.Access.Open
        val kind = if (form == null || itemId == null || open == null) null else kindThatFills(form, itemId, open.content)
        if (form == null || itemId == null || kind == null) {
            finish(); return
        }
        this.form = form
        this.itemId = itemId
        waiting = true
        // A pick that needs no ask answers inside this call, and the window finishes here, having drawn nothing.
        val picking = if (kind == Kind.CARD) {
            (model.api as? FillOnePick)?.fillOneCardPick(itemId, requester = fillRequester(form)) { card ->
                runOnUiThread { answerCard(card) }
            }
        } else {
            (model.api as? FillOnePick)?.fillOnePick(itemId, requester = fillRequester(form)) { cred ->
                runOnUiThread { answer(cred) }
            }
        }
        if (picking == null) {
            // No one pick on this app interface: nothing is handed back.
            waiting = false
            finish(); return
        }
        if (isFinishing) return
        onBackPressedDispatcher.addCallback(this) { stopWaiting() }
        val ask = FillAsk(this, model, onCancel = ::stopWaiting)
        setContent { AndvariTheme { Box(Modifier.fillMaxSize()) { ask.OnShow() } } }
    }

    /** On Android 10 and 11 a touch while the window is partly covered is dropped ([FillWindow]). */
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean = FillWindow.dispatch(this, ev, obscuredTold) { super.dispatchTouchEvent(it) }

    override fun onStop() {
        super.onStop()
        stopWaiting()
    }

    override fun onDestroy() {
        stopWaiting()
        super.onDestroy()
    }

    /** The kinds of item the gate hands values for. */
    private enum class Kind { LOGIN, CARD }

    /** Whether [itemId] is a login or a card that fills a row on [form] now, and which; null when not. No value is read. */
    private fun kindThatFills(form: ParsedForm, itemId: String, content: VaultContent): Kind? = runCatching {
        val kind = when {
            ContentFill.isLogin(content, itemId) -> Kind.LOGIN
            ContentFill.isCard(content, itemId) -> Kind.CARD
            else -> null
        }
        val trusted = TrustedBrowsers.isTrusted(applicationContext, form.appPackage)
        kind?.takeIf { ContentFill.offersFor(content, form, trusted).any { it.itemId == itemId } }
    }.getOrNull()

    /** The pick still waits: its ask to fill is cancelled, and the window finishes with nothing. */
    private fun stopWaiting() {
        if (!waiting) return
        if ((model.api.snapshot.ask as? AskState.Asking)?.use == SecretUse.FILL) model.cancelAsk()
        answer(null)
    }

    /** A login's answer: [cred] gives this login's values for the form; null gives nothing. */
    private fun answer(cred: FillCredential?) {
        if (!waiting) return
        val open = ContentFillSession.access(applicationContext) as? ContentFillSession.Access.Open
        if (cred == null || open == null) return answerOnce(null, null)
        answerOnce(open) { id -> ContentFill.loginWithPicked(open.content, id, cred) }
    }

    /** A card's answer: [card] gives this card's values for the form; null gives nothing. */
    private fun answerCard(card: CardData?) {
        if (!waiting) return
        val open = ContentFillSession.access(applicationContext) as? ContentFillSession.Access.Open
        if (card == null || open == null) return answerOnce(null, null)
        answerOnce(open) { id -> ContentFill.cardWithPicked(open.content, id, card) }
    }

    /** The pick's answer, taken once: [build] makes the picked item from the values the pick handed; null gives nothing. */
    private fun answerOnce(open: ContentFillSession.Access.Open?, build: ((String) -> VaultItem?)?) {
        if (!waiting) return
        waiting = false
        val form = form
        val itemId = itemId
        val dataset = if (build != null && form != null && itemId != null && open != null) {
            runCatching {
                DatasetBuilder.valueGateResult(applicationContext, form, itemId, open.content) { id ->
                    if (id == itemId) build(id) else null
                }
            }.getOrNull()
        } else {
            null
        }
        if (dataset != null) {
            ContentFillSession.HardLock.arm(applicationContext)
            val result = Intent().putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, dataset)
            // Unmarked, the platform keeps these values in place of the picked row for the rest of its fill session
            // and fills them again on a later tap without asking this gate, even after andvari locks. From Android 12
            // the mark below makes the result count for this one pick only, so every pick asks the gate again.
            // Known limit: Android 10 and 11 have no such mark, so there a picked row stays filled with its values
            // for the rest of that fill session.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                result.putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT_EPHEMERAL_DATASET, true)
            }
            setResult(RESULT_OK, result)
        }
        finish()
    }

    companion object {
        private const val EXTRA_ITEM = "io.silencelen.andvari.autofill.GATE_ITEM"

        /** The gate's launch for [itemId] on [form]: both baked into the row's own intent. */
        fun bake(context: Context, form: ParsedForm, itemId: String): Intent =
            FillBinding.bake(Intent(context, FillValueGateActivity::class.java), form).putExtra(EXTRA_ITEM, itemId)
    }
}
