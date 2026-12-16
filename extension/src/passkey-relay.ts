// The passkey relay (passkeyport.ts): built and registered only when the build's passkey switch is on
// (passkeyflag.ts). A content script: it exports nothing. In a frame that is not a secure context it installs nothing,
// so no port is ever taken there and the page script wraps nothing.
import { installPasskeyRelay } from "./passkeyport.ts";
import { REQUEST_PORT_PREFIX } from "./passkeywire.ts";

if (isSecureContext === true) {
  installPasskeyRelay(
    window,
    (m) => chrome.runtime.sendMessage({ type: "passkeyRequest", kind: m.kind, options: m.options, token: m.token }),
    (token) => chrome.runtime.connect({ name: REQUEST_PORT_PREFIX + token }),
  );
}
