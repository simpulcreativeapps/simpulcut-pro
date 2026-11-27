# SPDX-License-Identifier: AGPL-3.0-or-later
# Builds the official, signed SimpulCut Pro release APK. Run by the OWNER only.
#
# The keystore passphrase is asked for every time and handed to this one Gradle process through
# environment variables; it is never written to disk. keystore.properties should then hold only the
# keystore path and alias (no passwords), so no other program or AI agent can sign official builds.
#
#   .\tools\build-release-signed.ps1
#   .\tools\build-release-signed.ps1 -Abis arm64-v8a

param([string]$Abis = "arm64-v8a")
$ErrorActionPreference = "Stop"
Set-Location (Split-Path $PSScriptRoot -Parent)

$props = @{}
if (Test-Path keystore.properties) {
    foreach ($line in Get-Content keystore.properties) {
        if ($line -match '^\s*([A-Z_]+)\s*=\s*(.*)$') { $props[$Matches[1]] = $Matches[2].Trim() }
    }
}
if ($props.ContainsKey("RELEASE_KEYSTORE_PASSWORD") -or $props.ContainsKey("RELEASE_STORE_PASSWORD") -or $props.ContainsKey("RELEASE_KEY_PASSWORD")) {
    Write-Host "keystore.properties still contains a password, so anyone on this PC could sign official builds." -ForegroundColor Red
    Write-Host "Remove the *_PASSWORD lines (keep the path and alias), save the passphrase offline, then run this again." -ForegroundColor Red
    exit 1
}
$path = $props["RELEASE_KEYSTORE_PATH"]; if (-not $path) { $path = $props["RELEASE_STORE_FILE"] }
if (-not $path) { $path = Read-Host "Path to the release keystore (.jks)" }
$alias = $props["RELEASE_KEY_ALIAS"]; if (-not $alias) { $alias = Read-Host "Key alias" }

function Read-Secret([string]$prompt) {
    $secure = Read-Host $prompt -AsSecureString
    $ptr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
    try { [Runtime.InteropServices.Marshal]::PtrToStringBSTR($ptr) } finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($ptr) }
}

$storePass = Read-Secret "Keystore passphrase"
$keyPass = Read-Secret "Key passphrase (Enter = same as keystore)"
if (-not $keyPass) { $keyPass = $storePass }

# Check the passphrase now (seconds), not at the end of a 5-minute build. The passphrase goes to
# keytool through an environment variable, never on the command line.
$keytool = "C:\Program Files\Java\jdk-22\bin\keytool.exe"
if (-not (Test-Path $keytool)) { $keytool = "keytool" }
$keystoreFile = if ([IO.Path]::IsPathRooted($path)) { $path } else { Join-Path (Get-Location) $path }
$env:SIMPUL_KS_CHECK = $storePass
$env:SIMPUL_KEY_CHECK = $keyPass
try {
    & $keytool -list -keystore $keystoreFile -storepass:env SIMPUL_KS_CHECK -alias $alias *> $null
    $storeOk = ($LASTEXITCODE -eq 0)
    # Opening the private key needs the key passphrase; a certificate request to NUL proves it without
    # writing anything.
    $keyOk = $false
    if ($storeOk) {
        & $keytool -certreq -keystore $keystoreFile -storepass:env SIMPUL_KS_CHECK -alias $alias -keypass:env SIMPUL_KEY_CHECK -file NUL *> $null
        $keyOk = ($LASTEXITCODE -eq 0)
    }
} finally {
    Remove-Item Env:SIMPUL_KS_CHECK, Env:SIMPUL_KEY_CHECK -ErrorAction SilentlyContinue
}
if (-not $storeOk) {
    $storePass = $null; $keyPass = $null
    Write-Host "Wrong keystore passphrase (or wrong keystore/alias). Nothing was built or signed." -ForegroundColor Red
    exit 1
}
if (-not $keyOk) {
    $storePass = $null; $keyPass = $null
    Write-Host "The keystore opened, but the KEY inside did not accept that key passphrase. Nothing was built or signed." -ForegroundColor Red
    Write-Host "Try again pressing Enter at 'Key passphrase'. If that fails, the key may still use the OLD passphrase." -ForegroundColor Red
    exit 1
}
Write-Host "Passphrase OK. Building and signing..." -ForegroundColor Green

try {
    $env:RELEASE_KEYSTORE_PATH = $path
    $env:RELEASE_KEY_ALIAS = $alias
    $env:RELEASE_KEYSTORE_PASSWORD = $storePass
    $env:RELEASE_KEY_PASSWORD = $keyPass
    # Gradle needs JDK 17+; a system JAVA_HOME may still point at an older JDK, so prefer JDK 22 here.
    if (Test-Path "C:\Program Files\Java\jdk-22\bin\java.exe") {
        $env:JAVA_HOME = "C:\Program Files\Java\jdk-22"
        $env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
    }
    # A fresh terminal may not have ANDROID_HOME; fall back to the standard SDK location.
    if (-not $env:ANDROID_HOME -and (Test-Path "$env:LOCALAPPDATA\Android\Sdk")) {
        $env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
    }
    .\gradlew.bat :app:assembleRelease "-PsimpulcutAbis=$Abis" --no-daemon --no-configuration-cache
    if ($LASTEXITCODE -ne 0) { throw "Gradle build failed" }
} finally {
    Remove-Item Env:RELEASE_KEYSTORE_PASSWORD, Env:RELEASE_KEY_PASSWORD, Env:RELEASE_KEYSTORE_PATH, Env:RELEASE_KEY_ALIAS -ErrorAction SilentlyContinue
    $storePass = $null; $keyPass = $null
}

$version = (Get-Content version.properties | ConvertFrom-StringData)
$name = "SimpulCut-Pro-$($version.VERSION_MAJOR).$($version.VERSION_MINOR).$($version.VERSION_PATCH)-$($version.VERSION_SUFFIX)-arm64-release.apk"
$apk = Get-ChildItem app\build\outputs\apk\release\*.apk | Sort-Object LastWriteTime -Descending | Select-Object -First 1
Copy-Item $apk.FullName $name -Force
$bt = (Get-ChildItem "$env:LOCALAPPDATA\Android\Sdk\build-tools" -Directory | Sort-Object Name -Descending | Select-Object -First 1).FullName
& "$bt\apksigner.bat" verify --print-certs $name | Select-String "certificate DN|certificate SHA-256"
"SHA-256 " + (Get-FileHash $name -Algorithm SHA256).Hash.ToLower()
"size    " + (Get-Item $name).Length
