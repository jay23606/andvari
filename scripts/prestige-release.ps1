# andvari - the PRESTIGE-side release ceremony, as one script.
#
#   powershell -ExecutionPolicy Bypass -File scripts\prestige-release.ps1 -Version 0.21.0 -Ref v0.21.0 -Commit <40-hex sha>
#   powershell -ExecutionPolicy Bypass -File scripts\prestige-release.ps1 -Version 0.21.0 -Ref v0.21.0 -Commit <40-hex sha> -DryRun
#
# Normally driven by signandvari.ps1, which verifies the tag against the same -Commit pin before
# it checks anything out.
#
# WHY THIS EXISTS. The update-manifest signing key lives ONLY on this machine, deliberately: the
# build host never holds it. That does NOT make a build-host compromise harmless, and this comment
# used to say it did (security review 2026-10). Two gaps remain: this script, the MSI build and the
# update-signer all come from the tree being released and run here beside the key (c03; the
# -Commit pin and signandvari's last-signed baseline narrow that, see -Commit below), and the
# linux / linuxArch / extension digests this run signs come from release-spec.json, which the
# download origin serves unsigned, so a substituted spec and artifact pair that agree with each other
# pass every check here (q15). Keeping the key here means the last mile of every release is done by
# hand on this box; it used to be driven by a prompt re-authored per release, and that prompt is
# where a `seq` or a checksum goes wrong. This script does the same steps with the numbers read
# from the wire instead of typed.
#
# WHAT IT DOES
#   1. Preflight    - Windows, signing key present, signtool/java, clean tree on the expected ref,
#                     the live manifest + release spec are reachable and agree with -Version, the
#                     spec and live manifest agree on chromeStoreUrl, and - because the live
#                     manifest is the SIGNING BASE - its own detached signature verifies against
#                     the pinned public key before a single field of it is trusted.
#   2. MSI          - clear stale build outputs, scripts\build-windows.ps1, prove the produced MSI
#                     is THIS version (embedded ProductVersion), then Authenticode-sign + verify.
#   3. seq          - new seq = live seq + 1, read from the wire. Validate the release spec.
#   4. Manifest     - LIVE manifest as the base; replace only the fields the spec and the MSI supply.
#   5. Signature    - update-signer sign, then verify against the PINNED public key.
#   6. Bundle       - dist\release-bundle-<version>\ incl. the exact release-spec bytes this run
#                     consumed, with the .sig written LAST.
#   7. Handover     - how to deliver the bundle.
#
# THE PUBLIC MSI: THREE RUNS, THE KEY ONLY IN THE LAST. A public Authenticode signature replaces the
# file's bytes, so the manifest must hash the MSI AFTER that signature, and the build host signs it:
#   A. -MsiOnly       steps 1-2 without signing: build the MSI, prove its ProductVersion, write the
#                     record %LOCALAPPDATA%\andvari-release\msi-<version>-<commit>.json and put the
#                     unsigned MSI in dist\msi-only-<version>\andvari-<version>-unsigned.msi. The
#                     update-signing key is not opened and no manifest is built.
#   B. build host     public-release-sign signs that MSI with the public certificate (one signature).
#   C. -SignedMsi     the whole ceremony except the build and the household signing. The MSI must
#                     carry the ProductVersion of -Version; be the SAME installer as run A: every
#                     storage (with its CLSID) and every stream (with its size and SHA-256) except
#                     the root's two signature streams, read by the compound-file reader below in
#                     plain .NET, sorted, and digested into one SHA-256 that must equal the record's;
#                     and carry exactly one Authenticode signature, Status Valid, RFC 3161
#                     timestamped, whose chain ends at Microsoft Identity Verification Root
#                     Certificate Authority 2020 (pinned by SHA-256) and whose leaf subject hashes to
#                     ANDVARI_MSI_SIGNER_SUBJECT_SHA256. That value is the SHA-256, lowercase hex, of
#                     the leaf's DER-encoded subject (SubjectName.RawData); it is read from the
#                     environment, never from the repo, and no message prints the subject.
#                     Then that file's bytes go into windows.sha256 and bundle.json records
#                     msiSignedBy = public and the record's SHA-256.
# Without -MsiOnly or -SignedMsi the household path runs as before: build, sign with the household
# certificate, hash, sign the manifest (msiSignedBy = household).
#
# THE THREE CONSTRAINTS THAT HAVE BURNED A RELEASE BEFORE
#   * EXACT BYTES. The signature is detached over the literal bytes of manifest.json - no canonical
#     JSON, no re-serialization. Once step 5 signs the file, NOTHING may rewrite it. That is why the
#     manifest is assembled and written ONCE, in step 4, and only read afterwards.
#   * SEQ ARITHMETIC. Clients enforce an anti-rollback floor (core MIN_SEQ = 1 refuses seq < floor;
#     the extension's MIN_SEQ = 0 refuses seq <= lastAccepted - different numbers, same semantics).
#     A replayed or equal seq is silently refused by every fielded client, so seq is computed from a
#     cache-busted fetch of the live manifest, never from a number in a prompt.
#   * SIG LAST. The build-host watcher treats the appearance of manifest.json.sig as "bundle
#     complete". Everything else lands first; the sig is signed to a .partial name and RENAMED into
#     place (rename is atomic - the watcher can never see a half-written signature).
#
# The private key is only ever passed to the signer AS A PATH. This script never reads, prints,
# copies or hashes its contents. Its OWN output shows the path in unexpanded %USERPROFILE% form so
# a shoulder or a pasted log does not leak the account name - but the expanded path does appear on
# the signer's command line (unavoidable; visible to local process listing on this machine only).

[CmdletBinding()]
param(
    # Fleet version being released - must match app-desktop/build.gradle.kts packageVersion,
    # the release spec, and the MSI that build-windows.ps1 drops in dist\.
    [Parameter(Mandatory = $true)]
    [ValidatePattern('^\d+\.\d+\.\d+$')]
    [string]$Version,

    # Tag or commit this release is cut from. The working tree must be clean AND at this commit;
    # signing whatever happened to be checked out is how an unreviewed change ships.
    [Parameter(Mandatory = $true)]
    [string]$Ref,

    # The full 40-hex commit -Ref must resolve to (security review 2026-10). -Ref alone is a name
    # whose target can be moved on the remote. The pin comes from the build host's handover line,
    # which reads the build host's own tag, so HEAD == -Ref == -Commit closes a tag moved by anyone
    # other than the build host, a tag moved after the handover line was printed, and an accidental
    # re-tag - but a compromised build host chooses both the tag and the pin. The layer aimed at
    # that is signandvari's workstation-held baseline (the commit last signed here, outside the
    # repo: the release must descend from it, and the operator reviews and confirms the change
    # before this script runs); this script is the tree's own code and cannot be that check.
    # It is what bundle.json records as `commit`.
    [Parameter(Mandatory = $true)]
    [ValidatePattern('^[0-9a-fA-F]{40}$')]
    [string]$Commit,

    # Public download origin. Same value the clients pin as the default origin.
    [string]$BaseUrl = 'https://vault.andvaripass.com',

    # signtool.exe is frequently NOT on PATH (it lives in the Windows SDK bin dir). Preflight
    # requires it on PATH per the ceremony, but accepts an explicit path instead.
    [string]$SignToolPath,

    # Bundle output directory. Default dist\release-bundle-<version> (dist\ is gitignored).
    [string]$OutDir,

    # scp/rsync destination for the handover message, e.g. user@buildhost:~/andvari-release-drop.
    # Nothing host-specific is baked into this public repo; set it here or via ANDVARI_RELEASE_DROP.
    [string]$DropTarget = $env:ANDVARI_RELEASE_DROP,

    # BOOTSTRAP/RECOVERY ONLY. The live manifest is the SIGNING BASE, and preflight refuses to use
    # it unless its own signature (manifest.json.sig, served beside it) verifies against the pinned
    # public key. On the first-ever release, or when the channel's sig is genuinely missing/broken,
    # pass this - deliberately - to skip that one gate. It warns loudly; never routine.
    [switch]$AllowUnsignedBase,

    # Everything except building, signing and emitting: preflight, fetch, seq arithmetic, spec
    # validation and a full manifest preview. Skips the update-signer build (and with it the live
    # manifest's signature check, which needs the signer this run would build), the gradle MSI
    # build, Authenticode signing, manifest signing and the bundle. Signs nothing; it is still this
    # tree's code running on this account (signandvari's review and confirmation come first).
    [switch]$DryRun,

    # Run A of the public order: preflight, build the MSI, prove its ProductVersion, record its
    # content on this workstation and hand it over UNSIGNED. Signs nothing, never opens the
    # update-signing key, builds no manifest.
    [switch]$MsiOnly,

    # Run C of the public order: the MSI the build host signed with the public certificate (a path
    # here, or an scp source). It must be run A's installer with exactly one valid public signature;
    # its final bytes are hashed into the manifest. With -DryRun the checks run and nothing is signed.
    [string]$SignedMsi
)

$ErrorActionPreference = 'Stop'

# Run C's %TEMP% copy of the signed MSI is removed on every way out: a refusal anywhere in the
# script lands here (Remove-SignedMsiWork, below), and the trap then stops the run as before.
$script:SignedMsiWork = $null
trap { if (Get-Command Remove-SignedMsiWork -ErrorAction SilentlyContinue) { Remove-SignedMsiWork }; break }

if ($MsiOnly -and $SignedMsi) { throw 'refused: -MsiOnly and -SignedMsi are two different runs; pass one of them' }
if ($MsiOnly -and $DryRun)    { throw 'refused: -MsiOnly with -DryRun is refused: -MsiOnly already signs nothing, and a dry run builds no MSI' }

# The pinned update-signing PUBLIC key (core UpdateVerify.PINNED / extension PINNED_UPDATE_KEYS).
# Public material by design - this is the value fielded clients check against, so verifying with it
# here is the same check the clients will make.
$PinnedPubKey = 'e_2TpyoQG4ygtbdVO9RUWbUW4MTHGPO8eXL7Jqc_tHI'

$CertSubjectPattern = 'CN=andvari household releases'
$TimestampUrl       = 'http://timestamp.digicert.com'

# The public MSI's chain must end at Microsoft Identity Verification Root Certificate Authority 2020:
# the SHA-256 of that root certificate, the same pin the build host's public signing step checks.
# Azure leaf certificates are short-lived, so the leaf is never pinned; its subject is checked by
# hash against ANDVARI_MSI_SIGNER_SUBJECT_SHA256 (see -SignedMsi).
$PublicMsiRootSha256 = '5367f20c7ade0e2bca790915056d086b720c33c1fa2a2661acf787e3292e1270'

# The ONLY manifest fields this ceremony is allowed to change. Anything else in the live manifest -
# notably browserExtension.chromeStoreUrl, which no build produces - must survive untouched, and
# step 4 asserts exactly that against this list.
$ReplaceablePaths = @(
    'seq'
    'signedAt'
    'linux.version'
    'linux.url'
    'linux.sha256'
    # The Arch pacman package built beside the deb (scripts/build-linux.sh). ADDITIVE: the release
    # that introduces it ADDS the key to the live manifest - the one case step 4's "no added keys"
    # rule admits, and only for exactly these three leaves.
    'linuxArch.version'
    'linuxArch.url'
    'linuxArch.sha256'
    'browserExtension.version'
    'browserExtension.chromeUrl'
    'browserExtension.firefoxUrl'
    'windows.version'
    'windows.url'
    'windows.sha256'
)

# ---------------------------------------------------------------------------- output helpers ----

$script:StepNo = 0
function Write-Step {
    param([string]$Text)
    $script:StepNo++
    Write-Host ''
    Write-Host ("== {0}. {1}" -f $script:StepNo, $Text) -ForegroundColor Cyan
}
function Write-Info  { param([string]$Text) Write-Host "   $Text" }
function Write-Ok    { param([string]$Text) Write-Host "   OK   $Text" -ForegroundColor Green }
function Write-Would { param([string]$Text) Write-Host "   WOULD $Text" -ForegroundColor DarkGray }
function Write-Warn2 { param([string]$Text) Write-Host "   WARN $Text" -ForegroundColor Yellow }
function Die {
    param([string]$Text)
    # Fail loudly and early. Nothing in this script leaves partial state behind that a re-run
    # cannot simply overwrite, so aborting mid-way is always safe.
    throw "prestige-release: $Text"
}

# ------------------------------------------------------------------------------ json helpers ----

# Exact-bytes JSON writer. PowerShell's own ConvertTo-Json is NOT usable for the manifest: 5.1
# escapes characters 7.x does not, emits a different indent, and Set-Content -Encoding UTF8 on 5.1
# writes a BOM (which a strict client-side parser rejects). The signature is over whatever bytes
# land on disk, so the bytes are produced here, deterministically, and are pure ASCII (every
# non-ASCII char is \u-escaped) - no encoding ambiguity is possible.
function ConvertTo-JsonStringLiteral {
    param([AllowEmptyString()][string]$Text)
    $sb = New-Object System.Text.StringBuilder
    [void]$sb.Append('"')
    foreach ($ch in $Text.ToCharArray()) {
        $code = [int]$ch
        if     ($ch -eq '"')  { [void]$sb.Append('\"') }
        elseif ($ch -eq '\')  { [void]$sb.Append('\\') }
        elseif ($code -eq 8)  { [void]$sb.Append('\b') }
        elseif ($code -eq 9)  { [void]$sb.Append('\t') }
        elseif ($code -eq 10) { [void]$sb.Append('\n') }
        elseif ($code -eq 12) { [void]$sb.Append('\f') }
        elseif ($code -eq 13) { [void]$sb.Append('\r') }
        elseif ($code -lt 32 -or $code -gt 126) { [void]$sb.Append(('\u{0:x4}' -f $code)) }
        else { [void]$sb.Append($ch) }
    }
    [void]$sb.Append('"')
    return $sb.ToString()
}

# ConvertFrom-Json SILENTLY COERCES ISO-8601 strings into [DateTime] - signedAt comes back as a
# DateTime object, not the string that was in the file. Left unhandled that either crashes the
# emitter or, worse, re-emits the value in a different (culture-dependent!) format. Everything that
# touches a parsed manifest therefore normalizes dates back to the one format this channel uses.
function Format-JsonDateTime {
    param($Value)
    if ($Value -is [DateTimeOffset]) { $Value = $Value.UtcDateTime }
    $dt = [DateTime]$Value
    # A parsed DateTime can arrive with Kind=Unspecified (ConvertFrom-Json does this on some
    # PowerShell builds); ToUniversalTime() would then treat it as LOCAL time and shift it by this
    # workstation's UTC offset. Every date in this channel is UTC - pin the Kind before converting.
    if ($dt.Kind -eq [System.DateTimeKind]::Unspecified) {
        $dt = [DateTime]::SpecifyKind($dt, [System.DateTimeKind]::Utc)
    }
    return $dt.ToUniversalTime().ToString("yyyy-MM-dd'T'HH:mm:ss'Z'", [cultureinfo]::InvariantCulture)
}

# Paths (dotted) at which a parsed manifest holds a coerced [DateTime]. Used to refuse to re-emit a
# date-typed field this ceremony does not own, since the round trip could reformat it.
function Get-JsonDateTimePaths {
    param($Node, [string]$Prefix = '', $Acc = $null)
    if ($null -eq $Acc) { $Acc = New-Object System.Collections.ArrayList }
    if ($Node -is [DateTime] -or $Node -is [DateTimeOffset]) { [void]$Acc.Add($Prefix) }
    elseif ($Node -is [System.Management.Automation.PSCustomObject]) {
        foreach ($p in $Node.PSObject.Properties) {
            $childPath = if ($Prefix) { $Prefix + '.' + $p.Name } else { $p.Name }
            [void](Get-JsonDateTimePaths -Node $p.Value -Prefix $childPath -Acc $Acc)
        }
    }
    elseif ($Node -isnot [string] -and $Node -is [System.Collections.IEnumerable]) {
        $i = 0
        foreach ($item in $Node) { [void](Get-JsonDateTimePaths -Node $item -Prefix ("{0}[{1}]" -f $Prefix, $i) -Acc $Acc); $i++ }
    }
    return $Acc
}

function ConvertTo-ManifestJson {
    param($Node, [int]$Depth = 0)
    $pad  = ' ' * (2 * $Depth)
    $pad2 = ' ' * (2 * ($Depth + 1))

    if ($null -eq $Node) { return 'null' }
    if ($Node -is [string]) { return (ConvertTo-JsonStringLiteral -Text $Node) }
    if ($Node -is [DateTime] -or $Node -is [DateTimeOffset]) {
        return (ConvertTo-JsonStringLiteral -Text (Format-JsonDateTime -Value $Node))
    }
    if ($Node -is [bool])   { if ($Node) { return 'true' } else { return 'false' } }
    if ($Node -is [int] -or $Node -is [long] -or $Node -is [int16] -or $Node -is [byte]) {
        return ([long]$Node).ToString([cultureinfo]::InvariantCulture)
    }
    if ($Node -is [double] -or $Node -is [decimal] -or $Node -is [single]) {
        return ([double]$Node).ToString('R', [cultureinfo]::InvariantCulture)
    }
    if ($Node -is [System.Management.Automation.PSCustomObject]) {
        $parts = @()
        foreach ($p in $Node.PSObject.Properties) {
            $parts += ($pad2 + (ConvertTo-JsonStringLiteral -Text $p.Name) + ': ' +
                       (ConvertTo-ManifestJson -Node $p.Value -Depth ($Depth + 1)))
        }
        if ($parts.Count -eq 0) { return '{}' }
        return ("{`n" + ($parts -join ",`n") + "`n" + $pad + '}')
    }
    if ($Node -is [System.Collections.IEnumerable]) {
        $parts = @()
        foreach ($item in $Node) {
            $parts += ($pad2 + (ConvertTo-ManifestJson -Node $item -Depth ($Depth + 1)))
        }
        if ($parts.Count -eq 0) { return '[]' }
        return ("[`n" + ($parts -join ",`n") + "`n" + $pad + ']')
    }
    Die "cannot serialize a $($Node.GetType().FullName) into the manifest"
}

# Flatten a parsed JSON tree to dotted-path -> string so the assembled manifest can be diffed
# against the live one field by field. Cheaper and far more legible than a structural comparer.
function Get-JsonLeafMap {
    param($Node, [string]$Prefix = '', $Acc = $null)
    if ($null -eq $Acc) { $Acc = @{} }
    if ($Node -is [System.Management.Automation.PSCustomObject]) {
        foreach ($p in $Node.PSObject.Properties) {
            $childPath = if ($Prefix) { $Prefix + '.' + $p.Name } else { $p.Name }
            [void](Get-JsonLeafMap -Node $p.Value -Prefix $childPath -Acc $Acc)
        }
    }
    elseif ($Node -isnot [string] -and $Node -is [System.Collections.IEnumerable]) {
        $i = 0
        foreach ($item in $Node) {
            [void](Get-JsonLeafMap -Node $item -Prefix ("{0}[{1}]" -f $Prefix, $i) -Acc $Acc)
            $i++
        }
    }
    elseif ($Node -is [DateTime] -or $Node -is [DateTimeOffset]) {
        # NOT [string]$Node - that renders "07/24/2026 19:43:00" in the box's locale and would make
        # the live-vs-assembled diff below both culture- and timezone-dependent.
        $Acc[$Prefix] = Format-JsonDateTime -Value $Node
    }
    else {
        if ($null -eq $Node) { $Acc[$Prefix] = '<null>' } else { $Acc[$Prefix] = [string]$Node }
    }
    return $Acc
}

function Test-JsonMember {
    param($Node, [string]$Name)
    if ($null -eq $Node) { return $false }
    return ($null -ne $Node.PSObject.Properties[$Name])
}

function Get-RequiredMember {
    param($Node, [string]$Name, [string]$Where)
    if (-not (Test-JsonMember -Node $Node -Name $Name)) { Die "$Where is missing required field '$Name'" }
    $v = $Node.$Name
    if ($null -eq $v) { Die "$Where field '$Name' is null" }
    return $v
}

function Write-Utf8NoBom {
    param([string]$Path, [string]$Text)
    $enc = New-Object System.Text.UTF8Encoding($false)
    [System.IO.File]::WriteAllText($Path, $Text, $enc)
}

function Get-Sha256Lower {
    param([string]$Path)
    return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

# The ProductVersion embedded in an MSI's Property table, via the Windows Installer COM API. The
# filename proves nothing about what is inside the file; this does. Read-only open (mode 0).
function Get-MsiProductVersion {
    param([string]$Path)
    $ver = $null
    $installer = $null; $db = $null; $view = $null; $rec = $null
    try {
        $installer = New-Object -ComObject WindowsInstaller.Installer
        $db   = $installer.GetType().InvokeMember('OpenDatabase', 'InvokeMethod', $null, $installer, @($Path, 0))
        $view = $db.GetType().InvokeMember('OpenView', 'InvokeMethod', $null, $db,
                    @('SELECT `Value` FROM `Property` WHERE `Property` = ''ProductVersion'''))
        # [void] on the two value-less calls is load-bearing: an unassigned InvokeMember emits $null
        # onto the output stream, and a PowerShell function returns EVERYTHING it emitted. Without
        # it this returns @($null, $null, '0.21.0'), which interpolates as '  0.21.0' and makes the
        # version assertion below compare an ARRAY (where -ne filters and yields a truthy result)
        # instead of a string - failing on a perfectly correct MSI.
        [void]$view.GetType().InvokeMember('Execute', 'InvokeMethod', $null, $view, $null)
        $rec = $view.GetType().InvokeMember('Fetch', 'InvokeMethod', $null, $view, $null)
        if ($null -ne $rec) {
            $ver = [string]$rec.GetType().InvokeMember('StringData', 'GetProperty', $null, $rec, @(1))
        }
        [void]$view.GetType().InvokeMember('Close', 'InvokeMethod', $null, $view, $null)
    }
    catch { Die "could not read ProductVersion from $Path - $($_.Exception.Message)" }
    finally {
        # Closing the VIEW is not enough. The database and installer COM objects keep the .msi file
        # open for the remaining life of this process, so the very next step - signtool writing the
        # Authenticode signature into that same file - fails with "The file is being used by another
        # process". Release them explicitly and let the finalizers run. This also unwinds correctly
        # when the catch above throws, so a failed read cannot leave the MSI locked either.
        foreach ($o in @($rec, $view, $db, $installer)) {
            if ($null -ne $o) {
                try { [void][System.Runtime.InteropServices.Marshal]::FinalReleaseComObject($o) } catch { }
            }
        }
        $rec = $null; $view = $null; $db = $null; $installer = $null
        [GC]::Collect(); [GC]::WaitForPendingFinalizers(); [GC]::Collect()
    }
    if ([string]::IsNullOrWhiteSpace($ver)) { Die "MSI at $Path carries no ProductVersion property" }
    return $ver
}

# ------------------------------------------------------------ the same installer, run A to run C ----
# An MSI is an OLE compound file: a tree of storages and streams. The reader below walks that tree
# itself, in plain .NET (no COM, no download), because the Windows Installer _Streams table lists
# only some streams and hides the ones that hold the database tables. Every storage (its name and
# CLSID) and every stream (its name, size and SHA-256) becomes one line, except the two signature
# streams at the root; the lines are sorted, and the content digest is the SHA-256 of them all. An
# MSI's Authenticode signature covers every stream's content but those two, so signing changes none
# of these lines; the digest also covers the names, so it is at least as strict as that signature
# on what the installer holds. It leaves out state bits and timestamps.

$MsiSignatureStreams = @(([char]5 + 'DigitalSignature'), ([char]5 + 'MsiDigitalSignatureEx'))
$CfbEndOfChain = [uint32]4294967294
$CfbFreeSect   = [uint32]4294967295

function Get-BytesSha256Lower {
    param([byte[]]$Bytes)
    $h = [System.Security.Cryptography.SHA256]::Create()
    try { return (-join ($h.ComputeHash($Bytes) | ForEach-Object { $_.ToString('x2') })) }
    finally { $h.Dispose() }
}

function ConvertTo-CfbNameHex {
    param([string]$Name)
    return (-join ($Name.ToCharArray() | ForEach-Object { ([int]$_).ToString('x4') }))
}

function Get-CfbChain {
    param([uint32[]]$Fat, [uint32]$Start, [string]$What)
    $list = New-Object 'System.Collections.Generic.List[uint32]'
    $s = $Start
    while ($s -ne $script:CfbEndOfChain) {
        if ($s -ge $Fat.Length -or $list.Count -ge $Fat.Length) { Die "the MSI's $What sector chain is broken" }
        $list.Add($s)
        $s = $Fat[$s]
    }
    return ,$list
}

# Reads a compound file and returns its sorted entry lines, the content digest, and the bytes of the
# root's signature stream (null when the file carries none).
function Get-MsiCompoundContent {
    param([string]$Path)
    $b = [System.IO.File]::ReadAllBytes($Path)
    $magic = @(0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1)
    if ($b.Length -lt 1024) { Die "$Path is too short to be an MSI" }
    for ($i = 0; $i -lt 8; $i++) { if ($b[$i] -ne $magic[$i]) { Die "$Path is not a compound file, so not an MSI" } }
    $shift = [BitConverter]::ToUInt16($b, 0x1E)
    if ($shift -ne 9 -and $shift -ne 12) { Die "$Path has an unknown sector size" }
    if ([BitConverter]::ToUInt16($b, 0x20) -ne 6 -or [BitConverter]::ToUInt32($b, 0x38) -ne 4096) { Die "$Path has an unknown mini stream layout" }
    $ss = 1 -shl $shift
    $nSect = [int][Math]::Ceiling(($b.Length - $ss) / $ss)

    # The FAT: its sector numbers sit in the header (109) and then in the DIFAT chain.
    $nFat = [BitConverter]::ToUInt32($b, 0x2C)
    if ($nFat -lt 1 -or $nFat -gt $nSect) { Die "$Path has an impossible FAT size" }
    $fatSectors = New-Object 'System.Collections.Generic.List[uint32]'
    for ($i = 0; $i -lt 109 -and $fatSectors.Count -lt $nFat; $i++) { $fatSectors.Add([BitConverter]::ToUInt32($b, 0x4C + 4 * $i)) }
    $difat = [BitConverter]::ToUInt32($b, 0x44)
    $guard = 0
    while ($fatSectors.Count -lt $nFat) {
        if ($difat -ge $nSect -or $guard++ -gt $nSect) { Die "$Path has a broken DIFAT chain" }
        $off = ($difat + 1) * $ss
        for ($i = 0; $i -lt ($ss / 4 - 1) -and $fatSectors.Count -lt $nFat; $i++) { $fatSectors.Add([BitConverter]::ToUInt32($b, $off + 4 * $i)) }
        $difat = [BitConverter]::ToUInt32($b, $off + $ss - 4)
    }
    $fat = New-Object 'uint32[]' ($nFat * $ss / 4)
    for ($i = 0; $i -lt $nFat; $i++) {
        $fs = $fatSectors[$i]
        if ($fs -ge $nSect -or ($fs + 2) * $ss -gt $b.Length) { Die "$Path names a FAT sector outside the file" }
        [Buffer]::BlockCopy($b, ($fs + 1) * $ss, $fat, $i * $ss, $ss)
    }

    # A chain's bytes, cut to $Size; with a hash object, hashed instead of copied.
    $readChain = {
        param([uint32[]]$Table, [uint32]$Start, [long]$Size, [byte[]]$Source, [int]$Unit, [long]$Base, $Hash, [string]$What)
        $chain = Get-CfbChain -Fat $Table -Start $Start -What $What
        if ([long]$chain.Count * $Unit -lt $Size) { Die "the MSI's $What is shorter than its recorded size" }
        $out = if ($Hash) { $null } else { New-Object 'byte[]' $Size }
        $left = $Size; $pos = 0
        foreach ($sec in $chain) {
            if ($left -le 0) { break }
            $off = $Base + [long]$sec * $Unit
            $n = [long][Math]::Min($Unit, $left)
            if ($off + $n -gt $Source.Length) { Die "the MSI's $What runs past the end of the file" }
            if ($Hash) { [void]$Hash.TransformBlock($Source, [int]$off, [int]$n, $null, 0) }
            else { [Buffer]::BlockCopy($Source, [int]$off, $out, [int]$pos, [int]$n) }
            $left -= $n; $pos += $n
        }
        return ,$out
    }

    $dirChain = Get-CfbChain -Fat $fat -Start ([BitConverter]::ToUInt32($b, 0x30)) -What 'directory'
    $dir = & $readChain $fat ([BitConverter]::ToUInt32($b, 0x30)) ([long]$dirChain.Count * $ss) $b $ss $ss $null 'directory'
    $nEnt = [int]($dir.Length / 128)
    $ent = @()
    for ($i = 0; $i -lt $nEnt; $i++) {
        $o = 128 * $i
        $nl = [BitConverter]::ToUInt16($dir, $o + 64)
        # Version 3 files (512-byte sectors) use only the low 32 bits of the size.
        $size = if ($shift -eq 9) { [long][BitConverter]::ToUInt32($dir, $o + 120) } else { [long][BitConverter]::ToUInt64($dir, $o + 120) }
        $name = ''
        if ($nl -ge 2 -and $nl -le 64 -and ($nl % 2) -eq 0) { $name = [System.Text.Encoding]::Unicode.GetString($dir, $o, $nl - 2) }
        $clsid = -join ($dir[($o + 80)..($o + 95)] | ForEach-Object { $_.ToString('x2') })
        $ent += [pscustomobject]@{
            Name = $name; Type = [int]$dir[$o + 66]; Clsid = $clsid; Size = [long]$size
            Left = [BitConverter]::ToUInt32($dir, $o + 68); Right = [BitConverter]::ToUInt32($dir, $o + 72)
            Child = [BitConverter]::ToUInt32($dir, $o + 76); Start = [BitConverter]::ToUInt32($dir, $o + 116)
        }
    }
    if ($nEnt -lt 1 -or $ent[0].Type -ne 5) { Die "$Path has no root storage" }

    # The mini stream (the root entry's chain) and the mini FAT hold every stream under 4096 bytes.
    $root = $ent[0]
    $mini = New-Object 'byte[]' 0
    if ($root.Size -gt 0) { $mini = & $readChain $fat $root.Start $root.Size $b $ss $ss $null 'mini stream' }
    $miniFat = New-Object 'uint32[]' 0
    $nMiniFat = [BitConverter]::ToUInt32($b, 0x40)
    if ($nMiniFat -gt 0) {
        $mfBytes = & $readChain $fat ([BitConverter]::ToUInt32($b, 0x3C)) ([long]$nMiniFat * $ss) $b $ss $ss $null 'mini FAT'
        $miniFat = New-Object 'uint32[]' ($mfBytes.Length / 4)
        [Buffer]::BlockCopy($mfBytes, 0, $miniFat, 0, $mfBytes.Length)
    }

    $lines = New-Object 'System.Collections.Generic.List[string]'
    $lines.Add('R ' + $root.Clsid)
    $sigHex = @($script:MsiSignatureStreams | ForEach-Object { ConvertTo-CfbNameHex $_ })
    $signature = $null
    $seen = New-Object 'System.Collections.Generic.HashSet[uint32]'
    [void]$seen.Add(0)
    $storages = New-Object System.Collections.Queue
    $storages.Enqueue(@(0, ''))
    while ($storages.Count -gt 0) {
        $item = $storages.Dequeue(); $parent = $item[0]; $prefix = $item[1]
        # Names within one storage compare without case (each UTF-16 unit upper-cased), as the
        # compound file format does: two entries named alike in one storage are refused, so a second
        # signature stream can never hide beside the one that is read.
        $names = New-Object 'System.Collections.Generic.HashSet[string]' ([System.StringComparer]::Ordinal)
        $stack = New-Object System.Collections.Stack
        if ($ent[$parent].Child -ne $script:CfbFreeSect) { $stack.Push($ent[$parent].Child) }
        while ($stack.Count -gt 0) {
            $id = [uint32]$stack.Pop()
            if ($id -ge $nEnt -or -not $seen.Add($id)) { Die "$Path has a broken directory tree" }
            $e = $ent[$id]
            foreach ($next in @($e.Left, $e.Right)) { if ($next -ne $script:CfbFreeSect) { $stack.Push($next) } }
            if (-not $names.Add($e.Name.ToUpperInvariant())) { Die "$Path has two entries named alike (case ignored) in one storage" }
            $p = $prefix + (ConvertTo-CfbNameHex $e.Name)
            if ($e.Type -eq 1) {
                $lines.Add("D $p $($e.Clsid)")
                $storages.Enqueue(@($id, ($p + '/')))
            }
            elseif ($e.Type -eq 2) {
                if ($parent -eq 0 -and $sigHex -contains $p) {
                    if ($p -eq $sigHex[0]) {
                        $signature = if ($e.Size -lt 4096) { & $readChain $miniFat $e.Start $e.Size $mini 64 0 $null 'signature stream' }
                                     else { & $readChain $fat $e.Start $e.Size $b $ss $ss $null 'signature stream' }
                    }
                    continue
                }
                $h = [System.Security.Cryptography.SHA256]::Create()
                try {
                    if ($e.Size -lt 4096) { [void](& $readChain $miniFat $e.Start $e.Size $mini 64 0 $h "stream $p") }
                    else { [void](& $readChain $fat $e.Start $e.Size $b $ss $ss $h "stream $p") }
                    [void]$h.TransformFinalBlock((New-Object 'byte[]' 0), 0, 0)
                    $lines.Add("S $p $($e.Size) " + (-join ($h.Hash | ForEach-Object { $_.ToString('x2') })))
                }
                finally { $h.Dispose() }
            }
            else { Die "$Path has a directory entry of unknown type $($e.Type)" }
        }
    }
    $sorted = [string[]]$lines.ToArray()
    [Array]::Sort($sorted, [System.StringComparer]::Ordinal)
    $digest = Get-BytesSha256Lower -Bytes ([System.Text.Encoding]::UTF8.GetBytes(($sorted -join "`n") + "`n"))
    return [pscustomobject]@{ Lines = $sorted; Digest = $digest; Signature = $signature }
}

# Run A's record of the unsigned MSI. It lives on this workstation, outside the repo and outside the
# drop, so whatever comes back from the build host is compared with what this box built.
function Get-MsiRecordPath {
    param([string]$Version, [string]$Commit)
    if (-not $env:LOCALAPPDATA) { Die 'LOCALAPPDATA is not set - the MSI record lives under %LOCALAPPDATA%\andvari-release\' }
    return (Join-Path (Join-Path $env:LOCALAPPDATA 'andvari-release') ("msi-{0}-{1}.json" -f $Version, $Commit.ToLowerInvariant()))
}

function Write-MsiRecord {
    param([string]$MsiPath, [string]$Version, [string]$Commit)
    $content = Get-MsiCompoundContent -Path $MsiPath
    if ($null -ne $content.Signature) { Die "the MSI at $MsiPath already carries a signature - run A hands over an unsigned MSI only" }
    $recPath = Get-MsiRecordPath -Version $Version -Commit $Commit
    $recDir = Split-Path -Parent $recPath
    if (-not (Test-Path -LiteralPath $recDir -PathType Container)) { New-Item -ItemType Directory -Path $recDir -Force | Out-Null }
    $entries = ($content.Lines | ForEach-Object { '    ' + (ConvertTo-JsonStringLiteral -Text $_) }) -join (",`n")
    $text = "{`n  `"format`": 1,`n  `"version`": `"$Version`",`n  `"commit`": `"$($Commit.ToLowerInvariant())`",`n" +
            "  `"unsignedSha256`": `"$(Get-Sha256Lower -Path $MsiPath)`",`n  `"contentDigest`": `"$($content.Digest)`",`n" +
            "  `"entries`": [`n$entries`n  ]`n}`n"
    Write-Utf8NoBom -Path "$recPath.partial" -Text $text
    Move-Item -LiteralPath "$recPath.partial" -Destination $recPath -Force
    return [pscustomobject]@{ Path = $recPath; Digest = $content.Digest }
}

# Counts the signatures in the PKCS#7 blob of an MSI's signature stream: the signer infos plus every
# nested signature (an unsigned attribute), and whether an RFC 3161 timestamp is attached.
function Get-AuthenticodeSignatureCount {
    param([byte[]]$Pkcs7)
    try { Add-Type -AssemblyName System.Security -ErrorAction Stop } catch { }
    $cms = New-Object System.Security.Cryptography.Pkcs.SignedCms
    try { $cms.Decode($Pkcs7) } catch { Die "the MSI's signature stream is not a readable PKCS#7 signature - $($_.Exception.Message)" }
    $count = 0; $rfc3161 = $false
    foreach ($si in $cms.SignerInfos) {
        $count++
        foreach ($a in $si.UnsignedAttributes) {
            if ($a.Oid.Value -eq '1.3.6.1.4.1.311.2.4.1') { $count += $a.Values.Count }
            if ($a.Oid.Value -eq '1.3.6.1.4.1.311.3.3.1') { $rfc3161 = $true }
        }
    }
    return [pscustomobject]@{ Count = $count; Rfc3161 = $rfc3161; Certificates = $cms.Certificates }
}

# The chain's verdict: built, and no fault but the two that this check sets aside on purpose (a
# short-lived leaf past its end date, judged at the timestamp by Status; revocation, not checked).
function Test-ChainVerdict {
    param([bool]$Built, [string[]]$StatusFlags)
    $allowed = @('NoError', 'NotTimeValid', 'RevocationStatusUnknown', 'OfflineRevocation')
    if (-not $Built) { return $false }
    foreach ($f in @($StatusFlags)) { if ($f -and $allowed -notcontains $f) { return $false } }
    return $true
}

# What Windows says about the signed MSI. Windows only (Get-AuthenticodeSignature, the machine's
# trusted roots); the decisions are made by Assert-PublicMsiSignature.
function Get-MsiSignatureFacts {
    param([string]$Path, $Content)
    $auth = Get-AuthenticodeSignature -LiteralPath $Path
    $facts = [ordered]@{
        Status = [string]$auth.Status; Signatures = 0; Rfc3161 = $false
        TimeStamped = ($null -ne $auth.TimeStamperCertificate); RootSha256 = ''; LeafSubjectSha256 = ''; ChainOk = $false
    }
    $carried = $null
    if ($null -ne $Content.Signature) {
        $c = Get-AuthenticodeSignatureCount -Pkcs7 $Content.Signature
        $facts.Signatures = $c.Count; $facts.Rfc3161 = $c.Rfc3161; $carried = $c.Certificates
    }
    if ($null -ne $auth.SignerCertificate) {
        $leaf = $auth.SignerCertificate
        $facts.LeafSubjectSha256 = Get-BytesSha256Lower -Bytes $leaf.SubjectName.RawData
        # Azure leaf certificates live for days, so the chain is not judged on time (Status above
        # judged trust at the timestamp). It is built with the intermediates the signature carries, so
        # it does not depend on a download, and it must build cleanly: then the root it ends at is the
        # root the chain verdict is about.
        $chain = New-Object System.Security.Cryptography.X509Certificates.X509Chain
        $chain.ChainPolicy.RevocationMode = [System.Security.Cryptography.X509Certificates.X509RevocationMode]::NoCheck
        $chain.ChainPolicy.VerificationFlags = [System.Security.Cryptography.X509Certificates.X509VerificationFlags]::IgnoreNotTimeValid
        if ($null -ne $carried) { foreach ($x in $carried) { [void]$chain.ChainPolicy.ExtraStore.Add($x) } }
        $built = $chain.Build($leaf)
        $facts.ChainOk = Test-ChainVerdict -Built $built -StatusFlags @($chain.ChainStatus | ForEach-Object { [string]$_.Status })
        $n = $chain.ChainElements.Count
        if ($n -gt 0) { $facts.RootSha256 = Get-BytesSha256Lower -Bytes $chain.ChainElements[$n - 1].Certificate.RawData }
    }
    return [pscustomobject]$facts
}

# The public signature's rules. No message prints the signer's subject or its hash.
function Assert-PublicMsiSignature {
    param($Facts, [string]$ExpectedSubjectSha256)
    if ($Facts.Status -ne 'Valid') { Die "the signed MSI's Authenticode status is '$($Facts.Status)', not Valid (a publicly trusted chain is required; nothing is imported here)" }
    if ($Facts.Signatures -ne 1) { Die "the signed MSI carries $($Facts.Signatures) Authenticode signatures; exactly one, the public one, is required" }
    if (-not $Facts.Rfc3161 -or -not $Facts.TimeStamped) { Die 'the signed MSI carries no RFC 3161 timestamp - it would stop validating when the short-lived certificate expires' }
    if (-not $Facts.ChainOk) { Die "the signed MSI's certificate chain does not build cleanly from the certificates it carries" }
    if ($Facts.RootSha256 -ne $script:PublicMsiRootSha256) { Die 'the signed MSI chains to another root, not Microsoft Identity Verification Root Certificate Authority 2020' }
    if ($ExpectedSubjectSha256 -notmatch '^[0-9a-f]{64}$') { Die 'ANDVARI_MSI_SIGNER_SUBJECT_SHA256 is not set to 64 hex digits - the signer cannot be checked' }
    if ($Facts.LeafSubjectSha256 -ne $ExpectedSubjectSha256) { Die 'the signed MSI is signed by another subject than ANDVARI_MSI_SIGNER_SUBJECT_SHA256 names' }
}

# Run C: fetch the publicly signed MSI to a fresh folder and prove it is run A's installer with one
# valid public signature. Returns the file whose bytes go into the manifest.
function Invoke-SignedMsiChecks {
    param([string]$Source, [string]$Version, [string]$Commit, [string]$ExpectedSubjectSha256)
    if ($ExpectedSubjectSha256 -notmatch '^[0-9a-f]{64}$') { Die 'ANDVARI_MSI_SIGNER_SUBJECT_SHA256 is not set to 64 hex digits - the signer cannot be checked' }
    $recPath = Get-MsiRecordPath -Version $Version -Commit $Commit
    if (-not (Test-Path -LiteralPath $recPath -PathType Leaf)) { Die "no record of run A for $Version at $($Commit.ToLowerInvariant()) on this workstation - run -MsiOnly first" }
    try { $rec = [System.IO.File]::ReadAllText($recPath) | ConvertFrom-Json } catch { Die "the record of run A at $recPath is not readable" }
    if ($rec.format -ne 1 -or [string]$rec.version -ne $Version -or ([string]$rec.commit) -ne $Commit.ToLowerInvariant()) {
        Die "the record of run A at $recPath names version '$($rec.version)' and commit '$($rec.commit)', not $Version at $($Commit.ToLowerInvariant())"
    }

    $work = Join-Path ([System.IO.Path]::GetTempPath()) ('andvari-signed-msi-' + [Guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Path $work -Force | Out-Null
    # The copy is removed on a refusal here, and by Remove-SignedMsiWork on every later way out.
    $script:SignedMsiWork = $work
    try { return (Test-SignedMsiCopy -Source $Source -Version $Version -Work $work -Record $rec -RecordPath $recPath -ExpectedSubjectSha256 $ExpectedSubjectSha256) }
    catch { Remove-SignedMsiWork; throw }
}

function Remove-SignedMsiWork {
    if ($script:SignedMsiWork -and (Test-Path -LiteralPath $script:SignedMsiWork)) {
        Remove-Item -LiteralPath $script:SignedMsiWork -Recurse -Force -ErrorAction SilentlyContinue
    }
    $script:SignedMsiWork = $null
}

function Test-SignedMsiCopy {
    param([string]$Source, [string]$Version, [string]$Work, $Record, [string]$RecordPath, [string]$ExpectedSubjectSha256)
    $rec = $Record; $recPath = $RecordPath
    $msi = Join-Path $Work "andvari-$Version.msi"
    if ($Source -match '^[^\\/\s:]+:' -and $Source -notmatch '^[A-Za-z]:') {
        Invoke-Native -Exe 'scp' -Arguments @('-o', 'BatchMode=yes', '-o', 'ConnectTimeout=20', '--', $Source, $msi) -What 'scp of the signed MSI' | Out-Null
    }
    elseif (Test-Path -LiteralPath $Source -PathType Leaf) { Copy-Item -LiteralPath $Source -Destination $msi -Force }
    else { Die "-SignedMsi '$Source' is neither a file here nor an scp source" }
    if (-not (Test-Path -LiteralPath $msi -PathType Leaf)) { Die 'the signed MSI did not arrive' }

    $pv = Get-MsiProductVersion -Path $msi
    if ($pv -ne $Version) { Die "the signed MSI's embedded ProductVersion is '$pv' but -Version is $Version" }

    $content = Get-MsiCompoundContent -Path $msi
    if ($content.Digest -ne [string]$rec.contentDigest) {
        $was = @($rec.entries); $now = @($content.Lines)
        $diff = @($now | Where-Object { $was -notcontains $_ }) + @($was | Where-Object { $now -notcontains $_ })
        $diff | Select-Object -First 6 | ForEach-Object { Write-Host "     | $_" }
        Die 'the signed MSI is not the installer run A built: a stream or storage other than the signature differs (lines above)'
    }
    if ($null -eq $content.Signature) { Die 'the signed MSI carries no signature stream' }

    Assert-PublicMsiSignature -Facts (Get-MsiSignatureFacts -Path $msi -Content $content) -ExpectedSubjectSha256 $ExpectedSubjectSha256
    return [pscustomobject]@{
        Path = $msi; Sha256 = (Get-Sha256Lower -Path $msi); Size = (Get-Item -LiteralPath $msi).Length
        RecordSha256 = (Get-Sha256Lower -Path $recPath); ContentDigest = $content.Digest
    }
}

# --------------------------------------------------------------------------- native + fetch ----

# $ErrorActionPreference = 'Stop' does NOT make a native exe's non-zero exit throw. Every external
# call goes through here so a failed build/sign can never be mistaken for success.
function Invoke-Native {
    param([string]$Exe, [string[]]$Arguments, [string]$What, [switch]$Capture, [switch]$AllowFailure)
    $out = $null
    if ($Capture) {
        # Windows PowerShell 5.1 surfaces native stderr as ErrorRecords, so a merged 2>&1 stream
        # under $ErrorActionPreference = 'Stop' THROWS NativeCommandError before the exit code is
        # ever read - which would defeat -AllowFailure and turn "signtool says the chain is
        # untrusted" into a crash. This assignment is function-scoped: it relaxes the preference
        # for this call only, and Die's `throw` is unaffected by it.
        $ErrorActionPreference = 'Continue'
        $out = & $Exe @Arguments 2>&1 | ForEach-Object { [string]$_ }
    }
    else { & $Exe @Arguments }
    $code = $LASTEXITCODE
    if ($code -ne 0 -and -not $AllowFailure) {
        if ($Capture -and $out) { $out | ForEach-Object { Write-Host "     | $_" } }
        Die "$What failed (exit $code)"
    }
    return [pscustomobject]@{ ExitCode = $code; Output = (@($out) -join "`n") }
}

# Fetch a URL's EXACT BYTES into a temp file (returned path). The live manifest's bytes get
# signature-verified and its sibling .sig is raw binary/base64 - both must land byte-identical to
# what the server sent, so everything is fetched with -OutFile, never through a decoded .Content.
#
# GET only. HEAD 404s on /downloads/* through the CDN (ktor static route) - a HEAD probe here
# would report the file missing when it is perfectly fine.
#
# Cache-buster first: a CDN-cached stale manifest would hand back a too-low seq, and a manifest
# published at an already-used seq is silently refused by every armed client. If the query string
# upsets the static route we retry the plain URL - but that fallback FAILS OPEN to whatever a CDN
# edge has cached, so it is taken LOUDLY, never silently.
function Get-FileFromUrl {
    param([string]$Url, [string]$What)
    $headers = @{ 'Cache-Control' = 'no-cache'; 'Pragma' = 'no-cache' }
    $bust = $Url + '?cb=' + [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
    $dest = Join-Path ([System.IO.Path]::GetTempPath()) ('andvari-fetch-' + [Guid]::NewGuid().ToString('N'))
    try {
        Invoke-WebRequest -Uri $bust -Headers $headers -UseBasicParsing -TimeoutSec 30 -OutFile $dest | Out-Null
    }
    catch {
        $bustErr = $_.Exception.Message
        try   { Invoke-WebRequest -Uri $Url -Headers $headers -UseBasicParsing -TimeoutSec 30 -OutFile $dest | Out-Null }
        catch { Die "could not fetch $What from $Url - $($_.Exception.Message)" }
        Write-Warn2 "cache-busted fetch of $What FAILED ($bustErr); fell back to the plain URL."
        Write-Warn2 'a CDN edge may have served a STALE copy - if seq or any value below looks old, distrust this fetch first.'
    }
    if (-not (Test-Path -LiteralPath $dest -PathType Leaf) -or (Get-Item -LiteralPath $dest).Length -eq 0) {
        Die "$What at $Url was empty"
    }
    return $dest
}

function Get-JsonFromUrl {
    param([string]$Url, [string]$What)
    $path = Get-FileFromUrl -Url $Url -What $What
    $body = [System.IO.File]::ReadAllText($path, (New-Object System.Text.UTF8Encoding($false)))
    if ([string]::IsNullOrWhiteSpace($body)) { Die "$What at $Url was empty" }
    try   { $parsed = $body | ConvertFrom-Json }
    catch { Die "$What at $Url is not valid JSON - $($_.Exception.Message)" }
    # TempPath carries the exact on-the-wire bytes for signature checks / byte-exact copies.
    return [pscustomobject]@{ Text = [string]$body; Json = $parsed; TempPath = $path }
}

# ======================================================================== 1. PREFLIGHT ==========

$RepoRoot = Split-Path -Parent $PSScriptRoot

Write-Step 'Preflight'
Write-Host "   version $Version   ref $Ref   commit $Commit   dry-run $([bool]$DryRun)"

# --- platform -----------------------------------------------------------------------------------
if ($env:OS -ne 'Windows_NT' -or [System.Environment]::OSVersion.Platform -ne [System.PlatformID]::Win32NT) {
    Die 'this ceremony only runs on Windows (it builds an MSI and uses the workstation cert store)'
}
if ($PSVersionTable.PSVersion.Major -lt 5) { Die "PowerShell 5.1+ required (found $($PSVersionTable.PSVersion))" }
Write-Ok "Windows, PowerShell $($PSVersionTable.PSVersion)"

# --- repo ---------------------------------------------------------------------------------------
foreach ($rel in @('gradlew.bat', 'scripts\build-windows.ps1', 'app-desktop\build.gradle.kts')) {
    if (-not (Test-Path -LiteralPath (Join-Path $RepoRoot $rel))) { Die "not an andvari checkout: missing $rel under $RepoRoot" }
}
Write-Ok "repo $RepoRoot"

# --- signing key: existence + openability ONLY. Never read, never hash, never print its contents. -
$KeyPath        = Join-Path $env:USERPROFILE '.andvari\update-signing.key'
$KeyPathDisplay = '%USERPROFILE%\.andvari\update-signing.key'
if ($MsiOnly) {
    Write-Info '-MsiOnly: the update-signing key is not touched in this run'
}
elseif (-not (Test-Path -LiteralPath $KeyPath -PathType Leaf)) {
    Die "update-signing key not found at $KeyPathDisplay - this ceremony can only run on the workstation that holds it"
}
# Openable by THIS account: opened for read and closed at once, zero bytes read. Existence alone is
# not enough - after a local-to-domain account migration (0.28.0, 2026-10-15) the key kept a protected
# ACL naming only the old account's SID, Test-Path still passed, and the ceremony built and signed the
# MSI before update-signer hit "Access is denied" at the manifest signature.
if (-not $MsiOnly) {
    try {
        $probe = [System.IO.File]::Open($KeyPath, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::Read)
        $probe.Dispose()
    } catch {
        Die ("update-signing key at $KeyPathDisplay exists but this account ($env:USERDOMAIN\$env:USERNAME) cannot open it: " +
             $_.Exception.Message + " - if the account changed (e.g. a domain migration), in an elevated shell run " +
             "'takeown /f <path>' then 'icacls <path> /grant <DOMAIN\user>:(R)', and re-run")
    }
    Write-Ok "update-signing key present and openable by this account at $KeyPathDisplay"
}

# --- tools --------------------------------------------------------------------------------------
$javaCmd = Get-Command java.exe -CommandType Application -ErrorAction SilentlyContinue
if (-not $javaCmd) { $javaCmd = Get-Command java -ErrorAction SilentlyContinue }
if (-not $javaCmd) { Die 'java is not on PATH (JDK/JRE 17+ required for the update-signer)' }
$JavaExe = $javaCmd.Source
Write-Ok "java $JavaExe"

if ($SignToolPath) {
    if (-not (Test-Path -LiteralPath $SignToolPath -PathType Leaf)) { Die "-SignToolPath '$SignToolPath' does not exist" }
    $SignTool = (Resolve-Path -LiteralPath $SignToolPath).Path
}
else {
    $stCmd = Get-Command signtool.exe -CommandType Application -ErrorAction SilentlyContinue
    if (-not $stCmd) {
        Die 'signtool is not on PATH - open a "Developer Command Prompt"/SDK shell, or pass -SignToolPath "C:\Program Files (x86)\Windows Kits\10\bin\<ver>\x64\signtool.exe"'
    }
    $SignTool = $stCmd.Source
}
Write-Ok "signtool $SignTool"

# --- git: clean tree, at the expected ref -------------------------------------------------------
if (-not (Get-Command git -ErrorAction SilentlyContinue)) { Die 'git is not on PATH' }

$status = Invoke-Native -Exe 'git' -Arguments @('-C', $RepoRoot, 'status', '--porcelain') -What 'git status' -Capture
if ($status.Output.Trim().Length -gt 0) {
    Write-Host $status.Output
    Die 'working tree is not clean - commit or stash before cutting a release (the MSI is built from what is on disk, not from the ref)'
}
$head    = (Invoke-Native -Exe 'git' -Arguments @('-C', $RepoRoot, 'rev-parse', 'HEAD') -What 'git rev-parse HEAD' -Capture).Output.Trim()
$wantRes = Invoke-Native -Exe 'git' -Arguments @('-C', $RepoRoot, 'rev-parse', '--verify', "$Ref^{commit}") -What "git rev-parse $Ref" -Capture -AllowFailure
if ($wantRes.ExitCode -ne 0) { Die "ref '$Ref' does not resolve in this checkout (fetch tags first: git fetch --tags)" }
$want = $wantRes.Output.Trim()
if ($head -ne $want) { Die "HEAD is $head but -Ref $Ref is $want - check out the release ref first" }
$CommitPin = $Commit.ToLowerInvariant()
if ($want.ToLowerInvariant() -ne $CommitPin) { Die "-Ref $Ref resolves to $want, but -Commit is $CommitPin - the ref is not the pinned release commit" }
Write-Ok "clean tree at $Ref ($($head.Substring(0, 12)))"

# --- the version in the build file drives the MSI filename; a skew here breaks step 2 ------------
$pkgLine = Select-String -Path (Join-Path $RepoRoot 'app-desktop\build.gradle.kts') -Pattern 'packageVersion\s*=\s*"([^"]+)"'
if (-not $pkgLine) { Die 'could not read packageVersion from app-desktop\build.gradle.kts' }
$pkgVersion = $pkgLine.Matches[0].Groups[1].Value
if ($pkgVersion -ne $Version) {
    Die "app-desktop packageVersion is $pkgVersion but -Version is $Version - the tree at $Ref does not build the version you asked for"
}
Write-Ok "app-desktop packageVersion $pkgVersion"

# --- fetch live manifest + release spec NOW ------------------------------------------------------
# Deliberately ahead of the MSI build: a typo'd -Version or an unpublished spec should fail in
# seconds, not after a multi-minute gradle run. Step 3 does the arithmetic on what is fetched here.
$liveUrl = "$BaseUrl/downloads/manifest.json"
$specUrl = "$BaseUrl/downloads/release-spec.json"
$live = Get-JsonFromUrl -Url $liveUrl -What 'live manifest'
$spec = Get-JsonFromUrl -Url $specUrl -What 'release spec'
Write-Ok "live manifest fetched (seq $($live.Json.seq))"
Write-Ok "release spec fetched"

# The live manifest's own detached signature, served beside it. It is verified below (the
# update-signer jar may still need building first); fetching it here makes a missing/broken sig
# fail in seconds. -AllowUnsignedBase is the deliberate, loud bootstrap escape hatch.
$LiveSigPath = $null
if (-not $AllowUnsignedBase) {
    $LiveSigPath = Get-FileFromUrl -Url "$liveUrl.sig" -What 'live manifest signature'
    Write-Ok "live manifest signature fetched"
}

# The spec is emitted by scripts/release-spec.sh on the build host, alongside the artifacts it has
# already uploaded, so the operator never types a checksum. Its shape (specVersion 1) is:
#   { specVersion, generatedAt, intendedKeys[], linux{version,url,sha256}, linuxArch{version,url,sha256},
#     browserExtension{version,chromeStoreUrl,chromeUrl,firefoxUrl}, artifacts{...} }
# NOTE: specVersion is the SCHEMA version, not the release version, and there is no top-level
# `version` key - the fleet version lives at .linux.version.
$specSchema = Get-RequiredMember -Node $spec.Json -Name 'specVersion' -Where 'release spec'
if ([int]$specSchema -ne 1) {
    Die "release spec is schema specVersion $specSchema; this script understands 1 only - reconcile it with scripts/release-spec.sh before releasing"
}

# intendedKeys is the spec's own allow-list of the manifest keys it claims authority over. If it
# ever disagrees with the set this script actually splices, the two halves of the ceremony have
# drifted apart - and the failure mode is a release that quietly rewrites an entry nobody meant to
# touch. Fail instead.
$intendedKeys   = @(Get-RequiredMember -Node $spec.Json -Name 'intendedKeys' -Where 'release spec')
$expectIntended = @('linux', 'linuxArch', 'browserExtension')
$keysExtra   = @($intendedKeys   | Where-Object { $expectIntended -notcontains $_ })
$keysMissing = @($expectIntended | Where-Object { $intendedKeys   -notcontains $_ })
if ($keysExtra.Count -or $keysMissing.Count) {
    Die "release spec intendedKeys is [$($intendedKeys -join ', ')] but this script splices exactly [$($expectIntended -join ', ')] - reconcile with scripts/release-spec.sh"
}

$specFleetVersion = [string](Get-RequiredMember -Node (Get-RequiredMember -Node $spec.Json -Name 'linux' -Where 'release spec') -Name 'version' -Where 'release spec .linux')
if ($specFleetVersion -ne $Version) {
    Die "release spec is for version $specFleetVersion but -Version is $Version - the build host has not published a spec for this release yet (or you typed the wrong version)"
}
Write-Ok "release spec schema $specSchema, version $specFleetVersion matches -Version"

# --- chromeStoreUrl: the spec and the live manifest must AGREE, and preflight is where a
# disagreement has to surface. The publish-side watcher compares the manifest's browserExtension
# object against ITS authoritative copy of the spec, so a divergence discovered after the MSI is
# built and signed guarantees a quarantined bundle. This ceremony never splices chromeStoreUrl
# (the store listing is not a per-release artifact) - it refuses to start while the views differ.
$preExt     = Get-RequiredMember -Node $live.Json -Name 'browserExtension' -Where 'live manifest'
$preSpecExt = Get-RequiredMember -Node $spec.Json -Name 'browserExtension' -Where 'release spec'
$specHasStore = Test-JsonMember -Node $preSpecExt -Name 'chromeStoreUrl'
$liveHasStore = Test-JsonMember -Node $preExt     -Name 'chromeStoreUrl'
if ($specHasStore -ne $liveHasStore) {
    $whichWay = if ($specHasStore) { 'in the release spec but NOT in the live manifest' } else { 'in the live manifest but NOT in the release spec' }
    Die "browserExtension.chromeStoreUrl is $whichWay - the publish-side watcher would quarantine this release. Reconcile the spec and the manifest deliberately, then re-run."
}
if ($specHasStore) {
    $specStore = [string]$preSpecExt.chromeStoreUrl
    $liveStore = [string]$preExt.chromeStoreUrl
    if ($specStore -ne $liveStore) {
        Write-Warn2 'release spec chromeStoreUrl DIFFERS from the live manifest:'
        Write-Warn2 "  live: $liveStore"
        Write-Warn2 "  spec: $specStore"
        Die 'chromeStoreUrl diverges between the release spec and the live manifest - the publish-side watcher would quarantine this release. If the store listing really moved, change the manifest deliberately (out of band), then re-run.'
    }
    Write-Ok 'chromeStoreUrl agrees between the release spec and the live manifest'
}

# --- served deb: fetch what /downloads actually serves and prove it matches the spec -------------
# The deb is the ONE artifact renamed between build and serve (compose emits Debian's
# andvari_<ver>-<rev>_amd64.deb; /downloads serves andvari-<ver>.deb) and the one with no
# SHA256SUMS cross-check on the build host: the spec's sha256 was hashed from the LOCAL build
# output and the served URL is constructed by convention. So the agreement is PROVEN here, not
# assumed: GET the served deb and require it to hash to .linux.sha256 - before the multi-minute
# MSI build, and long before a signed manifest can point every Linux client at bytes that do not
# match their pinned digest. (The deb is already published when this ceremony runs; the spec is
# emitted alongside the uploaded artifacts.)
$preLinux  = Get-RequiredMember -Node $spec.Json -Name 'linux' -Where 'release spec'
$preDebUrl = [string](Get-RequiredMember -Node $preLinux -Name 'url'    -Where 'release spec .linux')
$preDebSha = ([string](Get-RequiredMember -Node $preLinux -Name 'sha256' -Where 'release spec .linux')).ToLowerInvariant()
if ($preDebUrl -notmatch '^/downloads/[A-Za-z0-9._-]+$') { Die "release spec linux.url '$preDebUrl' is not a /downloads/<file> path" }
if ($preDebSha -notmatch '^[0-9a-f]{64}$') { Die 'release spec .linux.sha256 is not a 64-char hex digest' }
$servedDebPath = Get-FileFromUrl -Url "$BaseUrl$preDebUrl" -What 'served linux deb'
$servedDebSha  = Get-Sha256Lower -Path $servedDebPath
Remove-Item -LiteralPath $servedDebPath -Force -ErrorAction SilentlyContinue
if ($servedDebSha -ne $preDebSha) {
    Die "the deb served at $BaseUrl$preDebUrl hashes to $servedDebSha but the release spec says $preDebSha - the rename/upload step published different bytes than the spec hashed. Re-upload the deb (or regenerate + republish the spec on the build host), then re-run."
}
Write-Ok "served deb $preDebUrl hashes to the spec's sha256 - rename/upload agreement proven"

# --- served Arch package: the deb's twin, same proof ---------------------------------------------
# package-arch.sh emits pacman's andvari-<ver>-<pkgrel>-x86_64.pkg.tar.zst; /downloads serves
# andvari-<ver>-x86_64.pkg.tar.zst. Same rename-by-convention, same reason to PROVE it here.
$preArch    = Get-RequiredMember -Node $spec.Json -Name 'linuxArch' -Where 'release spec'
$prePkgUrl  = [string](Get-RequiredMember -Node $preArch -Name 'url'    -Where 'release spec .linuxArch')
$prePkgSha  = ([string](Get-RequiredMember -Node $preArch -Name 'sha256' -Where 'release spec .linuxArch')).ToLowerInvariant()
if ($prePkgUrl -notmatch '^/downloads/[A-Za-z0-9._-]+$') { Die "release spec linuxArch.url '$prePkgUrl' is not a /downloads/<file> path" }
if ($prePkgSha -notmatch '^[0-9a-f]{64}$') { Die 'release spec .linuxArch.sha256 is not a 64-char hex digest' }
$servedPkgPath = Get-FileFromUrl -Url "$BaseUrl$prePkgUrl" -What 'served linux Arch package'
$servedPkgSha  = Get-Sha256Lower -Path $servedPkgPath
Remove-Item -LiteralPath $servedPkgPath -Force -ErrorAction SilentlyContinue
if ($servedPkgSha -ne $prePkgSha) {
    Die "the Arch package served at $BaseUrl$prePkgUrl hashes to $servedPkgSha but the release spec says $prePkgSha - the rename/upload step published different bytes than the spec hashed. Re-upload the package (or regenerate + republish the spec on the build host), then re-run."
}
Write-Ok "served Arch package $prePkgUrl hashes to the spec's sha256 - rename/upload agreement proven"

# --- update-signer jar: deleted and rebuilt from THIS tree on every real run (A14 review 3) -------
# It is the program handed the key's path. A jar an earlier build left in build\libs (another
# commit, another branch, anything else that wrote there) is not provably -Commit's, and reusing it
# made the reviewed diff describe the tree but not necessarily the signer that ran. So a real run
# deletes it and builds it here, from the checked-out tree, before the MSI build (a build failure
# still costs seconds, not a multi-minute MSI build); a dry run runs no jar it did not build, so it
# also skips the live manifest's signature check below, which the real run makes before the MSI.
$SignerJar = Join-Path $RepoRoot 'tools\update-signer\build\libs\andvari-update-signer.jar'
if ($DryRun) {
    Write-Would "delete and rebuild the update-signer from this tree: gradlew.bat :tools:update-signer:shadowJar"
}
elseif ($MsiOnly) {
    Write-Info '-MsiOnly: no update-signer is built and the live manifest signature is checked in run C'
}
else {
    if (Test-Path -LiteralPath $SignerJar) {
        Remove-Item -LiteralPath $SignerJar -Force
        Write-Info 'removed the update-signer jar an earlier build left'
    }
    Write-Info 'building the update-signer from this tree (gradlew :tools:update-signer:shadowJar)'
    Write-Info 'this build leaves out the Android app (-PandvariNoAndroid=true)'
    Push-Location $RepoRoot
    try { Invoke-Native -Exe (Join-Path $RepoRoot 'gradlew.bat') -Arguments @(':tools:update-signer:shadowJar', '--console=plain', '-PandvariNoAndroid=true') -What 'gradle :tools:update-signer:shadowJar' | Out-Null }
    finally { Pop-Location }
    if (-not (Test-Path -LiteralPath $SignerJar -PathType Leaf)) { Die "the update-signer build produced no jar at $SignerJar" }
    Write-Ok "update-signer built from this tree: $SignerJar"
}

# --- the signing base must itself be signed ------------------------------------------------------
# The live manifest is about to become the BASE of the next signed manifest: every field outside
# $ReplaceablePaths is carried into it verbatim, and step 5 puts the household signature over the
# result. Verify the live manifest's own signature against the SAME pinned key the fielded clients
# check, so this ceremony can never launder tampered or wrong-origin content into a fresh
# signature. (Staleness is a separate risk - seq and the cache-buster handle that.)
if ($AllowUnsignedBase) {
    Write-Warn2 '-AllowUnsignedBase: SKIPPING signature verification of the live manifest.'
    Write-Warn2 'the SIGNING BASE is unverified - every carried-over field is being taken on trust.'
    Write-Warn2 'this switch is for the first-ever release or a knowingly-broken channel ONLY.'
}
elseif ($DryRun) {
    # A dry run builds no signer and runs none it did not build (above).
    Write-Would 'verify the live manifest signature against the pinned key, with the update-signer this run builds'
}
elseif ($MsiOnly) {
    # Run A signs nothing; run C checks the base before it signs.
}
else {
    $baseVer = Invoke-Native -Exe $JavaExe -What 'update-signer verify (live manifest)' -Capture -AllowFailure -Arguments @(
        '-jar', $SignerJar, 'verify', $live.TempPath, $LiveSigPath, $PinnedPubKey
    )
    if ($baseVer.ExitCode -ne 0 -or $baseVer.Output -notmatch 'OK: signature valid') {
        $baseVer.Output -split "`n" | Where-Object { $_.Trim() } | ForEach-Object { Write-Host "     | $_" }
        Die "the LIVE manifest's signature does NOT verify against the pinned key - refusing to use it as the signing base. Investigate the channel before anything else; if this is a genuine bootstrap, re-run with -AllowUnsignedBase, deliberately."
    }
    Write-Ok 'live manifest signature verifies against the pinned key - safe to use as the base'
}

# --- paths --------------------------------------------------------------------------------------
if (-not $OutDir) { $OutDir = Join-Path $RepoRoot "dist\release-bundle-$Version" }
$MsiName      = "andvari-$Version.msi"
$MsiBuilt     = Join-Path $RepoRoot "dist\$MsiName"
$BundleMsi    = Join-Path $OutDir $MsiName
$BundleMan    = Join-Path $OutDir 'manifest.json'
$BundleSig    = Join-Path $OutDir 'manifest.json.sig'
$BundleSigTmp = Join-Path $OutDir 'manifest.json.sig.partial'
$BundleMeta   = Join-Path $OutDir 'bundle.json'
$BundleSpec   = Join-Path $OutDir 'release-spec.json'

# ======================================================================== 2. MSI ================

$msiSha  = ('0' * 64)
$msiSize = 0
$msiIsReal = $false
$msiSignedBy = 'household'
$msiRecordSha = $null

if ($SignedMsi) {
    Write-Step 'Check the publicly signed MSI against run A'
    $signed = Invoke-SignedMsiChecks -Source $SignedMsi -Version $Version -Commit $Commit -ExpectedSubjectSha256 $env:ANDVARI_MSI_SIGNER_SUBJECT_SHA256
    $MsiBuilt     = $signed.Path
    $msiSha       = $signed.Sha256
    $msiSize      = $signed.Size
    $msiIsReal    = $true
    $msiSignedBy  = 'public'
    $msiRecordSha = $signed.RecordSha256
    Write-Ok "the same installer as run A (content digest $($signed.ContentDigest))"
    Write-Ok 'one Authenticode signature, Valid, RFC 3161 timestamped, chained to the pinned public root, signer subject as expected'
    Write-Ok "$MsiName  sha256 $msiSha  ($msiSize bytes) - these final bytes go into windows.sha256"
}
elseif ($MsiOnly) { Write-Step 'Build the Windows MSI (unsigned, for the public signature)' }
else { Write-Step 'Build and Authenticode-sign the Windows MSI' }

if ($SignedMsi) { }
elseif ($DryRun) {
    Write-Would "run scripts\build-windows.ps1 (gradlew :app-desktop:packageMsi) -> dist\$MsiName"
    Write-Would "Authenticode-sign it (cert '$CertSubjectPattern', SHA256, RFC-3161 $TimestampUrl)"
    Write-Would "verify with: signtool verify /pa /v dist\$MsiName"
    if (Test-Path -LiteralPath $MsiBuilt -PathType Leaf) {
        $msiSha  = Get-Sha256Lower -Path $MsiBuilt
        $msiSize = (Get-Item -LiteralPath $MsiBuilt).Length
        $msiIsReal = $true
        Write-Info "an MSI from a previous run exists; using its sha256 for the preview: $msiSha"
    }
    else {
        Write-Warn2 "no dist\$MsiName on disk - the preview below uses a PLACEHOLDER windows.sha256"
    }
}
else {
    # --- no stale inputs. build-windows.ps1 selects its MSI with a wildcard (first match), so an
    # MSI left over from an EARLIER build could be picked up, signed, hashed into the manifest and
    # shipped as this release. Delete the target and every intermediate MSI up front - after this,
    # the only way step 2 can succeed is with an MSI this very run produced.
    $MsiWorkDir = Join-Path $RepoRoot 'app-desktop\build\compose\binaries\main\msi'
    if (Test-Path -LiteralPath $MsiBuilt) {
        Remove-Item -LiteralPath $MsiBuilt -Force
        Write-Info "removed stale dist\$MsiName from an earlier run"
    }
    if (Test-Path -LiteralPath $MsiWorkDir) {
        $staleMsis = @(Get-ChildItem -LiteralPath $MsiWorkDir -Filter '*.msi')
        if ($staleMsis.Count) {
            $staleMsis | Remove-Item -Force
            Write-Info "removed $($staleMsis.Count) stale intermediate MSI(s) from the compose build dir"
        }
    }

    # build-windows.ps1 does its own Set-Location; bracket it so our paths stay valid afterwards.
    Push-Location $RepoRoot
    try { & (Join-Path $RepoRoot 'scripts\build-windows.ps1') }
    finally { Pop-Location }

    # The intermediate dir was empty going in, so exactly ONE msi there proves the wildcard pick
    # was unambiguous and freshly built. Zero means the build silently produced nothing; more than
    # one means the pick is a guess - refuse either way.
    $builtMsis = @()
    if (Test-Path -LiteralPath $MsiWorkDir) { $builtMsis = @(Get-ChildItem -LiteralPath $MsiWorkDir -Filter '*.msi') }
    if ($builtMsis.Count -ne 1) {
        Die "expected exactly 1 MSI in the compose build dir after packageMsi, found $($builtMsis.Count) - refusing to guess which artifact is this release"
    }
    if (-not (Test-Path -LiteralPath $MsiBuilt -PathType Leaf)) { Die "build-windows.ps1 did not produce dist\$MsiName" }

    # And the MSI itself must claim the version being released - its filename proves nothing.
    $msiProductVersion = Get-MsiProductVersion -Path $MsiBuilt
    if ($msiProductVersion -ne $Version) {
        Die "the built MSI's embedded ProductVersion is '$msiProductVersion' but -Version is $Version - a stale or wrong artifact was about to be signed"
    }
    Write-Ok "MSI embedded ProductVersion $msiProductVersion matches -Version"

    if ($MsiOnly) {
        $rec = Write-MsiRecord -MsiPath $MsiBuilt -Version $Version -Commit $CommitPin
        Write-Ok "recorded the unsigned MSI's content (digest $($rec.Digest)) at $($rec.Path)"
        $handDir = Join-Path $RepoRoot "dist\msi-only-$Version"
        if (-not (Test-Path -LiteralPath $handDir)) { New-Item -ItemType Directory -Path $handDir -Force | Out-Null }
        $handMsi = Join-Path $handDir "andvari-$Version-unsigned.msi"
        Copy-Item -LiteralPath $MsiBuilt -Destination $handMsi -Force
        Write-Ok "unsigned MSI for the public signature: $handMsi  sha256 $(Get-Sha256Lower -Path $handMsi)"
        Write-Host ''
        Write-Host '   Next: the build host signs it with public-release-sign, then run C here:'
        Write-Host "     signandvari $Version -Commit $CommitPin -SignedMsi <the signed MSI, a path or user@host:path>"
        Write-Host ''
        Write-Host "run A complete - version $Version; nothing was signed and no manifest was built." -ForegroundColor Green
        exit 0
    }

    # --- pick the household code-signing cert ---------------------------------------------------
    # -CodeSigningCert filters to certs with the code-signing EKU *and* a usable private key, which
    # is what we want; fall back to a subject match so a cert minted without an explicit EKU (which
    # still signs fine) does not stall the ceremony.
    $certs = @(Get-ChildItem -Path Cert:\CurrentUser\My -CodeSigningCert |
               Where-Object { $_.Subject -match $CertSubjectPattern })
    if ($certs.Count -eq 0) {
        $certs = @(Get-ChildItem -Path Cert:\CurrentUser\My |
                   Where-Object { $_.Subject -match $CertSubjectPattern -and $_.HasPrivateKey })
        if ($certs.Count -gt 0) { Write-Warn2 'cert matched by subject only (no code-signing EKU advertised)' }
    }
    $certs = @($certs | Where-Object { $_.NotAfter -gt (Get-Date) })
    if ($certs.Count -eq 0) { Die "no unexpired signing cert with a private key matching '$CertSubjectPattern' in Cert:\CurrentUser\My" }
    if ($certs.Count -gt 1) {
        $certs | ForEach-Object { Write-Info "candidate $($_.Thumbprint)  expires $($_.NotAfter.ToString('yyyy-MM-dd'))" }
        Die "$($certs.Count) certs match '$CertSubjectPattern' - remove the stale one from Cert:\CurrentUser\My"
    }
    $cert = $certs[0]
    Write-Ok "cert $($cert.Thumbprint) (expires $($cert.NotAfter.ToString('yyyy-MM-dd')))"

    Write-Info 'Authenticode-signing the MSI...'
    Invoke-Native -Exe $SignTool -What 'signtool sign' -Arguments @(
        'sign',
        '/sha1', $cert.Thumbprint,
        '/fd',   'SHA256',
        '/tr',   $TimestampUrl,
        '/td',   'SHA256',
        $MsiBuilt
    ) | Out-Null

    # --- verify. An unsigned MSI has shipped before; this is the gate that stops it. -------------
    # signtool verify /pa walks the chain to a trusted root. The household cert is self-signed, so
    # on a box where it was never imported into Trusted Root this legitimately fails while the
    # signature itself is perfectly good. So: run it and show the output, but make the hard gate
    # the two facts that actually matter - a signature exists, it is OURS, and it is timestamped.
    $verify = Invoke-Native -Exe $SignTool -Arguments @('verify', '/pa', '/v', $MsiBuilt) -What 'signtool verify' -Capture -AllowFailure
    $verify.Output -split "`n" | Where-Object { $_.Trim() } | ForEach-Object { Write-Host "     | $_" }

    $auth = Get-AuthenticodeSignature -LiteralPath $MsiBuilt
    if ($auth.Status -eq 'NotSigned' -or $null -eq $auth.SignerCertificate) {
        Die "the MSI is NOT signed after signtool sign (status $($auth.Status))"
    }
    if ($auth.SignerCertificate.Thumbprint -ne $cert.Thumbprint) {
        Die "the MSI is signed by $($auth.SignerCertificate.Thumbprint), not the household cert $($cert.Thumbprint)"
    }
    if ($null -eq $auth.TimeStamperCertificate) {
        Die 'the MSI signature carries no RFC-3161 timestamp - it would stop validating the day the cert expires; re-run when the timestamp server is reachable'
    }
    if ($verify.ExitCode -ne 0 -or $auth.Status -ne 'Valid') {
        Write-Warn2 "signature present, by the household cert, timestamped - but chain status is '$($auth.Status)' (signtool exit $($verify.ExitCode))."
        Write-Warn2 'expected on a box where the self-signed household cert is not in Trusted Root. NOT a signing failure.'
    }
    else {
        Write-Ok 'signature valid and chain-trusted on this machine'
    }

    $msiSha  = Get-Sha256Lower -Path $MsiBuilt
    $msiSize = (Get-Item -LiteralPath $MsiBuilt).Length
    $msiIsReal = $true
    Write-Ok "$MsiName  sha256 $msiSha  ($msiSize bytes)"
}

# ======================================================================== 3. SEQ + SPEC =========

Write-Step 'Manifest inputs: seq arithmetic and release-spec validation'

$liveJson = $live.Json
foreach ($k in @('seq', 'signedAt', 'linux', 'browserExtension', 'windows')) {
    if (-not (Test-JsonMember -Node $liveJson -Name $k)) { Die "live manifest has no '$k' - refusing to guess its shape" }
}
if ($liveJson.seq -isnot [int] -and $liveJson.seq -isnot [long]) { Die "live manifest seq is not an integer (got '$($liveJson.seq)')" }

$liveSeq = [long]$liveJson.seq
if ($liveSeq -lt 1) { Die "live manifest seq is $liveSeq - below the core MIN_SEQ floor of 1; something is wrong upstream" }
$newSeq = $liveSeq + 1
Write-Ok "seq $liveSeq (live) -> $newSeq (new)"

# --- validate the spec's fields ------------------------------------------------------------------
$specLinux = Get-RequiredMember -Node $spec.Json -Name 'linux'            -Where 'release spec'
$specArch  = Get-RequiredMember -Node $spec.Json -Name 'linuxArch'        -Where 'release spec'
$specExt   = Get-RequiredMember -Node $spec.Json -Name 'browserExtension' -Where 'release spec'

$linuxVersion = [string](Get-RequiredMember -Node $specLinux -Name 'version' -Where 'release spec .linux')
$linuxUrl     = [string](Get-RequiredMember -Node $specLinux -Name 'url'     -Where 'release spec .linux')
$linuxSha     = ([string](Get-RequiredMember -Node $specLinux -Name 'sha256' -Where 'release spec .linux')).ToLowerInvariant()
$archVersion  = [string](Get-RequiredMember -Node $specArch -Name 'version'  -Where 'release spec .linuxArch')
$archUrl      = [string](Get-RequiredMember -Node $specArch -Name 'url'      -Where 'release spec .linuxArch')
$archSha      = ([string](Get-RequiredMember -Node $specArch -Name 'sha256'  -Where 'release spec .linuxArch')).ToLowerInvariant()
$extVersion   = [string](Get-RequiredMember -Node $specExt -Name 'version'    -Where 'release spec .browserExtension')
$extChromeUrl = [string](Get-RequiredMember -Node $specExt -Name 'chromeUrl'  -Where 'release spec .browserExtension')
$extFirefoxUrl= [string](Get-RequiredMember -Node $specExt -Name 'firefoxUrl' -Where 'release spec .browserExtension')

# linux and windows share the fleet version; the extension versions independently.
if ($linuxVersion -ne $Version) { Die "release spec .linux.version is $linuxVersion but -Version is $Version" }
if ($archVersion -ne $Version) { Die "release spec .linuxArch.version is $archVersion but -Version is $Version" }
if ($extVersion -notmatch '^\d+\.\d+\.\d+$') { Die "release spec .browserExtension.version '$extVersion' is not X.Y.Z" }
if ($linuxSha -notmatch '^[0-9a-f]{64}$') { Die "release spec .linux.sha256 is not a 64-char hex digest" }
if ($archSha -notmatch '^[0-9a-f]{64}$') { Die "release spec .linuxArch.sha256 is not a 64-char hex digest" }
foreach ($pair in @(@('linux.url', $linuxUrl), @('linuxArch.url', $archUrl), @('browserExtension.chromeUrl', $extChromeUrl), @('browserExtension.firefoxUrl', $extFirefoxUrl))) {
    if ($pair[1] -notmatch '^/downloads/[A-Za-z0-9._-]+$') { Die "release spec $($pair[0]) '$($pair[1])' is not a /downloads/<file> path" }
}
# The spec may also carry a windows block; it is IGNORED. The only authoritative source for the
# MSI's checksum is the MSI this script just built and signed.
if (Test-JsonMember -Node $spec.Json -Name 'windows') { Write-Info 'release spec has a windows block - ignored; the locally built MSI is authoritative' }
# Likewise .artifacts (local build paths + extension checksums) is advisory operator detail; the
# manifest has no sha256 for the extension entries and nothing from it is spliced.

# The spec DOES carry chromeStoreUrl, but the store listing is not a per-release artifact and this
# ceremony must leave it byte-identical to what is live. Preflight already refused to run unless
# the spec and the live manifest agree on it, so keeping the live value here is keeping BOTH.

Write-Ok "linux   $linuxVersion  $linuxUrl"
Write-Ok "linux   sha256 $linuxSha"
Write-Ok "arch    $archVersion  $archUrl"
Write-Ok "arch    sha256 $archSha"
Write-Ok "ext     $extVersion  $extChromeUrl / $extFirefoxUrl"
Write-Ok "windows $Version  /downloads/$MsiName  sha256 $msiSha$(if (-not $msiIsReal) { '  (PLACEHOLDER)' })"

# ======================================================================== 4. ASSEMBLE ===========

Write-Step 'Assemble the new manifest (live manifest as the base)'

# Two independent parses of the SAME fetched bytes: one pristine reference to diff against, one to
# mutate. Mutating in place preserves key order and every field this ceremony does not own.
$baseObj = $live.Text | ConvertFrom-Json
$newObj  = $live.Text | ConvertFrom-Json

# ConvertFrom-Json turned every ISO-8601-looking string into a [DateTime]. signedAt is ours and is
# overwritten below, so its round trip is harmless. Any OTHER date-typed field would be re-emitted
# from a parsed DateTime rather than carried across verbatim, which could quietly change its text -
# unacceptable for a field we are supposed to leave alone. Refuse rather than reformat.
$datePaths = @(Get-JsonDateTimePaths -Node $baseObj | Where-Object { $ReplaceablePaths -notcontains $_ })
if ($datePaths.Count) {
    Die "live manifest has date-like value(s) at $($datePaths -join ', ') that this ceremony does not own; re-emitting them could change their formatting. Update the script before releasing."
}

$signedAt = [DateTime]::UtcNow.ToString("yyyy-MM-dd'T'HH:mm:ss'Z'", [cultureinfo]::InvariantCulture)

$newObj.seq                           = $newSeq
$newObj.signedAt                      = $signedAt
$newObj.linux.version                 = $linuxVersion
$newObj.linux.url                     = $linuxUrl
$newObj.linux.sha256                  = $linuxSha
# linuxArch: replaced in place once the live manifest carries it; ADDED by the first release that
# ships the Arch package. That addition is the only "new key" step 4's diff admits, and it admits
# exactly these three leaves - the live manifest is otherwise still the base, byte for byte.
$liveHadArch = Test-JsonMember -Node $baseObj -Name 'linuxArch'
if ($liveHadArch) {
    $newObj.linuxArch.version         = $archVersion
    $newObj.linuxArch.url             = $archUrl
    $newObj.linuxArch.sha256          = $archSha
}
else {
    Write-Warn2 'the live manifest has no linuxArch entry - this release INTRODUCES it (appended after the existing keys; every existing key is carried over untouched)'
    $archNode = [pscustomobject][ordered]@{ version = $archVersion; url = $archUrl; sha256 = $archSha }
    $newObj | Add-Member -MemberType NoteProperty -Name 'linuxArch' -Value $archNode
}
$newObj.browserExtension.version      = $extVersion
$newObj.browserExtension.chromeUrl    = $extChromeUrl
$newObj.browserExtension.firefoxUrl   = $extFirefoxUrl
$newObj.windows.version               = $Version
$newObj.windows.url                   = "/downloads/$MsiName"
$newObj.windows.sha256                = $msiSha
# browserExtension.chromeStoreUrl is deliberately NOT assigned - no build produces it and the store
# listing does not move per release. The assertion below proves it survived.

$manifestText = (ConvertTo-ManifestJson -Node $newObj) + "`n"

# --- prove the emitter did what we meant --------------------------------------------------------
# Re-parse the exact text that will be signed and diff it, leaf by leaf, against the live manifest.
# Any changed path outside $ReplaceablePaths, or any added/removed key, aborts the ceremony.
$roundTrip = $manifestText | ConvertFrom-Json
$baseLeaves = Get-JsonLeafMap -Node $baseObj
$newLeaves  = Get-JsonLeafMap -Node $roundTrip

$added   = @($newLeaves.Keys  | Where-Object { -not $baseLeaves.ContainsKey($_) })
$removed = @($baseLeaves.Keys | Where-Object { -not $newLeaves.ContainsKey($_) })
# The one admitted addition: the three linuxArch leaves, and only on the release that introduces
# the entry (a live manifest that already has it must not grow a fourth leaf under it either).
if (-not $liveHadArch) {
    $archIntroduced = @('linuxArch.version', 'linuxArch.url', 'linuxArch.sha256')
    $added = @($added | Where-Object { $archIntroduced -notcontains $_ })
}
if ($added.Count)   { Die "assembled manifest ADDS key(s) the live manifest does not have: $($added -join ', ')" }
if ($removed.Count) { Die "assembled manifest DROPS key(s) present in the live manifest: $($removed -join ', ')" }

$changed = @($baseLeaves.Keys | Where-Object { $baseLeaves[$_] -ne $newLeaves[$_] } | Sort-Object)
$illegal = @($changed | Where-Object { $ReplaceablePaths -notcontains $_ })
if ($illegal.Count) { Die "assembled manifest changed field(s) this ceremony does not own: $($illegal -join ', ')" }

# And that each field we do own carries the value we intended.
$expected = @{
    'seq'                          = [string]$newSeq
    'signedAt'                     = $signedAt
    'linux.version'                = $linuxVersion
    'linux.url'                    = $linuxUrl
    'linux.sha256'                 = $linuxSha
    'linuxArch.version'            = $archVersion
    'linuxArch.url'                = $archUrl
    'linuxArch.sha256'             = $archSha
    'browserExtension.version'     = $extVersion
    'browserExtension.chromeUrl'   = $extChromeUrl
    'browserExtension.firefoxUrl'  = $extFirefoxUrl
    'windows.version'              = $Version
    'windows.url'                  = "/downloads/$MsiName"
    'windows.sha256'               = $msiSha
}
foreach ($path in $expected.Keys) {
    if (-not $newLeaves.ContainsKey($path)) { Die "assembled manifest is missing '$path'" }
    if ($newLeaves[$path] -ne $expected[$path]) {
        Die "assembled manifest '$path' is '$($newLeaves[$path])' but should be '$($expected[$path])'"
    }
}

Write-Ok "changed: $($changed -join ', ')"
Write-Ok "carried over untouched: $(@($baseLeaves.Keys | Where-Object { $changed -notcontains $_ } | Sort-Object) -join ', ')"
Write-Host ''
Write-Host '   ---------------- manifest.json (exact bytes to be signed) ----------------'
$manifestText.TrimEnd("`n") -split "`n" | ForEach-Object { Write-Host "   $_" }
Write-Host '   -------------------------------------------------------------------------'

if ($DryRun) {
    Write-Step 'Sign + emit - SKIPPED (-DryRun)'
    Write-Would "write $BundleMan and sign it with the key at $KeyPathDisplay"
    Write-Would "verify the signature against the pinned public key $PinnedPubKey"
    Write-Would "emit the bundle to $OutDir incl. the exact release-spec bytes consumed (manifest.json.sig written LAST)"
    if (-not $msiIsReal) { Write-Warn2 'the preview above is NOT signable as-is: windows.sha256 is a placeholder until the MSI is built.' }
    Write-Host ''
    Write-Host 'dry run complete - nothing was signed and nothing was written.' -ForegroundColor Cyan
    Remove-SignedMsiWork
    exit 0
}

# ======================================================================== 5. SIGN ===============

Write-Step 'Sign the manifest and verify against the pinned public key'

# Clean the bundle dir. Order matters: the .sig (and any leftover .partial) go FIRST, so a run that
# dies from here on can never leave a directory that the watcher reads as a complete bundle. This is
# also what makes a re-run after a failure safe - nothing here is append-only or seq-consuming.
if (-not (Test-Path -LiteralPath $OutDir)) { New-Item -ItemType Directory -Path $OutDir -Force | Out-Null }
foreach ($stale in @($BundleSig, $BundleSigTmp, $BundleMeta, $BundleSpec, $BundleMan, $BundleMsi)) {
    if (Test-Path -LiteralPath $stale) { Remove-Item -LiteralPath $stale -Force }
}

# Write the manifest ONCE, here. From this point the file is read-only by convention: the signature
# below is over these exact bytes, so a reformat, a re-serialization or even a line-ending fix
# invalidates it silently.
Write-Utf8NoBom -Path $BundleMan -Text $manifestText
$manifestSha = Get-Sha256Lower -Path $BundleMan
Write-Ok "manifest.json written ($((Get-Item -LiteralPath $BundleMan).Length) bytes, sha256 $manifestSha)"

Write-Info "signing with the key at $KeyPathDisplay (path only - this script never reads it)"
Invoke-Native -Exe $JavaExe -What 'update-signer sign' -Arguments @(
    '-jar', $SignerJar, 'sign', $BundleMan, '--key', $KeyPath, '--out', $BundleSigTmp
) | Out-Null
if (-not (Test-Path -LiteralPath $BundleSigTmp -PathType Leaf)) { Die 'update-signer reported success but produced no signature file' }

# The signer self-verifies before writing; this is the independent check that the signature matches
# the key the FIELDED CLIENTS pin, not merely the key that happened to be on disk. Positional args.
$ver = Invoke-Native -Exe $JavaExe -What 'update-signer verify' -Capture -Arguments @(
    '-jar', $SignerJar, 'verify', $BundleMan, $BundleSigTmp, $PinnedPubKey
)
if ($ver.Output -notmatch 'OK: signature valid') {
    Die "update-signer verify did not confirm the signature: $($ver.Output)"
}
Write-Ok "signature verifies against the pinned key $PinnedPubKey"

# Post-signature tripwire: confirm nothing touched manifest.json between signing and now.
if ((Get-Sha256Lower -Path $BundleMan) -ne $manifestSha) { Die 'manifest.json changed after it was signed - the signature is void' }

# ======================================================================== 6. BUNDLE =============

Write-Step 'Emit the bundle'

Copy-Item -LiteralPath $MsiBuilt -Destination $BundleMsi -Force
if ((Get-Sha256Lower -Path $BundleMsi) -ne $msiSha) { Die 'the MSI copied into the bundle does not match the one that was signed' }
Remove-SignedMsiWork

# The EXACT release-spec bytes this ceremony consumed. The receiving watcher holds its own
# authoritative copy of the spec and byte-compares this one against it, so a run that somehow saw
# a different spec (stale edge, tamper, wrong channel) is caught there - before publication, not
# on the clients.
[System.IO.File]::WriteAllBytes($BundleSpec, [System.IO.File]::ReadAllBytes($spec.TempPath))
Write-Ok 'release-spec.json (exact consumed bytes) written into the bundle'

$sigSha  = Get-Sha256Lower -Path $BundleSigTmp
$sigSize = (Get-Item -LiteralPath $BundleSigTmp).Length

# The tree must not have moved under the build (a gradle task, a hook): HEAD is still the pin.
$headEnd = (Invoke-Native -Exe 'git' -Arguments @('-C', $RepoRoot, 'rev-parse', 'HEAD') -What 'git rev-parse HEAD' -Capture).Output.Trim()
if ($headEnd.ToLowerInvariant() -ne $CommitPin) { Die "HEAD moved to $headEnd during the ceremony; -Commit is $CommitPin - refusing to write the bundle" }

# bundle.json is metadata for the receiving watcher, not signed material - ConvertTo-Json is fine
# here (unlike the manifest, whose exact bytes are load-bearing).
$meta = [pscustomobject][ordered]@{
    version   = $Version
    seq       = $newSeq
    ref       = $Ref
    commit    = $CommitPin
    # Which signature the MSI carries, and for the public one the SHA-256 of run A's record it
    # was proven against.
    msiSignedBy     = $msiSignedBy
    msiRecordSha256 = $msiRecordSha
    createdAt = [DateTime]::UtcNow.ToString("yyyy-MM-dd'T'HH:mm:ss'Z'", [cultureinfo]::InvariantCulture)
    files     = @(
        [pscustomobject][ordered]@{ name = $MsiName;             sha256 = $msiSha;      size = $msiSize }
        [pscustomobject][ordered]@{ name = 'manifest.json';      sha256 = $manifestSha; size = (Get-Item -LiteralPath $BundleMan).Length }
        [pscustomobject][ordered]@{ name = 'release-spec.json';  sha256 = (Get-Sha256Lower -Path $BundleSpec); size = (Get-Item -LiteralPath $BundleSpec).Length }
        [pscustomobject][ordered]@{ name = 'manifest.json.sig';  sha256 = $sigSha;      size = $sigSize }
    )
}
Write-Utf8NoBom -Path $BundleMeta -Text (($meta | ConvertTo-Json -Depth 6) + "`n")
Write-Ok "bundle.json written"

# THE COMPLETION SIGNAL, LAST. A rename within the same directory is atomic, so the watcher sees
# either no signature or the whole signature - never a partial one.
Move-Item -LiteralPath $BundleSigTmp -Destination $BundleSig -Force
Write-Ok "manifest.json.sig written LAST (completion signal)"

Write-Host ''
Write-Host "   bundle: $OutDir" -ForegroundColor Green
foreach ($f in @($MsiName, 'manifest.json', 'release-spec.json', 'bundle.json', 'manifest.json.sig')) {
    $p = Join-Path $OutDir $f
    Write-Host ("     {0,-28} {1,12} bytes  {2}" -f $f, (Get-Item -LiteralPath $p).Length, (Get-Sha256Lower -Path $p))
}

# ======================================================================== 7. HANDOVER ===========

Write-Step 'Next step - deliver the bundle'

$target = if ($DropTarget) { $DropTarget } else { '<user>@<build-host>:~/andvari-release-drop' }
Write-Host ''
Write-Host '   Copy the files INDIVIDUALLY, in this order. Copying the directory in one command'
Write-Host '   gives no ordering guarantee, and the watcher publishes as soon as the .sig lands.'
Write-Host ''
foreach ($f in @($MsiName, 'manifest.json', 'release-spec.json', 'bundle.json')) {
    Write-Host ("     scp `"{0}`" {1}/" -f (Join-Path $OutDir $f), $target)
}
Write-Host ("     scp `"{0}`" {1}/    # LAST - completion signal" -f $BundleSig, $target)
if (-not $DropTarget) {
    Write-Host ''
    Write-Host '   (set -DropTarget or $env:ANDVARI_RELEASE_DROP to have the real destination printed here)'
}
Write-Host ''
Write-Host "   The build host verifies the signature against the pinned key before publishing, then"
Write-Host "   puts manifest.json and manifest.json.sig on the server TOGETHER. Do not publish from"
Write-Host "   this machine."
Write-Host ''
Write-Host "release ceremony complete - version $Version, seq $newSeq." -ForegroundColor Green
