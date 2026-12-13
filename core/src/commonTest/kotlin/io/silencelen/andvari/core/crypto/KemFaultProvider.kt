package io.silencelen.andvari.core.crypto

/**
 * A provider like [base] whose ML-KEM a test can make fail while it runs, with every other call [base]'s own:
 *
 * - [encapsThrows]: the platform's engine throws on every encapsulation (after the shared code's input checks passed);
 * - [decapsThrows]: the engine throws on every decapsulation;
 * - [noEngine]: the provider answers as a platform with no ML-KEM engine at all, with its not-available exception.
 *
 * With all three off it is [base]. [encapsCalls] counts the encapsulations that reached the engine.
 */
internal class KemFaultProvider(private val base: CryptoProvider) : CryptoProvider by base {
    var encapsThrows = false
    var decapsThrows = false
    var noEngine = false
    var encapsCalls = 0
        private set

    override fun mlKem768(): MlKemEngineAccess {
        if (noEngine) throw CryptoException(ML_KEM_NOT_AVAILABLE)
        val real = base.mlKem768()
        return MlKemEngineAccess(object : MlKemEngine by real.engine {
            override fun encaps(ek: ByteArray, m: ByteArray): KemEncapsulation {
                encapsCalls++
                if (encapsThrows) throw IllegalStateException("the ML-KEM engine failed")
                return real.engine.encaps(ek, m)
            }

            override fun decaps(dk: ByteArray, ct: ByteArray): ByteArray {
                if (decapsThrows) throw IllegalStateException("the ML-KEM engine failed")
                return real.engine.decaps(dk, ct)
            }
        })
    }
}
