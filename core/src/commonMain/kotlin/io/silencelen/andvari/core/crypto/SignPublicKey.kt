package io.silencelen.andvari.core.crypto

/**
 * The one check of an Ed25519 public key that is about to be STORED as a sign-in or kit key (spec 01 §3): register,
 * password change, the upgrade, and every kit setup or commit take a key only when [accepts] says yes (`400
 * bad_auth_pub`, the kit's `400 bad_recovery_pub`). In order:
 *  1. exactly [BYTES] bytes;
 *  2. a canonical encoding: `y < p` (p = 2^255 - 19), and the sign bit is clear where `y` has no `x` other than 0
 *     (`y = 1` and `y = p - 1`);
 *  3. not one of libsodium's small-order encodings ([SMALL_ORDER], compared with the sign bit ignored, as libsodium
 *     compares them);
 *  4. `crypto_sign_ed25519_pk_to_curve25519` maps it (libsodium refuses a point off the curve or off the main
 *     subgroup there).
 * Where a request also carries a proof made by that key, the caller verifies that proof strictly as well.
 * libsodium's `crypto_core_ed25519_is_valid_point` is deliberately not used.
 */
object SignPublicKey {
    const val BYTES = 32

    private fun table(vararg rows: String): List<ByteArray> = rows.map { Bytes.fromHexLower(it) ?: error("table row") }

    /** libsodium's small-order list (`ge25519_has_small_order`), as a fixed table; byte 31's top bit is not compared. */
    val SMALL_ORDER: List<ByteArray> = table(
        // 0 (order 4)
        "0000000000000000000000000000000000000000000000000000000000000000",
        // 1 (order 1)
        "0100000000000000000000000000000000000000000000000000000000000000",
        // order 8
        "26e8958fc2b227b045c3f489f2ef98f0d5dfac05d3c63339b13802886d53fc05",
        // order 8
        "c7176a703d4dd84fba3c0b760d10670f2a2053fa2c39ccc64ec7fd7792ac037a",
        // p - 1 (order 2)
        "ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
        // p, read as 0 (order 4)
        "edffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
        // p + 1, read as 1 (order 1)
        "eeffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
    )

    /** True when [key] passes every step above. Never throws. */
    fun accepts(crypto: CryptoProvider, key: ByteArray): Boolean {
        if (key.size != BYTES) return false
        if (!isCanonical(key) || hasSmallOrder(key)) return false
        return runCatching { crypto.ed25519PkToCurve25519(key).size == BYTES }.getOrDefault(false)
    }

    /** `y < p`, and no sign bit on `y = 1` or `y = p - 1` (their only `x` is 0). [key] must be [BYTES] long. */
    fun isCanonical(key: ByteArray): Boolean {
        require(key.size == BYTES)
        val top = key[31].toInt() and 0x7f
        var allHigh = top == 0x7f
        for (i in 1..30) if (key[i].toInt() and 0xff != 0xff) allHigh = false
        if (allHigh && (key[0].toInt() and 0xff) >= 0xed) return false
        val signBit = key[31].toInt() and 0x80 != 0
        if (!signBit) return true
        var restZero = top == 0
        for (i in 1..30) if (key[i].toInt() != 0) restZero = false
        val yIsOne = restZero && key[0].toInt() == 1
        val yIsPMinusOne = allHigh && (key[0].toInt() and 0xff) == 0xec
        return !(yIsOne || yIsPMinusOne)
    }

    /** [key] equals a [SMALL_ORDER] row, the top bit of byte 31 not compared. [key] must be [BYTES] long. */
    fun hasSmallOrder(key: ByteArray): Boolean {
        require(key.size == BYTES)
        return SMALL_ORDER.any { row ->
            var same = true
            for (i in 0 until 31) if (row[i] != key[i]) same = false
            same && (row[31].toInt() and 0x7f) == (key[31].toInt() and 0x7f)
        }
    }
}
