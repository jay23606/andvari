package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.WhoCanRecover
import io.silencelen.andvari.core.app.fake.FakeScene

/**
 * What the Android not-confirmed tests need that the code does not have yet. Today both look a name up and find none,
 * so the tests are red by assertion and compile.
 *
 * BUILDER:
 * - [NOT_CONFIRMED]: the new state itself (for example `WhoCanRecover.NOT_CONFIRMED`).
 * - [scene]: the shared fake's scene whose account state holds no recovery record, so that the fake's recovery screen
 *   shows the new state (add it to `FakeScene` and `FakeScenes`, and point this at it).
 */
internal object A359NotConfirmedAndroidSeam {
    val NOT_CONFIRMED: WhoCanRecover? = WhoCanRecover.NOT_CONFIRMED
    val scene: FakeScene? = FakeScene.RECOVERY_NOT_CONFIRMED
}
