# Builds the app signed with the real key, and puts it into dist:
#
#     powershell -ExecutionPolicy Bypass -File tools\release.ps1
#
# The password is asked for here, and only given to the programs that sign. It is not saved.
param([string]$Key = "$HOME\yabai-release.jks", [string]$Alias = "yabai")
$ErrorActionPreference = "Stop"
$root = Split-Path $PSScriptRoot
# The computer's own Java may be too old for Gradle.
$jdk = "$env:LOCALAPPDATA\Android\tools\jdk-21"
if (Test-Path $jdk) { $env:JAVA_HOME = $jdk }
$keytool = "$env:JAVA_HOME\bin\keytool.exe"
if (-not (Test-Path $Key)) { Write-Host "There is no key at $Key"; exit 1 }

$asked = -not $env:RELEASE_PASSWORD
if ($asked) {
    $typed = Read-Host "Password of the signing key" -AsSecureString
    $env:RELEASE_PASSWORD = (New-Object Net.NetworkCredential("", $typed)).Password
}
$env:RELEASE_KEYSTORE = (Resolve-Path $Key).Path
$env:RELEASE_ALIAS = $Alias
Push-Location $root
try {
    # PowerShell 5 takes what programs write to stderr for an error of its own.
    $ErrorActionPreference = "Continue"
    $entry = & $keytool -list -v -keystore $Key -alias $Alias -storepass:env RELEASE_PASSWORD 2>$null
    if ($LASTEXITCODE) { Write-Host "The password is wrong, or the key '$Alias' is not in this file."; exit 1 }
    $wanted = (($entry | Select-String "SHA256:\s*([0-9A-F:]{95})").Matches[0].Groups[1].Value -replace ":").ToLower()

    # Without the daemon and the cache, nothing keeps the password.
    & .\gradlew.bat -q --no-daemon --no-configuration-cache :core:test :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
    if ($LASTEXITCODE) { Write-Host "The build failed."; exit 1 }

    $built = "app\build\outputs\apk\release\app-release.apk"
    $sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
    $signer = Get-ChildItem "$sdk\build-tools\*\lib\apksigner.jar" | Select-Object -Last 1
    $signed = & "$env:JAVA_HOME\bin\java.exe" -jar $signer.FullName verify --print-certs $built
    if ($LASTEXITCODE -or -not ($signed -match $wanted)) { Write-Host "The app is not signed with this key."; exit 1 }

    $version = (Select-String 'versionName = "(.+)"' app\build.gradle.kts).Matches[0].Groups[1].Value
    New-Item -ItemType Directory -Force dist | Out-Null
    $file = "dist\YABAI-NET-VPN-$version-android.apk"
    Copy-Item $built $file -Force
    Write-Host "Done: $root\$file"
    Write-Host "Key:  $wanted"
} finally {
    if ($asked) { Remove-Item Env:RELEASE_PASSWORD }
    Remove-Item Env:RELEASE_KEYSTORE, Env:RELEASE_ALIAS
    Pop-Location
}
