package io.silencelen.andvari.core.iphone

/**
 * The one name the iPhone's incoming-vault test needs that the code does not have yet.
 *
 * BUILDER: [isMark] answers whether [row], one of the rows [IphoneSharingRows.incomingRows] draws for an offered vault,
 * is the row that says the sender's comparison codes were not compared (for example a line whose id ends in a part of
 * its own). Replace the right-hand side only, with a read of the row and nothing else. Today no such row is drawn, so
 * it answers false and the test that needs it is red by assertion.
 */
internal object IphoneIncomingUncomparedSeam {
    @Suppress("UNUSED_PARAMETER")
    fun isMark(row: IphoneRow): Boolean = row.id.endsWith(".${IphoneSharingRows.INCOMING_UNCOMPARED}")
}
