import { createHash } from "node:crypto";
import { readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import type { Plugin } from "vite";

/**
 * The build's step that has the browser check the app's own files before it runs them: in the built page, every
 * `<script src>` and every `<link rel="modulepreload">` or `<link rel="stylesheet">` that loads a file under `assets/`
 * gets `integrity="sha384-..."` of exactly that file's bytes. A file changed after the build (on the server, or at a
 * cache in front of it), even by one byte, is then refused by the browser instead of run. The page itself is served
 * for revalidation at every load, so the values it names are always the server's current ones.
 *
 * The proof-of-work worker is the one built file the page does not load: vault/pow.ts starts it by URL, and a worker's
 * script cannot carry an integrity value.
 *
 * The page's small unhashed boot files, theme-boot.js and boot-shell.css (copied from public/ to the top of the build
 * folder, and kept under their names), are checked the same way by a second step ({@link withBootFileIntegrity}):
 * their bytes are fixed at build time, so the page names their SHA-384 too.
 */

/** The value of attribute [name] in the opening tag [tag], or null when the tag has none. */
function attr(tag: string, name: string): string | null {
  const m = tag.match(new RegExp(`\\s${name}\\s*=\\s*(?:"([^"]*)"|'([^']*)'|([^\\s>]+))`, "i"));
  return m === null ? null : (m[1] ?? m[2] ?? m[3] ?? "");
}

/** The path in the build folder of the file [url] names (no leading slash, no query), or null when it is not a local path. */
function buildPath(url: string): string | null {
  if (/^[a-z][a-z0-9+.-]*:/i.test(url) || url.startsWith("//")) return null;
  const path = url.split(/[?#]/)[0]!.replace(/^\.?\//, "");
  return path.split("/").includes("..") ? null : path;
}

/** The SRI value of [bytes]: `sha384-` and the base64 of their SHA-384. */
export function sha384Integrity(bytes: Uint8Array): string {
  return `sha384-${createHash("sha384").update(bytes).digest("base64")}`;
}

/** Whether [url] names a file under `assets/` of the build folder. */
function isAppFile(url: string | null): boolean {
  const path = url === null ? null : buildPath(url);
  return path !== null && path.startsWith("assets/");
}

/**
 * [page] with every `<link rel="modulepreload">` of a file under `assets/` that comes after the entry (the first module
 * script that loads a file under `assets/`) moved to just before it, in the same order, one per line. The browser then
 * has each preloaded module, checked against its integrity, before the entry can import it; a preload that came later
 * could find the module already fetched without one. Unchanged when there is no such entry or no preload after it.
 */
export function preloadsBeforeEntry(page: string): string {
  const entry = [...page.matchAll(/<script\b[^>]*>/gi)].find((m) => (attr(m[0], "type") ?? "").toLowerCase() === "module" && isAppFile(attr(m[0], "src")));
  if (entry === undefined) return page;
  const at = entry.index;
  const late = [...page.matchAll(/(\r?\n[ \t]*)?(<link\b[^>]*>)/gi)].filter(
    (m) => m.index > at && (attr(m[2]!, "rel") ?? "").toLowerCase() === "modulepreload" && isAppFile(attr(m[2]!, "href")),
  );
  if (late.length === 0) return page;
  let out = page;
  for (const m of [...late].reverse()) out = out.slice(0, m.index) + out.slice(m.index + m[0].length);
  const lineStart = out.lastIndexOf("\n", at - 1) + 1;
  const before = out.slice(lineStart, at);
  const indent = /^[ \t]*$/.test(before) ? before : "";
  return out.slice(0, at) + late.map((m) => `${m[2]}\n${indent}`).join("") + out.slice(at);
}

/**
 * [page] (the built index.html) with the integrity of the app's files on every tag that loads one, read by [readFile]
 * by their path in the build folder (null for a file that is not there), and its module preloads before its entry
 * script ({@link preloadsBeforeEntry}). Throws when the page loads a file under `assets/` that the build did not write.
 * Tags that load nothing under `assets/` are left as they are; an integrity a tag already carried is replaced by the
 * file's own.
 */
export function withIntegrity(page: string, readFile: (path: string) => Uint8Array | null): string {
  return preloadsBeforeEntry(page).replace(/<(script|link)\b[^>]*>/gi, (tag: string, kind: string) => {
    let url: string | null;
    if (kind.toLowerCase() === "script") {
      url = attr(tag, "src");
    } else {
      const rel = (attr(tag, "rel") ?? "").toLowerCase();
      if (rel !== "modulepreload" && rel !== "stylesheet") return tag;
      url = attr(tag, "href");
    }
    const path = url === null ? null : buildPath(url);
    if (path === null || !path.startsWith("assets/")) return tag;
    return tagWithIntegrity(tag, path, readFile);
  });
}

/** [tag] carrying the integrity of the built file at [path] (in place of any it had); throws when the file is not there. */
function tagWithIntegrity(tag: string, path: string, readFile: (path: string) => Uint8Array | null): string {
  const bytes = readFile(path);
  if (bytes === null) throw new Error(`the built page loads ${path}, which the build did not write`);
  const bare = tag.replace(/\s+integrity\s*=\s*(?:"[^"]*"|'[^']*'|[^\s>]+)/i, "");
  return bare.replace(/(\s*\/?>)$/, ` integrity="${sha384Integrity(bytes)}"$1`);
}

/**
 * [page] with the integrity of the file on every `<script src>` and `<link rel="stylesheet">` that loads a local file
 * outside `assets/` (today theme-boot.js and boot-shell.css, from public/), read by [readFile] by its path in the build
 * folder. Throws when the page loads such a file that the build did not write. The build runs it after
 * {@link withIntegrity}, which checks the files under `assets/`; together every script and stylesheet file the page
 * loads carries its SHA-384.
 */
export function withBootFileIntegrity(page: string, readFile: (path: string) => Uint8Array | null): string {
  return page.replace(/<(script|link)\b[^>]*>/gi, (tag: string, kind: string) => {
    let url: string | null;
    if (kind.toLowerCase() === "script") {
      url = attr(tag, "src");
    } else {
      if ((attr(tag, "rel") ?? "").toLowerCase() !== "stylesheet") return tag;
      url = attr(tag, "href");
    }
    const path = url === null ? null : buildPath(url);
    if (path === null || path === "" || path.startsWith("assets/")) return tag;
    return tagWithIntegrity(tag, path, readFile);
  });
}

/**
 * The Vite plugin that runs [withIntegrity] and then [withBootFileIntegrity] on the written index.html, once every file
 * of the build is on disk (public/ included), so the values are those of the bytes that ship.
 */
export function appFilesIntegrity(): Plugin {
  return {
    name: "andvari-app-files-integrity",
    apply: "build",
    enforce: "post",
    writeBundle: {
      sequential: true,
      order: "post",
      handler(options, bundle) {
        if (!("index.html" in bundle)) return;
        const dir = options.dir;
        if (dir === undefined) throw new Error("the build has no output folder to check the app's files in");
        const pagePath = join(dir, "index.html");
        const read = (path: string): Uint8Array | null => {
          try {
            return new Uint8Array(readFileSync(join(dir, path)));
          } catch {
            return null;
          }
        };
        writeFileSync(pagePath, withBootFileIntegrity(withIntegrity(readFileSync(pagePath, "utf8"), read), read));
      },
    },
  };
}
