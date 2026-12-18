package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider

/**
 * Deterministic conflict-copy id (spec 03 §5): UUIDv4-shaped, derived from
 * sha256("conflict|itemId|rev"). Concurrent materializers across members/devices converge
 * on ONE copy id, absorbed by the server's idempotent existing-item path — a divergence
 * here between implementations silently doubles conflict copies, which is why the
 * derivation is vector-pinned (spec/test-vectors/conflictcopy.json) and shared: SyncEngine
 * calls this, vector-gen generates from it, and web/src/vault/store.ts mirrors it
 * byte-for-byte.
 */
object ConflictCopy {
    fun id(crypto: CryptoProvider, itemId: String, rev: Long): String =
        Bytes.uuidV4FromBytes(crypto.sha256("conflict|$itemId|$rev".encodeToByteArray()))

    /**
     * The mark id of the held version [blob] of [itemId] (its sealed bytes as kept): sha256("copyput|itemId|blob") shaped
     * as a UUID, the label and shaping the web client keys a conflict copy's mark with. One held version has one mark id,
     * whatever flagged rev displaced it, so each version is kept as a copy source of its own under it. Read without a key.
     */
    fun markId(crypto: CryptoProvider, itemId: String, blob: String?): String =
        Bytes.uuidV4FromBytes(crypto.sha256("copyput|$itemId|${blob ?: ""}".encodeToByteArray()))
}
