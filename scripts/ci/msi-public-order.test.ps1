# The public MSI order in the signing box's release ceremony: run A records the unsigned installer and signs
# nothing, run C takes the publicly signed MSI only when it is run A's installer with one valid public
# signature, and hands back the FINAL file's bytes for windows.sha256.
#
#   pwsh -NoProfile -File scripts/ci/msi-public-order.test.ps1
#
# The ceremony's functions are loaded from the script by the PowerShell parser (the script's body needs
# Windows and is not run). The installers are real compound files written here; the signature stream holds
# a real PKCS#7 signature made with a throwaway certificate. Only the Windows calls are stand-ins:
# Get-MsiProductVersion (Windows Installer COM) and, inside Get-MsiSignatureFacts, Get-AuthenticodeSignature
# and the machine's chain; the signature count and the RFC 3161 attribute are read from the real stream.
#
# The ceremony is the one script in scripts/ that defines Invoke-SignedMsiChecks. CEREMONY_SCRIPT=<path>
# points it at another copy instead (used to show the cases failing against the script before the public
# order). MSI_ORDER_TEST_DIR=<dir> is the work folder and is left in place; without it a new temporary
# folder is used and removed at the end.
$ErrorActionPreference = 'Stop'
Set-StrictMode -Off

if ($env:CEREMONY_SCRIPT) { $Script = $env:CEREMONY_SCRIPT }
else {
    $found = @(Get-ChildItem -LiteralPath (Join-Path $PSScriptRoot '..') -Filter '*.ps1' |
               Where-Object { (Get-Content -Raw -LiteralPath $_.FullName) -match '(?m)^function Invoke-SignedMsiChecks\b' })
    if ($found.Count -ne 1) { Write-Output "FAIL expected one script in scripts/ defining Invoke-SignedMsiChecks, found $($found.Count)"; exit 1 }
    $Script = $found[0].FullName
}
$OwnDir = -not $env:MSI_ORDER_TEST_DIR
$W = if ($OwnDir) { Join-Path ([System.IO.Path]::GetTempPath()) ('msi-order-' + [Guid]::NewGuid().ToString('N')) } else { $env:MSI_ORDER_TEST_DIR }
New-Item -ItemType Directory -Path $W -Force | Out-Null
$env:TMPDIR = $W
$env:LOCALAPPDATA = Join-Path $W 'localappdata'

# --- load the ceremony's functions and the constants they read ------------------------------------------
$errs = $null; $toks = $null
$ast = [System.Management.Automation.Language.Parser]::ParseFile((Resolve-Path $Script).Path, [ref]$toks, [ref]$errs)
foreach ($st in $ast.EndBlock.Statements) {
    $isFn = $st -is [System.Management.Automation.Language.FunctionDefinitionAst]
    $isConst = $st -is [System.Management.Automation.Language.AssignmentStatementAst] -and
               $st.Left.Extent.Text -in @('$MsiSignatureStreams', '$CfbEndOfChain', '$CfbFreeSect', '$PublicMsiRootSha256')
    if ($isFn -or $isConst) { . ([scriptblock]::Create($st.Extent.Text)) }
}
function Write-Host { param([Parameter(ValueFromRemainingArguments = $true)]$Rest) }

# --- stand-ins for the Windows-only calls -----------------------------------------------------------------
$script:PV = '9.9.9'
$script:F = $null
function Get-MsiProductVersion { param([string]$Path) return $script:PV }
function Get-MsiSignatureFacts {
    param([string]$Path, $Content)
    $c = Get-AuthenticodeSignatureCount -Pkcs7 $Content.Signature
    return [pscustomobject]@{
        Status = $script:F.Status; Signatures = $c.Count; Rfc3161 = $c.Rfc3161
        TimeStamped = $script:F.TimeStamped; RootSha256 = $script:F.Root; LeafSubjectSha256 = $script:F.Leaf
        ChainOk = $script:F.ChainOk
    }
}

# --- a compound file writer (version 3, 512-byte sectors; streams under 4096 bytes in the mini stream) -----
function Set-U32 { param([byte[]]$B, [long]$Off, [uint32]$V) [Buffer]::BlockCopy([BitConverter]::GetBytes($V), 0, $B, [int]$Off, 4) }
function New-Node { param([string]$Name, [byte[]]$Data, $Children) [pscustomobject]@{ Name = $Name; Data = $Data; Children = @($Children) } }
function New-Cfb {
    param([string]$Path, $Root, [switch]$Reverse)
    $END = [uint32]4294967294; $FREE = [uint32]4294967295
    $flat = New-Object System.Collections.ArrayList
    $q = New-Object System.Collections.Queue
    [void]$flat.Add([pscustomobject]@{ Node = $Root; Type = 5; Kids = @() }); $q.Enqueue(0)
    while ($q.Count) {
        $i = $q.Dequeue(); $kids = @($flat[$i].Node.Children | Where-Object { $_ }); if ($Reverse) { [array]::Reverse($kids) }
        $ids = @()
        foreach ($k in $kids) {
            $t = if ($null -eq $k.Data) { 1 } else { 2 }
            $ids += $flat.Count; [void]$flat.Add([pscustomobject]@{ Node = $k; Type = $t; Kids = @() })
            if ($t -eq 1) { $q.Enqueue($flat.Count - 1) }
        }
        $flat[$i].Kids = $ids
    }
    $small = @($flat | Where-Object { $_.Type -eq 2 -and $_.Node.Data.Length -lt 4096 })
    $big = @($flat | Where-Object { $_.Type -eq 2 -and $_.Node.Data.Length -ge 4096 })
    $nMini = 0; foreach ($s in $small) { $nMini += [Math]::Ceiling($s.Node.Data.Length / 64) }
    $dirS = [Math]::Ceiling($flat.Count * 128 / 512); $mfS = [Math]::Ceiling($nMini * 4 / 512); $msS = [Math]::Ceiling($nMini * 64 / 512)
    $bigS = 0; foreach ($s in $big) { $bigS += [Math]::Ceiling($s.Node.Data.Length / 512) }
    $rest = $dirS + $mfS + $msS + $bigS; $F = 1; while ([Math]::Ceiling(($F + $rest) * 4 / 512) -gt $F) { $F++ }
    $total = $F + $rest
    $b = New-Object 'byte[]' ((1 + $total) * 512)
    $fat = New-Object 'uint32[]' ($F * 128); for ($i = 0; $i -lt $fat.Length; $i++) { $fat[$i] = $FREE }
    for ($i = 0; $i -lt $F; $i++) { $fat[$i] = [uint32]4294967293 }
    $next = $F
    $alloc = { param($n) $s = $script:nx; for ($j = 0; $j -lt $n; $j++) { $fat[$s + $j] = if ($j -eq $n - 1) { $END } else { [uint32]($s + $j + 1) } }; $script:nx += $n; return $s }
    $script:nx = $next
    $dirStart = & $alloc $dirS
    $mfStart = if ($mfS) { & $alloc $mfS } else { $END }
    $msStart = if ($msS) { & $alloc $msS } else { $END }
    # mini stream content and mini FAT
    $miniFat = New-Object 'uint32[]' ([Math]::Max(1, $mfS) * 128); for ($i = 0; $i -lt $miniFat.Length; $i++) { $miniFat[$i] = $FREE }
    $mpos = 0
    foreach ($s in $small) {
        $n = [Math]::Ceiling($s.Node.Data.Length / 64); $s | Add-Member Start ([uint32]$mpos)
        if ($n -eq 0) { $s.Start = $END }
        for ($j = 0; $j -lt $n; $j++) { $miniFat[$mpos + $j] = if ($j -eq $n - 1) { $END } else { [uint32]($mpos + $j + 1) } }
        $msecOff = $mpos * 64
        for ($k = 0; $k -lt $s.Node.Data.Length; $k++) {
            $o = $msecOff + $k; $sec = $msStart + [Math]::Floor($o / 512)
            $b[($sec + 1) * 512 + ($o % 512)] = $s.Node.Data[$k]
        }
        $mpos += $n
    }
    foreach ($s in $big) {
        $n = [Math]::Ceiling($s.Node.Data.Length / 512); $st = & $alloc $n; $s | Add-Member Start ([uint32]$st)
        [Buffer]::BlockCopy($s.Node.Data, 0, $b, ($st + 1) * 512, $s.Node.Data.Length)
    }
    if ($mfS) { [Buffer]::BlockCopy($miniFat, 0, $b, ($mfStart + 1) * 512, $mfS * 512) }
    [Buffer]::BlockCopy($fat, 0, $b, 512, $F * 512)
    # directory
    for ($i = 0; $i -lt $dirS * 4; $i++) {
        $o = ($dirStart + 1) * 512 + 128 * $i
        Set-U32 $b ($o + 68) $FREE; Set-U32 $b ($o + 72) $FREE; Set-U32 $b ($o + 76) $FREE
        if ($i -ge $flat.Count) { continue }
        $e = $flat[$i]; $nb = [System.Text.Encoding]::Unicode.GetBytes($e.Node.Name)
        [Buffer]::BlockCopy($nb, 0, $b, $o, $nb.Length)
        [Buffer]::BlockCopy([BitConverter]::GetBytes([uint16]($nb.Length + 2)), 0, $b, $o + 64, 2)
        $b[$o + 66] = $e.Type; $b[$o + 67] = 1
        if ($e.Kids.Count) { Set-U32 $b ($o + 76) ([uint32]$e.Kids[0]) }
        if ($e.Type -eq 5) { Set-U32 $b ($o + 116) $msStart; Set-U32 $b ($o + 120) ([uint32]($nMini * 64)) }
        elseif ($e.Type -eq 2) { Set-U32 $b ($o + 116) $e.Start; Set-U32 $b ($o + 120) ([uint32]$e.Node.Data.Length) }
        else { Set-U32 $b ($o + 116) 0 }
    }
    foreach ($e in $flat) {
        for ($j = 0; $j -lt $e.Kids.Count - 1; $j++) {
            Set-U32 $b (($dirStart + 1) * 512 + 128 * $e.Kids[$j] + 72) ([uint32]$e.Kids[$j + 1])
        }
    }
    # header
    [Buffer]::BlockCopy([byte[]](0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1), 0, $b, 0, 8)
    $b[0x18] = 0x3E; $b[0x1A] = 3; $b[0x1C] = 0xFE; $b[0x1D] = 0xFF; $b[0x1E] = 9; $b[0x20] = 6
    Set-U32 $b 0x2C ([uint32]$F); Set-U32 $b 0x30 ([uint32]$dirStart); Set-U32 $b 0x38 4096
    Set-U32 $b 0x3C $mfStart; Set-U32 $b 0x40 ([uint32]$mfS); Set-U32 $b 0x44 $END; Set-U32 $b 0x48 0
    for ($i = 0; $i -lt 109; $i++) { Set-U32 $b (0x4C + 4 * $i) $(if ($i -lt $F) { [uint32]$i } else { $FREE }) }
    [System.IO.File]::WriteAllBytes($Path, $b)
}

function Get-Bytes { param([int]$N, [int]$Seed) $r = New-Object System.Random $Seed; $x = New-Object 'byte[]' $N; $r.NextBytes($x); return ,$x }

# The installer: table-like streams, a summary stream, a cabinet over 4096 bytes and an embedded storage.
function New-Installer {
    param([string]$Path, [byte[]]$Signature, [switch]$Reverse, [byte[]]$Cab = (Get-Bytes 9000 3), [object[]]$Extra = @())
    $kids = @(
        (New-Node ([string][char]0x4840 + 'TablesStream') (Get-Bytes 300 1) @()),
        (New-Node ([string][char]5 + 'SummaryInformation') (Get-Bytes 120 2) @()),
        (New-Node 'product.cab' $Cab @()),
        (New-Node 'Transform' $null @((New-Node 'inner' (Get-Bytes 70 4) @())))
    )
    if ($Signature) { $kids += (New-Node ([string][char]5 + 'DigitalSignature') $Signature @()) }
    $kids += $Extra
    New-Cfb -Path $Path -Root (New-Node 'Root Entry' $null $kids) -Reverse:$Reverse
}

# --- real PKCS#7 signatures from a throwaway certificate ---------------------------------------------------
$rsa = [System.Security.Cryptography.RSA]::Create(2048)
$req = [System.Security.Cryptography.X509Certificates.CertificateRequest]::new('CN=Example Test Signer, O=Example Org', $rsa,
       [System.Security.Cryptography.HashAlgorithmName]::SHA256, [System.Security.Cryptography.RSASignaturePadding]::Pkcs1)
$cert = $req.CreateSelfSigned([DateTimeOffset]::UtcNow.AddDays(-1), [DateTimeOffset]::UtcNow.AddDays(1))
function New-Cms {
    param([switch]$Timestamp, [switch]$Nested)
    $ci = [System.Security.Cryptography.Pkcs.ContentInfo]::new([byte[]](1, 2, 3))
    $cms = [System.Security.Cryptography.Pkcs.SignedCms]::new($ci, $false)
    $cms.ComputeSignature([System.Security.Cryptography.Pkcs.CmsSigner]::new($cert))
    if ($Timestamp) { $cms.SignerInfos[0].AddUnsignedAttribute([System.Security.Cryptography.AsnEncodedData]::new('1.3.6.1.4.1.311.3.3.1', [byte[]](0x30, 3, 2, 1, 1))) }
    if ($Nested) {
        $inner = [System.Security.Cryptography.Pkcs.SignedCms]::new($ci, $false)
        $inner.ComputeSignature([System.Security.Cryptography.Pkcs.CmsSigner]::new($cert))
        $cms.SignerInfos[0].AddUnsignedAttribute([System.Security.Cryptography.AsnEncodedData]::new('1.3.6.1.4.1.311.2.4.1', $inner.Encode()))
    }
    return ,$cms.Encode()
}
# The value the operator sets: SHA-256, lowercase hex, of the leaf's DER-encoded subject.
function Get-TestSha { param([byte[]]$B) return ([System.BitConverter]::ToString([System.Security.Cryptography.SHA256]::HashData($B)) -replace '-', '').ToLowerInvariant() }
$SubjectHash = Get-TestSha $cert.SubjectName.RawData
$OtherHash = Get-TestSha ([System.Text.Encoding]::UTF8.GetBytes('CN=Example Other Signer'))

# --- the cases -----------------------------------------------------------------------------------------------
$Version = '9.9.9'
$CommitA = 'a' * 40
$CommitB = 'b' * 40
$Unsigned = Join-Path $W 'unsigned.msi'; New-Installer -Path $Unsigned
$Good = Join-Path $W 'good.msi'; New-Installer -Path $Good -Signature (New-Cms -Timestamp) -Reverse
$Failed = 0

function Reset-World {
    $script:PV = $Version
    $script:F = [pscustomobject]@{ Status = 'Valid'; TimeStamped = $true; Root = $PublicMsiRootSha256; Leaf = $SubjectHash; ChainOk = $true }
    $env:ANDVARI_MSI_SIGNER_SUBJECT_SHA256 = $SubjectHash
    # Every case gets its own LOCALAPPDATA, so no case sees another's record and nothing is removed.
    $env:LOCALAPPDATA = Join-Path $W ('localappdata-' + [Guid]::NewGuid().ToString('N'))
    [void](Write-MsiRecord -MsiPath $Unsigned -Version $Version -Commit $CommitA)
}
function Invoke-C { param([string]$Msi, [string]$Commit = $CommitA) Invoke-SignedMsiChecks -Source $Msi -Version $Version -Commit $Commit -ExpectedSubjectSha256 $env:ANDVARI_MSI_SIGNER_SUBJECT_SHA256 }
function Test-Refusal {
    param([string]$Name, [string]$Want, [scriptblock]$Arrange, [string]$Msi = $Good)
    try { Reset-World; & $Arrange; [void](Invoke-C -Msi $Msi); Write-Output "FAIL $Name : accepted"; $script:Failed++ }
    catch {
        $m = $_.Exception.Message
        if ($m -like "*$Want*" -and $m -notlike "*$SubjectHash*") { Write-Output "ok   $Name" }
        else { Write-Output "FAIL $Name : $m"; $script:Failed++ }
    }
}

# A writes the record of the unsigned installer.
try {
    Reset-World
    $rec = Get-Content -Raw (Get-MsiRecordPath -Version $Version -Commit $CommitA) | ConvertFrom-Json
    $c = Get-MsiCompoundContent -Path $Unsigned
    if ($rec.version -eq $Version -and $rec.commit -eq $CommitA -and $rec.contentDigest -eq $c.Digest -and $c.Lines.Count -eq 6 -and $null -eq $c.Signature) { Write-Output 'ok   run A records version, commit and the content digest of the unsigned MSI' }
    else { Write-Output 'FAIL run A record content'; $Failed++ }
} catch { Write-Output "FAIL run A record: $($_.Exception.Message)"; $Failed++ }

# A refuses an MSI that is already signed, and A's path exits before any signing or key use.
try { [void](Write-MsiRecord -MsiPath $Good -Version $Version -Commit $CommitA); Write-Output 'FAIL run A took a signed MSI'; $Failed++ }
catch { if ($_.Exception.Message -like '*already carries a signature*') { Write-Output 'ok   run A refuses an MSI that already carries a signature' } else { Write-Output "FAIL run A signed MSI: $($_.Exception.Message)"; $Failed++ } }
$text = Get-Content -Raw $Script
$iA = $text.IndexOf('run A complete'); $iSign = $text.IndexOf("-What 'signtool sign'"); $iMan = $text.IndexOf("-What 'update-signer sign'")
$keyGuard = $text -match "if \(-not \`$MsiOnly\) \{\s+try \{\s+\`$probe = \[System\.IO\.File\]::Open\(\`$KeyPath"
if ($iA -gt 0 -and $iA -lt $iSign -and $iA -lt $iMan -and $keyGuard) { Write-Output 'ok   run A exits before signtool and the manifest signer, and never opens the key' }
else { Write-Output 'FAIL run A order in the script'; $Failed++ }

# The two runs cannot be mixed.
foreach ($pair in @(@('-MsiOnly', '-SignedMsi', 'x.msi'), @('-MsiOnly', '-DryRun'))) {
    $out = & pwsh -NoProfile -File $Script -Version $Version -Ref v9.9.9 -Commit $CommitA @pair 2>&1 | Out-String
    if ($LASTEXITCODE -ne 0 -and $out -match '-MsiOnly (and -SignedMsi|with -DryRun) ') { Write-Output "ok   refused: $($pair -join ' ')" }
    else { Write-Output "FAIL not refused: $($pair -join ' ')"; $Failed++ }
}

# C's refusals, one fault each.
Test-Refusal 'C refuses without a record of run A' 'no record of run A' { $env:LOCALAPPDATA = Join-Path $W ('empty-' + [Guid]::NewGuid().ToString('N')) }
Test-Refusal 'C refuses a record made for another commit' "commit '$CommitB'" {
    $p = Get-MsiRecordPath -Version $Version -Commit $CommitA
    [System.IO.File]::WriteAllText($p, ([System.IO.File]::ReadAllText($p) -replace ('"commit": "' + $CommitA), ('"commit": "' + $CommitB)))
}
$Changed = Join-Path $W 'changed.msi'; $cab = Get-Bytes 9000 3; $cab[5000] = $cab[5000] -bxor 1
New-Installer -Path $Changed -Signature (New-Cms -Timestamp) -Cab $cab
Test-Refusal 'C refuses an installer with one changed stream' 'not the installer run A built' { } $Changed
$Two = Join-Path $W 'two.msi'; New-Installer -Path $Two -Signature (New-Cms -Timestamp -Nested)
Test-Refusal 'C refuses two signatures' 'carries 2 Authenticode signatures' { } $Two
$NoTs = Join-Path $W 'nots.msi'; New-Installer -Path $NoTs -Signature (New-Cms)
Test-Refusal 'C refuses a signature with no RFC 3161 timestamp' 'no RFC 3161 timestamp' { } $NoTs
Test-Refusal 'C refuses a chain to another root' 'chains to another root' { $script:F.Root = 'c' * 64 }
Test-Refusal 'C refuses another signer subject' 'another subject' { $script:F.Leaf = $OtherHash }
Test-Refusal 'C refuses when the subject value is missing' 'ANDVARI_MSI_SIGNER_SUBJECT_SHA256 is not set' { $env:ANDVARI_MSI_SIGNER_SUBJECT_SHA256 = '' }
Test-Refusal 'C refuses a status that is not Valid' "status is 'UnknownError', not Valid" { $script:F.Status = 'UnknownError' }
Test-Refusal 'C refuses another ProductVersion' "ProductVersion is '9.9.8'" { $script:PV = '9.9.8' }
Test-Refusal 'C refuses a chain that does not build cleanly' 'does not build cleanly' { $script:F.ChainOk = $false }

# Two entries named alike in one storage: a second signature stream must never hide beside the one read.
$Sig = [string][char]5 + 'DigitalSignature'; $SigEx = [string][char]5 + 'MsiDigitalSignatureEx'
$DupSig = Join-Path $W 'dupsig.msi'
New-Installer -Path $DupSig -Signature (New-Cms -Timestamp -Nested) -Extra @((New-Node $Sig (New-Cms -Timestamp) @()))
Test-Refusal 'C refuses two DigitalSignature streams' 'two entries named alike' { } $DupSig
$DupEx = Join-Path $W 'dupex.msi'
New-Installer -Path $DupEx -Signature (New-Cms -Timestamp) -Extra @((New-Node $SigEx (Get-Bytes 40 7) @()), (New-Node $SigEx (Get-Bytes 50 8) @()))
Test-Refusal 'C refuses two MsiDigitalSignatureEx streams' 'two entries named alike' { } $DupEx
$DupCase = Join-Path $W 'dupcase.msi'
New-Installer -Path $DupCase -Signature (New-Cms -Timestamp) -Extra @((New-Node 'PRODUCT.CAB' (Get-Bytes 30 9) @()))
Test-Refusal 'C refuses two entries whose names differ only in case' 'two entries named alike' { } $DupCase

# The chain verdict: built, and no fault but a past end date or unknown revocation.
try {
    $v = @((Test-ChainVerdict -Built $true -StatusFlags @('NotTimeValid')), (Test-ChainVerdict -Built $true -StatusFlags @()),
           (Test-ChainVerdict -Built $false -StatusFlags @()), (Test-ChainVerdict -Built $true -StatusFlags @('NotSignatureValid')),
           (Test-ChainVerdict -Built $true -StatusFlags @('NotTimeValid', 'UntrustedRoot')), (Test-ChainVerdict -Built $true -StatusFlags @('PartialChain')))
    if (($v -join ',') -eq 'True,True,False,False,False,False') { Write-Output 'ok   the chain verdict takes only a clean build (a past end date aside)' }
    else { Write-Output "FAIL chain verdict: $($v -join ',')"; $Failed++ }
} catch { Write-Output "FAIL chain verdict: $($_.Exception.Message)"; $Failed++ }

# Run C's temporary copy: gone after a refusal; after success it stays until the bundle copy, then goes.
try {
    $left = @(Get-ChildItem -LiteralPath $W -Directory -Filter 'andvari-signed-msi-*')
    Reset-World; $r = Invoke-C -Msi $Good; $kept = Test-Path -LiteralPath $r.Path
    Remove-SignedMsiWork; $gone = -not (Test-Path -LiteralPath (Split-Path -Parent $r.Path))
    if ($left.Count -eq 0 -and $kept -and $gone) { Write-Output 'ok   run C removes its temporary copy after a refusal, and after the bundle copy' }
    else { Write-Output "FAIL temporary copy: left after refusals $($left.Count), kept $kept, gone $gone"; $Failed++ }
} catch { Write-Output "FAIL temporary copy: $($_.Exception.Message)"; $Failed++ }

# Run A's target for the unsigned MSI (signandvari): never the bundle drop or inside it, judged as the far
# side resolves the paths. signandvari's functions load in a child scope; ssh is a stand-in that answers a
# machine id per host and the path resolved like realpath -m, with ~ as /hm.
# The wrapper is the one script in scripts/ that defines Assert-MsiSignTarget; SIGNANDVARI_SCRIPT=<path>
# points at another copy (when none defines it, every case below fails).
$SvScript = if ($env:SIGNANDVARI_SCRIPT) { $env:SIGNANDVARI_SCRIPT } else {
    @(Get-ChildItem -LiteralPath (Join-Path $PSScriptRoot '..') -Filter '*.ps1' |
      Where-Object { (Get-Content -Raw -LiteralPath $_.FullName) -match '(?m)^function Assert-MsiSignTarget\b' } |
      ForEach-Object { $_.FullName }) | Select-Object -First 1
}
& {
    $stmts = if ($SvScript) { [System.Management.Automation.Language.Parser]::ParseFile($SvScript, [ref]$null, [ref]$null).EndBlock.Statements } else { @() }
    foreach ($st in $stmts) {
        if ($st -is [System.Management.Automation.Language.FunctionDefinitionAst]) { . ([scriptblock]::Create($st.Extent.Text)) }
    }
    function Write-Host { param([Parameter(ValueFromRemainingArguments = $true)]$Rest) }
    $ids = @{ 'u@build' = ('a' * 32); 'u@build-alias' = ('a' * 32); 'u@other' = ('b' * 32) }
    function ssh {
        $h = $args[$args.Count - 2]; $cmd = $args[$args.Count - 1]
        if ($cmd -notmatch '^cat /etc/machine-id && realpath -m -- (.+)$') { $global:LASTEXITCODE = 1; return 'unexpected command' }
        $p = ($Matches[1] -replace '^"\$HOME"/?', '/hm/').Replace("'", '')
        $parts = New-Object System.Collections.ArrayList
        foreach ($seg in $p -split '/') {
            if ($seg -eq '' -or $seg -eq '.') { continue }
            if ($seg -eq '..') { if ($parts.Count) { $parts.RemoveAt($parts.Count - 1) }; continue }
            [void]$parts.Add($seg)
        }
        $global:LASTEXITCODE = 0
        $ids[$h]; '/' + ($parts -join '/')
    }
    $cases = @(
        @('refuses another host name for the same machine', 'u@build-alias', '/x/drop/', '/x/drop/', $true),
        @('refuses a // spelling of the drop', 'u@build', '/x//drop/', '/x/drop/', $true),
        @('refuses a /./ spelling of the drop', 'u@build', '/x/./drop/', '/x/drop/', $true),
        @('refuses a subfolder of the drop', 'u@build', '/x/drop/sign/', '/x/drop/', $true),
        @('refuses a home-relative path into the drop', 'u@build', '~/drop/sign/', '/hm/drop/', $true),
        @('takes another folder on the same machine', 'u@build', '/x/sign/', '/x/drop/', $false),
        @('takes a sibling whose name starts like the drop', 'u@build', '/x/dropbox/', '/x/drop/', $false),
        @('takes the same path on another machine', 'u@other', '/x/drop/', '/x/drop/', $false)
    )
    foreach ($c in $cases) {
        $refused = $false; $msg = ''
        try { Assert-MsiSignTarget -SignHost $c[1] -SignPath $c[2] -DropHost 'u@build' -DropPath $c[3] }
        catch { $refused = $true; $msg = $_.Exception.Message }
        $right = if ($c[4]) { $refused -and $msg -like '*bundle drop or inside it*' } else { -not $refused }
        if ($right) { Write-Output "ok   run A target $($c[0])" } else { Write-Output "FAIL run A target $($c[0]): $msg"; $script:Failed++ }
    }
}

# C accepts the good case: same installer (other layout), one public signature; the FINAL bytes are handed on.
try {
    Reset-World
    $r = Invoke-C -Msi $Good
    $want = (Get-FileHash -Algorithm SHA256 -LiteralPath $Good).Hash.ToLowerInvariant()
    $unsignedSha = (Get-FileHash -Algorithm SHA256 -LiteralPath $Unsigned).Hash.ToLowerInvariant()
    $recSha = (Get-FileHash -Algorithm SHA256 -LiteralPath (Get-MsiRecordPath -Version $Version -Commit $CommitA)).Hash.ToLowerInvariant()
    if ($r.Sha256 -eq $want -and $r.Sha256 -ne $unsignedSha -and $r.Path -ne $Good -and $r.RecordSha256 -eq $recSha) {
        Write-Output 'ok   C accepts the signed MSI of run A and hands on the final file sha256 for windows.sha256'
    } else { Write-Output 'FAIL C good case: wrong hash handed on'; $Failed++ }
    Remove-SignedMsiWork
    $mText = Get-Content -Raw $Script
    if ($mText -match '\$msiSha\s+= \$signed\.Sha256' -and $mText -match '\$newObj\.windows\.sha256\s+= \$msiSha' -and $mText -match 'msiSignedBy\s+= \$msiSignedBy') {
        Write-Output 'ok   the manifest windows.sha256 and bundle.json take the run C values'
    } else { Write-Output 'FAIL the manifest does not take the run C hash'; $Failed++ }
} catch { Write-Output "FAIL C good case: $($_.Exception.Message)"; $Failed++ }

if ($OwnDir) { Remove-Item -LiteralPath $W -Recurse -Force -ErrorAction SilentlyContinue }
if ($Failed) { Write-Output "$Failed case(s) FAILED"; exit 1 }
Write-Output 'all public MSI order cases passed'
