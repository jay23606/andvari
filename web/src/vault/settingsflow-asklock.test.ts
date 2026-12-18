import { beforeAll, describe, expect, it, vi } from "vitest";
import { memoryStorage } from "../api/devicesecret";
import { KdfPolicyError } from "../crypto/keys";
import { initSodium } from "../crypto/sodium";
import { ASK_LOCK_AFTER, type AskPlace, askNoticeFor, askPlaceOf, WebAskGate } from "./askgate";
import { pinnedSession, SessionWire, U } from "./o1unreadable.testkit";
import { NO_SESSION_WRAP, reauth, type SettingsSession } from "./settingsflow";
import type { WrapProof } from "./sessionwrap";

/**
 * The Settings re-check of the master password counts toward the same five-wrong-answers lock as the ask before a show
 * or a copy: one count per account in the browser's ask place, the fifth wrong answer from either road locks the
 * account, and a locked account's re-check derives nothing. The proof on this device is stood in for (its own tests are
 * elsewhere): what is drawn here is the count.
 */
const RIGHT = "pw-ok2";
const WRONG = "pw-no2";
const NOTICE_KEY = `andvari-ask-notice:${U}`;

const reader = { secret: () => "v-shown", versionPassword: () => null };
const askCheck = async (pw: string): Promise<"proven" | "wrong_password" | "unchecked"> => (pw === RIGHT ? "proven" : "wrong_password");

beforeAll(async () => {
  await initSodium();
});

/** A Settings session over [place] whose proof on this device answers [answer] for each password; `prove` records the calls. */
async function sessionOver(place: AskPlace, answer: (pw: string) => WrapProof): Promise<{ s: SettingsSession; prove: ReturnType<typeof vi.fn> }> {
  const { s } = await pinnedSession(new SessionWire(), memoryStorage());
  const prove = vi.fn(async (pw: string) => answer(pw));
  const wrap = { pendingAll: [], serverKeysNotKnown: false, prove };
  const session = { ...s, opened: { userId: U, uvk: new Uint8Array(32) }, wrap, askPlace: place } as unknown as SettingsSession;
  return { s: session, prove };
}

const byPassword = (pw: string): WrapProof =>
  pw === RIGHT ? { kind: "proven", signSecret: new Uint8Array(64), wrap: { kdfSalt: "", kdfParams: { v: 1, alg: "argon2id", ops: 3, memBytes: 65536 }, wrappedUvk: "" } } : { kind: "wrong_password" };

describe("the Settings re-check counts toward the five-wrong-answers lock", () => {
  it("five wrong re-checks lock: the notice is kept and a gate over the same place hears the lock as from this page", async () => {
    const place = askPlaceOf(memoryStorage());
    const gate = new WebAskGate(place, U, askCheck, reader);
    const heard: boolean[] = [];
    gate.onAskLock((fromHere) => void heard.push(fromHere));
    const { s } = await sessionOver(place, byPassword);
    for (let i = 0; i < ASK_LOCK_AFTER - 1; i++) {
      expect(await reauth(s, WRONG)).toEqual({ kind: "wrong_password" });
      expect(gate.wrongAnswers(), "the re-check counts in the gate's own count").toBe(i + 1);
      expect(gate.lockHeard).toBe(false);
    }
    expect(await reauth(s, WRONG)).toEqual({ kind: "wrong_password" });
    expect(place.kept.get(NOTICE_KEY), "the lock's notice is kept").not.toBeNull();
    expect(askNoticeFor(place, U)).toBe("ask-locked-after-wrong-answers");
    expect(gate.lockHeard, "the gate over the same place heard the lock").toBe(true);
    expect(heard, "the page's gate hears the lock as given in this page").toEqual([true]);
  });

  it("three wrong ask answers and two wrong re-checks lock the account", async () => {
    const place = askPlaceOf(memoryStorage());
    const gate = new WebAskGate(place, U, askCheck, reader);
    const heard: boolean[] = [];
    gate.onAskLock((fromHere) => void heard.push(fromHere));
    for (let i = 0; i < 3; i++) {
      void gate.requestSecret("item-1", "password", "show");
      expect(await gate.answerAsk(WRONG)).toBe("wrong");
    }
    const { s } = await sessionOver(place, byPassword);
    expect(await reauth(s, WRONG)).toEqual({ kind: "wrong_password" });
    expect(gate.lockHeard).toBe(false);
    expect(await reauth(s, WRONG)).toEqual({ kind: "wrong_password" });
    expect(askNoticeFor(place, U)).toBe("ask-locked-after-wrong-answers");
    expect(gate.lockHeard).toBe(true);
    expect(heard).toEqual([true]);
  });

  it("a right re-check leaves the count as it was", async () => {
    const place = askPlaceOf(memoryStorage());
    const gate = new WebAskGate(place, U, askCheck, reader);
    const { s } = await sessionOver(place, byPassword);
    expect(await reauth(s, WRONG)).toEqual({ kind: "wrong_password" });
    expect(await reauth(s, WRONG)).toEqual({ kind: "wrong_password" });
    expect(gate.wrongAnswers()).toBe(2);
    expect((await reauth(s, RIGHT)).kind).toBe("key");
    expect(gate.wrongAnswers(), "only a way in with the master password clears the count").toBe(2);
    expect(askNoticeFor(place, U)).toBeNull();
  });

  it("a locked account's re-check derives nothing and is refused as a session to lock and unlock again", async () => {
    const place = askPlaceOf(memoryStorage());
    const { s, prove } = await sessionOver(place, byPassword);
    for (let i = 0; i < ASK_LOCK_AFTER; i++) await reauth(s, WRONG);
    expect(askNoticeFor(place, U)).not.toBeNull();
    prove.mockClear();
    expect(await reauth(s, RIGHT)).toEqual({ kind: "refused", code: NO_SESSION_WRAP });
    expect(await reauth(s, WRONG)).toEqual({ kind: "refused", code: NO_SESSION_WRAP });
    expect(prove, "no derivation while the account is locked").not.toHaveBeenCalled();
  });

  it("a notice another tab kept locks the re-check too, with no derivation", async () => {
    const place = askPlaceOf(memoryStorage());
    place.kept.set(NOTICE_KEY, "ask-locked-after-wrong-answers");
    const { s, prove } = await sessionOver(place, byPassword);
    expect(await reauth(s, RIGHT)).toEqual({ kind: "refused", code: NO_SESSION_WRAP });
    expect(prove).not.toHaveBeenCalled();
  });

  it("a proof that judged no password (a cost out of bounds, no wrap) is never counted", async () => {
    const place = askPlaceOf(memoryStorage());
    const gate = new WebAskGate(place, U, askCheck, reader);
    const { s: noWrap } = await sessionOver(place, () => ({ kind: "no_wrap" }));
    for (let i = 0; i < ASK_LOCK_AFTER + 1; i++) expect(await reauth(noWrap, WRONG)).toEqual({ kind: "refused", code: NO_SESSION_WRAP });
    const low = { v: 1, alg: "argon2id", ops: 1, memBytes: 8192 };
    const { s: weakened } = await sessionOver(place, () => ({ kind: "weakened", error: new KdfPolicyError("kdf_below_floor", low) }));
    for (let i = 0; i < ASK_LOCK_AFTER + 1; i++) expect(await reauth(weakened, WRONG)).toEqual({ kind: "refused", code: "kdf_below_floor" });
    expect(gate.wrongAnswers()).toBe(0);
    expect(askNoticeFor(place, U)).toBeNull();
    expect(gate.lockHeard).toBe(false);
  });
});
