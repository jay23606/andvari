import { describe, expect, it } from "vitest";
import { KitCaptureHold } from "./kitcapture";
import { PasswordRuleRefused } from "./kitflow";

/**
 * The kit capture at sign-in holds what a second rotation needs without the typed password: a copy of the 64-byte
 * sign secret, zeroed when the capture is used, abandoned, signed out or locked. The typed password is handed to the
 * vault's entry once (for the quiet re-key) and the reference is dropped once that entry has finished, however it ends.
 */
const ORIGIN = "https://vault.example.org";
const PW = "pw-a1";
const secretOf = (b: number) => new Uint8Array(64).fill(b);
const zeroed = (a: Uint8Array) => a.length === 64 && a.every((x) => x === 0);

describe("kit capture hold", () => {
  it("after enter() has finished, no password reference is held, also when the entry throws", async () => {
    const hold = new KitCaptureHold(PW, secretOf(7), "u1", ORIGIN);
    let seen: string | null = null;
    await hold.enter(async (p) => {
      seen = p;
      // During the entry the password is still the hold's (the quiet re-key reads it).
      expect(hold.password).toBe(PW);
    });
    expect(seen).toBe(PW);
    expect(hold.password).toBeNull();

    const thrown = new KitCaptureHold(PW, secretOf(7), "u1", ORIGIN);
    await expect(thrown.enter(async () => { throw new Error("entry failed"); })).rejects.toThrow("entry failed");
    expect(thrown.password).toBeNull();
  });

  it("a second entry hands no password", async () => {
    const hold = new KitCaptureHold(PW, secretOf(7), "u1", ORIGIN);
    await hold.enter(async () => {});
    let again: string | null | undefined;
    await hold.enter(async (p) => { again = p; });
    expect(again).toBeNull();
  });

  for (const event of ["used", "abandon", "sign_out", "lock"] as const) {
    it(`the held copy is zeroed at ${event}, and the password reference dropped`, () => {
      const copy = secretOf(9);
      const hold = new KitCaptureHold(PW, copy, "u1", ORIGIN);
      hold.end(event);
      expect(zeroed(copy)).toBe(true);
      expect(hold.ended).toBe(event);
      expect(hold.password).toBeNull();
    });
  }

  it("enter() as the capture's use zeroes the copy before the entry runs", async () => {
    const copy = secretOf(9);
    const hold = new KitCaptureHold(PW, copy, "u1", ORIGIN);
    let zeroAtEntry = false;
    await hold.enter(async () => { zeroAtEntry = zeroed(copy); });
    expect(zeroAtEntry).toBe(true);
    expect(hold.ended).toBe("used");
  });

  it("a rotation is proved with its own copy of the held secret; the held one stays until an event", () => {
    const copy = secretOf(5);
    const hold = new KitCaptureHold(PW, copy, "u1", ORIGIN);
    const p = hold.proverFor(() => "proceed");
    expect(p.userId).toBe("u1");
    expect(p.origin).toBe(ORIGIN);
    expect(p.signSecret).not.toBe(copy);
    expect([...p.signSecret]).toEqual([...copy]);
    p.signSecret.fill(0);
    expect(zeroed(copy)).toBe(false);
  });

  it("the rule is asked at every rotation: a refusal hands no key", () => {
    const hold = new KitCaptureHold(PW, secretOf(5), "u1", ORIGIN);
    expect(() => hold.proverFor(() => "trust_gate")).toThrow(PasswordRuleRefused);
    expect(() => hold.proverFor(() => "refuse_entry")).toThrow(PasswordRuleRefused);
  });

  it("after any event no rotation can be proved", () => {
    for (const event of ["used", "abandon", "sign_out", "lock"] as const) {
      const hold = new KitCaptureHold(PW, secretOf(5), "u1", ORIGIN);
      hold.end(event);
      expect(() => hold.proverFor(() => "proceed")).toThrow();
    }
  });
});
