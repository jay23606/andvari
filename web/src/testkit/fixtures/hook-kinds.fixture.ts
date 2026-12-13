// Run only by cutoff-kit-runs.test.ts, through vitest itself (the suite's include pattern does not match this name).
// For each kind of hook: a test cut off by its limit writes a mark late, the hook notes what it saw when it started,
// and a check test after it asserts that the hook started only after that late write.
import { setTimeout as realDelay } from "node:timers/promises";
import {
  afterAll,
  afterEach,
  beforeAll,
  beforeEach,
  describe,
  expect,
  it,
  onTestFailed,
  onTestFinished,
  test,
} from "vitest";

const LIMIT_MS = 150;
const LATE_WRITE_MS = 450;

const marks = new Map<string, string>();
const seen = new Map<string, string | undefined>();

const note = (kind: string): void => {
  if (!seen.has(kind) || seen.get(kind) === undefined) seen.set(kind, marks.get(kind));
};

const cutOff = (kind: string, before?: () => void): void => {
  it(`cut: ${kind}`, { timeout: LIMIT_MS }, async () => {
    before?.();
    await realDelay(LATE_WRITE_MS);
    marks.set(kind, "late");
  });
};

const check = (kind: string): void => {
  it(`check: ${kind}`, () => {
    expect(seen.get(kind)).toBe("late");
  });
};

describe("a later describe's beforeAll", () => {
  cutOff("beforeAll");
});
describe("the describe after it", () => {
  beforeAll(() => note("beforeAll"));
  check("beforeAll");
});

describe("the file's own beforeEach", () => {
  beforeEach(() => note("beforeEach"));
  cutOff("beforeEach");
  check("beforeEach");
});

describe("onTestFinished", () => {
  cutOff("onTestFinished", () => onTestFinished(() => note("onTestFinished")));
  check("onTestFinished");
});

describe("onTestFailed", () => {
  cutOff("onTestFailed", () => onTestFailed(() => note("onTestFailed")));
  check("onTestFailed");
});

describe("a cleanup returned by beforeEach", () => {
  beforeEach(() => () => note("beforeEach cleanup"));
  cutOff("beforeEach cleanup");
  check("beforeEach cleanup");
});

describe("a cleanup returned by beforeAll", () => {
  beforeAll(() => () => note("beforeAll cleanup"));
  cutOff("beforeAll cleanup");
});
describe("after the beforeAll cleanup", () => {
  check("beforeAll cleanup");
});

describe("it.afterEach", () => {
  it.afterEach(() => note("it.afterEach"));
  cutOff("it.afterEach");
  check("it.afterEach");
});

describe("test.afterAll", () => {
  test.afterAll(() => note("test.afterAll"));
  cutOff("test.afterAll");
});
describe("after test.afterAll", () => {
  check("test.afterAll");
});

describe("it.beforeEach", () => {
  it.beforeEach(() => note("it.beforeEach"));
  cutOff("it.beforeEach");
  check("it.beforeEach");
});

describe("afterEach", () => {
  afterEach(() => note("afterEach"));
  cutOff("afterEach");
  check("afterEach");
});

describe("afterAll", () => {
  afterAll(() => note("afterAll"));
  cutOff("afterAll");
});
describe("after afterAll", () => {
  check("afterAll");
});
