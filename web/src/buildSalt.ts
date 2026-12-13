import { createHash } from "node:crypto";
import type { Plugin, Rollup } from "vite";

/**
 * The one build input that renames every app file: an environment variable, empty by default. Empty, the build is the
 * one it has always been, so the files that change rarely keep their names and browsers download nothing new for them.
 * Set to a new value, every hashed file name under assets/ changes, the vendored chunks and the proof-of-work worker
 * included: the way to have browsers and caches in front of the server drop a file that was changed in place under
 * its old name. Only the hashes in the names take it in: no file carries the salt itself, and a file's bytes change only
 * where it names another file. web/vite.config.ts is the one place that reads it.
 */
export const BUILD_SALT_VARIABLE = "ANDVARI_BUILD_SALT";

/** The plugin that mixes [salt] into the hash in every chunk's name (scripts and the worker); none when it is empty. */
export function saltedChunkNames(salt: string): Plugin[] {
  if (salt === "") return [];
  return [{ name: "andvari-build-salt", augmentChunkHash: () => salt }];
}

/**
 * The name pattern of the other built files (the stylesheet) with [salt] mixed into the hash in their names: the
 * hash of the salt and the file's bytes, in the shape of the build's own hash. Only used when the salt is set.
 */
export function saltedAssetNames(salt: string): (asset: Rollup.PreRenderedAsset) => string {
  return (asset) => {
    const hash = createHash("sha256").update(salt).update("\0").update(asset.source).digest("base64url").slice(0, 8);
    return `assets/[name].${hash}.[ext]`;
  };
}
