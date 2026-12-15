# andvari - build the Windows MSI installer. Run on a Windows box with JDK 17 + WiX.
# Prerequisites: the pinned Eclipse Adoptium JDK 17 (see below) and the WiX Toolset on PATH. Produces dist\andvari-<version>.msi + sha256.
$ErrorActionPreference = "Stop"

$repo = Split-Path -Parent $PSScriptRoot
Set-Location $repo

# The packaging bundles the pinned Eclipse Adoptium JDK 17 (app-desktop\release-jdk.properties) and
# refuses any other. Unzipped outside the places Gradle searches, it is named by
# ANDVARI_RELEASE_JDK=<its folder>, as for scripts/build-linux.sh. Gradle ranks the JVM it runs on above
# every other JDK it finds, so that folder is also JAVA_HOME for the Gradle run (a Temurin of another
# patch installed on this box would win otherwise); JAVA_HOME is put back after it. Unset, nothing changes.
$gradleArgs = @(':app-desktop:packageMsi', '--console=plain', '-PandvariNoAndroid=true')
$savedJavaHome = $env:JAVA_HOME
if ($env:ANDVARI_RELEASE_JDK) {
    $gradleArgs = @("-Porg.gradle.java.installations.paths=$($env:ANDVARI_RELEASE_JDK)") + $gradleArgs
    $env:JAVA_HOME = $env:ANDVARI_RELEASE_JDK
}
Write-Host "[build-windows] this build leaves out the Android app (-PandvariNoAndroid=true)"
Write-Host "[build-windows] packaging MSI (gradlew :app-desktop:packageMsi)..."
try {
    & .\gradlew.bat @gradleArgs
} finally {
    $env:JAVA_HOME = $savedJavaHome
}
if ($LASTEXITCODE -ne 0) { throw "gradle packageMsi failed" }

$msi = Get-ChildItem -Path "app-desktop\build\compose\binaries\main\msi\*.msi" | Select-Object -First 1
if (-not $msi) { throw "no MSI produced" }

# Read the packaged version from the build file so dist naming matches.
$version = (Select-String -Path "app-desktop\build.gradle.kts" -Pattern 'packageVersion\s*=\s*"([^"]+)"').Matches[0].Groups[1].Value
New-Item -ItemType Directory -Force -Path dist | Out-Null
$dest = "dist\andvari-$version.msi"
Copy-Item $msi.FullName $dest -Force

$sha = (Get-FileHash $dest -Algorithm SHA256).Hash.ToLower()
Write-Host "[build-windows] $dest"
Write-Host "[build-windows] sha256 $sha"
Write-Host "[build-windows] To publish: copy the .msi to the server's downloads directory and bump the windows entry in its manifest.json"
