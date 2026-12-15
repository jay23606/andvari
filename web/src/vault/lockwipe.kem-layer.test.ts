import { beforeAll, describe, expect, it } from "vitest";
import type { ApiClient } from "../api/client";
import type { Mutation, PushResponse, SyncResponse } from "../api/types";
import { ctEquals } from "../crypto/bytes";
import { MlKem768, type MlKemKeyPair } from "../crypto/mlkem";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { Account } from "./account";
import { accountIdOfSeed, type OpenedAccount } from "./accountopen";
import { wipeAtLock } from "./lockwipe";
import { A, B, NOW, PV_B, Server, b64, bytesHold, label, person, recordingStorage, secretsIn, withContacts } from "./pqmirror.rig.testkit";
import * as S from "./pqmirror.seam.testkit";
import { SessionFence } from "./sessionfence";
import type { SharedLogSession } from "./sharedlogs";
import { type ItemWire, VaultStore } from "./store";

/**
 * Where the account's ML-KEM private key goes in a session. The shared-vault layer is handed the opened account's own
 * array and keeps no copy of it, so after the lock the key it holds reads all zero too. And nothing in this browser's
 * storage holds that key, in any text form or as bytes, though the session opened a grant with it. The lock writes
 * nothing to that storage (lockwipe.ts), so the storage is read once the grant is adopted. The opened account's own key
 * after the lock: lockwipe.kem.test.ts.
 */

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
async function opened(p: S.Person): Promise<OpenedAccount> {
  return {
    accountId: await accountIdOfSeed(p.seed),
    userId: p.userId,
    uvk: p.uvk,
    identity: p.identity,
    signing: p.signing,
    genesis: null as never,
    personalVaultId: crypto.randomUUID(),
    personalVk: randomBytes(32),
    kem: { publicKey: p.kem.ek, privateKey: p.kem.dk },
  };
}

/** An unlocked session: the opened account, its Account and its store, synced once. */
async function session() {
  const p = await person(A);
  const o = await opened(p);
  const account = Account.fromOpened(o, null);
  const fence = new SessionFence();
  const wired = fence.wrap(new HeldApi());
  const store = new VaultStore(wired as unknown as ApiClient, account, undefined, undefined, wired as unknown as ItemWire);
  store.attachFence(fence);
  await store.sync();
  return { p, o, account, store };
}

const zero = (b: Uint8Array) => b.length > 0 && b.every((x) => x === 0);

/** The ML-KEM pair the shared-vault layer of [shared] keeps to open grants sealed to this account. */
const kemHeldBy = (shared: SharedLogSession): MlKemKeyPair | null => (shared.logs as unknown as { kem?: MlKemKeyPair | null }).kem ?? null;

/** True when [dk]'s private half opens what is sealed to [ek]: a key someone holds, not one made up. */
async function opensWhatIsSealedTo(ek: Uint8Array, dk: Uint8Array): Promise<boolean> {
  const sealed = await MlKem768.encaps(ek);
  return ctEquals(await MlKem768.decaps(dk, sealed.ciphertext), sealed.sharedSecret);
}

type Recorded = ReturnType<typeof recordingStorage>;

/**
 * Where [storage] holds [dk], in any value it was ever given or holds now: in a text form, by the rig's detector, or as
 * raw bytes (a value whose characters are the key's bytes).
 */
function dkIn(storage: Recorded, dk: Uint8Array): string[] {
  const named = [["the ML-KEM private key", dk]] as const;
  const entries = [...storage.writes, ...storage.map.entries()];
  const found: string[] = [];
  if (secretsIn(entries.map(([k, v]) => `${k}=${v}`).join("\n"), named).length > 0) found.push("as text");
  if (entries.some(([k, v]) => bytesHold(Buffer.from(`${k}=${v}`, "latin1"), dk))) found.push("as bytes");
  return found;
}

describe("the account's ML-KEM private key in a session: the shared-vault layer's is zero after the lock, and storage holds none", () => {
  beforeAll(async () => {
    await initSodium();
  });

  it("the shared-vault layer is handed the opened account's own ML-KEM private key, not a copy, so after the lock the key it holds reads all zero too", async () => {
    const { p, o, account, store } = await session();
    const shared = S.newSession(p, new Server().wireFor(A), recordingStorage(), account.logKeyRing(), NOW);
    const held = kemHeldBy(shared);
    // Control: the layer holds a pair, its private key is the very array the opened account holds, and it opens what is
    // sealed to the account's ML-KEM key.
    expect(held, "the shared-vault layer holds an ML-KEM pair").not.toBeNull();
    expect(held!.privateKey, "the same array as the opened account's").toBe(o.kem!.privateKey);
    expect(await opensWhatIsSealedTo(o.kem!.publicKey, held!.privateKey)).toBe(true);
    expect(zero(held!.privateKey)).toBe(false);
    await wipeAtLock(store, account, o);
    expect(zero(held!.privateKey), "the shared-vault layer's key after the lock").toBe(true);
  });

  it("nothing in this browser's storage holds the ML-KEM private key in any text form or as bytes, though the session opened a grant with it", async () => {
    const { p, account } = await session();
    // The key to look for, as a copy: nothing the session does to its own array changes what is looked for.
    const dk = p.kem.dk.slice();
    expect(zero(dk)).toBe(false);

    // Control: the detector finds the key planted in each form, and takes no other key for it.
    const offset = new Uint8Array(dk.length + 1);
    offset.set(dk, 1);
    for (const form of [
      JSON.stringify({ k: b64(dk) }),
      Buffer.from(offset).toString("base64url"),
      Buffer.from(dk).toString("hex"),
      JSON.stringify(Array.from(dk)),
      Buffer.from(dk).toString("latin1"),
    ]) {
      const planted = recordingStorage();
      planted.set("planted", form);
      expect(dkIn(planted, dk).length, form.slice(0, 32)).toBeGreaterThan(0);
    }
    const other = recordingStorage();
    other.set("other", JSON.stringify({ k: b64(randomBytes(dk.length)) }));
    expect(dkIn(other, dk), "another key is not taken for it").toEqual([]);

    // The owner shares a vault with this account: the grant is sealed to this account's keys.
    const owner = await person(B);
    const server = new Server();
    server.seedState(B, owner.uvk, withContacts(S.keyedRecord(p, b64(p.identity.publicKey), label("Member"), b64(p.kem.ek), S.PQ_SIG_UNUSED)));
    const ownerAccount = await S.accountOf(owner, PV_B, randomBytes(32));
    const ownerSide = S.newSession(owner, server.wireFor(B), recordingStorage(), ownerAccount.logKeyRing(), NOW);
    await ownerSide.refreshState();
    expect(S.markWithKem(ownerSide.currency, A, b64(p.identity.publicKey), b64(p.kem.ek))).toBe(true);
    const created = await ownerSide.logs.append(null, { kind: "create", name: "Family" });
    if (created.kind !== "appended") throw new Error(`test: create: ${created.kind}`);
    const v = created.vaultId;
    expect(S.appended(await ownerSide.logs.append(v, { kind: "add", contactUserId: A, role: "writer", releaseUncompared: false })), "shared").toBe(true);

    // This account's session, over a storage that records every write, opens the grant with its ML-KEM key and adopts it.
    server.seedState(A, p.uvk, withContacts(S.keyedRecord(owner, b64(owner.identity.publicKey), label("Owner"), b64(owner.kem.ek), S.PQ_SIG_UNUSED)));
    const stored = recordingStorage();
    const mine = S.newSession(p, server.wireFor(A), stored, account.logKeyRing(), NOW);
    await mine.refreshState();
    expect(S.markWithKem(mine.currency, B, b64(owner.identity.publicKey), b64(owner.kem.ek))).toBe(true);
    mine.noteGrantRow(v, { wrappedVk: "", signedGrant: server.grantOf(v, A) });
    mine.noteVaultMeta(v, server.metas.get(v)!);
    expect((await mine.onSharedVault(v, null))?.kind, "asked").toBe("ask");
    expect((await mine.answer(mine.pendingAsks()[0]!, true)).kind, "adopted with the account's ML-KEM key").toBe("adopted");
    expect(stored.writes.length, "the session stored its state").toBeGreaterThan(0);
    expect(dkIn(stored, dk), "once the grant is adopted").toEqual([]);
  });
});
