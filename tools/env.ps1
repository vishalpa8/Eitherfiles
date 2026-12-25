# Configures this PowerShell session for building Aether Files on Windows.
# Usage:  . .\tools\env.ps1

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

# Trust the Windows root certificate store for corporate TLS inspection proxies.
$javaTrust = '-Djavax.net.ssl.trustStoreType=Windows-ROOT'
$env:SDKMANAGER_OPTS = $javaTrust
$env:GRADLE_OPTS = $javaTrust

if ($env:ANDROID_HOME) {
    $paths = "$env:ANDROID_HOME\platform-tools", "$env:ANDROID_HOME\cmdline-tools\latest\bin"
    $env:PATH = (($paths + ($env:PATH -split ';')) | Where-Object { $_ } | Select-Object -Unique) -join ';'
}
