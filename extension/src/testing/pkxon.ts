// Test support: the build's passkey switch, on, the way the harness turns it on (passkeyswitch.harness.test.ts): the
// define's global, set before the worker or passkeyflag.ts is first loaded in this process. A test file that needs the
// switch on imports this module FIRST; node --test runs every test file in its own process, so a file that does not
// import it sees the switch off.
(globalThis as { __ANDVARI_PASSKEYS_ENABLED__?: boolean }).__ANDVARI_PASSKEYS_ENABLED__ = true;
export {};
