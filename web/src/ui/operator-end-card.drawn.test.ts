import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { createElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient } from "../api/client";
import type { Json } from "../api/decode";
import { browserStorage, memoryStorage } from "../api/devicesecret";
import { b64, f3Accounts, honestGenesisB64, OTHER_USER, PERSONAL_VAULT, type RigAccount, USER } from "../crypto/accountf3rig.testkit";
import { DEFAULT_KDF_PARAMS } from "../crypto/keys";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { FIRST_EMAIL, FIRST_ORIGIN, FIRST_PASSWORD, firstCard, firstWrapKey, v2KeysJson } from "../vault/operatorfirst.web.testkit";
import { keepPolicyWipeNotice } from "../vault/policywipe";
import { App } from "./App";
import {
  CREATE_ACCOUNT_HERE, ENDED_COPY_OPEN, ENDED_COPY_READ, fill, OPERATOR_NOT_ON_WEB, OPERATOR_UNSENT_MANY, OPERATOR_UNSENT_ONE, OPERATOR_UNSENT_UNKNOWN, POLICY_WIPE_ALL_SENT,
  POLICY_WIPE_HELD_KEPT, POLICY_WIPE_HELD_KEPT_ONE, POLICY_WIPE_HELD_UNSENT_ONE, POLICY_WIPE_NOTHING_LOST, POLICY_WIPE_SENT_FOR_YOUR_VAULTS, POLICY_WIPE_UNSENT_MANY, policyWipeText,
  SESSION_ENDED_HELD, SIGN_IN, SIGN_IN_ENDED_KEPT, SIGN_IN_ENDED_KEPT_OPERATOR, UNSENT_LOST_MANY, UNSENT_LOST_ONE, UNSENT_SEND_FIRST_SIGN_IN, UNSENT_UNKNOWN, withoutLastSentence,
} from "./copy";
import { buttonsNamed, click, closePage, draw, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { createWebContext, type WebContext } from "./opensession";
import { webStorage } from "./restorestop.testkit";
import { loadSession, REVOKE_UNCONFIRMED, saveSession } from "./session";
import { endByClientDecision, firstScreenAccount, sessionEndLine } from "./sessionend";
import { SIGN_OUT_ARMED_LABEL, SIGN_OUT_LABEL, SIGN_OUT_QUESTION, SIGN_OUT_QUESTION_OPERATOR } from "./SignOutLink";
import { Welcome } from "./Welcome";

/*
 * The card a person lands on after this browser ended a sign-in by itself and kept the copy, because changes made here
 * were not sent (App endByClient): drawn as App draws it, from the session record without its pair and the line App
 * says. For the operator account, which no browser opens, its copy here included, the card says the operator line, the
 * count in that account's own words, what stays and Sign out, and offers neither the sign-in nor the copy; its Sign out
 * asks in that account's own words too, with no way to send the changes first. For every other reason the card is as it
 * was. The operator account's card is read from this browser's stored card, never from App's line alone, so it holds
 * after a reload, when App's notice of the end is gone. With nothing unsent, App signs out instead and lands on the first
 * screen, which after the operator account's end does not offer that account. Where the stored card names the account
 * before its unlock card is drawn, that card offers no unlock, and its held session is ended once, also across a reload.
 *
 * The notice App says after a server's rule removed a copy here is read against the stored card too: for the copy of the
 * account it names as the operator, no line says that changes were sent first or that held copies open again at an
 * unlock, since a browser does neither for that account. For every other account the notice is as it was.
 */

/** The kit's time limit at a sign-in: the other reason this browser ends a sign-in by itself, in Welcome's own words. */
const KIT_TIMEOUT_NOTICE = /const KIT_TIMEOUT_NOTICE = "([^"]+)";/.exec(readFileSync(fileURLToPath(new URL("./Welcome.tsx", import.meta.url)), "utf8"))![1]!;

/** The changes this browser's copy holds unsent, as Sign out counts them at its click and App at its end (null: it cannot tell). */
const queue = vi.hoisted(() => ({ unsent: 0 as number | null }));
vi.mock("./session", async (real) => {
  const r = await real<typeof import("./session")>();
  return { ...r, unsentChangeCount: async () => queue.unsent };
});

/** The server's rules App reads at its start. */
const RULES = {
  minVersion: {}, kdfParams: { ...DEFAULT_KDF_PARAMS }, autoLockSeconds: 300, clipboardClearSeconds: 30, offlineCacheAllowed: true, sessionAccessTtlSeconds: 3600, sessionRefreshTtlDays: 30,
  attachmentMaxBytes: 1_000_000, itemAttachmentsMaxBytes: 4_000_000, signup: { mode: "open", full: false, powBits: 0, ageConfirmRequired: false }, totpRequired: false,
};

let alice: RigAccount;
let bob: RigAccount;
let served: Uint8Array[] = [];
let drawn: Drawn[] = [];
let salt: Uint8Array;
let wk: Uint8Array;
/** The account keys the server serves (none: an empty answer), and a step run once while they are on their way. */
let keysJson: { [k: string]: Json } | null = null;
let duringKeys: (() => Promise<void>) | null = null;
/** The refresh token each end of a session carries, in order. */
const ended: string[] = [];

beforeAll(async () => {
  await initSodium();
  [alice, bob] = f3Accounts() as [RigAccount, RigAccount];
  salt = randomBytes(16);
  wk = await firstWrapKey(salt);
});
beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
  keysJson = null;
  duringKeys = null;
  ended.length = 0;
  vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
    const route = `${init?.method ?? "GET"} ${new URL(url, FIRST_ORIGIN).pathname}`;
    const json = (body: unknown) => new Response(JSON.stringify(body), { status: 200, headers: { "Content-Type": "application/json" } });
    if (route === "GET /api/v1/instance") return json({ cards: served.map(b64), rotations: [] });
    if (route === "GET /api/v1/client-policy") return json({ ...RULES, serverTime: Date.now() });
    if (route === "POST /api/v1/auth/end-session") ended.push(String((JSON.parse(String(init?.body ?? "{}")) as { refreshToken?: unknown }).refreshToken));
    if (route === "GET /api/v1/account/keys" && duringKeys !== null) {
      const step = duringKeys;
      duringKeys = null;
      await step();
    }
    if (route === "GET /api/v1/account/keys" && keysJson !== null) return json(keysJson);
    return json({});
  });
  vi.stubGlobal(
    "WebSocket",
    class {
      send(): void {}
      close(): void {}
    },
  );
  queue.unsent = 0;
});
afterEach(async () => {
  for (const d of drawn) await d.unmount();
  drawn = [];
  vi.unstubAllGlobals();
});
afterAll(async () => {
  await closePage();
});

/** The origin pinned at the server's first card (naming bob); with [handover], advanced to card 1, which names alice (account USER). */
async function pinnedContext(handover: boolean): Promise<WebContext> {
  const card0 = firstCard(bob, 0, null, bob, OTHER_USER);
  served = [card0];
  const ctx = createWebContext(new ApiClient(FIRST_ORIGIN), FIRST_ORIGIN, memoryStorage(), null);
  const g = await ctx.pins.begin(FIRST_ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error(`test: the Trust Gate, not ${g.kind}`);
  ctx.pins.confirmTrustGate(g.ticket);
  if (handover) {
    served = [card0, firstCard(bob, 1, card0, alice, USER)];
    expect((await ctx.pins.refresh(FIRST_ORIGIN)).kind).toBe("ok");
  }
  return ctx;
}

/**
 * The card App lands on after it ended this browser's sign-in of account USER with [notice], with [unsent] changes not
 * sent (null: it cannot tell): the copy kept, the record without its pair, the line App says (with the line of a
 * session end the server did not confirm last, when [revoke] says so), drawn as ended by this browser. [storedCardNames]:
 * the card this browser stored names the account as the operator (as it does whenever App ends a sign-in with that line).
 */
async function cardAfterTheEnd(notice: string, unsent: number | null, revoke: "confirmed" | "unconfirmed" = "confirmed", storedCardNames = notice === OPERATOR_NOT_ON_WEB): Promise<HTMLElement> {
  const ctx = await pinnedContext(storedCardNames);
  localStorage.setItem(`andvari.cacheOptIn.${USER}`, "1");
  saveSession({ baseUrl: FIRST_ORIGIN, userId: USER, personalVaultId: PERSONAL_VAULT, email: FIRST_EMAIL, tokens: { accessToken: "a", refreshToken: "r" } });
  queue.unsent = unsent;
  const end = endByClientDecision(ctx.client, notice, unsent);
  if (end.kind !== "kept") throw new Error(`test: the copy kept, not ${end.kind}`);
  const line = revoke === "confirmed" ? end.line : [end.line, REVOKE_UNCONFIRMED].join(" ");
  openPage();
  const d = await draw(
    createElement(Welcome, {
      ctx, policy: null, policyError: false, onRetryPolicy: async () => {}, mode: { unlock: end.session }, notice: line, endedByBrowser: true,
      onReady: () => {}, onForget: () => {},
    }),
  );
  drawn.push(d);
  await vi.waitFor(() => expect(buttonsNamed(d.page, SIGN_OUT_LABEL).length).toBe(1), { timeout: 10_000, interval: 10 });
  await settle();
  return d.page;
}

/** What the card offers besides its line: its welcome, the copy's paragraph and its open, the sign-in, the password fields, Sign out. */
const offers = (page: HTMLElement) => ({
  welcomeBack: (page.textContent ?? "").includes("Welcome back"),
  copyParagraph: (page.textContent ?? "").includes(ENDED_COPY_READ),
  openTheCopy: buttonsNamed(page, ENDED_COPY_OPEN).length,
  signIn: buttonsNamed(page, SIGN_IN).length,
  passwordFields: page.querySelectorAll('input[type="password"]').length,
  signOut: buttonsNamed(page, SIGN_OUT_LABEL).length,
});

/** The card's line: its notice box that starts with [reason]. */
const lineOn = (page: HTMLElement, reason: string): string => [...page.querySelectorAll(".msg.info")].map((m) => m.textContent ?? "").find((t) => t.startsWith(reason)) ?? "";

/** The count line of a card, from its one, many ({0} the count) and cannot-tell forms, picked as the card picks them. */
const countLine = (one: string, many: string, unknown: string, unsent: number | null): string => (unsent === null ? unknown : unsent === 1 ? one : fill(many, String(unsent)));

/** Arms the card's Sign out with its first click, and gives the question it asks then: the notice box beside its armed press. */
async function armedQuestion(page: HTMLElement): Promise<string> {
  await click(buttonsNamed(page, SIGN_OUT_LABEL)[0]!);
  await vi.waitFor(() => expect(buttonsNamed(page, SIGN_OUT_ARMED_LABEL)).toHaveLength(1), { timeout: 10_000, interval: 10 });
  await settle();
  expect(buttonsNamed(page, "Stay signed in"), "beside it, the press that leaves things as they are").toHaveLength(1);
  const boxes = [...(buttonsNamed(page, SIGN_OUT_ARMED_LABEL)[0]!.parentElement?.querySelectorAll(".msg.info") ?? [])];
  expect(boxes, "one question beside the armed press").toHaveLength(1);
  return boxes[0]!.textContent ?? "";
}

/** Paragraphs and notice boxes drawn with nothing in them: a line that goes takes its room with it. */
const emptyBoxes = (page: HTMLElement): string[] => [...page.querySelectorAll("p, .msg")].filter((e) => (e.textContent ?? "").trim() === "").map((e) => e.outerHTML);

/** The page's notice boxes of each kind, their text. */
const boxes = (page: HTMLElement, kind: "info" | "err"): string[] => [...page.querySelectorAll(`.msg.${kind}`)].map((m) => (m.textContent ?? "").trim());

/**
 * The card App draws after a reload over a session record without its pair, the copy kept with [unsent] changes not sent:
 * no notice, and not ended by this browser as far as this document knows. With [handover], the stored card names the
 * account as the operator.
 */
async function cardAfterAReload(handover: boolean, unsent: number | null): Promise<HTMLElement> {
  const ctx = await pinnedContext(handover);
  localStorage.setItem(`andvari.cacheOptIn.${USER}`, "1");
  saveSession({ baseUrl: FIRST_ORIGIN, userId: USER, personalVaultId: PERSONAL_VAULT, email: FIRST_EMAIL, tokens: null });
  queue.unsent = unsent;
  openPage();
  const d = await draw(
    createElement(Welcome, {
      ctx, policy: null, policyError: false, onRetryPolicy: async () => {}, mode: { unlock: loadSession()! },
      onReady: () => {}, onForget: () => {},
    }),
  );
  drawn.push(d);
  await vi.waitFor(() => expect(buttonsNamed(d.page, SIGN_OUT_LABEL).length).toBe(1), { timeout: 10_000, interval: 10 });
  await settle();
  return d.page;
}

/** App's origin pinned at card 0 in this browser's own storage (the Trust Gate passed then); the server now serves card 1 too, which names alice as the operator. */
async function appPinnedBeforeTheHandover(): Promise<void> {
  localStorage.setItem("andvari.baseUrl", FIRST_ORIGIN);
  const card0 = firstCard(bob, 0, null, bob, OTHER_USER);
  served = [card0];
  const pinning = createWebContext(new ApiClient(FIRST_ORIGIN), FIRST_ORIGIN, browserStorage, null);
  const g = await pinning.pins.begin(FIRST_ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error(`test: the Trust Gate, not ${g.kind}`);
  pinning.pins.confirmTrustGate(g.ticket);
  served = [card0, firstCard(bob, 1, card0, alice, USER)];
}

/** App drawn over what this browser holds now, as a page load draws it. */
async function drawApp(): Promise<Drawn> {
  openPage().history.replaceState(null, "", "/");
  const app = await draw(createElement(App));
  drawn.push(app);
  return app;
}

/** Alice's held session as App keeps it: the offline copy on, [unsent] changes not sent, and the pair. */
function heldSession(unsent: number): void {
  localStorage.setItem(`andvari.cacheOptIn.${USER}`, "1");
  localStorage.setItem(`andvari.cacheConsentMigrated.${USER}`, "1");
  saveSession({ baseUrl: FIRST_ORIGIN, userId: USER, personalVaultId: PERSONAL_VAULT, email: FIRST_EMAIL, tokens: { accessToken: "a", refreshToken: "r" } });
  queue.unsent = unsent;
}

/**
 * App over alice's held session, her password typed on the unlock card and sent. The server serves card 0 alone until
 * then, so the unlock card is drawn as for an account no stored card names; while her keys are on their way, another tab
 * of this browser stores card 1, which the server serves from then on and which names her as the operator.
 */
async function appUnlockSent(unsent: number): Promise<Drawn> {
  heldSession(unsent);
  const handover = served;
  served = handover.slice(0, 1);
  keysJson = { ...v2KeysJson(alice, salt, wk), genesis: honestGenesisB64(alice, 3) };
  duringKeys = async () => {
    served = handover;
    expect((await createWebContext(new ApiClient(FIRST_ORIGIN), FIRST_ORIGIN, browserStorage, null).pins.refresh(FIRST_ORIGIN)).kind, "the fixture: the other tab's refresh").toBe("ok");
  };
  const app = await drawApp();
  await vi.waitFor(() => expect(app.page.querySelector('input[type="password"]')).not.toBeNull(), { timeout: 120_000, interval: 10 });
  const field = app.page.querySelector('input[type="password"]') as HTMLInputElement;
  await type(field, FIRST_PASSWORD);
  await pressEnter(field);
  return app;
}

const COUNTS = [
  [1, "one change"],
  [3, "three changes"],
  [null, "changes this browser cannot count"],
] as const;

const OPERATOR_CARD = { welcomeBack: false, copyParagraph: false, openTheCopy: 0, signIn: 0, passwordFields: 0, signOut: 1 };

describe("the card after this browser ended the operator account's sign-in and kept its copy: the operator line, the count in that account's own words, what stays and Sign out, and neither the sign-in nor the copy", () => {
  for (const [unsent, what] of COUNTS) {
    it(`with ${what} not sent: that line, no box left empty, and a Sign out that asks in that account's own words with no way to send them first`, async () => {
      const page = await cardAfterTheEnd(OPERATOR_NOT_ON_WEB, unsent);
      expect(offers(page)).toEqual(OPERATOR_CARD);
      const count = countLine(OPERATOR_UNSENT_ONE, OPERATOR_UNSENT_MANY, OPERATOR_UNSENT_UNKNOWN, unsent);
      const everyOtherReasons = [UNSENT_LOST_ONE, UNSENT_UNKNOWN, ...(unsent === null ? [] : [fill(UNSENT_LOST_MANY, String(unsent))]), SIGN_IN_ENDED_KEPT];
      for (const line of everyOtherReasons) expect(page.textContent, "a line every other reason's card says").not.toContain(line);
      expect(lineOn(page, OPERATOR_NOT_ON_WEB)).toBe([OPERATOR_NOT_ON_WEB, count, SIGN_IN_ENDED_KEPT_OPERATOR].join(" "));
      expect(emptyBoxes(page), "boxes left empty").toEqual([]);
      expect(await armedQuestion(page), "the Sign out question").toBe([SIGN_OUT_QUESTION_OPERATOR, count].join(" "));
      expect(page.textContent, "the way to send them first").not.toContain(UNSENT_SEND_FIRST_SIGN_IN);
      expect(emptyBoxes(page), "boxes left empty once armed").toEqual([]);
    });
  }

  it("reached from an open vault whose refreshed card names the account, the server not confirming the session's end: the same card, that line last", async () => {
    const page = await cardAfterTheEnd(OPERATOR_NOT_ON_WEB, 1, "unconfirmed");
    expect(offers(page)).toEqual(OPERATOR_CARD);
    expect(lineOn(page, OPERATOR_NOT_ON_WEB)).toBe([OPERATOR_NOT_ON_WEB, OPERATOR_UNSENT_ONE, SIGN_IN_ENDED_KEPT_OPERATOR, REVOKE_UNCONFIRMED].join(" "));
  });
});

describe("the same card after this browser ended a sign-in for another reason (the kit's time limit) is as it was: its welcome, the count line, the sign-in, the copy's paragraph and its open", () => {
  for (const [unsent, what] of COUNTS) {
    it(`with ${what} not sent: its line as it was, and a Sign out that asks the whole question with the way to send them first`, async () => {
      const page = await cardAfterTheEnd(KIT_TIMEOUT_NOTICE, unsent);
      expect(offers(page)).toEqual({ welcomeBack: true, copyParagraph: true, openTheCopy: 1, signIn: 1, passwordFields: 2, signOut: 1 });
      const count = countLine(UNSENT_LOST_ONE, UNSENT_LOST_MANY, UNSENT_UNKNOWN, unsent);
      expect(lineOn(page, KIT_TIMEOUT_NOTICE)).toBe([KIT_TIMEOUT_NOTICE, count, SIGN_IN_ENDED_KEPT].join(" "));
      expect(await armedQuestion(page), "the Sign out question").toBe([SIGN_OUT_QUESTION, count, UNSENT_SEND_FIRST_SIGN_IN].join(" "));
    });
  }
});

describe("the card is read from this browser's stored card, never from App's line alone", () => {
  it("after an end App says with the operator account's line, over a stored card that does not name the account: the card any other end leaves, with its welcome, the sign-in and the copy, and the whole Sign out question", async () => {
    const page = await cardAfterTheEnd(OPERATOR_NOT_ON_WEB, 1, "confirmed", false);
    expect(offers(page)).toEqual({ welcomeBack: true, copyParagraph: true, openTheCopy: 1, signIn: 1, passwordFields: 2, signOut: 1 });
    expect(boxes(page, "info").filter((t) => t === OPERATOR_NOT_ON_WEB), "no line of the card's own besides App's").toEqual([]);
    expect(await armedQuestion(page), "the Sign out question").toBe([SIGN_OUT_QUESTION, UNSENT_LOST_ONE, UNSENT_SEND_FIRST_SIGN_IN].join(" "));
  });
});

describe("the first screen after an end: after the operator account's end it does not offer that account", () => {
  it("the address it offers: none after the operator account's end, alone or with what App says after it; the ended session's after any other end", () => {
    // App's sign-out hands the first screen its address only through that decision.
    const app = readFileSync(fileURLToPath(new URL("./App.tsx", import.meta.url)), "utf8");
    expect(app).toContain("const offered = firstScreenAccount(notice, knownEmail);");
    expect(app).toContain('{ kind: "welcome", notice: line, ...(offered ? { knownEmail: offered } : {}) }');
    for (const notice of [OPERATOR_NOT_ON_WEB, [OPERATOR_NOT_ON_WEB, REVOKE_UNCONFIRMED].join(" ")]) expect(firstScreenAccount(notice, FIRST_EMAIL), notice).toBeUndefined();
    for (const notice of [undefined, KIT_TIMEOUT_NOTICE, sessionEndLine("expired"), sessionEndLine("revoked"), sessionEndLine("unconfirmed")]) {
      expect(firstScreenAccount(notice, FIRST_EMAIL), String(notice)).toBe(FIRST_EMAIL);
    }
    expect(firstScreenAccount(KIT_TIMEOUT_NOTICE, undefined), "no address known").toBeUndefined();
  });

  it("App, after the unlock card refused the operator account with nothing unsent: no session kept, the presses in the order of a browser that knows no account, no address filled in, and the operator line the one notice", async () => {
    await appPinnedBeforeTheHandover();
    const app = await appUnlockSent(0);
    await vi.waitFor(
      () => {
        expect(app.page.querySelector('input[type="password"]'), "the unlock card left").toBeNull();
        expect(buttonsNamed(app.page, SIGN_IN), "the first screen").toHaveLength(1);
      },
      { timeout: 120_000, interval: 10 },
    );
    await settle(10);
    expect(loadSession(), "no session kept").toBeNull();
    expect(boxes(app.page, "info"), "the one notice").toEqual([OPERATOR_NOT_ON_WEB]);
    expect(boxes(app.page, "err"), "no refusal plate").toEqual([]);
    const presses = [...app.page.querySelectorAll("button")];
    const create = presses.findIndex((b) => b.textContent === CREATE_ACCOUNT_HERE);
    const signIn = presses.findIndex((b) => b.textContent === SIGN_IN);
    expect(create, "the usual first press").toBeGreaterThan(-1);
    expect(create, "the usual order").toBeLessThan(signIn);
    expect(presses[create]!.className, "the usual primary").toBe("primary");
    expect(presses[signIn]!.className, "Sign in, not the primary").toBe("secondary");
    await click(presses[signIn]!);
    const email = app.page.querySelector('input[type="email"]') as HTMLInputElement | null;
    expect(email, "the sign-in form").not.toBeNull();
    expect(email!.value, "no address filled in").toBe("");
  }, 240_000);
});

describe("after a reload, the card after an end: the operator account's card is read from the stored card, so it holds", () => {
  it("App drawn again after it ended the operator account's sign-in with changes kept: its one line the operator line, no welcome, no sign-in, no copy, and a Sign out that asks in that account's own words with no way to send them first", async () => {
    await appPinnedBeforeTheHandover();
    const first = await appUnlockSent(2);
    const kept = [OPERATOR_NOT_ON_WEB, fill(OPERATOR_UNSENT_MANY, "2"), SIGN_IN_ENDED_KEPT_OPERATOR].join(" ");
    await vi.waitFor(() => expect(lineOn(first.page, OPERATOR_NOT_ON_WEB), "the card after the end").toBe(kept), { timeout: 120_000, interval: 10 });
    await settle(10);
    // The reload: this App goes, and a new one is drawn over the same storage, the same copy and the same stored card.
    await first.unmount();
    drawn = drawn.filter((d) => d !== first);
    const page = (await drawApp()).page;
    await vi.waitFor(() => expect(buttonsNamed(page, SIGN_OUT_LABEL), "the card after the reload").toHaveLength(1), { timeout: 120_000, interval: 10 });
    await settle(10);
    expect(loadSession()?.tokens ?? null, "the record kept, without its pair").toBeNull();
    expect(offers(page)).toEqual(OPERATOR_CARD);
    expect(page.textContent, "the line of a session the server ended").not.toContain(SESSION_ENDED_HELD);
    expect(boxes(page, "info"), "the card's one line").toEqual([OPERATOR_NOT_ON_WEB]);
    expect(boxes(page, "err"), "no refusal plate").toEqual([]);
    expect(emptyBoxes(page), "boxes left empty").toEqual([]);
    expect(await armedQuestion(page), "the Sign out question").toBe([SIGN_OUT_QUESTION_OPERATOR, fill(OPERATOR_UNSENT_MANY, "2")].join(" "));
    expect(page.textContent, "the way to send them first").not.toContain(UNSENT_SEND_FIRST_SIGN_IN);
  }, 240_000);

  it("App over the held session of the account the stored card names when the unlock card is drawn: no field or press, the operator line in the card's own ink, and Sign out; the held session ended once, by its own token, and App drawn again (a reload) ends nothing more and draws the card of a session ended here", async () => {
    await appPinnedBeforeTheHandover();
    heldSession(2);
    const first = await drawApp();
    await vi.waitFor(() => expect(ended, "the held session's end").toHaveLength(1), { timeout: 120_000, interval: 10 });
    await settle(20);
    expect(offers(first.page)).toEqual(OPERATOR_CARD);
    expect(buttonsNamed(first.page, "Unlock"), "the unlock press").toHaveLength(0);
    const ink = [...first.page.querySelectorAll("p")].filter((p) => p.closest(".msg") === null && (p.textContent ?? "").trim() === OPERATOR_NOT_ON_WEB);
    expect(ink, "the operator line, once, in the card's own ink").toHaveLength(1);
    expect(boxes(first.page, "err"), "no refusal plate").toEqual([]);
    expect(ended, "the end, by the held session's own refresh token").toEqual(["r"]);
    expect(loadSession()?.tokens ?? null, "the record kept, without its pair").toBeNull();
    expect(await armedQuestion(first.page), "the Sign out question").toBe([SIGN_OUT_QUESTION_OPERATOR, fill(OPERATOR_UNSENT_MANY, "2")].join(" "));
    // The reload: this App goes, and a new one is drawn over the same storage, the same copy and the same stored card.
    await first.unmount();
    drawn = drawn.filter((d) => d !== first);
    const page = (await drawApp()).page;
    await vi.waitFor(() => expect(buttonsNamed(page, SIGN_OUT_LABEL), "the card after the reload").toHaveLength(1), { timeout: 120_000, interval: 10 });
    await settle(20);
    expect(offers(page)).toEqual(OPERATOR_CARD);
    expect(boxes(page, "info"), "the card's one line").toEqual([OPERATOR_NOT_ON_WEB]);
    expect(ended, "no second end").toEqual(["r"]);
  }, 240_000);

  it("drawn as App draws it after a reload, for the account the stored card names, with changes this browser cannot count: the same card", async () => {
    const page = await cardAfterAReload(true, null);
    expect(offers(page)).toEqual(OPERATOR_CARD);
    expect(boxes(page, "info"), "the card's one line").toEqual([OPERATOR_NOT_ON_WEB]);
    expect(emptyBoxes(page), "boxes left empty").toEqual([]);
    expect(await armedQuestion(page), "the Sign out question").toBe([SIGN_OUT_QUESTION_OPERATOR, OPERATOR_UNSENT_UNKNOWN].join(" "));
  });

  it("for an account no card names, the card after a reload is as it was: its welcome, the server's end line, the sign-in, the copy, and the whole Sign out question with the way to send them first", async () => {
    const page = await cardAfterAReload(false, 3);
    expect(offers(page)).toEqual({ welcomeBack: true, copyParagraph: true, openTheCopy: 1, signIn: 1, passwordFields: 2, signOut: 1 });
    expect(boxes(page, "info"), "the server's end line").toEqual([SESSION_ENDED_HELD]);
    expect(page.textContent).not.toContain(OPERATOR_NOT_ON_WEB);
    expect(await armedQuestion(page), "the Sign out question").toBe([SIGN_OUT_QUESTION, fill(UNSENT_LOST_MANY, "3"), UNSENT_SEND_FIRST_SIGN_IN].join(" "));
  });
});

/** The server's name a kept notice says. */
const SERVER = "vault.example.org";
/** The words every form of the notice opens with. */
const WIPE_OPENS = POLICY_WIPE_NOTHING_LOST.slice(0, POLICY_WIPE_NOTHING_LOST.indexOf(","));

/**
 * App's origin pinned in this browser's own storage at the server's first card, which names bob (the Trust Gate passed
 * then); with [handover], a refresh then stored card 1, which names alice. The server serves the chain stored.
 */
async function appPinnedAt(handover: boolean): Promise<void> {
  localStorage.setItem("andvari.baseUrl", FIRST_ORIGIN);
  const card0 = firstCard(bob, 0, null, bob, OTHER_USER);
  served = [card0];
  const pinning = createWebContext(new ApiClient(FIRST_ORIGIN), FIRST_ORIGIN, browserStorage, null);
  const g = await pinning.pins.begin(FIRST_ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error(`test: the Trust Gate, not ${g.kind}`);
  pinning.pins.confirmTrustGate(g.ticket);
  if (!handover) return;
  served = [card0, firstCard(bob, 1, card0, alice, USER)];
  expect((await pinning.pins.refresh(FIRST_ORIGIN)).kind, "the fixture: card 1 stored").toBe("ok");
}

/** What a server's rule removed with a copy: the changes lost with it, the copies held and the changes kept with them. */
type Removed = { readonly unsent: number | null; readonly held?: number; readonly parked?: number };

/**
 * A server's rule removed the copy of account [copy] in this browser, and the notice of it waits to be said: App drawn as
 * a page load draws it, over alice's session record without its pair ([kept]) or over no session. The notice App says,
 * once its card is drawn.
 */
async function wipeNoticeSaid(copy: string, removed: Removed, kept = true): Promise<string> {
  if (kept) saveSession({ baseUrl: FIRST_ORIGIN, userId: USER, personalVaultId: PERSONAL_VAULT, email: FIRST_EMAIL, tokens: null });
  keepPolicyWipeNotice(copy, { server: SERVER, unsent: removed.unsent, unsure: 0, held: removed.held ?? 0, parked: removed.parked ?? 0 }, true);
  const app = await drawApp();
  await vi.waitFor(() => expect(buttonsNamed(app.page, SIGN_OUT_LABEL).length + buttonsNamed(app.page, SIGN_IN).length, "the card").toBeGreaterThan(0), { timeout: 120_000, interval: 10 });
  await settle(20);
  const said = [...app.page.querySelectorAll(".banner span")].map((s) => (s.textContent ?? "").trim()).filter((t) => t.startsWith(WIPE_OPENS));
  expect(said, "the notice, once").toHaveLength(1);
  return said[0]!;
}

/** The notice as it reads for an account no stored card names. */
const noticeAsItWas = (removed: Removed): string => policyWipeText({ server: SERVER, unsent: removed.unsent, unsure: 0, held: removed.held ?? 0, parked: removed.parked ?? 0 });

describe("the notice of a copy a server's rule removed, for the account this browser's stored card names as the operator: no line says a change was sent first or that a held copy opens again at an unlock", () => {
  it("no change waiting and nothing held: the notice's first sentence alone", async () => {
    await appPinnedAt(true);
    expect(await wipeNoticeSaid(USER, { unsent: 0 })).toBe(fill(withoutLastSentence(POLICY_WIPE_NOTHING_LOST), SERVER));
  }, 240_000);

  it("no change waiting and one copy held: the first sentence alone, then the held line without its sentence about an unlock", async () => {
    await appPinnedAt(true);
    expect(await wipeNoticeSaid(USER, { unsent: 0, held: 1 })).toBe([fill(withoutLastSentence(POLICY_WIPE_ALL_SENT), SERVER), withoutLastSentence(POLICY_WIPE_HELD_KEPT_ONE)].join(" "));
  }, 240_000);

  it("no change waiting, two copies held and a change kept with them: the first sentence alone, the held line for both without its sentence about an unlock, and the kept change's line as it was", async () => {
    await appPinnedAt(true);
    expect(await wipeNoticeSaid(USER, { unsent: 0, held: 2, parked: 1 })).toBe(
      [fill(withoutLastSentence(POLICY_WIPE_SENT_FOR_YOUR_VAULTS), SERVER), fill(withoutLastSentence(POLICY_WIPE_HELD_KEPT), "2"), POLICY_WIPE_HELD_UNSENT_ONE].join(" "),
    );
  }, 240_000);

  it("no session of that account kept here: the notice is read against the stored card all the same, so its first sentence alone", async () => {
    await appPinnedAt(true);
    expect(await wipeNoticeSaid(USER, { unsent: 0 }, false)).toBe(fill(withoutLastSentence(POLICY_WIPE_NOTHING_LOST), SERVER));
  }, 240_000);

  it("changes lost with the copy: the notice as it was, which says they could not be sent and are lost", async () => {
    await appPinnedAt(true);
    expect(await wipeNoticeSaid(USER, { unsent: 2 })).toBe(fill(POLICY_WIPE_UNSENT_MANY, SERVER, "2"));
  }, 240_000);
});

describe("the same notice for an account no stored card names is as it was", () => {
  const cases: [string, Removed][] = [
    ["no change waiting and nothing held", { unsent: 0 }],
    ["no change waiting and one copy held", { unsent: 0, held: 1 }],
    ["no change waiting, two copies held and a change kept with them", { unsent: 0, held: 2, parked: 1 }],
  ];
  for (const [what, removed] of cases) {
    it(`${what}: the notice's words as they were`, async () => {
      await appPinnedAt(false);
      expect(await wipeNoticeSaid(USER, removed)).toBe(noticeAsItWas(removed));
    }, 240_000);
  }

  it("a notice kept for another account's copy, while the stored card names alice: its words as they were", async () => {
    await appPinnedAt(true);
    expect(await wipeNoticeSaid(OTHER_USER, { unsent: 0, held: 1 })).toBe(noticeAsItWas({ unsent: 0, held: 1 }));
  }, 240_000);
});
