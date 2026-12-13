package io.silencelen.andvari.core.crypto

/**
 * Installs on [spy] an ML-KEM engine that keeps a copy of every key it is asked to encapsulate to, and returns that list,
 * so a test outside the crypto code can see which key a seal went to. It lives in the crypto test package because only
 * that package may name the engine. No placeholder: every API here exists before the change.
 */
internal fun watchEncapsTargets(spy: HybridSealTestSeam.Spy, base: CryptoProvider): MutableList<ByteArray> {
    val inner = base.mlKem768().engine
    val seen = ArrayList<ByteArray>()
    spy.engine = object : MlKemEngine by inner {
        override fun encaps(ek: ByteArray, m: ByteArray): KemEncapsulation {
            seen += ek.copyOf()
            return inner.encaps(ek, m)
        }
    }
    return seen
}
