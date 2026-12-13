// The hook around the backup panel's sealer, for the tests that mock `../export/export` with it. Not a seam: the names
// of the product it reaches are all in `backupreseal.seam.testkit.ts`.
//
// Each test file mocks the export module so:
//
//   vi.mock("../export/export", async (importOriginal) => {
//     const orig = await importOriginal<typeof import("../export/export")>();
//     const { mockedExport } = await import("./backupreseal.hook.testkit");
//     return mockedExport(orig);
//   });
//
// The real sealer runs every time. The hook only acts at a seal's start (a removal, a lock), records the buffers handed
// to the sealer, and, where a test asks for it, hands the sealer a damaged buffer in place of the one the panel handed.
// It never changes the panel or its check.
import * as Seam from "./backupreseal.seam.testkit";

/** One buffer the sealer read: the seal (1 for the first), the file's place in that seal, what the panel handed, what was sealed. */
export interface Handing {
  seal: number;
  index: number;
  /** The buffer the panel handed the sealer for this file (the object itself). */
  given: Uint8Array;
  /** The buffer the sealer sealed: [given], or the damaged buffer a test asked for. */
  sealed: Uint8Array;
}

/** A damaged buffer for the file at [index] of [seal], made from the panel's [bytes]; null to seal the panel's own. */
export type Damage = (seal: number, index: number, bytes: Uint8Array) => Uint8Array | null;

export const sealing = {
  /** How many seals started. */
  seals: 0,
  /** How many seals ended (returned or threw). */
  ended: 0,
  /** What runs at the start of each of the next seals, one per seal, in order (the real seal runs right after it). */
  atStart: [] as Array<() => Promise<void>>,
  damage: null as Damage | null,
  handed: [] as Handing[],
};

export function resetSealing(): void {
  sealing.seals = 0;
  sealing.ended = 0;
  sealing.atStart = [];
  sealing.damage = null;
  sealing.handed = [];
}

/** The export module with its sealer wrapped by the hook, every other export as it is. */
export function mockedExport<T extends object>(orig: T): T {
  const real = (orig as Record<string, unknown>)[Seam.SEALER];
  if (typeof real !== "function") throw new Error(`the export module exports no ${Seam.SEALER}`);
  const sealer = real as (...args: unknown[]) => Promise<unknown>;
  const wrapped = async (...args: unknown[]): Promise<unknown> => {
    const seal = ++sealing.seals;
    try {
      const at = sealing.atStart.shift();
      if (at) await at();
      const sections = Seam.sectionsIn(args).map((section, index) =>
        Seam.handing(section, (given) => {
          const damaged = sealing.damage === null ? null : sealing.damage(seal, index, given);
          const sealed = damaged ?? given;
          // A buffer swapped for a damaged one is spent here, as the sealer spends the buffer it seals.
          if (damaged !== null) given.fill(0);
          sealing.handed.push({ seal, index, given, sealed });
          return sealed;
        }),
      );
      return await sealer(...Seam.withSections(args, sections));
    } finally {
      sealing.ended++;
    }
  };
  return { ...orig, [Seam.SEALER]: wrapped } as T;
}
