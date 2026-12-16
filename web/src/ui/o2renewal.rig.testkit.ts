import { vi } from "vitest";
import { makeClient, loadSession, SESSION_STORAGE_KEY } from "./session";
import { webStorage } from "./restorestop.testkit";

/** Rig of the renewal-is-not-a-sign-in tests (not a seam: nothing here is to be filled). */

/** A well-formed id made of one repeated digit (no long literal in the tests). */
export const uuidOf = (d: string): string => `${d.repeat(8)}-${d.repeat(4)}-4${d.repeat(3)}-8${d.repeat(3)}-${d.repeat(12)}`;

/** One change of the session record as the browser tells the other documents of it: a storage event's fields. */
export interface RecordChange {
  readonly key: string;
  readonly oldValue: string | null;
  readonly newValue: string | null;
}

/**
 * Another document of the same browser (another tab): the browser's one localStorage, a sessionStorage of its own.
 * [run] runs [act] as that document and answers the changes of the session record it made, in order, each only where the
 * record's text changed (a browser tells the other documents of nothing else).
 * Rig limits, for whoever reads a red control: one JS realm, so session.ts's module state (the tab id, the record that
 * could not be written) is shared with this document, and anything of this document that runs while [act] awaits reads
 * the other document's sessionStorage; [act] here awaits only the server double.
 */
export class OtherDocument {
  readonly session: Storage = webStorage();

  async run(act: () => void | Promise<void>): Promise<RecordChange[]> {
    const local = localStorage;
    const mine = sessionStorage;
    const set = local.setItem;
    const remove = local.removeItem;
    const changes: RecordChange[] = [];
    const note = (key: string, before: string | null) => {
      const after = local.getItem(key);
      if (key === SESSION_STORAGE_KEY && after !== before) changes.push({ key, oldValue: before, newValue: after });
    };
    local.setItem = (key: string, value: string) => {
      const before = local.getItem(key);
      set.call(local, key, value);
      note(key, before);
    };
    local.removeItem = (key: string) => {
      const before = local.getItem(key);
      remove.call(local, key);
      note(key, before);
    };
    vi.stubGlobal("sessionStorage", this.session);
    try {
      await act();
    } finally {
      vi.stubGlobal("sessionStorage", mine);
      local.setItem = set;
      local.removeItem = remove;
    }
    return changes;
  }
}

/** A route no client calls by itself: it answers 200 to the current access token only, so an older one renews first. */
export const PROBE = "/api/v1/renewal-probe";

/**
 * The server's side of one account's routine renewal. The access token given at the sign-in has expired, and each new
 * one answers a single probe; the refresh route rotates the pair while it is sent the current refresh token (and refuses
 * any other, as the server's own refusal); [answer] gives null for every route it does not own.
 */
export function renewalServer(firstRefresh: string) {
  const state = { refresh: firstRefresh, access: null as string | null, rotations: 0, refused: 0 };
  const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
  const answer = (route: string, init?: RequestInit): Response | null => {
    if (route === "POST /api/v1/auth/refresh") {
      const sent = (JSON.parse(String(init?.body ?? "{}")) as { refreshToken?: string }).refreshToken;
      if (sent !== state.refresh) {
        state.refused += 1;
        return json({ error: "unauthorized", message: "no" }, 401);
      }
      state.rotations += 1;
      state.access = `ab${state.rotations}`;
      state.refresh = `rb${state.rotations}`;
      return json({ accessToken: state.access, refreshToken: state.refresh });
    }
    if (route === `GET ${PROBE}`) {
      const auth = new Headers(init?.headers).get("Authorization");
      if (state.access === null || auth !== `Bearer ${state.access}`) return json({ error: "unauthorized", message: "expired" }, 401);
      state.access = null; // each access token answers one probe, so every later probe renews first
      return json({});
    }
    return null;
  };
  return { state, answer };
}

/**
 * A routine renewal over the wire, run inside an [OtherDocument]: that document's client, made from the session it holds,
 * sends a request with its expired access token; the 401 sets off the real refresh (the pair written with its mark, then
 * the server's new pair written by the rotation hook), and the request is sent again.
 */
export async function renewOverTheWire(origin: string): Promise<void> {
  const client = makeClient(loadSession(), origin);
  await client.sendRequest("GET", PROBE, undefined, { auth: true });
}
