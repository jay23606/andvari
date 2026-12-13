import { fileURLToPath } from "node:url";
import { defineConfig } from "vitest/config";
import { SUITE_LIMIT_MS } from "./src/testkit/cutoff-wait.testkit";

export default defineConfig({
  resolve: {
    alias: [
      // libsodium-wrappers-sumo 0.7.16 shipped an ESM entry that imported
      // ./libsodium-sumo.mjs — a file excluded from the npm package — so the CJS
      // build (which resolves the libsodium-sumo dependency normally) is used, and
      // 0.8.4 keeps it. The exports map blocks subpath imports, hence the absolute path.
      {
        find: "libsodium-wrappers-sumo",
        replacement: fileURLToPath(
          new URL("./node_modules/libsodium-wrappers-sumo/dist/modules-sumo/libsodium-wrappers.js", import.meta.url),
        ),
      },
      // The tests' "vitest" is vitest itself, with each test's body held so that a test cut off by its limit is
      // awaited before the next one starts (src/testkit/cutoff-wait.testkit.ts).
      { find: /^vitest$/, replacement: fileURLToPath(new URL("./src/testkit/vitest-owned.testkit.ts", import.meta.url)) },
    ],
  },
  test: {
    environment: "node",
    setupFiles: ["./src/testkit/cutoff-wait-setup.testkit.ts"],
    // The limit is for a heavily loaded shared host, where the slowest test seen took about 11 s; it promises nothing
    // about speed. A test that forbids a slow wait sets its own limit below that wait.
    // 30 s; the kit (src/testkit/cutoff-wait.testkit.ts) adds its wait for a cut-off test to each afterEach/afterAll limit.
    testTimeout: SUITE_LIMIT_MS,
    hookTimeout: SUITE_LIMIT_MS,
  },
});
