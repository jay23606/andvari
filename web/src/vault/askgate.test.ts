import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { memoryStorage, type KeyValue } from "../api/devicesecret";
import { answerExportAsk, EXPORT_ASK_LOCK_AFTER, exportAskWrongAnswers } from "../export/exportask";
import { ASK_GRACE_MS, ASK_LOCK_AFTER, askNoticeFor, askPasswordUnlocked, askPlaceOf, keptWithFallback, registerAskSession, WebAskGate, type AskReader } from "./askgate";

/**
 * The web vault's ask gate on its own, with a check and a reader of its own: what the second set's road tests do not
 * reach (the setting's yes, a check that cannot run, answers given together, the place shared by the tabs of one
 * browser, a storage that refuses writes, and the export's wrong answers counted with every other ask's).
 */

const RIGHT = "pw-a1";
const WRONG = "pw-x9";
const USER = "user-one";
const OTHER = "user-two";

let mono = 1_000;
beforeEach(() => {
  mono = 1_000;
  vi.spyOn(performance, "now").mockImplementation(() => mono);
});
afterEach(() => {
  vi.restoreAllMocks();
});

const reader: AskReader = {
  secret: (itemId, field) => (itemId === "item-1" && field === "password" ? "value-1" : null),
  versionPassword: (itemId, _vaultId, rev) => (itemId === "item-1" && rev === 1 ? "value-old" : null),
};

function checkWith(results?: ("proven" | "wrong_password" | "unchecked")[]) {
  const calls: string[] = [];
  const check = async (pw: string) => {
    calls.push(pw);
    const r = results?.shift();
    if (r !== undefined) return r;
    return pw === RIGHT ? ("proven" as const) : ("wrong_password" as const);
  };
  return { calls, check };
}

function gateIn(kept: KeyValue, userId = USER, check = checkWith().check): WebAskGate {
  return new WebAskGate(askPlaceOf(kept), userId, check, reader);
}

async function settled<T>(p: Promise<T>): Promise<{ done: boolean; value?: T }> {
  let out: { done: boolean; value?: T } = { done: false };
  void p.then((value) => {
    out = { done: true, value };
  });
  for (let i = 0; i < 10; i++) await new Promise((r) => setTimeout(r, 0));
  return out;
}

describe("the web ask gate", () => {
  it("the yes that turns the setting off opens no grace: with the setting on again, a show asks", async () => {
    const gate = gateIn(memoryStorage());
    const off = gate.setAskAgain(false);
    expect(gate.ask?.use).toBe("setting-off");
    expect(await gate.answerAsk(RIGHT)).toBe("ok");
    await off;
    expect(gate.askAgainOn).toBe(false);
    await gate.setAskAgain(true);
    const p = gate.requestSecret("item-1", "password", "show");
    expect((await settled(p)).done, "the setting's yes opened a grace").toBe(false);
    gate.cancelAsk();
    expect(await p).toBeNull();
  });

  it("an answer the session cannot check opens nothing and is not counted; the ask stays", async () => {
    const kept = memoryStorage();
    const c = checkWith(["unchecked", "unchecked"]);
    const gate = gateIn(kept, USER, c.check);
    const p = gate.requestSecret("item-1", "password", "copy");
    expect(await gate.answerAsk(RIGHT)).toBe("unchecked");
    expect(await gate.answerAsk(RIGHT)).toBe("unchecked");
    expect(gate.ask?.wrongTries, "an unchecked answer was counted").toBe(0);
    expect((await settled(p)).done).toBe(false);
    expect(await gate.answerAsk(RIGHT)).toBe("ok");
    expect(await p).toBe("value-1");
  });

  it("answers given together are checked one after another, and each wrong one is counted", async () => {
    const gate = gateIn(memoryStorage());
    void gate.requestSecret("item-1", "password", "show");
    const both = await Promise.all([gate.answerAsk(WRONG), gate.answerAsk(WRONG)]);
    expect(both).toEqual(["wrong", "wrong"]);
    expect(gate.ask?.wrongTries).toBe(2);
    gate.cancelAsk();
  });

  it("the grace is 30 s from the yes on the monotonic clock, and the history's Show of a version is asked as a field is", async () => {
    const gate = gateIn(memoryStorage());
    const v = gate.requestVersionPassword("item-1", "vault-1", 1, "show");
    expect(gate.ask?.use).toBe("show");
    expect(gate.ask?.itemId).toBe("item-1");
    expect(await gate.answerAsk(RIGHT)).toBe("ok");
    expect(await v).toBe("value-old");
    mono += ASK_GRACE_MS - 1;
    expect((await settled(gate.requestSecret("item-1", "password", "show"))).value).toBe("value-1");
    mono += 1;
    const late = gate.requestSecret("item-1", "password", "show");
    expect((await settled(late)).done).toBe(false);
    expect(await gate.answerAsk(RIGHT)).toBe("ok");
    expect(await late).toBe("value-1");
    // Inside the new grace, a rev that is not one of the item's versions gives null at once.
    expect((await settled(gate.requestVersionPassword("item-1", "vault-1", 2, "show"))).value).toBeNull();
  });

  it("a lock of one account is heard by its other gates in the same browser only, and a gate opened under its notice refuses", async () => {
    const kept = memoryStorage();
    const one = gateIn(kept);
    const two = gateIn(kept);
    const otherAccount = gateIn(kept, OTHER);
    const elsewhere = gateIn(memoryStorage());
    const p = one.requestSecret("item-1", "password", "show");
    for (let i = 0; i < ASK_LOCK_AFTER; i++) await one.answerAsk(WRONG);
    expect(await p).toBeNull();
    expect(one.lockHeard).toBe(true);
    expect(two.lockHeard, "another gate of the account in this browser").toBe(true);
    expect(otherAccount.lockHeard, "another account").toBe(false);
    expect(elsewhere.lockHeard, "another browser").toBe(false);
    expect(askNoticeFor(askPlaceOf(kept), USER)).toBe("ask-locked-after-wrong-answers");
    expect(askNoticeFor(askPlaceOf(kept), OTHER)).toBeNull();
    // A tab opened while the notice is kept (a reload) hands nothing over.
    const reloaded = gateIn(kept);
    expect(await reloaded.requestSecret("item-1", "password", "show")).toBeNull();
    expect(reloaded.ask).toBeNull();
    // The master-password unlock takes count and notice away.
    askPasswordUnlocked(askPlaceOf(kept), USER);
    expect(askNoticeFor(askPlaceOf(kept), USER)).toBeNull();
    const fresh = gateIn(kept);
    void fresh.requestSecret("item-1", "password", "show");
    expect(fresh.ask?.wrongTries).toBe(0);
    fresh.cancelAsk();
  });

  it("a lock tells the listeners of this tab once", async () => {
    const gate = gateIn(memoryStorage());
    let heard = 0;
    const stop = gate.onAskLock(() => void heard++);
    void gate.requestSecret("item-1", "password", "show");
    for (let i = 0; i < ASK_LOCK_AFTER; i++) await gate.answerAsk(WRONG);
    expect(heard).toBe(1);
    stop();
  });

  it("a browser whose storage refuses writes still keeps the count for this page", async () => {
    const refusing: KeyValue = { get: () => null, set: () => {}, remove: () => {} };
    const kept = keptWithFallback(refusing);
    const one = gateIn(kept);
    void one.requestSecret("item-1", "password", "show");
    await one.answerAsk(WRONG);
    one.cancelAsk();
    const two = gateIn(kept);
    void two.requestSecret("item-1", "password", "show");
    expect(two.ask?.wrongTries).toBe(1);
    two.cancelAsk();
  });
});

describe("the export's wrong answers are counted by the gate of the session", () => {
  it("export and ask wrong answers make one count; the fifth, whichever ask it comes from, locks the account", async () => {
    const kept = memoryStorage();
    const gate = gateIn(kept);
    const other = gateIn(kept);
    const session = {};
    registerAskSession(session, gate);
    const account = { checkPassword: async (pw: string) => (pw === RIGHT ? ("proven" as const) : ("wrong_password" as const)) };
    let locks = 0;
    void gate.requestSecret("item-1", "password", "show");
    for (let i = 0; i < 2; i++) await gate.answerAsk(WRONG);
    gate.cancelAsk();
    expect(exportAskWrongAnswers(session)).toBe(2);
    expect((await answerExportAsk(account, session, WRONG, () => void locks++)).kind).toBe("wrong");
    expect((await answerExportAsk(account, session, RIGHT, () => void locks++)).kind, "a yes does not reset the count").toBe("yes");
    expect(exportAskWrongAnswers(session)).toBe(3);
    void other.requestSecret("item-1", "password", "show");
    expect(other.ask?.wrongTries, "the export's wrong answer is in the count every ask shows").toBe(3);
    await other.answerAsk(WRONG);
    other.cancelAsk();
    expect((await answerExportAsk(account, session, WRONG, () => void locks++)).kind).toBe("locked");
    expect(EXPORT_ASK_LOCK_AFTER).toBe(ASK_LOCK_AFTER);
    expect(locks).toBe(1);
    expect(gate.lockHeard).toBe(true);
    expect(other.lockHeard).toBe(true);
    expect(askNoticeFor(askPlaceOf(kept), USER)).toBe("ask-locked-after-wrong-answers");
    // Once locked, the export locks again without a check.
    expect((await answerExportAsk(account, session, RIGHT, () => void locks++)).kind).toBe("locked");
    expect(locks).toBe(2);
  });

  it("a session with no gate keeps the export's own count", async () => {
    const session = {};
    const account = { checkPassword: async () => "wrong_password" as const };
    await answerExportAsk(account, session, WRONG, () => {});
    expect(exportAskWrongAnswers(session)).toBe(1);
  });
});
