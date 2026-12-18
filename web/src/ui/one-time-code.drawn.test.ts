// The item detail's one-time code row and breach check, drawn: the row holds only the current code (never the key),
// drops it at the end of its period and asks again (at once inside the grace, a new ask after it); Copy copies the code
// on show. The breach check asks nothing and leaves the grace shut.
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { act, createElement } from "react";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { ApiClient } from "../api/client";
import type { ItemDoc, Mutation, PushResponse, SyncResponse, WireItem } from "../api/types";
import type { KdfParams } from "../crypto/keys";
import { initSodium } from "../crypto/sodium";
import { normalizeTotp, parseOtpauthUri, totpCode } from "../crypto/totp";
import { signedEnroll, testOperatorKey } from "../testing/signedaccount.testkit";
import { WebAskGate } from "../vault/askgate";
import { type ItemWire, VaultStore } from "../vault/store";
import { answerShowAsk, showOrCopyAsk } from "./askanswer.testkit";
import { ASK_CANCEL, ASK_TITLE_SHOW } from "./copy";
import { buttonNamed, click, closePage, draw, type Drawn, openPage, settle } from "./dom.testkit";
import { Detail } from "./Vault";

const KDF: KdfParams = { v: 1, alg: "argon2id13", ops: 1, memBytes: 8192 };
/** The key that must never reach the screen or the clipboard. */
const KEY = "JBSWY3DPEHPK3PXP";
const PW = "pw-otc2";
/** A wall clock 25 s into a 30 s step: the first code has 5 s left. */
const T = 1_800_000_025_000;
/** The drawn lines' marks, built from their code points so this file stays plain ASCII. */
const DASH = String.fromCharCode(0x2014);
const WARN = String.fromCharCode(0x26a0);
const CHECK = String.fromCharCode(0x2713);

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

async function storeWith(doc: ItemDoc): Promise<{ store: VaultStore; id: string }> {
  const recovery = await testOperatorKey();
  const { account } = await signedEnroll({
    inviteToken: "otc-t2",
    email: "otcdrawn@example.com",
    displayName: "otc",
    password: "pw-enrl",
    kdfParams: KDF,
    recoveryPublicKey: recovery.publicKey,
    recoveryEk: recovery.ek, recoveryFingerprint: recovery.fp,
  });
  const vaultId = account.personalVaultId;
  const id = account.newItemId();
  const up = account.encryptItem(vaultId, id, doc);
  const items: WireItem[] = [{ itemId: id, vaultId, rev: 1, createdAt: 0, updatedAt: 1, deleted: false, conflict: false, formatVersion: up.formatVersion, attachmentIds: [], blob: up.blob }];
  const api = new FakeApi();
  api.queue.push({ rev: 2, full: true, vaults: [], grants: [], items, removedGrants: [] });
  const store = new VaultStore(api as unknown as ApiClient, account, undefined, undefined, api as unknown as ItemWire);
  await store.sync();
  return { store, id };
}

const LOGIN: ItemDoc = { type: "login", name: "Mail", login: { username: "robin", password: PW, totp: KEY } };
const BAD_KEY: ItemDoc = { type: "login", name: "Odd", login: { username: "robin", password: "pw-odd2", totp: "not a key at all !" } };

const noop = (): void => {};
function drawItem(store: VaultStore, itemId: string, client: Partial<ApiClient> = {}): Promise<Drawn> {
  const item = store.get(itemId)!;
  return draw(createElement(Detail, { item, client: client as ApiClient, store, policy: null, readOnly: true, copyOut: false, moveTargets: [], onUsed: noop, onEdit: noop, onDelete: async () => {}, onMoved: noop, onBack: noop }));
}

function gateOf(store: VaultStore): WebAskGate {
  const gate = (store as unknown as { askGate: unknown }).askGate;
  if (!(gate instanceof WebAskGate)) throw new Error("the rig: the store has the web's own gate");
  return gate;
}

/** The code the row draws (its digits, spaces taken out), or null when no code is drawn. */
function drawnCode(page: ParentNode): string | null {
  const digits = page.querySelector('.totp span[aria-hidden="true"]');
  return digits === null ? null : (digits.textContent ?? "").replace(/\s/g, "");
}

async function codeAt(seconds: number): Promise<string> {
  return totpCode(parseOtpauthUri(normalizeTotp(KEY)), seconds);
}

/** Moves the faked clocks (wall, monotonic and the row's ticks) by [ms], then lets the row's work settle. */
async function pass(ms: number): Promise<void> {
  await act(async () => {
    vi.advanceTimersByTime(ms);
  });
  await settle();
}

async function sha1Upper(text: string): Promise<string> {
  const d = new Uint8Array(await crypto.subtle.digest("SHA-1", new TextEncoder().encode(text)));
  return [...d].map((b) => b.toString(16).padStart(2, "0")).join("").toUpperCase();
}

const vaultTsx = readFileSync(fileURLToPath(new URL("./Vault.tsx", import.meta.url)), "utf8");
/** The source of Vault.tsx from [from] up to [to]. */
function slice(from: string, to: string): string {
  const start = vaultTsx.indexOf(from);
  const end = vaultTsx.indexOf(to, start);
  expect(start, `${from} moved`).toBeGreaterThan(-1);
  expect(end, `${to} moved`).toBeGreaterThan(start);
  return vaultTsx.slice(start, end);
}

let screen: Drawn | null = null;
beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  openPage();
});
afterEach(async () => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
  await screen?.unmount();
  screen = null;
  await closePage();
});

describe("the one-time code row", () => {
  it("after Show and the yes draws the current code; the key is never on the page or the clipboard, and Copy copies the code on show", async () => {
    const { store, id } = await storeWith(LOGIN);
    const writes: string[] = [];
    vi.stubGlobal("navigator", { userAgent: navigator.userAgent, clipboard: { writeText: async (v: string) => void writes.push(v), readText: async () => writes.at(-1) ?? "" } });
    const reads = vi.spyOn(store, "oneTimeCode");
    screen = await drawItem(store, id);
    await click(screen.page.querySelector('[aria-label="Show One-time code"]')!);
    await answerShowAsk(screen.page);
    await settle();
    const now = Math.floor(Date.now() / 1000);
    const code = drawnCode(screen.page);
    expect([await codeAt(now), await codeAt(now - 1)]).toContain(code);
    expect(screen.page.innerHTML).not.toContain(KEY);
    expect(reads).toHaveBeenCalledTimes(1);
    await click(screen.page.querySelector(".totp")!);
    expect(writes[0]).toBe(code);
    expect(writes.join(" ")).not.toContain(KEY);
    expect(reads).toHaveBeenCalledTimes(1);
  });

  it("a key that makes no code draws the unreadable state after the yes", async () => {
    const { store, id } = await storeWith(BAD_KEY);
    screen = await drawItem(store, id);
    await click(screen.page.querySelector('[aria-label="Show One-time code"]')!);
    await answerShowAsk(screen.page);
    await settle();
    expect(screen.page.querySelector(`[aria-label="One-time code ${DASH} unreadable"]`)).not.toBeNull();
    expect(drawnCode(screen.page)).toBe("invalid");
    expect(screen.page.innerHTML).not.toContain("not a key at all");
  });

  it("at the period's end inside the grace the next code comes at once; after the grace the code is gone and a new ask is up", async () => {
    const { store, id } = await storeWith(LOGIN);
    vi.useFakeTimers({ toFake: ["setInterval", "clearInterval", "Date", "performance"], now: T });
    screen = await drawItem(store, id);
    await click(screen.page.querySelector('[aria-label="Show One-time code"]')!);
    await answerShowAsk(screen.page);
    await settle();
    expect(drawnCode(screen.page)).toBe(await codeAt(T / 1000));
    await pass(5_000);
    expect(showOrCopyAsk(screen.page), "inside the grace no new ask").toBeNull();
    expect(drawnCode(screen.page)).toBe(await codeAt(T / 1000 + 5));
    await pass(30_000);
    expect(drawnCode(screen.page), "the code past its period").toBeNull();
    const ask = showOrCopyAsk(screen.page);
    expect(ask, "a new ask after the grace").not.toBeNull();
    expect(ask!.querySelector("h2")?.textContent).toBe(ASK_TITLE_SHOW);
    expect(gateOf(store).opensNow()).toBe(false);
    await click(buttonNamed(ask!, ASK_CANCEL));
    expect(drawnCode(screen.page)).toBeNull();
    expect(screen.page.querySelector('[aria-label="Show One-time code"]')).not.toBeNull();
  });

  it("the detail never asks for the key: no hidden-value read of the one-time code field (the editor's setup key Show stays)", () => {
    for (const src of [slice("export function Detail(", "function TrashView("), slice("function HiddenTotp(", "function SecretInput("), slice("function TotpView(", "function HealthLine(")]) {
      expect(src).not.toContain('"totp"');
      expect(src).not.toContain("requestSecret");
      expect(src).not.toContain("secretForAsk");
    }
    expect(slice("export function Editor(", "function StrengthBar(")).toContain('toggleShown("totp")');
  });
});

describe("the breach check line", () => {
  it("draws the count with no ask, sends one 5-hex prefix, and the grace stays shut", async () => {
    const { store, id } = await storeWith(LOGIN);
    const own = await sha1Upper(PW);
    const ranges: string[] = [];
    const client = { hibpRange: async (prefix: string) => (ranges.push(prefix), `${own.slice(5)}:3\r\n${"0".repeat(35)}:1`) };
    screen = await drawItem(store, id, client as unknown as Partial<ApiClient>);
    await click(buttonNamed(screen.page, "Check breach exposure"));
    await settle();
    expect(showOrCopyAsk(screen.page)).toBeNull();
    expect(gateOf(store).ask).toBeNull();
    expect(gateOf(store).opensNow()).toBe(false);
    expect(ranges).toEqual([own.slice(0, 5)]);
    expect(screen.page.textContent).toContain(`${WARN} found in 3 breaches ${DASH} change it`);
    expect(screen.page.innerHTML).not.toContain(own.slice(5));
  });

  it("draws the clean and the failed lines as before", async () => {
    const { store, id } = await storeWith(LOGIN);
    let body: string | null = `${"0".repeat(35)}:1`;
    const client = {
      hibpRange: async () => {
        if (body === null) throw new Error("offline");
        return body;
      },
    };
    screen = await drawItem(store, id, client as unknown as Partial<ApiClient>);
    await click(buttonNamed(screen.page, "Check breach exposure"));
    await settle();
    expect(screen.page.textContent).toContain(`${CHECK} not in any known breach`);
    body = null;
    await click(buttonNamed(screen.page, "Check breach exposure"));
    await settle();
    expect(screen.page.textContent).toContain("breach check unavailable");
    expect(showOrCopyAsk(screen.page)).toBeNull();
  });
});
