package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.client.CardData

/**
 * Who asked for a fill: the app's package, and the web domain of the page the form is on (null for an app's own form).
 * A fill unlock's yes covers only a pick by the requester it was started for ([UnlockForFilling], [FillOnePick]). A
 * requester whose package is blank binds nothing: no fill unlock's one fill covers a pick by it, not even a pick by the
 * same blank requester.
 */
data class FillRequester(val appPackage: String, val webDomain: String?)

/**
 * The one pick of a fill: the road a phone's fill windows take to the values of the item picked. Each pick hands its
 * values once: at once when the pick is covered (the one fill a fill unlock was started for, picked by the same requester
 * within the grace; the grace of a yes; or a platform that asks nothing before a fill), otherwise after the yes of the
 * FILL ask the pick puts on show ([AskAgainApi]), or null on a cancel, a lock or an end. The values are read only then.
 *
 * A pick from another requester asks, and neither takes nor voids the one fill. The one fill is taken by the first pick
 * by its requester, a login's or a card's.
 */
interface FillOnePick {
    /** One pick of the login [itemId] by [requester]: its values for a fill, once, or null. */
    fun fillOnePick(itemId: String, requester: FillRequester, onResult: (FillCredential?) -> Unit)

    /** One pick of the card [itemId] by [requester]: the whole card for a fill, once, or null. */
    fun fillOneCardPick(itemId: String, requester: FillRequester, onResult: (CardData?) -> Unit)
}
