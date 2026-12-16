package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.RecoveryApi
import io.silencelen.andvari.core.app.RecoveryChangeResult
import io.silencelen.andvari.core.app.RecoveryScreen
import io.silencelen.andvari.core.app.WhoCanRecover
import kotlin.test.assertNotNull

/**
 * The two names the not-confirmed tests need that the code does not have yet.
 *
 * BUILDER:
 * - [NOT_CONFIRMED]: replace the right-hand side with the new state itself (for example `WhoCanRecover.NOT_CONFIRMED`).
 *   Today it looks the state up by name and finds none, so every test that needs the state is red by assertion
 *   ("the state does not exist yet"), and the controls still compile and run.
 * - [chooseOnlyMe]: the "Only me" answer Android and desktop offer in the not-confirmed state. Today the one
 *   private-posture write the API has is [RecoveryApi.turnOffOperatorRecovery] (`setPosture(PRIVATE)`, one
 *   `PUT /account/recovery` with posture `private`). If the product adds an intent of its own for this answer, CALL it
 *   here; a copy of product code in this seam proves nothing.
 */
internal object A359NotConfirmedSeam {
    val NOT_CONFIRMED: WhoCanRecover? = WhoCanRecover.NOT_CONFIRMED

    suspend fun chooseOnlyMe(api: RecoveryApi, screen: RecoveryScreen, password: String): RecoveryChangeResult =
        api.turnOffOperatorRecovery(screen, password)

    /** The state, or a failed assertion while it does not exist. */
    fun notConfirmed(): WhoCanRecover = assertNotNull(NOT_CONFIRMED, "the not-confirmed state does not exist yet")
}
