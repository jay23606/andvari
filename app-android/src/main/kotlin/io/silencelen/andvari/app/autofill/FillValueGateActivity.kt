package io.silencelen.andvari.app.autofill

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.autofill.AutofillManager

/**
 * andvari's value gate: the authentication behind every row the platform fills on a pick (a vetted app's own login,
 * a verified browser's login or card), in the service's answer and in an unlock's result. The platform keeps a whole
 * answer for its fill session and shows its rows again when the person moves between the fields, without asking
 * andvari; a lock, a sign-out or a wipe in between would not reach values handed over with the answer. So those rows
 * hold no value, and a pick fires this window instead.
 *
 * It shows nothing and finishes at once. It reads the form the service baked into the row ([FillBinding], never the
 * structure that arrives with the launch) and the item the row names, reads the vault again, and hands back that one
 * item's values ([DatasetBuilder.valueGateResult]) only while the vault is open now and the item still fills a row
 * that carries values for this form. Locked, signed out, or another account's vault open where the item is not: it
 * hands back nothing. Only andvari can start it (not exported).
 *
 * The person picked the row, so the item's values are read with the reads that record a use.
 */
class FillValueGateActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        val form = FillBinding.resolve(intent)
        val itemId = intent.getStringExtra(EXTRA_ITEM)?.takeIf { it.isNotEmpty() }
        val open = ContentFillSession.access(applicationContext) as? ContentFillSession.Access.Open
        val dataset = if (form != null && itemId != null && open != null) {
            runCatching {
                DatasetBuilder.valueGateResult(applicationContext, form, itemId, open.content) { id ->
                    ContentFill.loginById(open.content, id) ?: ContentFill.cardById(open.content, id)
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
