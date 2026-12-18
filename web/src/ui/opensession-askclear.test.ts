import { afterEach, describe, expect, it } from "vitest";
import { askNoticeFor, browserAskPlace } from "../vault/askgate";
import type { OpenedAccount } from "../vault/accountopen";
import type { SessionHow } from "../vault/contactbook";
import type { PinState, WebPin } from "../vault/pinstore";
import { enterVault, type WebContext } from "./opensession";

/**
 * The ask's count of wrong answers and its lock notice go on every way into the vault where the typed master password
 * opened the account's keys on this device: the unlock of a held session (online, or this browser's copy opened by
 * password) and a sign-in with the password. They stay on every other way in: a kit recovery, a sign-up, and an entry
 * that names no way at all. The entry here stops right after that point (its context lets nothing past the card check).
 */
const U = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const OTHER = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";
const COUNT_KEY = "andvari-ask-wrong:" + U;
const NOTICE_KEY = "andvari-ask-notice:" + U;
const pinNaming = (operator: string) => ({ operator, origin: "https://vault.example.org" }) as unknown as WebPin;

function ctx(): WebContext {
  const trap = new Proxy({}, { get: () => { throw new Error("reached past the card check"); } });
  const stored: PinState = { kind: "pinned", pin: pinNaming(OTHER) } as unknown as PinState;
  const pins = { state: () => stored, pinFor: () => pinNaming(OTHER) };
  return { client: trap, wire: trap, storage: trap, origin: "https://vault.example.org", pins } as unknown as WebContext;
}

const opened = { userId: U } as unknown as OpenedAccount;
const WRAP = { kdfSalt: "c2FsdA", kdfParams: { v: 1, alg: "argon2id13", ops: 3, memBytes: 67108864 }, wrappedUvk: "" };
type Mode = "online" | "offline" | "forked_copy" | "ended_copy" | "restored_copy";

async function enterWith(how: SessionHow | null | undefined, mode: Mode | undefined): Promise<void> {
  const place = browserAskPlace();
  place.kept.set(COUNT_KEY, "3");
  place.kept.set(NOTICE_KEY, "ask-locked-after-wrong-answers");
  const params = { opened, keys: { kdfSalt: "c2FsdA" }, wrap: WRAP, email: "a@example.org", pin: pinNaming(OTHER), cardNotice: null, ...(how !== undefined ? { how } : {}), ...(mode !== undefined ? { mode } : {}) };
  await enterVault(ctx(), params).catch(() => undefined);
}

afterEach(() => {
  browserAskPlace().kept.remove(COUNT_KEY);
  browserAskPlace().kept.remove(NOTICE_KEY);
});

describe("a way in opened by the typed master password clears the ask's count and notice", () => {
  const clears: [string, SessionHow | null, Mode | undefined][] = [
    ["the unlock of a held session", null, "online"],
    ["this browser's copy opened by password while offline", null, "offline"],
    ["a held copy opened by password", null, "ended_copy"],
    ["a sign-in with the password", "password", "online"],
    ["a sign-in with the password that opens this browser's copy", "password", "offline"],
  ];
  for (const [what, how, mode] of clears) {
    it(what, async () => {
      await enterWith(how, mode);
      expect(browserAskPlace().kept.get(COUNT_KEY)).toBeNull();
      expect(askNoticeFor(browserAskPlace(), U)).toBeNull();
    });
  }
});

describe("a way in that never checked the master password keeps them", () => {
  const keeps: [string, SessionHow | null | undefined, Mode | undefined][] = [
    ["a kit recovery", "recovered", "online"],
    ["a sign-up", "registered", "online"],
    ["an entry that names no way in", undefined, "online"],
  ];
  for (const [what, how, mode] of keeps) {
    it(what, async () => {
      await enterWith(how, mode);
      expect(browserAskPlace().kept.get(COUNT_KEY)).toBe("3");
      expect(askNoticeFor(browserAskPlace(), U)).toBe("ask-locked-after-wrong-answers");
    });
  }
});
