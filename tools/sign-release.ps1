<#
.SYNOPSIS
Align, sign and verify the Repdf release APK with the local release keystore.

.DESCRIPTION
Defaults match this workstation and Repdf 0.2.0. The keystore password is read
from REPDF_KEYSTORE_PASSWORD or prompted without echo. If
REPDF_KEY_PASSWORD is not set, the keystore password is used for the key too.
The signed arm64 APK is written to dist\repdf-<versionName>-arm64-v8a.apk.
Pass -InputApk and -OutputApk to sign another ABI split.

.EXAMPLE
.\tools\sign-release.ps1

.EXAMPLE
.\tools\sign-release.ps1 -Build

.EXAMPLE
$env:REPDF_KEYSTORE_PASSWORD = 'from-ci-secret-store'
.\tools\sign-release.ps1 -CheckOnly
#>
[CmdletBinding()]
param(
    [string]$KeystorePath = 'D:\keys\repdf\repdf-release.p12',
    [string]$KeyAlias = 'repdf-release',
    [string]$InputApk = '',
    [string]$OutputApk = '',
    [string]$ExpectedVersion = '',
    [string]$BuildToolsDir = '',
    [switch]$Build,
    [switch]$CheckOnly
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$isWindowsHost = $env:OS -eq 'Windows_NT'
$repoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$gradleName = if ($isWindowsHost) { 'gradlew.bat' } else { 'gradlew' }
$gradlew = Join-Path $repoRoot $gradleName
if (-not (Test-Path -LiteralPath $gradlew -PathType Leaf)) {
    throw "Cannot find $gradleName under $repoRoot"
}

if (-not (Test-Path -LiteralPath $KeystorePath -PathType Leaf)) {
    throw "Keystore not found: $KeystorePath"
}

# keytool/apksigner need a working Java home. Prefer an explicit valid
# JAVA_HOME, then the JDK used by this project on this workstation.
$javaCandidates = @($env:JAVA_HOME, 'D:\APP\Android\jdk-17') | Where-Object { $_ }
$javaHome = $null
$javaExe = if ($isWindowsHost) { 'java.exe' } else { 'java' }
foreach ($candidate in $javaCandidates) {
    if (Test-Path -LiteralPath (Join-Path (Join-Path $candidate 'bin') $javaExe) -PathType Leaf) {
        $javaHome = $candidate
        break
    }
}
if (-not $javaHome) {
    throw 'Set JAVA_HOME to a JDK 17 installation (java.exe not found).'
}
$env:JAVA_HOME = $javaHome
$env:PATH = (Join-Path $javaHome 'bin') + [IO.Path]::PathSeparator + $env:PATH

if (-not $BuildToolsDir) {
    $sdkRoot = $env:ANDROID_SDK_ROOT
    if (-not $sdkRoot) { $sdkRoot = $env:ANDROID_HOME }
    if (-not $sdkRoot) { $sdkRoot = 'C:\Users\YAOLINR\AppData\Local\Android\Sdk' }
    if (-not (Test-Path -LiteralPath $sdkRoot -PathType Container)) {
        throw "Android SDK not found at $sdkRoot. Set ANDROID_SDK_ROOT or pass -BuildToolsDir."
    }
    $buildToolsParent = Join-Path $sdkRoot 'build-tools'
    $zipName = if ($isWindowsHost) { 'zipalign.exe' } else { 'zipalign' }
    $signerName = if ($isWindowsHost) { 'apksigner.bat' } else { 'apksigner' }
    $candidateDirs = Get-ChildItem -LiteralPath $buildToolsParent -Directory | Where-Object {
        (Test-Path -LiteralPath (Join-Path $_.FullName $signerName) -PathType Leaf) -and
        (Test-Path -LiteralPath (Join-Path $_.FullName $zipName) -PathType Leaf)
    } | Sort-Object { [version]$_.Name } -Descending
    $buildTools = $candidateDirs | Select-Object -First 1
    if (-not $buildTools) {
        throw "No usable build-tools found under $buildToolsParent"
    }
    $BuildToolsDir = $buildTools.FullName
}

$zipName = if ($isWindowsHost) { 'zipalign.exe' } else { 'zipalign' }
$signerName = if ($isWindowsHost) { 'apksigner.bat' } else { 'apksigner' }
$aaptName = if ($isWindowsHost) { 'aapt2.exe' } else { 'aapt2' }
$zipalign = Join-Path $BuildToolsDir $zipName
$apksigner = Join-Path $BuildToolsDir $signerName
$aapt2 = Join-Path $BuildToolsDir $aaptName
foreach ($tool in @($zipalign, $apksigner, $aapt2)) {
    if (-not (Test-Path -LiteralPath $tool -PathType Leaf)) {
        throw "Missing Android build-tool: $tool"
    }
}

if ($Build) {
    Write-Host '==> Building unsigned release APK'
    & $gradlew :app:assembleRelease --offline --no-daemon --console=plain
    if ($LASTEXITCODE -ne 0) {
        throw "Gradle assembleRelease failed (exit $LASTEXITCODE)."
    }
}

if (-not $InputApk) {
    $InputApk = Join-Path $repoRoot 'app/build/outputs/apk/release/app-arm64-v8a-release-unsigned.apk'
}
if (-not (Test-Path -LiteralPath $InputApk -PathType Leaf)) {
    throw "Unsigned release APK not found: $InputApk. Run gradlew :app:assembleRelease or pass -Build."
}
$InputApk = (Resolve-Path -LiteralPath $InputApk).Path

$badging = & $aapt2 dump badging $InputApk 2>&1
if ($LASTEXITCODE -ne 0) {
    throw "aapt2 could not read the input APK (exit $LASTEXITCODE)."
}
$packageLine = $badging | Where-Object { $_ -match '^package:' } | Select-Object -First 1
if (-not $packageLine -or $packageLine -notmatch "versionName='([^']+)'") {
    throw 'Could not read versionName from the input APK.'
}
$versionName = $Matches[1]
if ($ExpectedVersion -and $versionName -ne $ExpectedVersion) {
    throw "APK versionName $versionName does not match expected release $ExpectedVersion."
}
if (-not $OutputApk) {
    $OutputApk = Join-Path $repoRoot "dist/repdf-$versionName-arm64-v8a.apk"
}
$outputDir = Split-Path -Parent ([IO.Path]::GetFullPath($OutputApk))
if ($outputDir -and -not (Test-Path -LiteralPath $outputDir -PathType Container)) {
    New-Item -ItemType Directory -Path $outputDir -Force | Out-Null
}
$OutputApk = [IO.Path]::GetFullPath($OutputApk)
if ($OutputApk -eq $InputApk) {
    throw 'OutputApk must not overwrite the unsigned input APK.'
}

Write-Host "Keystore : $KeystorePath"
Write-Host "Alias    : $KeyAlias"
Write-Host "Input    : $InputApk"
Write-Host "Output   : $OutputApk"
Write-Host "Tools    : $BuildToolsDir"

if ($CheckOnly) {
    Write-Host 'CheckOnly: paths and tools are valid; no file was changed.'
    exit 0
}

function Read-SecretText([string]$prompt) {
    $secure = Read-Host -Prompt $prompt -AsSecureString
    $pointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
    try {
        return [Runtime.InteropServices.Marshal]::PtrToStringBSTR($pointer)
    } finally {
        [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($pointer)
    }
}

$storePassword = $env:REPDF_KEYSTORE_PASSWORD
if ([string]::IsNullOrEmpty($storePassword)) {
    $storePassword = Read-SecretText 'Keystore password'
}
$keyPassword = $env:REPDF_KEY_PASSWORD
if ([string]::IsNullOrEmpty($keyPassword)) {
    # The PKCS12 release key normally uses the same password for both.
    $keyPassword = $storePassword
}
if ([string]::IsNullOrEmpty($storePassword)) {
    throw 'Keystore password is empty.'
}

$tempDir = Join-Path $repoRoot 'build/sign-release'
New-Item -ItemType Directory -Path $tempDir -Force | Out-Null
$aligned = Join-Path $tempDir 'aligned.apk'
$signedTemp = Join-Path $tempDir 'signed.apk'
Remove-Item -LiteralPath $aligned, $signedTemp -Force -ErrorAction SilentlyContinue

$oldStoreSecret = $env:REPDF_SIGN_STORE_PASSWORD
$oldKeySecret = $env:REPDF_SIGN_KEY_PASSWORD
try {
    Write-Host '==> Aligning (zipalign must run before signing)'
    & $zipalign -f -p 4 $InputApk $aligned
    if ($LASTEXITCODE -ne 0) {
        throw "zipalign failed (exit $LASTEXITCODE)."
    }

    # Pass secrets through the child-process environment, never through the
    # command line. apksigner reads their values but does not print them.
    $env:REPDF_SIGN_STORE_PASSWORD = $storePassword
    $env:REPDF_SIGN_KEY_PASSWORD = $keyPassword

    Write-Host '==> Signing release APK'
    & $apksigner sign `
        --ks $KeystorePath `
        --ks-key-alias $KeyAlias `
        --ks-pass 'env:REPDF_SIGN_STORE_PASSWORD' `
        --key-pass 'env:REPDF_SIGN_KEY_PASSWORD' `
        --out $signedTemp `
        $aligned
    if ($LASTEXITCODE -ne 0) {
        throw "APK signing failed (exit $LASTEXITCODE). Check -KeyAlias, the password and the keystore type."
    }

    Write-Host '==> Verifying signature and certificate'
    $verifyOutput = & $apksigner verify --verbose --print-certs $signedTemp 2>&1
    $verifyExit = $LASTEXITCODE
    $verifyOutput | ForEach-Object { Write-Host $_ }
    if ($verifyExit -ne 0) {
        throw "APK signature verification failed (exit $verifyExit)."
    }
    if (($verifyOutput | Out-String) -match 'CN=Android Debug') {
        throw 'Refusing to publish: this APK is signed with an Android debug certificate.'
    }

    Move-Item -LiteralPath $signedTemp -Destination $OutputApk -Force
} finally {
    # Restore any caller-owned variables; otherwise remove the temporary ones.
    if ($null -eq $oldStoreSecret) {
        Remove-Item Env:\REPDF_SIGN_STORE_PASSWORD -ErrorAction SilentlyContinue
    } else {
        $env:REPDF_SIGN_STORE_PASSWORD = $oldStoreSecret
    }
    if ($null -eq $oldKeySecret) {
        Remove-Item Env:\REPDF_SIGN_KEY_PASSWORD -ErrorAction SilentlyContinue
    } else {
        $env:REPDF_SIGN_KEY_PASSWORD = $oldKeySecret
    }
    $storePassword = $null
    $keyPassword = $null
    Remove-Item -LiteralPath $aligned, $signedTemp -Force -ErrorAction SilentlyContinue
}

$result = Get-Item -LiteralPath $OutputApk
$hash = (Get-FileHash -LiteralPath $OutputApk -Algorithm SHA256).Hash
Write-Host ''
Write-Host 'Signed and verified successfully.'
Write-Host "APK      : $($result.FullName)"
Write-Host "Size     : $($result.Length) bytes"
Write-Host "SHA-256  : $hash"
Write-Host 'Certificate fingerprint: see Signer #1 certificate SHA-256 digest above.'
Write-Host 'Keep the .p12 file and both passwords safe; every future update must use the same key.'
