// The store's two roads for the item detail: the current one-time code (asked like a show; never the key) and the
// breach check of one login's password (inside the store; a count only, with no ask and no grace).
import { beforeAll, describe, expect, it } from "vitest";
import type { ApiClient } from "../api/client";
import type { ItemDoc, Mutation, PushResponse, SyncResponse, WireItem } from "../api/types";
import type { KdfParams } from "../crypto/keys";
import { initSodium } from "../crypto/sodium";
import { parseOtpauthUri, normalizeTotp, totpCode } from "../crypto/totp";
import { signedEnroll, testOperatorKey } from "../testing/signedaccount.testkit";
import { openAskGrace } from "./askanswer.testkit";
import { WebAskGate } from "./askgate";
import { type ItemWire, VaultStore } from "./store";

const KDF: KdfParams = { v: 1, alg: "argon2id13", ops: 1, memBytes: 8192 };
/** A one-time code key that must never leave the store, and a password whose hash the fake range lists. */
const KEY = "JBSWY3DPEHPK3PXP";
const PW = "pw-otc1";

class FakeApi {
  queue: SyncResponse[] = [];
  rev = 1;
  async sync(): Promise<SyncResponse> {
    const resp = this.queue.shift() ?? { rev: this.rev, full: false, vaults: [], grants: [], items: [], removedGrants: [] };
    this.rev = Math.max(this.rev, resp.rev);
    return resp;
  }
  async pushMutations(mutations: Mutation[]): Promise<PushResponse> {
    return { rev: ++this.rev, results: mutations.map((m) => ({ mutationId: m.mutationId, status: "applied" as const, newItemRev: 2 })) };
  }
}

async function storeWith(docs: Record<string, ItemDoc>): Promise<{ store: VaultStore; ids: Record<string, string> }> {
  const recovery = await testOperatorKey();
  const { account } = await signedEnroll({
    inviteToken: "otc-t1",
    email: "otc@example.com",
    displayName: "otc",
    password: "pw-enrl",
    kdfParams: KDF,
    recoveryPublicKey: recovery.publicKey,
    recoveryEk: recovery.ek, recoveryFingerprint: recovery.fp,
  });
  const vaultId = account.personalVaultId;
  const ids: Record<string, string> = {};
  const items: WireItem[] = [];
  for (const [k, doc] of Object.entries(docs)) {
    const itemId = account.newItemId();
    ids[k] = itemId;
    const up = account.encryptItem(vaultId, itemId, doc);
    items.push({ itemId, vaultId, rev: 1, createdAt: 0, updatedAt: 1, deleted: false, conflict: false, formatVersion: up.formatVersion, attachmentIds: [], blob: up.blob });
  }
  const api = new FakeApi();
  api.queue.push({ rev: 2, full: true, vaults: [], grants: [], items, removedGrants: [] });
  const store = new VaultStore(api as unknown as ApiClient, account, undefined, undefined, api as unknown as ItemWire);
  await store.sync();
  return { store, ids };
}

const LOGIN: ItemDoc = { type: "login", name: "Mail", login: { username: "robin", password: PW, totp: KEY } };
const BAD_KEY: ItemDoc = { type: "login", name: "Odd", login: { username: "robin", password: "pw-odd1", totp: "not a key at all !" } };
const NO_KEY: ItemDoc = { type: "login", name: "Plain", login: { username: "robin", password: "pw-pl1" } };
const NOTE: ItemDoc = { type: "note", name: "Plan", notes: "the boat key hangs by the north door" };

function gateOf(store: VaultStore): WebAskGate {
  const gate = (store as unknown as { askGate: unknown }).askGate;
  if (!(gate instanceof WebAskGate)) throw new Error("the rig: the store has the web's own gate");
  return gate;
}

async function sha1Upper(text: string): Promise<string> {
  const d = new Uint8Array(await crypto.subtle.digest("SHA-1", new TextEncoder().encode(text)));
  return [...d].map((b) => b.toString(16).padStart(2, "0")).join("").toUpperCase();
}

beforeAll(async () => {
  await initSodium();
});

describe("the current one-time code", () => {
  it("outside the grace answers nothing and asks nothing", async () => {
    const { store, ids } = await storeWith({ login: LOGIN });
    expect(await store.oneTimeCode(ids.login!)).toBeNull();
    expect(gateOf(store).ask).toBeNull();
  });

  it("after the yes answers exactly the code, its seconds left and its period, and never the key", async () => {
    const { store, ids } = await storeWith({ login: LOGIN });
    await openAskGrace(store);
    const answer = await store.oneTimeCode(ids.login!);
    const now = Math.floor(Date.now() / 1000);
    expect(answer).not.toBeNull();
    expect(typeof answer).toBe("object");
    const got = answer as { code: string; secondsRemaining: number; periodSeconds: number };
    expect(Object.keys(got).sort()).toEqual(["code", "periodSeconds", "secondsRemaining"]);
    expect(got.periodSeconds).toBe(30);
    expect(got.secondsRemaining >= 1 && got.secondsRemaining <= 30).toBe(true);
    const cfg = parseOtpauthUri(normalizeTotp(KEY));
    expect([await totpCode(cfg, now), await totpCode(cfg, now - 1)]).toContain(got.code);
    const text = JSON.stringify(answer);
    expect(text).not.toContain(KEY);
    expect(text.toLowerCase()).not.toContain("otpauth");
  });

  it("a key that makes no code answers unreadable, and only after the yes", async () => {
    const { store, ids } = await storeWith({ odd: BAD_KEY });
    expect(await store.oneTimeCode(ids.odd!)).toBeNull();
    await openAskGrace(store);
    expect(await store.oneTimeCode(ids.odd!)).toBe("unreadable");
  });

  it("a login with no key, and an item that is gone, answer nothing", async () => {
    const { store, ids } = await storeWith({ plain: NO_KEY });
    await openAskGrace(store);
    expect(await store.oneTimeCode(ids.plain!)).toBeNull();
    expect(await store.oneTimeCode("no-such-item")).toBeNull();
  });

  it("a closed store and a refusing gate answer nothing, inside what was the grace", async () => {
    const one = await storeWith({ login: LOGIN });
    await openAskGrace(one.store);
    gateOf(one.store).endAtLock();
    expect(await one.store.oneTimeCode(one.ids.login!)).toBeNull();
    const two = await storeWith({ login: LOGIN });
    await openAskGrace(two.store);
    two.store.close();
    expect(await two.store.oneTimeCode(two.ids.login!)).toBeNull();
  });

  it("is asked again after its own wait: a store closed while the code is made answers nothing", async () => {
    const { store, ids } = await storeWith({ login: LOGIN });
    await openAskGrace(store);
    const running = store.oneTimeCode(ids.login!);
    store.close();
    expect(await running).toBeNull();
  });
});

describe("the breach check of one login", () => {
  it("answers the count from one 5-hex prefix, asks nothing and leaves the grace shut", async () => {
    const { store, ids } = await storeWith({ login: LOGIN });
    const own = await sha1Upper(PW);
    const asked: string[] = [];
    const range = async (prefix: string): Promise<string | null> => {
      asked.push(prefix);
      return `${own.slice(5)}:7\r\n${"0".repeat(35)}:1`;
    };
    const count = await store.checkBreach(ids.login!, range);
    expect(count).toBe(7);
    expect(asked).toEqual([own.slice(0, 5)]);
    expect(gateOf(store).ask).toBeNull();
    expect(gateOf(store).opensNow()).toBe(false);
    expect(store.openItem(ids.login!)).toBeUndefined();
  });

  it("answers 0 for a password the range does not list, and nothing when the range could not be fetched", async () => {
    const { store, ids } = await storeWith({ login: LOGIN });
    expect(await store.checkBreach(ids.login!, async () => `${"0".repeat(35)}:1`)).toBe(0);
    expect(await store.checkBreach(ids.login!, async () => null)).toBeNull();
    expect(
      await store.checkBreach(ids.login!, async () => {
        throw new Error("offline");
      }),
    ).toBeNull();
  });

  it("a gone item and a note send nothing", async () => {
    const { store, ids } = await storeWith({ note: NOTE });
    const asked: string[] = [];
    const range = async (prefix: string): Promise<string | null> => {
      asked.push(prefix);
      return "";
    };
    expect(await store.checkBreach("no-such-item", range)).toBeNull();
    expect(await store.checkBreach(ids.note!, range)).toBeNull();
    expect(asked).toEqual([]);
  });

  it("a store closed while the password is hashed sends nothing", async () => {
    const { store, ids } = await storeWith({ login: LOGIN });
    const asked: string[] = [];
    const running = store.checkBreach(ids.login!, async (prefix) => {
      asked.push(prefix);
      return "";
    });
    store.close();
    expect(await running).toBeNull();
    expect(asked).toEqual([]);
  });
});
