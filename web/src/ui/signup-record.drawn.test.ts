import "fake-indexeddb/auto";
import { createElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient } from "../api/client";
import { memoryStorage } from "../api/devicesecret";
import type { AccountStateResponseV2 } from "../api/wire";
import type { WireApi } from "../api/wireclient";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { NONE } from "../crypto/trust/grammar";
import { adAccountState } from "../crypto/ad";
import { toB64, utf8 } from "../crypto/bytes";
import { seal } from "../crypto/envelope";
import { EMPTY_DOCUMENT, encodeDocument } from "../vault/accountdoc";
import { AccountStateStore, openAccountBlob } from "../vault/accountdocstore";
import type { OpenedAccount } from "../vault/accountopen";
import type { PinStore } from "../vault/pinstore";
import { readMirror, recordRecoveryChoice } from "../vault/recoverymirror";
import { escrowAtUnlock, readEscrowSeen, type SettingsSession, writeOwedRecord } from "../vault/settingsflow";
import { CREATE_ACCOUNT_HERE, KIT_TITLE } from "./copy";
import { buttonNamed, click, closePage, draw, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { browserStorages, KDF, ORIGIN, pinnedStore, RemakeServer } from "./forget-earlier.testkit";
import { writeSignupRecovery } from "./opensession";
import { FreshStart, recordStepLine } from "./Welcome";

/**
 * The sign-up's recovery record where the server takes its write and this browser's storage then refuses to keep it:
 * whether the record reached the account cannot be told here, so the step that says the record could not be saved, with
 * its button to try again, is shown (the account exists by then, and the step stands before its new kit, which is never
 * skipped). Drawn, with the person's own acts, over a server that keeps the account state.
 */
const EMAIL = "alice@example.com";
const PASSWORD = "correct horse Battery 9 staple";
const U = "11111111-1111-4111-8111-111111111111";

class StateServer extends RemakeServer {
  sealedState: string | null = null;
  seq = 0;
  puts = 0;
  /** How many writes to come get no answer and are not taken (the request never reached the server), and how many did. */
  lose = 0;
  lost = 0;
  /** Run once the server has taken a write of the account state, before its answer reaches the browser. */
  afterPut: () => void = () => {};
  async accountState(): Promise<AccountStateResponseV2> {
    return { sealedState: this.sealedState, seq: this.seq };
  }
  async putAccountState(sealedState: string, baseSeq: number): Promise<AccountStateResponseV2> {
    if (this.lose > 0) {
      this.lose--;
      this.lost++;
      throw new Error("no answer");
    }
    if (baseSeq !== this.seq) throw new Error("stale");
    this.sealedState = sealedState;
    this.seq++;
    this.puts++;
    this.afterPut();
    return { sealedState, seq: this.seq };
  }
}

/** Storage that writes until [refuse] is called, and refuses every write from then until [writeAgain]. */
function refusingStorage() {
  const storage = memoryStorage();
  const set = storage.set;
  return {
    storage,
    refuse: () => {
      storage.set = () => {
        throw new Error("QuotaExceededError");
      };
    },
    writeAgain: () => {
      storage.set = set;
    },
  };
}

async function until(what: string, holds: () => boolean, ms = 60_000): Promise<void> {
  const end = Date.now() + ms;
  while (!holds()) {
    if (Date.now() > end) throw new Error(`never: ${what}`);
    await settle(1);
    await new Promise((r) => setTimeout(r, 20));
  }
}

describe("the sign-up's recovery record, kept by the server and refused by this browser's storage", () => {
  let st: ReturnType<typeof browserStorages>;
  let drawn: Drawn | null = null;
  beforeAll(async () => {
    await initSodium();
    openPage();
  });
  afterAll(async () => {
    await closePage();
  });
  beforeEach(() => {
    st = browserStorages();
    vi.stubGlobal(
      "fetch",
      vi.fn(() => Promise.reject(new Error("nothing may be sent"))),
    );
  });
  afterEach(async () => {
    await drawn?.unmount();
    drawn = null;
    vi.unstubAllGlobals();
    st.restore();
  });

  /** Draws the sign-up and walks it as a person does, up to the end of the registration's recovery record. */
  async function signedUp(server: StateServer, keeps: ReturnType<typeof refusingStorage>) {
    const pins = await pinnedStore();
    const pin = pins.pinFor(ORIGIN);
    if (pin === null) throw new Error("no pin");
    const ctx = { client: new ApiClient(ORIGIN), wire: server as unknown as WireApi, pins: pins as PinStore, origin: ORIGIN, storage: keeps.storage };
    const policy = { signup: { mode: "open", full: false, ageConfirmRequired: false, powBits: 0 }, kdfParams: KDF } as never;
    drawn = await draw(createElement(FreshStart, { ctx, policy, policyError: false, onRetryPolicy: async () => {}, mode: { fresh: true }, onReady: () => {}, onForget: () => {}, pin, cardNotice: null }));
    const page = drawn.page;
    await click(buttonNamed(page, CREATE_ACCOUNT_HERE));
    const email = page.querySelector("input[type=email]") as HTMLInputElement;
    await type(email, EMAIL);
    await pressEnter(email);
    await until("the code step", () => page.querySelector("input[autocomplete=one-time-code]") !== null);
    const code = page.querySelector("input[autocomplete=one-time-code]") as HTMLInputElement;
    await type(code, "123456");
    await pressEnter(code);
    await until("the account step", () => page.querySelectorAll("input[type=password]").length === 2);
    await type(page.querySelector("input[autocomplete=name]") as HTMLInputElement, "Alice");
    const [pw, again] = [...page.querySelectorAll("input[type=password]")] as HTMLInputElement[];
    await type(pw!, PASSWORD);
    await type(again!, PASSWORD);
    await pressEnter(again);
    await until("the record's write", () => server.puts + server.lost > 0, 120_000);
    await turns();
    return page;
  }

  /** What follows a write's answer runs without waiting on anything: a few turns let it end and be drawn. */
  async function turns(): Promise<void> {
    for (let i = 0; i < 10; i++) {
      await settle(1);
      await new Promise((r) => setTimeout(r, 20));
    }
  }

  /** The screen as the person sees it: the kit's title, the record step's line (read from the page), its button, any field. */
  const screen = (page: HTMLElement, recordLine: string | null = null) => ({
    kit: (page.textContent ?? "").includes(KIT_TITLE),
    errors: page.querySelectorAll(".msg.err").length,
    recordLine: recordLine !== null && (page.textContent ?? "").includes(recordLine),
    primary: page.querySelectorAll("button.primary").length,
    fields: page.querySelectorAll("input").length,
  });
  const mirrored = (keeps: ReturnType<typeof refusingStorage>) => [...keeps.storage.map.keys()].some((k) => k.startsWith("andvari.recmirror."));

  /** Presses the record step's one button ("Try again"), where the record step is what is drawn. */
  async function tryAgain(page: HTMLElement, server: StateServer, puts: number): Promise<void> {
    const button = page.querySelectorAll("button.primary");
    if (button.length !== 1 || page.querySelectorAll("input").length !== 0) return;
    await click(button[0]!);
    await until("the try's write", () => server.puts > puts, 10_000).catch(() => {});
    await turns();
  }

  it("drawn: the record's step with its button to try again shows, not the kit; a try with storage writing again finds the record the server took (writing nothing) and keeps it here, and the kit shows with no line of the record step", async () => {
    const server = new StateServer();
    const keeps = refusingStorage();
    server.afterPut = keeps.refuse;
    const page = await signedUp(server, keeps);
    const line = page.querySelector(".msg.err")?.textContent ?? null;
    const first = { sent: server.sent.includes("register"), puts: server.puts, screen: screen(page, line) };
    keeps.writeAgain();
    server.afterPut = () => {};
    await tryAgain(page, server, 1);
    expect({ first, retried: { puts: server.puts, mirrored: mirrored(keeps), screen: screen(page, line) } }).toEqual({
      first: { sent: true, puts: 1, screen: { kit: false, errors: 1, recordLine: true, primary: 1, fields: 0 } },
      retried: { puts: 1, mirrored: true, screen: expect.objectContaining({ kit: true, errors: 0, recordLine: false }) },
    });
  }, 180_000);

  it("drawn: a try whose write is again not known stays on the record step with its line, and no kit shows", async () => {
    const server = new StateServer();
    const keeps = refusingStorage();
    // The first write gets no answer and never reached the server, so the try finds no record and writes it.
    server.lose = 1;
    const page = await signedUp(server, keeps);
    const line = page.querySelector(".msg.err")?.textContent ?? null;
    // Storage writes for the try's read, and refuses once the server has taken the try's write.
    server.afterPut = keeps.refuse;
    await tryAgain(page, server, 0);
    // The first write's line: its outcome is not known. The try's: the server took it, and this browser didn't keep it.
    const after = page.querySelector(".msg.err")?.textContent ?? null;
    expect({ puts: server.puts, mirrored: mirrored(keeps), lines: [line, after], screen: screen(page, after) }).toEqual({
      puts: 1,
      mirrored: false,
      lines: [recordStepLine({ kind: "unknown", error: null, sent: true }), recordStepLine({ kind: "unknown", error: null, sent: true, notKept: true })],
      screen: { kit: false, errors: 1, recordLine: true, primary: 1, fields: 0 },
    });
  }, 180_000);

  it("drawn: where the record is written at once, the kit shows after the registration, with no record step", async () => {
    const server = new StateServer();
    const keeps = refusingStorage();
    const page = await signedUp(server, keeps);
    expect({ puts: server.puts, mirrored: mirrored(keeps), screen: screen(page) }).toEqual({
      puts: 1,
      mirrored: true,
      screen: expect.objectContaining({ kit: true, errors: 0 }),
    });
  }, 180_000);

  it("the sign-up's record answers that its outcome is not known (it is shown with a retry)", async () => {
    const server = new StateServer();
    const keeps = refusingStorage();
    server.afterPut = keeps.refuse;
    const opened = { userId: U, uvk: randomBytes(32) } as unknown as OpenedAccount;
    const ctx = { wire: server as unknown as WireApi, storage: keeps.storage };
    const kind = await writeSignupRecovery(ctx, opened, 1_763_164_800_000);
    keeps.writeAgain();
    server.afterPut = () => {};
    const retried = await writeSignupRecovery(ctx, opened, 1_763_164_800_000).catch((e: unknown) => `threw: ${String(e)}`);
    expect({ kind, retried, puts: server.puts, mirrored: readMirror(keeps.storage, U) !== null }).toEqual({ kind: "unknown", retried: "unchanged", puts: 1, mirrored: true });
  });
});

/**
 * A sign-up's recovery record whose write failed (the server unreachable, an end that took the session's tokens): the
 * next sign-in on this browser finds the record missing and writes the same choice again, once; a record that is there
 * at the next sign-in is left as it is.
 */
describe("the sign-up's recovery record missing at the next sign-in", () => {
  beforeAll(async () => {
    await initSodium();
  });
  const NOW = 1_763_164_800_000;
  const sessionOf = (opened: OpenedAccount) => ({ opened, pins: { pinFor: () => null } }) as unknown as SettingsSession;

  it("a failed write: the next sign-in writes the record again with the same choice, and the one after writes nothing", async () => {
    const server = new StateServer();
    const storage = memoryStorage();
    const opened = { userId: U, uvk: randomBytes(32) } as unknown as OpenedAccount;
    const put = server.putAccountState.bind(server);
    server.putAccountState = async () => {
      throw new Error("unreachable");
    };
    const first = await writeSignupRecovery({ wire: server as unknown as WireApi, storage }, opened, NOW).catch(() => "threw");
    server.putAccountState = put;
    const store = new AccountStateStore(U, opened.uvk, server as unknown as WireApi, storage);
    await escrowAtUnlock(sessionOf(opened), store, storage, NOW + 10);
    const read = await new AccountStateStore(U, opened.uvk, server as unknown as WireApi, memoryStorage()).read();
    const recovery = read.kind === "ok" ? read.document.recovery : null;
    await escrowAtUnlock(sessionOf(opened), store, storage, NOW + 20);
    expect({ first, puts: server.puts, posture: recovery?.posture, fp: recovery?.fp }).toEqual({ first: "unknown", puts: 1, posture: "private", fp: NONE });
  });

  it("a write that went through: the next sign-in writes nothing", async () => {
    const server = new StateServer();
    const storage = memoryStorage();
    const opened = { userId: U, uvk: randomBytes(32) } as unknown as OpenedAccount;
    const first = await writeSignupRecovery({ wire: server as unknown as WireApi, storage }, opened, NOW);
    await escrowAtUnlock(sessionOf(opened), new AccountStateStore(U, opened.uvk, server as unknown as WireApi, storage), storage, NOW + 10);
    expect({ first, puts: server.puts }).toEqual({ first: "written", puts: 1 });
  });
});

/**
 * The sign-up's record write whose outcome was not known, and another browser of the account asked at its unlock in the
 * meantime: the record step's try never writes over the record the other browser wrote, whatever either chose. A record
 * this build cannot read (a newer posture value) counts as a record for every write that never replaces one.
 */
describe("the sign-up's record step beside a record written since", () => {
  beforeAll(async () => {
    await initSodium();
  });
  const NOW = 1_763_164_800_000;
  const FP = "ab".repeat(32);
  const sessionOf = (opened: OpenedAccount) => ({ opened, pins: { pinFor: () => null } }) as unknown as SettingsSession;
  const recordOn = async (server: StateServer, uvk: Uint8Array) => {
    const read = await new AccountStateStore(U, uvk, server as unknown as WireApi, memoryStorage()).read();
    const r = read.kind === "ok" ? read.document.recovery : null;
    return r === null ? null : { posture: r.posture, fp: r.fp };
  };

  for (const [mine, theirs] of [
    [{ posture: "private", fp: NONE }, { posture: "operator", fp: FP }],
    [{ posture: "operator", fp: FP }, { posture: "private", fp: NONE }],
  ] as const) {
    it(`a try after the other browser wrote ${theirs.posture} (this one chose ${mine.posture}) leaves that record and writes nothing`, async () => {
      const server = new StateServer();
      const mineKeeps = memoryStorage();
      const opened = { userId: U, uvk: randomBytes(32) } as unknown as OpenedAccount;
      const put = server.putAccountState.bind(server);
      server.putAccountState = async () => {
        throw new Error("no answer");
      };
      const first = await writeSignupRecovery({ wire: server as unknown as WireApi, storage: mineKeeps }, opened, NOW, mine);
      server.putAccountState = put;
      const elsewhere = memoryStorage();
      const other = new AccountStateStore(U, opened.uvk, server as unknown as WireApi, elsewhere);
      const theirsWrite = (await recordRecoveryChoice(other, elsewhere, U, theirs, NOW + 5)).kind;
      const retried = await writeSignupRecovery({ wire: server as unknown as WireApi, storage: mineKeeps }, opened, NOW + 10, mine);
      expect({
        first, theirsWrite, retried, puts: server.puts, record: await recordOn(server, opened.uvk),
        mirror: readMirror(mineKeeps, U), escrowSeen: readEscrowSeen(mineKeeps, U),
      }).toEqual({ first: "unknown", theirsWrite: "written", retried: "unchanged", puts: 1, record: theirs, mirror: null, escrowSeen: null });
    });
  }

  it("a record this build cannot read is left as it is by the sign-up's write, its try and the next sign-in's stash", async () => {
    const server = new StateServer();
    const uvk = randomBytes(32);
    const unreadable = '"recovery":{"posture":"trusted","fp":"none","at":5}';
    const text = encodeDocument(U, { ...EMPTY_DOCUMENT, seq: 1 }).slice(0, -1) + "," + unreadable + "}";
    server.sealedState = toB64(seal(uvk, utf8(text), adAccountState(U)));
    server.seq = 1;
    const storage = memoryStorage();
    const opened = { userId: U, uvk } as unknown as OpenedAccount;
    const ctx = { wire: server as unknown as WireApi, storage };
    const first = await writeSignupRecovery(ctx, opened, NOW);
    const retried = await writeSignupRecovery(ctx, opened, NOW + 5, { posture: "operator", fp: FP });
    writeOwedRecord(storage, U, { posture: "private", fp: NONE });
    await escrowAtUnlock(sessionOf(opened), new AccountStateStore(U, uvk, server as unknown as WireApi, storage), storage, NOW + 10);
    const kept = openAccountBlob(uvk, U, server.sealedState) ?? "";
    expect({ first, retried, puts: server.puts, kept: kept.includes(unreadable), mirror: readMirror(storage, U) }).toEqual({
      first: "unchanged", retried: "unchanged", puts: 0, kept: true, mirror: null,
    });
  });
});
