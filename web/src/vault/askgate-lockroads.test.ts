import { afterEach, describe, expect, it, vi } from "vitest";
import { memoryStorage } from "../api/devicesecret";
import * as askgate from "./askgate";
import { ASK_GRACE_MS, ASK_LOCK_AFTER, askPlaceOf, askSettingKey, WebAskGate } from "./askgate";

/**
 * How the ask's lock and grace meet the rest of the page: who hears the lock and where it came from, the grace on both
 * clocks, the setting turned on in another tab, and the count kept under the account's Web Lock.
 */
const U = "user-lockroads";
const RIGHT = "pw-ok1";
const WRONG = "pw-no1";

const check = async (pw: string): Promise<"proven" | "wrong_password" | "unchecked"> => (pw === RIGHT ? "proven" : "wrong_password");
const reader = { secret: () => "v-shown", versionPassword: () => null };

/** One browser's kept values, seen by [tabs] places (each its own page). */
function browserTabs(tabs: number): askgate.AskPlace[] {
  const shared = memoryStorage();
  return Array.from({ length: tabs }, () => askPlaceOf({ get: (k) => shared.get(k), set: (k, v) => shared.set(k, v), remove: (k) => shared.remove(k) }));
}

afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

describe("the ask's lock, as the page hears it", () => {
  it("the fifth wrong answer tells this gate's listener the lock came from here; another gate of the account hears it as not here", async () => {
    const [place] = browserTabs(1);
    const here = new WebAskGate(place!, U, check, reader);
    const other = new WebAskGate(place!, U, check, reader);
    const heardHere: unknown[] = [];
    const heardOther: unknown[] = [];
    here.onAskLock((fromHere?: boolean) => void heardHere.push(fromHere));
    other.onAskLock((fromHere?: boolean) => void heardOther.push(fromHere));
    for (let i = 0; i < ASK_LOCK_AFTER; i++) {
      void here.requestSecret("item-1", "password", "show");
      expect(await here.answerAsk(WRONG)).toBe("wrong");
    }
    expect(heardHere).toEqual([true]);
    expect(heardOther).toEqual([false]);
  });
});

describe("the grace, on both clocks", () => {
  it("an hour on the wall clock alone ends the grace: the next show asks again", async () => {
    let mono = 1_000;
    let wall = 1_700_000_000_000;
    vi.spyOn(performance, "now").mockImplementation(() => mono);
    vi.spyOn(Date, "now").mockImplementation(() => wall);
    const [place] = browserTabs(1);
    const gate = new WebAskGate(place!, U, check, reader);
    const first = gate.requestSecret("item-1", "password", "show");
    expect(await gate.answerAsk(RIGHT)).toBe("ok");
    expect(await first).toBe("v-shown");
    // Inside the grace on both clocks: handed out at once, no ask.
    mono += 1_000;
    wall += 1_000;
    expect(await gate.requestSecret("item-1", "password", "show")).toBe("v-shown");
    // The monotonic clock stood still through a sleep; the wall clock moved an hour.
    wall += 3_600_000;
    void gate.requestSecret("item-1", "password", "show");
    expect(gate.ask, "a new ask after the wall clock passed the grace").not.toBeNull();
  });

  it("the monotonic clock alone passing the grace ends it too", async () => {
    let mono = 1_000;
    const wall = 1_700_000_000_000;
    vi.spyOn(performance, "now").mockImplementation(() => mono);
    vi.spyOn(Date, "now").mockImplementation(() => wall);
    const [place] = browserTabs(1);
    const gate = new WebAskGate(place!, U, check, reader);
    void gate.requestSecret("item-1", "password", "show");
    expect(await gate.answerAsk(RIGHT)).toBe("ok");
    mono += ASK_GRACE_MS;
    void gate.requestSecret("item-1", "password", "show");
    expect(gate.ask).not.toBeNull();
  });
});

describe("the setting turned on in another tab", () => {
  it("ends this tab's grace when the browser tells of the setting's removal", async () => {
    const heard = (askgate as Record<string, unknown>).askStorageHeard as ((place: askgate.AskPlace, key: string, newValue: string | null) => void) | undefined;
    expect(heard, "the page's handler of the browser's storage event").toBeTypeOf("function");
    const [place] = browserTabs(1);
    const gate = new WebAskGate(place!, U, check, reader);
    void gate.requestSecret("item-1", "password", "show");
    expect(await gate.answerAsk(RIGHT)).toBe("ok");
    expect(await gate.requestSecret("item-1", "password", "show"), "the grace is open").toBe("v-shown");
    heard!(place!, askSettingKey(U), null);
    void gate.requestSecret("item-1", "password", "show");
    expect(gate.ask, "the grace ended").not.toBeNull();
  });
});

describe("the count under the account's Web Lock", () => {
  it("two wrong answers at once in two tabs count two, each under the account's own lock name", async () => {
    const names: string[] = [];
    let tail: Promise<unknown> = Promise.resolve();
    const locks = {
      request: (name: string, run: () => Promise<unknown>) => {
        names.push(name);
        const next = tail.then(run);
        tail = next.catch(() => undefined);
        return next;
      },
    };
    vi.stubGlobal("navigator", { locks });
    const [a, b] = browserTabs(2);
    const ga = new WebAskGate(a!, U, check, reader);
    const gb = new WebAskGate(b!, U, check, reader);
    void ga.requestSecret("item-1", "password", "show");
    void gb.requestSecret("item-1", "password", "show");
    const answers = await Promise.all([ga.answerAsk(WRONG), gb.answerAsk(WRONG)]);
    expect(answers).toEqual(["wrong", "wrong"]);
    expect(names).toEqual([`andvari-ask-count:${U}`, `andvari-ask-count:${U}`]);
    expect(ga.wrongAnswers()).toBe(2);
    expect(gb.wrongAnswers()).toBe(2);
  });
});
