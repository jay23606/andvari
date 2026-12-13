// The test kit (vitest-owned.testkit.ts, cutoff-wait.testkit.ts, cutoff-wait-setup.testkit.ts) seen from outside: each
// case runs vitest itself, through its node API, on one small test file under fixtures/ and reads the state vitest
// gives each of its tests. The fixtures are named *.fixture.ts, which the suite's include pattern (vitest's default,
// *.test.* and *.spec.*) does not match, so they run only here. "With the kit" uses vitest.config.ts as it stands;
// "without" uses no config file at all, so the fixture's "vitest" is vitest itself and no setup file runs.
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import { createVitest } from "vitest/node";

const WEB = fileURLToPath(new URL("../..", import.meta.url));
const CONFIG = fileURLToPath(new URL("../../vitest.config.ts", import.meta.url));
const FIXTURES = "src/testkit/fixtures/";
const RUN_LIMIT_MS = 120_000;

interface Seen {
  readonly name: string;
  readonly mode?: string;
  readonly result?: { readonly state?: string; readonly errors?: ReadonlyArray<{ readonly message?: string }> };
  readonly tasks?: readonly Seen[];
}

interface Outcome {
  /** The file's own state, and every error vitest gave the file or one of its describes. */
  readonly file: string | undefined;
  readonly fileErrors: string[];
  /** Each test's state ("pass", "fail", ...) and its first error, by name. */
  readonly tests: Map<string, { state: string | undefined; error: string | undefined }>;
}

async function run(fixture: string, withKit: boolean): Promise<Outcome> {
  const exitCode = process.exitCode;
  const vitest = await createVitest("test", {
    root: WEB,
    config: withKit ? CONFIG : false,
    include: [`${FIXTURES}*.fixture.ts`],
    watch: false,
    fileParallelism: false,
    reporters: [{}],
  });
  try {
    const result = await vitest.start([`${FIXTURES}${fixture}`]);
    const files = result.testModules.map((m) => (m as unknown as { task: Seen }).task);
    expect(files.length).toBe(1);
    const tests = new Map<string, { state: string | undefined; error: string | undefined }>();
    const fileErrors: string[] = [];
    const walk = (task: Seen): void => {
      if (task.tasks === undefined) {
        tests.set(task.name, { state: task.result?.state, error: task.result?.errors?.[0]?.message });
        return;
      }
      for (const e of task.result?.errors ?? []) fileErrors.push(e.message ?? "");
      task.tasks.forEach(walk);
    };
    const file = files[0] as Seen;
    walk(file);
    return { file: file.result?.state, fileErrors, tests };
  } finally {
    await vitest.close();
    process.exitCode = exitCode;
  }
}

const stateOf = (o: Outcome, name: string): string | undefined => o.tests.get(name)?.state;

describe("the test kit, seen from vitest's own run", () => {
  it(
    "leaves vitest's reading of parameter lists as it is: a refused afterAll stays a failed file",
    async () => {
      const o = await run("parameters.fixture.ts", true);
      expect(o.file).toBe("fail");
      expect(o.fileErrors.join("\n")).toMatch(/must use object destructuring pattern/);
      expect([...o.tests.values()].map((t) => t.state)).toEqual(["pass", "pass", "pass"]);
    },
    RUN_LIMIT_MS,
  );

  it(
    "with no hook in the file, the setup file alone holds the next test until the cut-off body has settled",
    async () => {
      const kit = await run("setup-wait.fixture.ts", true);
      const bare = await run("setup-wait.fixture.ts", false);
      const second = "starts after that late write, so a reset at its start stays clean";
      expect({
        kit: [stateOf(kit, "is cut off by its limit and writes to a global later"), stateOf(kit, second)],
        bare: stateOf(bare, second),
      }).toEqual({ kit: ["fail", "pass"], bare: "fail" });
    },
    RUN_LIMIT_MS,
  );

  it(
    "a body that never settles leaves every later test of its file failed as not run, one marked as failing too",
    async () => {
      const o = await run("not-run.fixture.ts", true);
      const later = o.tests.get("a later test");
      const marked = o.tests.get("a later test marked as failing");
      expect({
        cut: stateOf(o, "is cut off by its limit and never settles"),
        later: later?.state,
        laterNotRun: /^Not run: /.test(later?.error ?? ""),
        marked: marked?.state,
        markedNotRun: /^Not run: /.test(marked?.error ?? ""),
      }).toEqual({ cut: "fail", later: "fail", laterNotRun: true, marked: "fail", markedNotRun: true });
    },
    RUN_LIMIT_MS,
  );

  it(
    "every kind of hook starts only after a cut-off body has settled",
    async () => {
      const o = await run("hook-kinds.fixture.ts", true);
      const wanted = (name: string): string => (name.startsWith("cut: ") ? "fail" : "pass");
      // A cut-off test must fail by its time limit; a state other than the wanted one comes with its error, to say why.
      const asWanted = (name: string, t: { state?: string; error?: string }): boolean =>
        t.state === wanted(name) && (!name.startsWith("cut: ") || /timed out/.test(t.error ?? ""));
      const states = Object.fromEntries(
        [...o.tests].map(([name, t]) => [name, asWanted(name, t) ? t.state : `${t.state}: ${t.error}`]),
      );
      const want = Object.fromEntries([...o.tests.keys()].map((name) => [name, wanted(name)]));
      expect(o.tests.size).toBe(22);
      expect(states).toEqual(want);
    },
    RUN_LIMIT_MS,
  );
});
