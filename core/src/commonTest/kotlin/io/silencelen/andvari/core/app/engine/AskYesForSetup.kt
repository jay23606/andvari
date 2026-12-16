package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AskMethod
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * For a test whose subject is not the ask: the ask on show answered with [password] through the real answer path, as
 * the person types it. An export's opening puts its own ask on show, even inside a grace, and that yes covers that one
 * export only; the yes to a show, copy or fill opens the grace. Fails, by name, when no ask is on show or the yes leaves
 * it there.
 */
internal fun EngineAppApi.answerTheAskForSetup(password: String) {
    val ask = assertIs<AskState.Asking>(snapshot.ask, "an ask is on show")
    if (ask.method == AskMethod.BIOMETRIC) useMasterPasswordForAsk()
    answerAskWithPassword(password.toCharArray())
    assertNull(snapshot.ask, "the yes took the ask away")
}

/**
 * For a test whose subject is not the ask: the phone's one pick of the login [itemId] for a fill, the road its value gate
 * takes, with the FILL ask it puts on show answered with [password]; inside a grace an earlier yes opened, the pick is
 * handed at once and nothing is asked. Either way the grace is open after it, so the test's own fills go on. The pick
 * records the use of [itemId] that a fill of it within the content's use window repeats, so no use is counted twice.
 * Fails, by name, when the pick is not handed the login's values.
 */
internal fun EngineAppApi.pickForAFillForSetup(itemId: String, password: String) {
    var handed = false
    fillOnePick(itemId) { handed = it != null }
    if (snapshot.ask != null) answerTheAskForSetup(password)
    assertTrue(handed, "the pick was handed the login's values")
}

/**
 * For a test whose subject is not the ask: the show of [field] of [itemId] asked for, as a screen asks it, and its ask
 * answered with [password]. The yes opens the grace the test's own reads then use; the show records the use of [itemId]
 * that a read of it within the content's use window repeats.
 */
internal fun EngineAppApi.showForSetup(itemId: String, field: SecretField, password: String) {
    requestSecret(itemId, field, SecretUse.SHOW) {}
    answerTheAskForSetup(password)
}
