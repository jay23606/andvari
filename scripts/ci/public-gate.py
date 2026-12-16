#!/usr/bin/env python3
"""The public gate: a scan of a pull request's commit messages, title, body and ADDED lines for generic leak classes.

usage: public-gate.py [--fetch <remote>] [--title-file <file>] [--body-file <file>] <repo> <base-sha> <head-sha>
exit:  0 = clean, 1 = at least one hit, 2 = it could not scan (bad input, a missing commit, a git error)

What it reads, and nothing more:
  - the message of every commit in <base>..<head> (the pull request's commits);
  - the pull request's title and body, each from a file (the workflow writes them there from the event, as data);
    on main the squash commit takes its message from them, so they are read as messages;
  - every file the pull request adds or changes, and every line it ADDS: git diff <merge-base>...<head>, not the
    whole tree. Content that is already on the base branch is the release gate's business (scripts/verify.sh runs
    scripts/ci/doc-leak-scan.sh over the whole tree), not this scan's.

The rules, each a generic class with no name of any particular machine, network or person in it:
  private-ip      private and special addresses: IPv4 10/8, 172.16/12, 192.168/16, 100.64/10, 169.254/16;
                  IPv6 fc00::/7 and fe80::/10. Doc scope and messages (code legitimately holds the Android
                  emulator's host address and loopback).
  private-name    host names under .local, .lan, .internal, .home.arpa and .ts.net. Doc scope and messages.
  personal-path   the root home folder, /home/<name>/, /Users/<name>/, C:\\Users\\<name>\\. Doc scope and messages.
  email           e-mail addresses. Doc scope and messages. These pass:
                    - users.noreply.github.com, example.com, example.org and example.net addresses;
                    - the addresses the BASE branch's SECURITY.md publishes, everywhere; an address the pull
                      request's own SECURITY.md adds passes only inside SECURITY.md (a code-owned file);
                    - the product's public identifiers that are not mailboxes, matched exactly (ADDRESSES_ALLOWED);
                    - on a commit's Signed-off-by: or Co-authored-by: line, that commit's own author or committer
                      address, which the commit already makes public. Any other address on such a line fails.
  secret-*        secret shapes: a PEM private key header, GitHub tokens (ghp_ gho_ ghu_ ghs_ ghr_ github_pat_),
                  an AWS access key id (AKIA...), a Slack token (xox[abprs]-), a Google API key (AIza...) and a
                  JWT (eyJ...eyJ...). Every file's added lines and every message. There is deliberately no
                  entropy rule: test vectors and test data are full of long hex and base64 runs.
  invisible-char  invisible and bidirectional-control characters (the Trojan Source class): U+202A-202E,
                  U+2066-2069, U+200B-200F, U+2028, U+2029, U+FEFF and U+00AD. Every file's added lines and every
                  message. (Emoji built with U+200D belong in code as escapes.)
  at-mention      a bare @login in a message (it notifies a real person). Text in backticks is exempt, and so is
                  an npm @scope/name.
  binary-file     an added or changed file with a NUL byte in its first 8000 bytes (git's binary test) has no
                  lines to read, so it passes only as a known binary type (BINARY_ALLOWED: images, fonts, PDF);
                  any other binary file needs the owner.
  key-store       an added or changed key-store file (KEY_STORES), binary or not: always.

The doc scope is every Markdown file (*.md), the file type scripts/ci/doc-leak-scan.sh reads.

How it must be run: from the BASE branch's copy of this file, never the pull request's. The workflow
(.github/workflows/public-gate.yml) checks the base commit out and runs this file from there, and the pull
request's head is only fetched into that checkout as git objects: data, never code. A pull request that edits this
scanner is still judged by the base branch's scanner, not by its own edit.

The head is read without trusting anything in it: the diff ignores .gitattributes (--text, no textconv, no external
diff), so a pull request cannot mark a file binary to hide its lines; renames are off, so a file renamed into the doc
scope is read whole.

Every hit is printed as the rule, where it is (file and line, or commit and message line) and the matched text
MASKED: its first 4 characters and then ***, so a real secret is never echoed into a public log. An invisible
character is printed as its code point. File names are printed with anything outside printable ASCII escaped.

Python 3 standard library only; run it with python3 -I.
"""
import argparse
import os
import re
import subprocess
import sys

sys.dont_write_bytecode = True

MAX_PRINTED = 500

# ---- the rules --------------------------------------------------------------------------------------------------
_O = r"(?:25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])"
PRIVATE_IPV4 = re.compile(
    r"(?<![0-9.])(?:"
    r"10\." + _O + r"\." + _O + r"\." + _O
    + r"|172\.(?:1[6-9]|2[0-9]|3[01])\." + _O + r"\." + _O
    + r"|192\.168\." + _O + r"\." + _O
    + r"|100\.(?:6[4-9]|[7-9][0-9]|1[01][0-9]|12[0-7])\." + _O + r"\." + _O
    + r"|169\.254\." + _O + r"\." + _O
    + r")(?![0-9]|\.[0-9])"
)
# fc00::/7 is fcxx and fdxx; fe80::/10 is fe8x to febx. At least two colons, so a lone hex word never matches.
PRIVATE_IPV6 = re.compile(r"(?i)(?<![0-9a-z:])(?:f[cd][0-9a-f]{2}|fe[89ab][0-9a-f]):[0-9a-f]{0,4}:[0-9a-f:]*")
PRIVATE_NAME = re.compile(
    r"(?i)[a-z0-9-]+\.(?:local|lan|internal|home\.arpa|ts\.net)(?![a-z0-9-]|\.[a-z0-9])"
)
_NOT_A_NAME = r"(?![<${%]|(?:Public|Default|Shared)[\\/])"  # placeholders, variables and the shared profiles
_SL = "/"  # the root user's home folder is built from parts, so this file never holds that path literally
PERSONAL_PATH = re.compile(
    r"(?<![A-Za-z0-9_.~-])(?:" + _SL + "root" + _SL
    + r"|/home/" + _NOT_A_NAME + r"[^/\s]+/"
    r"|/Users/" + _NOT_A_NAME + r"[^/\s]+/)"
    r"|(?<![A-Za-z0-9])[A-Za-z]:(?:\\{1,2}|/)Users(?:\\{1,2}|/)" + _NOT_A_NAME + r"[^\\/\s]+(?:\\|/)"
)
EMAIL = re.compile(
    r"(?<![A-Za-z0-9._%+-])[A-Za-z0-9._%+-]+@(?![0-9]x\.)((?:[A-Za-z0-9-]+\.)+[A-Za-z]{2,})(?![A-Za-z0-9-])"
)
EMAIL_DOMAINS_ALLOWED = ("users.noreply.github.com", "example.com", "example.org", "example.net")
# The product's public identifiers that have an address's shape but are not mailboxes. Exact addresses only, never
# a domain: the browser add-on's id.
ADDRESSES_ALLOWED = ("andvari@andvaripass.com",)
TRAILER = re.compile(r"(?i)^\s*(?:signed-off-by|co-authored-by)\s*:")

SECRETS = [
    ("secret-private-key", re.compile(r"-----BEGIN [A-Z0-9 ]*PRIVATE KEY[A-Z ]*-----")),
    ("secret-github-token", re.compile(r"\b(?:gh[pousr]_[A-Za-z0-9]{36,}|github_pat_[A-Za-z0-9_]{22,})")),
    ("secret-aws-key", re.compile(r"\bAKIA[0-9A-Z]{16}\b")),
    ("secret-slack-token", re.compile(r"\bxox[abprs]-[A-Za-z0-9-]{10,}")),
    ("secret-google-api-key", re.compile(r"\bAIza[0-9A-Za-z_-]{35}(?![0-9A-Za-z_-])")),
    ("secret-jwt", re.compile(r"\beyJ[A-Za-z0-9_-]+\.eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+")),
]

INVISIBLE = re.compile("[\u202a-\u202e\u2066-\u2069\u200b-\u200f\u2028\u2029\ufeff\u00ad]")

# A GitHub login: letters, digits and single inner hyphens, at most 39 characters. Not after a word character, a
# dot, a slash, a plus, a hyphen or another @, so the @ of an e-mail address is not a mention; and the whole name,
# not followed by a slash, so an npm @scope/name is not one either.
AT_MENTION = re.compile(r"(?<![A-Za-z0-9_.`/@+-])@[A-Za-z0-9](?:[A-Za-z0-9]|-(?=[A-Za-z0-9])){0,38}(?![A-Za-z0-9/-])")
BACKTICK_SPAN = re.compile(r"(`+)(?:(?!\1).)+?\1")
FENCE = re.compile(r"^\s*(```|~~~)")

# Binary files a pull request may add or change (they have no lines to read): images, fonts and PDF.
BINARY_ALLOWED = {"png", "jpg", "jpeg", "gif", "webp", "ico", "icns", "ttf", "otf", "woff", "woff2", "pdf"}
# Key stores fail always, binary or not.
KEY_STORES = {"jks", "keystore", "p12", "pfx", "bks", "der", "key", "gpg"}


# ---- output -----------------------------------------------------------------------------------------------------
def printable(s):
    """Anything outside printable ASCII escaped, so no name or text can carry a control or bidi character."""
    out = []
    for ch in s:
        o = ord(ch)
        if 0x20 <= o < 0x7F:
            out.append(ch)
        elif o <= 0xFF:
            out.append("\\x%02x" % o)
        else:
            out.append("\\u%04x" % o if o <= 0xFFFF else "\\U%08x" % o)
    return "".join(out)


def mask(text):
    return printable(text[:4]) + "***"


class Report:
    def __init__(self):
        self.hits = 0

    def hit(self, rule, where, shown):
        self.hits += 1
        if self.hits <= MAX_PRINTED:
            print("HIT %s %s %s" % (rule, where, shown))


# ---- git --------------------------------------------------------------------------------------------------------
class GitError(Exception):
    pass


def git(repo, *args, data=None):
    cmd = ["git", "-C", repo, "-c", "core.quotePath=true", "-c", "log.showSignature=false", *args]
    r = subprocess.run(cmd, input=data, capture_output=True)
    if r.returncode != 0:
        raise GitError("git %s: %s" % (args[0], printable(r.stderr.decode("utf-8", "replace").strip())[:300]))
    return r.stdout


def c_unquote(b):
    """Undo git's C-style quoting of a path ("a\\tb", octal escapes)."""
    if not (len(b) >= 2 and b[:1] == b'"' and b[-1:] == b'"'):
        return b
    b = b[1:-1]
    out = bytearray()
    simple = {ord("a"): 7, ord("b"): 8, ord("t"): 9, ord("n"): 10, ord("v"): 11, ord("f"): 12, ord("r"): 13,
              ord('"'): 34, ord("\\"): 92}
    i = 0
    while i < len(b):
        c = b[i]
        if c == 92 and i + 1 < len(b):
            n = b[i + 1]
            if n in simple:
                out.append(simple[n])
                i += 2
                continue
            octal = b[i + 1:i + 4]
            if len(octal) == 3 and all(48 <= x <= 55 for x in octal):
                out.append(int(octal, 8) & 0xFF)
                i += 4
                continue
        out.append(c)
        i += 1
    return bytes(out)


def changed_files(repo, merge_base, head):
    """{path bytes: (new blob id, content changed)} for every file the head adds or changes (not deletions)."""
    raw = git(repo, "diff", "--raw", "-z", "--no-abbrev", "--no-renames", "--no-ext-diff", merge_base, head)
    parts = raw.split(b"\0")
    files = {}
    i = 0
    while i + 1 < len(parts):
        meta, path = parts[i], parts[i + 1]
        i += 2
        if not meta.startswith(b":"):
            continue
        fields = meta[1:].split()
        new_mode, old_sha, new_sha = fields[1], fields[2], fields[3]
        if new_mode == b"160000" or set(new_sha) == {ord("0")}:
            continue
        files[path] = (new_sha, new_sha != old_sha)
    return files


def binary_paths(repo, files):
    """The paths whose new content has a NUL in the first 8000 bytes (git's binary test)."""
    if not files:
        return set()
    proc = subprocess.Popen(["git", "-C", repo, "cat-file", "--batch"], stdin=subprocess.PIPE,
                            stdout=subprocess.PIPE)
    binary = set()
    try:
        for path, (sha, _) in files.items():
            proc.stdin.write(sha + b"\n")
            proc.stdin.flush()
            header = proc.stdout.readline().split()
            if len(header) != 3:
                raise GitError("cat-file: no blob %s" % sha.decode())
            size = int(header[2])
            body = proc.stdout.read(size + 1)
            if b"\0" in body[:8000]:
                binary.add(path)
    finally:
        proc.stdin.close()
        proc.wait()
    return binary


def added_lines(repo, merge_base, head):
    """(path bytes, new line number, line bytes) for every added line, from a -U0 patch read by its hunk counts."""
    patch = git(repo, "diff", "--no-color", "--no-ext-diff", "--no-textconv", "--no-renames", "--text", "-U0",
                "--src-prefix=a/", "--dst-prefix=b/", merge_base, head)
    path = None
    rem_old = rem_new = 0
    lineno = 0
    hunk = re.compile(rb"^@@ -[0-9]+(?:,([0-9]+))? \+([0-9]+)(?:,([0-9]+))? @@")
    for raw in patch.split(b"\n"):
        if rem_old > 0 or rem_new > 0:
            if raw.startswith(b"+"):
                rem_new -= 1
                yield path, lineno, raw[1:]
                lineno += 1
            elif raw.startswith(b"-"):
                rem_old -= 1
            elif raw.startswith(b" "):
                rem_old -= 1
                rem_new -= 1
                lineno += 1
            continue
        if raw.startswith(b"diff --git "):
            path = None
        elif raw.startswith(b"+++ "):
            target = c_unquote(raw[4:].rstrip(b"\r"))
            path = target[2:] if target.startswith(b"b/") else None
        elif raw.startswith(b"@@ "):
            m = hunk.match(raw)
            if not m:
                raise GitError("unreadable hunk header")
            rem_old = int(m.group(1)) if m.group(1) is not None else 1
            lineno = int(m.group(2))
            rem_new = int(m.group(3)) if m.group(3) is not None else 1


def messages(repo, base, head):
    """(commit id, {author and committer address}, message) for every commit of the pull request."""
    out = git(repo, "log", "-z", "--no-color", "--format=%H%n%ae%n%ce%n%B", "%s..%s" % (base, head))
    for rec in out.split(b"\0"):
        if not rec.strip():
            continue
        sha, ae, ce, body = (rec.split(b"\n", 3) + [b"", b"", b""])[:4]
        own = {ae.decode("utf-8", "replace").strip().lower(), ce.decode("utf-8", "replace").strip().lower()} - {""}
        yield sha.decode("ascii", "replace"), own, body.decode("utf-8", "replace")


def security_addresses(repo, commit):
    try:
        text = git(repo, "show", "%s:SECURITY.md" % commit).decode("utf-8", "replace")
    except GitError:
        return set()
    return {m.group(0).lower() for m in EMAIL.finditer(text)}


# ---- the scan ---------------------------------------------------------------------------------------------------
def in_doc_scope(path):
    return path.lower().endswith(".md")


def extension(path):
    name = path.rsplit("/", 1)[-1]
    return name.rsplit(".", 1)[1].lower() if "." in name else ""


def email_allowed(match, published, own=()):
    address = match.group(0).lower()
    domain = match.group(1).lower()
    if address in published or address in ADDRESSES_ALLOWED or address in own:
        return True
    return any(domain == d or domain.endswith("." + d) for d in EMAIL_DOMAINS_ALLOWED)


def scan_text_rules(text, where, report, published, own=()):
    """The rules of the doc scope and the messages: addresses, names, personal paths, e-mail."""
    for rule, rx in (("private-ip", PRIVATE_IPV4), ("private-ip", PRIVATE_IPV6), ("private-name", PRIVATE_NAME),
                     ("personal-path", PERSONAL_PATH)):
        for m in rx.finditer(text):
            report.hit(rule, where, mask(m.group(0)))
    for m in EMAIL.finditer(text):
        if not email_allowed(m, published, own):
            report.hit("email", where, mask(m.group(0)))


def scan_every_file_rules(text, where, report):
    for rule, rx in SECRETS:
        for m in rx.finditer(text):
            report.hit(rule, where, mask(m.group(0)))
    for m in INVISIBLE.finditer(text):
        report.hit("invisible-char", where, "U+%04X" % ord(m.group(0)))


def scan_message(text, label, report, published, own=()):
    """A commit message, or the pull request's title or body: every message rule and every every-file rule.
    own: the commit's author and committer addresses, which pass on its Signed-off-by: and Co-authored-by: lines."""
    fenced = False
    for i, line in enumerate(text.split("\n"), 1):
        line = line.rstrip("\r")
        where = "%s line %d" % (label, i)
        scan_every_file_rules(line, where, report)
        scan_text_rules(line, where, report, published, own if TRAILER.match(line) else ())
        if FENCE.match(line):
            fenced = not fenced
            continue
        if not fenced:
            for m in AT_MENTION.finditer(BACKTICK_SPAN.sub("", line)):
                report.hit("at-mention", where, mask(m.group(0)))


def scan(repo, base, head, report, title=None, body=None):
    published = security_addresses(repo, base)
    # An address the pull request's own SECURITY.md adds passes only inside SECURITY.md.
    published_in_security_md = published | security_addresses(repo, head)
    merge_base = git(repo, "merge-base", base, head).decode().strip()

    n_commits = 0
    for sha, own, body_text in messages(repo, base, head):
        n_commits += 1
        scan_message(body_text, "commit %s message" % sha[:12], report, published, own)
    for label, text in (("pull request title", title), ("pull request body", body)):
        if text is not None:
            scan_message(text, label, report, published)

    files = changed_files(repo, merge_base, head)
    binary = binary_paths(repo, files)
    for path, (_, changed) in sorted(files.items()):
        name = printable(path.decode("utf-8", "replace"))
        ext = extension(path.decode("utf-8", "replace"))
        if ext in KEY_STORES:
            report.hit("key-store", name, "a key-store file (.%s) needs the owner" % printable(ext))
        elif path in binary and changed:
            if ext in BINARY_ALLOWED:
                print("NOTE binary file of an allowed type, not line-scanned: %s" % name)
            else:
                report.hit("binary-file", name, "a binary file of this type needs the owner")

    seen = set()
    n_lines = 0
    for path, lineno, raw in added_lines(repo, merge_base, head):
        if path is None or path in binary:
            continue
        seen.add(path)
        n_lines += 1
        name = path.decode("utf-8", "replace")
        text = raw.decode("utf-8", "replace").rstrip("\r")
        where = "%s:%d" % (printable(name), lineno)
        scan_every_file_rules(text, where, report)
        if in_doc_scope(name):
            scan_text_rules(text, where, report, published_in_security_md if name == "SECURITY.md" else published)

    print("scanned: %d commit message(s)%s, %d added line(s) in %d file(s), %d binary, merge base %s"
          % (n_commits, " and the title and body" if title is not None or body is not None else "", n_lines,
             len(seen), len(binary), merge_base[:12]))


def read_text(path):
    with open(path, "rb") as f:
        return f.read().decode("utf-8", "replace")


def main(argv):
    ap = argparse.ArgumentParser(prog="public-gate.py", add_help=True)
    ap.add_argument("--fetch", metavar="REMOTE")
    ap.add_argument("--title-file")
    ap.add_argument("--body-file")
    ap.add_argument("repo")
    ap.add_argument("base")
    ap.add_argument("head")
    try:
        args = ap.parse_args(argv)
    except SystemExit:
        return 2
    for label, sha in (("base", args.base), ("head", args.head)):
        if not re.fullmatch(r"[0-9a-f]{40}|[0-9a-f]{64}", sha):
            print("public-gate: the %s is not a full commit id" % label, file=sys.stderr)
            return 2
    if not os.path.isdir(args.repo):
        print("public-gate: no such repository directory", file=sys.stderr)
        return 2
    try:
        title = read_text(args.title_file) if args.title_file else None
        body = read_text(args.body_file) if args.body_file else None
    except OSError:
        print("public-gate: cannot read the title or body file", file=sys.stderr)
        return 2
    report = Report()
    try:
        if args.fetch is not None:
            # The head as objects only: nothing of it is checked out, and nothing of it runs.
            git(args.repo, "fetch", "--quiet", "--no-tags", "--no-recurse-submodules", "--no-write-fetch-head",
                args.fetch, args.head)
        for sha in (args.base, args.head):
            git(args.repo, "cat-file", "-e", sha + "^{commit}")
        scan(args.repo, args.base, args.head, report, title, body)
    except GitError as e:
        print("public-gate: could not scan: %s" % e, file=sys.stderr)
        return 2
    if report.hits:
        if report.hits > MAX_PRINTED:
            print("... and %d more" % (report.hits - MAX_PRINTED))
        print("public-gate: %d hit(s). Each is the rule, where it is, and the first 4 characters of the match."
              % report.hits)
        print("Take the private value out of the commit, the title, the body or the added line (an example.com")
        print("name, a documentation address, a placeholder), or put a name in backticks; then push again, "
              "or edit the title or body.")
        return 1
    print("public-gate: clean")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
