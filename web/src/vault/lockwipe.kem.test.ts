import { beforeAll, describe, expect, it } from "vitest";
import type { ApiClient } from "../api/client";
import type { Mutation, PushResponse, SyncResponse } from "../api/types";
import { ctEquals } from "../crypto/bytes";
import { MlKem768 } from "../crypto/mlkem";
import { accountKemFromIdentitySeed } from "../crypto/pqseam.testkit";
import { boxKeypairFromSeed, randomBytes, signKeypairFromSeed } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { Account } from "./account";
import { accountIdOfKeys, accountIdOfSeed, type OpenedAccount } from "./accountopen";
import { wipeAtLock } from "./lockwipe";
import { SessionFence } from "./sessionfence";
import { type ItemWire, VaultStore } from "./store";

/**
 * The lock drops the account's ML-KEM private key exactly as it drops its X25519 one: the opened account holds the
 * ML-KEM pair the product derives from its identity seed, and after the lock its decapsulation key is all zero, as its
 * X25519 private key is. This file reads none of the shared-vault test kits, so it runs as it is against a build from
 * before the opened account held its ML-KEM pair. The shared-vault layer's copy and the browser's storage:
 * lockwipe.kem-layer.test.ts.
 */

const USER = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";

class HeldApi {
  rev = 1;
  async sync(): Promise<SyncResponse> {
    return { rev: this.rev, full: true, vaults: [], grants: [], items: [], removedGrants: [] };
  }
  async pushMutations(mutations: Mutation[]): Promise<PushResponse> {
    return { rev: ++this.rev, results: mutations.map((m) => ({ mutationId: m.mutationId, status: "applied" as const, newItemRev: 1 })) };
  }
}

/** The account as an unlock opens it: the identity seed's keys and the ML-KEM pair the product derives from that seed. */
async function opened(): Promise<OpenedAccount> {
  const seed = randomBytes(32);
  const kem = await accountKemFromIdentitySeed(seed);
  return {
    accountId: await accountIdOfSeed(seed),
    userId: USER,
    uvk: randomBytes(32),
    identity: boxKeypairFromSeed(seed),
    signing: signKeypairFromSeed(seed),
    genesis: null as never,
    personalVaultId: crypto.randomUUID(),
    personalVk: randomBytes(32),
    kem: { publicKey: kem.ek, privateKey: kem.dk },
  };
}

/** An unlocked session: the opened account, its Account and its store, synced once. */
async function session() {
  const o = await opened();
  const account = Account.fromOpened(o, null);
  const fence = new SessionFence();
  const wired = fence.wrap(new HeldApi());
  const store = new VaultStore(wired as unknown as ApiClient, account, undefined, undefined, wired as unknown as ItemWire);
  store.attachFence(fence);
  await store.sync();
  return { o, account, store };
}

const zero = (b: Uint8Array) => b.length > 0 && b.every((x) => x === 0);

/** True when [dk]'s private half opens what is sealed to [ek]: a key someone holds, not one made up. */
async function opensWhatIsSealedTo(ek: Uint8Array, dk: Uint8Array): Promise<boolean> {
  const sealed = await MlKem768.encaps(ek);
  return ctEquals(await MlKem768.decaps(dk, sealed.ciphertext), sealed.sharedSecret);
}

describe("a lock drops the account's ML-KEM private key exactly as it drops the X25519 one", () => {
  beforeAll(async () => {
    await initSodium();
  });

  it("after a lock the account's ML-KEM private key is all zero, exactly like its X25519 private key", async () => {
    const { o, account, store } = await session();
    const kem = o.kem!;
    const dk = kem.privateKey;
    const x25519 = o.identity.privateKey;
    // Control: the pair is the identity seed's own (the account ID over the opened keys is the one the product derives
    // from the seed alone), its private half opens what is sealed to its public half, and neither private key is zero.
    expect(await accountIdOfKeys(o.identity.publicKey, kem.publicKey)).toBe(o.accountId);
    expect(dk.length).toBe(MlKem768.DK_BYTES);
    expect(await opensWhatIsSealedTo(kem.publicKey, dk)).toBe(true);
    expect({ mlkem: zero(dk), x25519: zero(x25519) }).toEqual({ mlkem: false, x25519: false });
    await wipeAtLock(store, account, o);
    expect(store.isClosed()).toBe(true);
    expect({ mlkem: zero(dk), x25519: zero(x25519) }).toEqual({ mlkem: true, x25519: true });
  });
});
