package io.silencelen.andvari.core.iphone

/**
 * The names the iPhone's CSV warn-first tests use for product code. Names are aligned here and only here: each entry
 * says what it MEANS. A body that ends in the line comment "today mirror" (upper case, see the guard in jvmTest) is
 * replaced by a one-line call into product code and the comment dropped.
 */
internal object CsvWarnFirstPhoneSeam {
    /**
     * The save press of a CSV export asked of the actions directly (as a kept tap of an older list would), with
     * [formulaTick] (the formula cells' tick) and [plainTick] (the plain-text warning's tick), for the export's opening
     * [opening]; [answer] gets the one file to hand the phone, or null.
     */
    @Suppress("UNUSED_PARAMETER")
    fun saveDirect(actions: IphoneActions, formulaTick: Boolean, plainTick: Boolean, opening: Int, answer: (IphoneFile?) -> Unit) {
        actions.saveExportCsv(formulaTick, plainTick, opening, answer)
    }
}
