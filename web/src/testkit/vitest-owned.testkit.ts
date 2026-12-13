// The "vitest" module as the web tests import it: vitest.config.ts points the name here. Everything is vitest's own,
// except that `it` and `test`, in every form (skip, only, fails, each, runIf and the rest), hand each test's body to
// cutoff-wait.testkit.ts before vitest runs it, and that every hook a test file registers (beforeAll, beforeEach,
// afterEach, afterAll, also as it.* and test.*, the cleanup a beforeAll or beforeEach returns, onTestFinished and
// onTestFailed) first waits for a test body still running after its test was cut off. Each wrapper keeps the wrapped
// function's parameter list as vitest reads it. Names, options and results are untouched; a hook's limit grows by the
// wait. Not held: tests made by test.extend (left as vitest gives them), and a hook that is itself cut off.
import {
  afterAll as vitestAfterAll,
  afterEach as vitestAfterEach,
  beforeAll as vitestBeforeAll,
  beforeEach as vitestBeforeEach,
  it as vitestIt,
  onTestFailed as vitestOnTestFailed,
  onTestFinished as vitestOnTestFinished,
  test as vitestTest,
} from "../../node_modules/vitest/dist/index.js";
import { hookLimit, ownedBody, waitingFirst } from "./cutoff-wait.testkit";

export * from "../../node_modules/vitest/dist/index.js";

type Register = (this: unknown, fn: unknown, timeout?: number) => unknown;

/**
 * [register] (one of vitest's hook functions) with each hook waiting first, its limit grown by the wait, and its
 * `this` passed on: vitest's beforeAll and afterAll read a chain's fixtures from it, as in test.afterAll.
 */
function waitingHook<R>(register: R, cleanupToo: boolean): R {
  const plain = register as unknown as Register;
  return function (this: unknown, fn: unknown, timeout?: number): unknown {
    return plain.call(this, waitingFirst(fn, cleanupToo), hookLimit(timeout));
  } as unknown as R;
}

export const beforeAll: typeof vitestBeforeAll = waitingHook(vitestBeforeAll, true);
export const beforeEach: typeof vitestBeforeEach = waitingHook(vitestBeforeEach, true);
export const afterEach: typeof vitestAfterEach = waitingHook(vitestAfterEach, false);
export const afterAll: typeof vitestAfterAll = waitingHook(vitestAfterAll, false);
export const onTestFinished: typeof vitestOnTestFinished = waitingHook(vitestOnTestFinished, false);
export const onTestFailed: typeof vitestOnTestFailed = waitingHook(vitestOnTestFailed, false);

/** The hooks as properties of it and test (it.afterEach, test.beforeAll, ...): the same waiting hooks. */
const HOOKS = new Map<PropertyKey, unknown>([
  ["beforeAll", beforeAll],
  ["beforeEach", beforeEach],
  ["afterEach", afterEach],
  ["afterAll", afterAll],
]);

// Forms that build a new test function from fixtures (extend, scoped, override), and a describe reached through
// it or test, whose function is a factory and not a test's body: returned as they are.
const LEFT_AS_IS = new Set<PropertyKey>(["extend", "scoped", "override", "describe", "suite"]);

/** A tagged-template table (it.each`...`): its values are data, not test bodies. */
const isTemplateTable = (first: unknown): boolean =>
  Array.isArray(first) && Object.prototype.hasOwnProperty.call(first, "raw");

const owning = new WeakMap<object, object>();

/** [target] with every function passed after its first argument held as a test body, and its forms wrapped the same. */
function owned<T extends object>(target: T): T {
  const known = owning.get(target);
  if (known !== undefined) return known as T;
  const wrapped = new Proxy(target, {
    apply(fn, self, args: unknown[]) {
      const table = isTemplateTable(args[0]);
      const passed = args.map((a, i) => (i > 0 && !table && typeof a === "function" ? ownedBody(a as () => unknown) : a));
      const out: unknown = Reflect.apply(fn as (...a: unknown[]) => unknown, self, passed);
      return typeof out === "function" ? owned(out) : out;
    },
    get(t, key, receiver) {
      const value: unknown = Reflect.get(t, key, receiver);
      const own = Object.getOwnPropertyDescriptor(t, key);
      // A property that can neither change nor be redefined must be returned as it is.
      const fixed = own !== undefined && own.configurable === false && own.writable === false;
      if (typeof value !== "function" || fixed || LEFT_AS_IS.has(key)) return value;
      return HOOKS.get(key) ?? owned(value);
    },
  });
  owning.set(target, wrapped);
  return wrapped;
}

export const it: typeof vitestIt = owned(vitestIt);
export const test: typeof vitestTest = owned(vitestTest);
