package io.silencelen.andvari.app

import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.Security
import javax.net.ssl.SSLContext
import kotlin.test.Test
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * A Robolectric class left at its default must not break the JDK's own TLS for the rest of the test process.
 *
 * All the unit tests share one process. Were Conscrypt put first among the security providers (Robolectric's own default),
 * the JDK's table of TLS key-exchange groups would read its curve parameters from Conscrypt the first time any TLS is
 * made, could not take the binary-field curves, and would fail for good: every later TLS case in the process would fail
 * with it, whichever class it is in (the bell socket tests among them), only because of the order the classes ran in.
 * The unit tests run with Robolectric's Conscrypt off (app-android/build.gradle.kts), so this class, at its default,
 * leaves the JDK's providers as they are.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class TlsAfterRobolectricDefaultTest {
    @Test
    fun theJdksOwnTlsStillWorksInsideARobolectricClassAtItsDefault() {
        val made = runCatching {
            SSLContext.getInstance("TLS", "SunJSSE").apply { init(null, null, null) }.createSSLEngine("localhost", 443).supportedProtocols.size
        }
        assertTrue(made.isSuccess && made.getOrThrow() > 0, "the JDK's TLS in this process: ${made.exceptionOrNull()}")
        assertNotEquals("Conscrypt", Security.getProviders().first().name, "the first security provider")
    }
}
