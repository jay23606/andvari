// The names the tests of what the browser keeps of the web vault (its HTTP cache, its Cache Storage, and the app's own
// files) take from the product. Only the right-hand side or the body of an entry may be replaced, by code that keeps
// what the entry says it MEANS; nothing else in this file changes without a written security review.
import type { ApiClient } from "./api/client";
import { withIntegrity as appFilesWithIntegrity } from "./appFilesIntegrity";
import { endRestoreStopAtSignOut } from "./ui/opensession";
import { clearSession, dropKeptAtSignOut, lockRevokeUnconfirmed, wipeLocalAccountState, wipeVaultCache } from "./ui/session";
import { revokeForSignOut } from "./ui/tabsession";
import { forgetHeldSession } from "./ui/Welcome";

/**
 * The person's own sign-out of [userId] in a tab that holds the session's pair in [client], as App's `signOut`
 * runs it for kind "user": the server's sign-out first (its answer is the one that empties the browser's HTTP cache),
 * then everything this browser drops. Resolves to whether the server confirmed the sign-out.
 *
 * Today the body repeats App's `signOut` call for call, between the two marker lines; a test reads App.tsx and fails
 * when a call here is not in App's `signOut`. A change that adds a step to App's `signOut` adds the same call here; a
 * change that moves App's steps into one exported function makes this body that one call. Nothing else goes here.
 */
export async function signOutHere(client: ApiClient, userId: string): Promise<boolean> {
  // mirror of App.signOut: begin
  const revoked = await revokeForSignOut(client, null, lockRevokeUnconfirmed(userId));
  dropKeptAtSignOut(userId);
  clearSession();
  client.setTokens(null);
  await wipeVaultCache(userId);
  endRestoreStopAtSignOut(userId, "user");
  // mirror of App.signOut: end
  return revoked;
}

/**
 * What this browser does once the server confirmed the deletion of [userId]'s account (App's `onAccountDeleted`):
 * everything of the account goes. Today `wipeLocalAccountState`, the call App makes there.
 */
export async function deleteAccountHere(userId: string, email: string): Promise<void> {
  await wipeLocalAccountState(userId, email, "confirmed");
}

/**
 * "Forget this server" over a held session of [userId] whose pair [client] holds: nothing is sent (the origin's pin
 * is not in force), and the session and the copy go. Today `forgetHeldSession`, the call the first screen makes.
 */
export async function forgetServerHere(client: ApiClient, userId: string): Promise<string> {
  return forgetHeldSession({ client }, { session: { userId } as never });
}

/**
 * PLACEHOLDER. The build's step that writes the integrity of the app's files into the built page: given the built
 * `index.html` text and a reader of the built files by their path in the build folder (`assets/index.<hash>.js`; null
 * for a file that is not there), it returns the page in which every `<script src>` and every `<link rel="modulepreload">`
 * or `<link rel="stylesheet">` that loads a file under `assets/` carries `integrity="sha384-<base64 of the file's
 * SHA-384>"` of exactly that file's bytes, and it throws when the page loads a file under `assets/` that is not there.
 * Tags that load nothing under `assets/` may be left as they are.
 *
 * Today the build has no such step: the page is returned unchanged. It must become the product's step, the function
 * the build itself runs (from web/vite.config.ts or the release's build script), called as it is called there.
 */
export function withIntegrity(page: string, readFile: (path: string) => Uint8Array | null): string {
  return appFilesWithIntegrity(page, readFile);
}

/**
 * PLACEHOLDER. Build the web app as the release builds it, into [outDir] (absolute, empty), and resolve once the
 * built `index.html` and every file under `assets/` are written there. Today the release build is `vite build` with
 * web/vite.config.ts (package.json "build", after the type check), so the body runs Vite's own build with that
 * configuration and nothing else. It must become whatever the release runs to produce the files it ships, every step
 * that writes or rewrites a shipped file included (an integrity step after the bundle, for one).
 */
export async function buildTheApp(outDir: string): Promise<void> {
  const { build } = await import("vite");
  const { fileURLToPath } = await import("node:url");
  const webDir = fileURLToPath(new URL("..", import.meta.url));
  // The release builds with NODE_ENV unset (Vite then builds for production); the test runner sets it to "test".
  const before = process.env.NODE_ENV;
  process.env.NODE_ENV = "production";
  try {
    await build({
      root: webDir,
      mode: "production",
      configFile: fileURLToPath(new URL("../vite.config.ts", import.meta.url)),
      logLevel: "silent",
      build: { outDir, emptyOutDir: true, write: true },
    });
  } finally {
    if (before === undefined) delete process.env.NODE_ENV;
    else process.env.NODE_ENV = before;
  }
}

/**
 * The built files under `assets/` that the page itself never loads, so that no tag of the page can carry their
 * integrity, each with why that is allowed. Today the proof-of-work worker (vault/pow.ts starts it by URL, and a
 * worker's script cannot carry an integrity value). Nothing the page loads may be listed here.
 */
export const LOADED_BY_URL_NOT_BY_THE_PAGE: readonly RegExp[] = [/^assets\/powworker[.-][^/]+\.js$/];
