package io.silencelen.andvari.core.iphone

/**
 * THE SEAM OF THE TESTS OF THE VAULT'S SEARCH IN THE BAR AND ITS PULL TO SYNC: the only test file of this set that
 * whoever makes the change may edit, and only to align a name (a function, a parameter, a class, a field) with the code
 * the change adds. The tests were written ahead of the change; no assertion, fixture value or test step outside this
 * file changes without a written yes.
 *
 * Each entry says what it must MEAN. The right-hand side is today's code. Entries marked PLACEHOLDER stand in for
 * something today's code does not have: today they compile against the real calls and do not do what they mean, so the
 * tests that need them fail; the change replaces the body with a call to the product's own code of that meaning. A body
 * holds no rule of its own (no `if` on a page, a kind or a state): the rule is the product's.
 *
 * What the tests hold, in short: the vault list's search field is drawn in the page's top bar as the system's search
 * field, with the input's own words as its placeholder, and is no longer a row among the list's; what is typed in it
 * searches exactly as before. The list offers a pull to sync in place of its Sync now press: a pull starts the very sync
 * Sync now started, by the same road and under the same conditions, and Swift awaits its end. The end is said once, when
 * that sync ends (done, failed, or cut by a lock or the model's end), and at once where no sync starts and none runs. A
 * pull while a sync runs starts none and waits for the one that runs.
 */
internal object VaultPullSeam {

    /**
     * PLACEHOLDER. MEANING: [input] is drawn in the page's top bar as the system's search field (its label as the
     * placeholder), never as a row among the list's rows.
     *
     * TODAY: false: no input is drawn in the bar. MUST BECOME: the product's flag of the input, for example `input.inBar`.
     */
    fun inBar(input: IphoneRow.Input): Boolean = input.inBar

    /**
     * PLACEHOLDER. MEANING: an echoed input of id [id] and kind [kind], made over [form] by the product's own builder of
     * an input and asked to stand in the bar; the product decides whether an input of that kind may.
     *
     * TODAY: the builder with no such ask. MUST BECOME: the same builder with the ask, for example `form.input(..., inBar = true)`.
     */
    fun barInput(form: IphoneForm, id: String, kind: IphoneInputKind): IphoneRow.Input =
        form.input(id, IphoneSentences.placeholder(IphonePlaceholder.VAULT_SEARCH), kind, false, false, false, true, null, inBar = true)

    /**
     * PLACEHOLDER. MEANING: the pull to sync [list] offers, kept as Swift keeps the list it drew; null where the list
     * offers none. Calling it is the pull Swift's refresh control makes: it hands the product the callback [done] that
     * Swift awaits, which the product calls once, when the sync the pull started or joined ends, or at once where none
     * starts and none runs.
     *
     * TODAY: null: no list offers a pull. MUST BECOME: the product's pull of the list, called as Swift calls it, for
     * example `list.refresh?.let { r -> { done: () -> Unit -> r.pull(done) } }`.
     */
    fun pull(list: IphoneRowList): ((() -> Unit) -> Unit)? = list.refresh?.let { r -> { done: () -> Unit -> r.pull(done) } }
}
