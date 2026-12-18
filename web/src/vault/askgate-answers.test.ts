import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { memoryStorage, type KeyValue } from "../api/devicesecret";
import { ASK_GRACE_MS, ASK_LOCK_AFTER, askNoticeFor, askPasswordUnlocked, askPlaceOf, WebAskGate, type AskReader } from "./askgate";

/**
 * The web ask gate's answers and kept values: an answer the session cannot check is its own answer (never a wrong one,
 * never counted, nothing handed over or changed); a kept count or notice that cannot be read fails toward the lock, as
 * on the phones and the desktop; a count kept in this page's memory never lets a failed write set the count back; and
 * neither a yes, a cancel nor a reload takes count or notice away. No rising delay: an ask never carries a wait.
 */

const RIGHT = "pw-a1";
const WRONG = "pw-x9";
const USER = "user-one";
const COUNT_KEY = "andvari-ask-wrong:" + USER;
const NOTICE_KEY = "andvari-ask-notice:" + USER;
const SETTING_KEY = "andvari-ask-setting:" + USER;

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
  versionPassword: () => null,
};

type Checked = "proven" | "wrong_password" | "unchecked";
function checkWith(results: Checked[] = []) {
  return async (pw: string): Promise<Checked> => results.shift() ?? (pw === RIGHT ? "proven" : "wrong_password");
}

function gateIn(kept: KeyValue, check = checkWith()): WebAskGate {
  return new WebAskGate(askPlaceOf(kept), USER, check, reader);
}

async function settled<T>(p: Promise<T>): Promise<{ done: boolean; value?: T }> {
  let out: { done: boolean; value?: T } = { done: false };
  void p.then((value) => {
    out = { done: true, value };
  });
  for (let i = 0; i < 10; i++) await new Promise((r) => setTimeout(r, 0));
  return out;
}

/** Kept values whose reads of [throwsOn] fail with an error, as a storage that cannot be read. */
function unreadable(throwsOn: string): KeyValue {
  const m = memoryStorage();
  return {
    get: (k) => {
      if (k === throwsOn) throw new Error("storage cannot be read");
      return m.get(k);
    },
    set: (k, v) => m.set(k, v),
    remove: (k) => m.remove(k),
  };
}

describe("an answer the session cannot check", () => {
  it("is its own answer on a show and on a copy: never wrong, never counted, nothing handed over, the ask stays", async () => {
    for (const use of ["show", "copy"] as const) {
      const kept = memoryStorage();
      const gate = gateIn(kept, checkWith(["unchecked", "unchecked"]));
      const p = gate.requestSecret("item-1", "password", use);
      expect(await gate.answerAsk(RIGHT)).toBe("unchecked");
      expect(await gate.answerAsk(WRONG)).toBe("unchecked");
      expect(gate.wrongAnswers(), "an unchecked answer was counted").toBe(0);
      expect(kept.get(COUNT_KEY)).toBeNull();
      expect(gate.ask?.use).toBe(use);
      expect(gate.ask?.wrongTries).toBe(0);
      expect((await settled(p)).done, "something was handed over").toBe(false);
      expect(await gate.answerAsk(RIGHT)).toBe("ok");
      expect(await p).toBe("value-1");
    }
  });

  it("is its own answer on the ask before turning the setting off, and the setting stays on", async () => {
    const kept = memoryStorage();
    const gate = gateIn(kept, checkWith(["unchecked"]));
    const off = gate.setAskAgain(false);
    expect(gate.ask?.use).toBe("setting-off");
    expect(await gate.answerAsk(RIGHT)).toBe("unchecked");
    expect(gate.askAgainOn).toBe(true);
    expect(kept.get(SETTING_KEY)).toBeNull();
    expect(gate.ask?.use, "the ask went away").toBe("setting-off");
    expect(gate.wrongAnswers()).toBe(0);
    expect((await settled(off)).done).toBe(false);
    gate.cancelAsk();
    await off;
    expect(gate.askAgainOn).toBe(true);
  });

  it("never brings the lock nearer: after four wrong answers it still leaves the account open", async () => {
    const gate = gateIn(memoryStorage(), checkWith(["wrong_password", "wrong_password", "wrong_password", "wrong_password", "unchecked", "unchecked"]));
    void gate.requestSecret("item-1", "password", "show");
    for (let i = 0; i < ASK_LOCK_AFTER - 1; i++) expect(await gate.answerAsk(WRONG)).toBe("wrong");
    expect(await gate.answerAsk(WRONG)).toBe("unchecked");
    expect(await gate.answerAsk(WRONG)).toBe("unchecked");
    expect(gate.lockHeard).toBe(false);
    expect(gate.wrongAnswers()).toBe(ASK_LOCK_AFTER - 1);
    gate.cancelAsk();
  });
});

describe("a kept count or notice that cannot be read fails toward the lock", () => {
  it("a kept count that does not parse counts as one short of the lock", async () => {
    for (const text of ["abc", "-1", "1.5", "", " 2", "99999999999999999999"]) {
      const kept = memoryStorage();
      kept.set(COUNT_KEY, text);
      const gate = gateIn(kept);
      expect(gate.wrongAnswers(), JSON.stringify(text)).toBe(ASK_LOCK_AFTER - 1);
      const p = gate.requestSecret("item-1", "password", "show");
      expect(gate.ask?.wrongTries).toBe(ASK_LOCK_AFTER - 1);
      expect(await gate.answerAsk(WRONG)).toBe("wrong");
      expect(gate.lockHeard, `one wrong answer over ${JSON.stringify(text)} locks`).toBe(true);
      expect(await p).toBeNull();
    }
  });

  it("a kept count that reads well counts as it reads", () => {
    for (const [text, n] of [["0", 0], ["3", 3], ["07", 7]] as const) {
      const kept = memoryStorage();
      kept.set(COUNT_KEY, text);
      expect(gateIn(kept).wrongAnswers()).toBe(n);
    }
  });

  it("a count whose read fails counts as one short of the lock", () => {
    const gate = gateIn(unreadable(COUNT_KEY));
    expect(gate.wrongAnswers()).toBe(ASK_LOCK_AFTER - 1);
  });

  it("a kept notice that is not the notice still counts as the lock, and a notice whose read fails is the lock", async () => {
    const kept = memoryStorage();
    kept.set(NOTICE_KEY, "not the notice");
    expect(askNoticeFor(askPlaceOf(kept), USER)).toBe("ask-locked-after-wrong-answers");
    const gate = gateIn(kept);
    expect(gate.lockHeard).toBe(true);
    expect(await gate.requestSecret("item-1", "password", "show")).toBeNull();
    expect(gate.ask).toBeNull();

    const failing = unreadable(NOTICE_KEY);
    expect(askNoticeFor(askPlaceOf(failing), USER)).toBe("ask-locked-after-wrong-answers");
    const other = gateIn(failing);
    expect(other.lockHeard).toBe(true);
    expect(other.opensNow()).toBe(false);
    expect(await other.requestSecret("item-1", "password", "copy")).toBeNull();
  });
});

describe("the count held in this page's memory", () => {
  it("a write that does not hold never sets the count back, and the fifth wrong answer still locks", async () => {
    const m = memoryStorage();
    // Writes of the count are lost: the kept value stays as it was before.
    const losing: KeyValue = { get: (k) => m.get(k), set: (k, v) => (k === COUNT_KEY ? undefined : m.set(k, v)), remove: (k) => m.remove(k) };
    const one = gateIn(losing);
    void one.requestSecret("item-1", "password", "show");
    for (let i = 0; i < 2; i++) await one.answerAsk(WRONG);
    expect(one.wrongAnswers()).toBe(2);
    one.cancelAsk();
    const two = gateIn(losing);
    void two.requestSecret("item-1", "password", "show");
    expect(two.ask?.wrongTries, "a second gate of this page").toBe(2);
    for (let i = 0; i < ASK_LOCK_AFTER - 2; i++) await two.answerAsk(WRONG);
    expect(two.lockHeard).toBe(true);
    expect(one.lockHeard).toBe(true);
  });

  it("a write that throws never sets the count back either, and the answer is still wrong", async () => {
    const m = memoryStorage();
    const throwing: KeyValue = {
      get: (k) => m.get(k),
      set: (k, v) => {
        if (k === COUNT_KEY || k === NOTICE_KEY) throw new Error("storage full");
        m.set(k, v);
      },
      remove: (k) => m.remove(k),
    };
    const gate = gateIn(throwing);
    const p = gate.requestSecret("item-1", "password", "show");
    for (let i = 0; i < ASK_LOCK_AFTER - 1; i++) expect(await gate.answerAsk(WRONG)).toBe("wrong");
    expect(gate.wrongAnswers()).toBe(ASK_LOCK_AFTER - 1);
    expect(await gate.answerAsk(WRONG)).toBe("wrong");
    expect(gate.lockHeard).toBe(true);
    expect(await p).toBeNull();
    // The lock is held in memory too: a gate opened in this page after it refuses.
    expect(askNoticeFor(askPlaceOf(throwing), USER)).toBe("ask-locked-after-wrong-answers");
    expect(gateIn(throwing).lockHeard).toBe(true);
    // A master-password unlock takes the held count and lock away as well.
    askPasswordUnlocked(askPlaceOf(throwing), USER);
    expect(askNoticeFor(askPlaceOf(throwing), USER)).toBeNull();
    const fresh = gateIn(throwing);
    expect(fresh.lockHeard).toBe(false);
    expect(fresh.wrongAnswers()).toBe(0);
  });

  it("a kept count lower than the one held here reads as the held one", async () => {
    const kept = memoryStorage();
    const gate = gateIn(kept);
    void gate.requestSecret("item-1", "password", "show");
    for (let i = 0; i < 3; i++) await gate.answerAsk(WRONG);
    gate.cancelAsk();
    kept.set(COUNT_KEY, "1");
    expect(gate.wrongAnswers()).toBe(3);
    expect(gateIn(kept).wrongAnswers()).toBe(3);
  });
});

describe("what never clears the count or the notice", () => {
  it("a yes and a cancel keep the count; a reload keeps count and notice", async () => {
    const kept = memoryStorage();
    const gate = gateIn(kept);
    const p = gate.requestSecret("item-1", "password", "show");
    await gate.answerAsk(WRONG);
    await gate.answerAsk(WRONG);
    expect(await gate.answerAsk(RIGHT)).toBe("ok");
    expect(await p).toBe("value-1");
    expect(gate.wrongAnswers(), "a yes").toBe(2);
    mono += ASK_GRACE_MS;
    void gate.requestSecret("item-1", "password", "copy");
    await gate.answerAsk(WRONG);
    gate.cancelAsk();
    expect(gate.wrongAnswers(), "a cancel").toBe(3);
    const reloaded = gateIn(kept);
    expect(reloaded.wrongAnswers(), "a reload").toBe(3);
    void reloaded.requestSecret("item-1", "password", "copy");
    for (let i = 0; i < 2; i++) await reloaded.answerAsk(WRONG);
    expect(reloaded.lockHeard).toBe(true);
    const again = gateIn(kept);
    expect(again.lockHeard, "a reload after the lock").toBe(true);
    expect(askNoticeFor(askPlaceOf(kept), USER)).toBe("ask-locked-after-wrong-answers");
  });
});

describe("no rising delay, and the setting's grace", () => {
  it("an ask never carries a wait, however many wrong answers came before", async () => {
    const gate = gateIn(memoryStorage());
    void gate.requestSecret("item-1", "password", "show");
    for (let i = 0; i < ASK_LOCK_AFTER - 1; i++) {
      expect(await gate.answerAsk(WRONG)).toBe("wrong");
      expect(gate.ask?.waitUntil).toBeNull();
    }
    expect(await gate.answerAsk(RIGHT)).toBe("ok");
  });

  it("turning the setting on ends this tab's grace", async () => {
    const gate = gateIn(memoryStorage());
    const p = gate.requestSecret("item-1", "password", "show");
    expect(await gate.answerAsk(RIGHT)).toBe("ok");
    await p;
    expect((await settled(gate.requestSecret("item-1", "password", "show"))).value).toBe("value-1");
    await gate.setAskAgain(true);
    const late = gate.requestSecret("item-1", "password", "show");
    expect((await settled(late)).done, "the grace outlived turning the setting on").toBe(false);
    gate.cancelAsk();
    expect(await late).toBeNull();
  });
});
