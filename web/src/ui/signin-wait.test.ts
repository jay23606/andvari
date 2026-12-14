import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it, vi } from "vitest";
import { ApiClient, ApiError } from "../api/client";
import { fill, SIGN_IN_WAIT, SIGNIN_BACKOFF, TOTP_OFF_WAIT, TOTP_WAIT_MINUTES } from "./copy";
import { waitText } from "./reauthtext";
import { refusalText, signInRefusalText } from "./Welcome";

/**
 * The sign-in's back-off has a line of its own, apart from the wait a signed-in session is told.
 * The server answers a sign-in, whose caller has proven nothing, with a fixed 60 seconds: the line says "at least a
 * minute" and shows no number. A signed-in session is told its own device's real wait, and that line shows the number.
 */
describe("the sign-in's wait and a session's wait are two lines", () => {
  const backoff = Object.assign(new ApiError(429, "rate_limited", "slow down"), { retryAfterS: 60 });

  it("a sign-in the server holds back reads the sign-in's own line, whatever number the answer names", () => {
    expect(signInRefusalText(backoff)).toBe(SIGN_IN_WAIT);
    expect(signInRefusalText(Object.assign(new ApiError(429, "rate_limited", "x"), { retryAfterS: 900 }))).toBe(SIGN_IN_WAIT);
    expect(SIGN_IN_WAIT).not.toBe(SIGNIN_BACKOFF);
    expect(SIGN_IN_WAIT).not.toMatch(/\d|\{\d+\}/);
    // Every other refusal of a sign-in reads as before.
    const other = new ApiError(500, "server_error", "x");
    expect(signInRefusalText(other)).toBe(refusalText(other));
  });

  it("an HTML 429 from a proxy in front of the server (a Cloudflare-style page) reads the sign-in's own wait line", async () => {
    const page = "<!DOCTYPE html><html><head><title>Too many requests</title></head><body><h1>Error 1015</h1><p>You are being rate limited.</p></body></html>";
    vi.stubGlobal("fetch", async () => new Response(page, { status: 429, headers: { "Content-Type": "text/html; charset=UTF-8", "Retry-After": "60" } }));
    try {
      const refused = await new ApiClient("http://server", null)
        .sendRequest("POST", "/api/v1/auth/prelogin", { email: "a@example.com" }, { auth: false })
        .then(() => null, (e: unknown) => e);
      expect(refused).toBeInstanceOf(ApiError);
      expect((refused as ApiError).status).toBe(429);
      expect(signInRefusalText(refused)).toBe(SIGN_IN_WAIT);
    } finally {
      vi.unstubAllGlobals();
    }
  });

  it("a signed-in session's wait still shows the number the server names", () => {
    expect(waitText(900)).toBe(fill(TOTP_OFF_WAIT, fill(TOTP_WAIT_MINUTES, "15")));
  });

  it("the sign-in form reads its refusals through that text", () => {
    const welcome = readFileSync(fileURLToPath(new URL("./Welcome.tsx", import.meta.url)), "utf8");
    const signIn = welcome.slice(welcome.indexOf("function SignIn("), welcome.indexOf("// ---- Unlock a session this browser holds"));
    expect(signIn).toContain("setErr(signInRefusalText(r.error));");
    expect(signIn).not.toContain("setErr(refusalText(r.error));");
  });
});
