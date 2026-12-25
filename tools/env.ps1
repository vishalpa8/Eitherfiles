# Configures this PowerShell session for building Aether Files on Windows.
# Usage:  . .\tools\env.ps1
# The Rust toolchain for the nearby-transfer engine lives in .toolchain\ (tools\setup.ps1).

$root = Split-Path -Parent $PSScriptRoot
$tc = Join-Path $root '.toolchain'

$java = Get-Command java -ErrorAction SilentlyContinue
if ($java) {
    $env:JAVA_HOME = Split-Path -Parent (Split-Path -Parent $java.Source)
}

if (-not $env:ANDROID_HOME) {
    if (Test-Path 'C:\Android\Sdk') {
        $env:ANDROID_HOME = 'C:\Android\Sdk'
    } elseif (Test-Path "$env:LOCALAPPDATA\Android\Sdk") {
        $env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
    }
}
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
$env:ANDROID_NDK_HOME = "$env:ANDROID_HOME\ndk\28.2.13676358"

$env:RUSTUP_HOME = "$tc\rustup"
$env:CARGO_HOME = "$tc\cargo"
# Corporate networks often block certificate revocation servers, which makes every
# crates.io download fail. Certificates are still verified; only that lookup is skipped.
$env:CARGO_HTTP_CHECK_REVOKE = 'false'

# Trust the Windows root certificate store for corporate TLS inspection proxies.
$javaTrust = '-Djavax.net.ssl.trustStoreType=Windows-ROOT'
$env:SDKMANAGER_OPTS = $javaTrust
$env:GRADLE_OPTS = $javaTrust

$paths = "$tc\cargo\bin", "$tc\llvm-mingw\bin"
if ($env:ANDROID_HOME) {
    $paths += "$env:ANDROID_HOME\platform-tools", "$env:ANDROID_HOME\cmdline-tools\latest\bin"
}
$env:PATH = (($paths + ($env:PATH -split ';')) | Where-Object { $_ } | Select-Object -Unique) -join ';'
