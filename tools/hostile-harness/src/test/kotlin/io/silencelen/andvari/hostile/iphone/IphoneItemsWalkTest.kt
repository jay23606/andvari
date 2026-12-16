package io.silencelen.andvari.hostile.iphone

import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.hostile.world
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * An item made, changed and deleted on the iPhone through the content its model hands, over the REAL engine and the
 * real server in its test mode, and read back on a second iPhone signed in to the same account (a second [IphoneWalk],
 * the same engine and model). Every change reaches the server as one push.
 */
class IphoneItemsWalkTest {
    /**
     * A member signed in on the iPhone and on a second iPhone. On the first, an item is made, then its name and password
     * are changed, then it is deleted, each followed by a sync of the second: the second lists it, then lists the changed
     * one with its new password, then lists it no more. Each change was one push, nothing is said and nothing escapes on
     * either, at every step.
     */
    @Test fun anItemMadeChangedAndDeletedOnTheIphoneIsSeenSoOnASecondDevice() = world {
        operator()
        member("bob")
        IphoneWalk(this, "iphone").use { p ->
            IphoneWalk(this, "second").use { q ->
                p.signIn("bob@example.org")
                q.signIn("bob@example.org")
                suspend fun quiet(at: String) {
                    for (w in listOf(p, q)) {
                        assertNull(w.onMain { w.m.saidOn(w.api.snapshot) }, "$at: nothing is said on ${w.tag}")
                        assertNull(w.m.wentWrong.value, "$at: nothing went wrong on ${w.tag}")
                        w.crashes.none()
                    }
                }
                suspend fun onePush(at: String, mark: Int) =
                    assertEquals(1, proxy.requests(WireRoute.PUSH, "iphone", mark).size, "$at: one push reached the server: ${proxy.tail()}")

                var mark = proxy.mark()
                assertEquals(ActionResult.Ok, p.save("Bank", "first password 1"), "made: ${proxy.tail()}")
                assertEquals(ActionResult.Ok, p.sync())
                onePush("made", mark)
                assertEquals(ActionResult.Ok, q.sync())
                assertEquals(listOf("Bank"), q.names(), "the second lists it")
                quiet("made")

                val id = p.onMain { p.content().state.items.single().itemId }
                mark = proxy.mark()
                assertEquals(ActionResult.Ok, p.onMain { p.content().saveLogin(id, login("Bank account", "second password 2"), null) }, "changed: ${proxy.tail()}")
                assertEquals(ActionResult.Ok, p.sync())
                onePush("changed", mark)
                assertEquals(ActionResult.Ok, q.sync())
                assertEquals(listOf("Bank account"), q.names(), "the second lists the changed one")
                // A show on the second asks first: the yes typed into its ask opens the grace the read below uses.
                val shown = CompletableDeferred<String?>()
                q.onMain { assertNotNull(q.m.askAgain).requestSecret(id, SecretField.PASSWORD, SecretUse.SHOW) { shown.complete(it) } }
                q.onMain { q.m.answerAsk(Steps.PASSWORD) }
                assertNotNull(withTimeout(30_000) { shown.await() }, "the yes hands the show")
                assertEquals("second password 2", assertNotNull(q.onMain { q.content().revealSecret(id, SecretField.PASSWORD) }), "with its new password")
                quiet("changed")

                mark = proxy.mark()
                assertEquals(ActionResult.Ok, p.onMain { p.content().deleteItem(id) }, "deleted: ${proxy.tail()}")
                assertEquals(ActionResult.Ok, p.sync())
                onePush("deleted", mark)
                assertEquals(ActionResult.Ok, q.sync())
                assertEquals(emptyList(), q.names(), "the second lists it no more")
                assertEquals(emptyList(), p.names(), "nor does the iPhone")
                quiet("deleted")
            }
        }
    }
}
