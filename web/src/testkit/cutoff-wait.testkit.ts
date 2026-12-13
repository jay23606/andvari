// The body of each test, held while it runs. vitest ends a test at its time limit but cannot stop its body, which keeps
// running into the hooks after it and into the next test. Two places wait for such a body: every hook a test file
// registers (vitest-owned.testkit.ts wraps them: beforeAll, beforeEach, afterEach, afterAll, also reached as it.* and
// test.*, the cleanup a beforeAll or beforeEach returns, onTestFinished and onTestFailed), and the setup file
// cutoff-wait-setup.testkit.ts before the next test of the same file starts. Test files need no change: they import
// "vitest", which vitest.config.ts points at vitest-owned.testkit.ts.
import { clearTimeout, setTimeout } from "node:timers";

/** The suite's limit for one test and for one hook (vitest.config.ts reads it from here). */
export const SUITE_LIMIT_MS = 30_000;

/** How long a cut-off body is waited for: as long again as the suite's limit for one test. */
export const SETTLE_LIMIT_MS = SUITE_LIMIT_MS;

let settleLimitMs = SETTLE_LIMIT_MS;

/** The wait in force: SETTLE_LIMIT_MS, unless a proof fixture set a shorter one. */
export const settleLimit = (): number => settleLimitMs;

/**
 * For the proof fixtures under fixtures/ ONLY (cutoff-kit-runs.test.ts runs them): a shorter wait, so a body that never
 * settles is given up on quickly. The kit is loaded afresh for each test file, so the change ends with that file.
 */
export function setSettleLimitForProof(ms: number): void {
  settleLimitMs = ms;
}

/** A test's body as it runs: [done] settles when the body has, whatever its outcome. */
export interface Body {
  readonly done: Promise<void>;
  settled: boolean;
}

export interface Held {
  /** The body of the test that started last. Tests of one file run one after another, so it is the current one's. */
  running: Body | null;
  /** The body of the test that just ended while it was still running, and that test's name. */
  late: { readonly body: Body; readonly name: string } | null;
  /** The name of a test whose body did not settle within the wait: every later test of the file is not run. */
  stuck: string | null;
}

const held: Held = { running: null, late: null, stuck: null };

export const heldBodies = (): Held => held;

/**
 * [wrapper] with [original]'s parameter list as vitest reads it. vitest decides which fixtures a hook or a test body
 * asks for, and refuses a first parameter that is not destructured, by parsing the function's source text
 * (getUsedProps in @vitest/runner reads `fn.toString()`), so the wrapper answers with the original's text and length.
 */
function sameParameters<W extends object>(wrapper: W, original: (...a: never[]) => unknown): W {
  Object.defineProperty(wrapper, "toString", { value: () => original.toString(), configurable: true, writable: true });
  Object.defineProperty(wrapper, "length", { value: original.length, configurable: true });
  return wrapper;
}

const isThenable = (v: unknown): v is PromiseLike<unknown> =>
  v !== null && (typeof v === "object" || typeof v === "function") && typeof (v as PromiseLike<unknown>).then === "function";

type Hook = (...a: unknown[]) => unknown;

/** A hook's own limit plus the wait before it; no limit (0 or less, or infinite) stays none. */
export function hookLimit(timeout: number | undefined): number {
  // vitest gives a hook without its own limit the configured hookTimeout, but a test file cannot read that setting:
  // vitest reads it through the runner (getDefaultHookTimeout), which neither "vitest" nor "@vitest/runner" exports.
  // So the suite's limit stands in for it; a hookTimeout set above SUITE_LIMIT_MS is not followed by wrapped hooks.
  const own = timeout ?? SUITE_LIMIT_MS;
  return own > 0 && Number.isFinite(own) ? own + SETTLE_LIMIT_MS : own;
}

/** The name of the test a hook runs for, read from the test context vitest passes it (none for a suite's hook). */
export const testNameOf = (args: readonly unknown[]): string | undefined =>
  (args[0] as { task?: { name?: string } } | undefined)?.task?.name;

/**
 * [fn] as a hook that first waits for a cut-off test body (settleBeforeHook); its parameter list reads as [fn]'s. With
 * [cleanupToo], a function [fn] returns (a beforeEach's or beforeAll's cleanup) waits the same way before it runs.
 */
export function waitingFirst(fn: unknown, cleanupToo = false): unknown {
  if (typeof fn !== "function") return fn; // vitest reports the wrong type itself
  const hook = fn as Hook;
  const run = (self: unknown, args: unknown[]): unknown => {
    const out = hook.apply(self, args);
    if (!cleanupToo) return out;
    if (typeof out === "function") return waitingFirst(out);
    return isThenable(out) ? Promise.resolve(out).then((r) => (typeof r === "function" ? waitingFirst(r) : r)) : out;
  };
  return sameParameters(function (this: unknown, ...args: unknown[]): unknown {
    const wait = settleBeforeHook(testNameOf(args));
    return wait === null ? run(this, args) : wait.then(() => run(this, args));
  }, hook);
}

/** [fn] as a test body whose run is held while it lasts. A body that returns no promise has nothing to wait for. */
export function ownedBody<F extends (...args: never[]) => unknown>(fn: F): F {
  return sameParameters(function (this: unknown, ...args: Parameters<F>): unknown {
    const out = fn.apply(this, args);
    if (isThenable(out)) {
      const body: { done: Promise<void>; settled: boolean } = { done: Promise.resolve(), settled: false };
      const settle = (): void => {
        body.settled = true;
      };
      body.done = Promise.resolve(out).then(settle, settle);
      held.running = body;
    }
    return out;
  }, fn) as unknown as F;
}

/**
 * Whether [body] settled within the wait (settleLimit()). node:timers is used so a body parked on a faked clock is
 * still waited out by the real one.
 */
export async function settledInTime(body: Body): Promise<boolean> {
  let timer: ReturnType<typeof setTimeout> | undefined;
  const settled = await Promise.race([
    body.done.then(() => true),
    new Promise<boolean>((resolve) => {
      timer = setTimeout(resolve, settleLimitMs, false);
    }),
  ]);
  clearTimeout(timer);
  return settled;
}

/**
 * Before a hook of a test file runs: waits for a test body still running after its test ended, so the hook comes after
 * the body's last write. [testName] is the test the hook runs for (a suite's hook has none). A body that does not
 * settle in time marks the rest of the file not run; the hook then runs anyway. Null, at no cost, when there is
 * nothing to wait for.
 */
export function settleBeforeHook(testName: string | undefined): Promise<void> | null {
  if (held.stuck !== null) return null;
  // While the test's own afterEach hooks, onTestFinished and onTestFailed run, its body is still `running` (the setup
  // file's afterEach, which moves it to `late`, runs after every afterEach of the file); later hooks (a cleanup, an
  // afterAll, the next describe's beforeAll) find it as `late` until the setup file's beforeEach takes it.
  const body = held.running ?? held.late?.body ?? null;
  if (body === null || body.settled) return null;
  const name = (held.running === body ? testName : held.late?.name) ?? "(unnamed)";
  return settledInTime(body).then((settled) => {
    if (!settled) held.stuck = name;
  });
}
