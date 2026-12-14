import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { TWO_STEP_HOLD_MS, TwoStepHold } from "./onboardflow";

/**
 * The two-step hold (spec 01 §2) keeps the sign secret and the wrap key for the retry with the code for at most as long
 * as the extension keeps its pending seed (5 minutes), and a timer zeroes them at that limit: nothing waits for a read,
 * a form reset or the screen going away.
 */
const KDF = { kdfSalt: "c2FsdA", kdfParams: { memoryKiB: 65536, iterations: 3, parallelism: 1 } } as never;
const here = (p: string) => fileURLToPath(new URL(p, import.meta.url));
const zeroed = (a: Uint8Array) => a.every((x) => x === 0);
const made = () => ({ s: new Uint8Array(64).fill(7), w: new Uint8Array(32).fill(9) });

describe("two-step hold: a time limit with a timer", () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });
  afterEach(() => {
    vi.useRealTimers();
  });

  it("the limit is 5 minutes, the extension's own", () => {
    expect(TWO_STEP_HOLD_MS).toBe(5 * 60 * 1000);
    const ext = readFileSync(here("../../../extension/src/background.ts"), "utf8");
    expect(ext).toMatch(/const PENDING_TOTP_TTL_MS = 5 \* 60 \* 1000;/);
  });

  it("the timer zeroes both keys at the limit, with nothing read", () => {
    const { s, w } = made();
    const hold = new TwoStepHold(s, w, KDF, "a@x.example");
    vi.advanceTimersByTime(TWO_STEP_HOLD_MS - 1);
    expect(hold.held).toBe(true);
    expect(zeroed(s) || zeroed(w)).toBe(false);
    vi.advanceTimersByTime(1);
    expect(zeroed(s)).toBe(true);
    expect(zeroed(w)).toBe(true);
    expect(hold.held).toBe(false);
    expect(hold.take()).toBeNull();
    expect(vi.getTimerCount()).toBe(0);
  });

  it("keys taken by the retry before the limit are the retry's: the timer is gone and zeroes nothing", () => {
    const { s, w } = made();
    const hold = new TwoStepHold(s, w, KDF, "a@x.example");
    vi.advanceTimersByTime(TWO_STEP_HOLD_MS - 1);
    const k = hold.take();
    expect(k).not.toBeNull();
    expect(vi.getTimerCount()).toBe(0);
    vi.advanceTimersByTime(TWO_STEP_HOLD_MS);
    expect(zeroed(k!.signSecret) || zeroed(k!.wrapKey)).toBe(false);
  });

  it("a drop zeroes at once and stops the timer", () => {
    const { s, w } = made();
    const hold = new TwoStepHold(s, w, KDF, "a@x.example");
    hold.drop();
    expect(zeroed(s) && zeroed(w)).toBe(true);
    expect(vi.getTimerCount()).toBe(0);
  });

  it("a clock past the limit with no timer tick (a sleeping machine, a throttled tab): take refuses and zeroes", () => {
    const { s, w } = made();
    const hold = new TwoStepHold(s, w, KDF, "a@example.org");
    vi.setSystemTime(Date.now() + TWO_STEP_HOLD_MS);
    expect(vi.getTimerCount()).toBe(1);
    expect(hold.take()).toBeNull();
    expect(zeroed(s)).toBe(true);
    expect(zeroed(w)).toBe(true);
    expect(vi.getTimerCount()).toBe(0);
  });

  it("a clock past the limit with no timer tick: held says no and zeroes", () => {
    const { s, w } = made();
    const hold = new TwoStepHold(s, w, KDF, "a@example.org");
    vi.setSystemTime(Date.now() + TWO_STEP_HOLD_MS - 1);
    expect(hold.held).toBe(true);
    vi.setSystemTime(Date.now() + 1);
    expect(vi.getTimerCount()).toBe(1);
    expect(hold.held).toBe(false);
    expect(zeroed(s)).toBe(true);
    expect(zeroed(w)).toBe(true);
    expect(hold.take()).toBeNull();
  });

  it("the sign-in screen hands on a hold only while it holds; past the limit the typed password signs in again", () => {
    const src = readFileSync(here("../ui/Welcome.tsx"), "utf8");
    expect(src).toContain("const hold = needTotp && twoStep.current?.held === true ? twoStep.current : null;");
  });
});
