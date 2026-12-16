# andvari spec 08 — passkeys

A login may hold one WebAuthn credential, the record `login.passkey` (spec 02 §3.3). This file is
normative for every platform's signer: what it does with the record when a site asks to create a
passkey or to sign in with one. The threats are in spec 05 (Passkeys).

## 1. Algorithm

ES256 (COSE `-7`) only. A creation request whose offered algorithms do not include `-7` is
declined. A record whose `alg` is not `-7` is kept and never used by a 1.0.0 client.

## 2. Authenticator data

- **UP** (user present) is always set.
- **UV** (user verified) is set only when the person was verified for THIS request: a biometric,
  the device's code, the quick-unlock PIN, or the master password given for this request. An open
  vault alone is presence, not verification.
- **BE** (backup eligible) is always set. **BS** (backed up) is set in every assertion, and in
  every attestation except that of a passkey made where the site is answered before the server
  holds the passkey: the iPhone's AutoFill extension, which answers once the passkey is sealed
  into the device's waiting queue, leaves BS out of its attestation.
- **AT** (attested credential data) is set at creation only.
- The signature counter is always 0. Using a passkey never writes the item (spec 02 §3.3).

## 3. Attestation

Format `none`, with an empty statement. The AAGUID is the same on every platform:
`6d7d2a66-03b5-451a-8df2-548cef2f342a`. It names the product, never a device. Only discoverable
credentials are made.

## 4. Site binding

A signature is made only for a request whose rpId equals the record's `rpId` exactly. Who vouches
for the request's rpId and origin differs by platform and is written per platform below.

### 4.1 iPhone

Written with the iPhone's passkey piece.

### 4.2 Android

A caller that names a web origin is taken as a browser only when its package is on the shipped
copy of Google's list of privileged apps and the list names, under that package, the original
certificate of its verified signing lineage. A browser with several signers must have every signer
listed.

Residual risk: a browser that rotated its signing key away from a leaked original stays trusted
until Google drops that certificate from its list. The shipped copy is therefore refreshed from
Google's list at each release, and each refresh records the source URL, the downloaded file's
sha256, the diff against the previous copy and its reviewer.

The rest of this section is written with Android's passkey piece.

### 4.3 Browser extension

The extension trusts only what the browser says about a request: the page's origin, tab, frame and document
come from the browser's record of the sender, never from the page. A request is taken only from a secure page whose
origin is https with a host name. Its rpId must be that host, or a suffix of it that isn't a public suffix, by the
same rule as on Android. The answer goes back only to the document that asked: another frame, or a page that has
moved on, gets nothing.

What a site can still tell: the extension's page script stands in for the browser's own create and get, and carries
nothing of its own but their name and length. A site that looks closely can still tell that the extension is there:
- the stand-in's source code, through Function.prototype.toString;
- the extension's script file, named in the stack trace of an error. In Firefox that address is different for each
  install, so a site that sees it can also tell one install from another;
- the order in which the request's options are read, and, when andvari hands a request back to the browser, that
  they're read twice;
- the error's message: when andvari turns a request down, the NotAllowedError or InvalidStateError it gives has an empty message, where the browser's own has text;
- the time a request takes, since the person answers in andvari's own window.
So a site can learn that andvari's extension is installed. None of these lets it read anything from the vault.

## 5. Presence

No signature is made without a press on andvari's own prompt, made for that request.

## 6. Personal vault only (1.0.0)

A passkey is created only in the personal vault, and only a passkey in the personal vault is
offered or used. The personal vault is told by the vault's kind, never by its name. A login with a
passkey that lies in a shared vault keeps its record untouched, and that passkey is not offered.

## 7. Replacing

A creation for an rpId and user handle that a login of the personal vault already holds replaces
that login's record; the earlier record stays in the item's versions (spec 02 §7). A request's
exclude list is honoured.

## 8. Duplicates

When two items hold the same `credentialId` (a copy, a conflict copy), the lookup takes the one with
the newest `createdAt`, then the item changed last, and offers one. A restore never brings into the
personal vault a second record for a `credentialId` the personal vault already holds, whatever
`createdAt` the file gives it: a record the file's personal vault brings is not restored, its item is
restored without it, and the vault's own record stays as it is (spec 07 §3). A record a shared vault
of the file brings is restored with its item into that shared vault, where it is not offered (§6).

## 9. Export

The sealed export carries the record with its item (spec 07 §2). The CSV export does not carry it
(spec 07 §1).

## 10. Vault borders

Each vault is told by its kind (§6). A move or a copy of a login with a record out of the personal
vault into any other vault is refused when it is planned, before anything is written. A copy into
the personal vault from another vault is written without the record; the source is untouched (a
move still deletes it). Between two shared vaults the record is carried untouched. A value under
`login.passkey` that is no record is carried on every road as any unknown key.
The command-line tool's `item put` into the personal vault follows the copy rule: an item is
stored without a record the personal vault does not already hold for that item, the rest of the
item is stored, and a line names the record's site; the item's own record, put back after an edit,
is kept. An `item put` into any vault but the personal one, a shared vault (§6), whose item holds a
well-typed record under `login.passkey` is refused before anything is stored, whatever the item's
type, whether or not the item already holds a record, and even when it is the item's own record
put back unchanged: the tool ends with an error that says passkeys stay in the personal vault.
When the item already holds a record, in the personal vault or in a shared one, anything else put
under `login.passkey` leaves that record as it is, byte for byte, and the rest of the item is
stored: in the personal vault, a record that differs from it in any way (a changed name, a number
written another way, an extra part); in either vault, one with a part missing or of the wrong type,
any other value, null, or no `login.passkey` at all. So to edit an item of a shared vault that
holds a record, put it with `login.passkey` taken out or left null. A line names the record's
site: for a different well-typed record, the line that it was not saved; for anything else, the
same record written another way or with an extra part included, the line that the item keeps its
passkey. In a shared vault only the second line can follow, since a put that brings a well-typed
record there is refused. A put whose `login` is not an object (null included) over an item that
holds a record is refused as a bad item. Taking `login.passkey` out of an item does not remove its
record; the tool has no command that does.
