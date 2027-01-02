# Run after assembleCompact. Requires Android SDK build-tools 36.
param([string]$Sdk = $env:ANDROID_HOME)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$root = Split-Path -Parent $PSScriptRoot
$signer = Join-Path $Sdk 'build-tools/36.0.0/apksigner.bat'
$main = Join-Path $root 'app/build/outputs/apk/compact/VibraTuner.apk'
$plugin = Join-Path $root 'youtube-plugin/build/outputs/apk/compact/VibraTuner-YouTube.apk'

function Get-ApkCertificate([string]$Path) {
    $result = & $signer verify --print-certs $Path
    if ($LASTEXITCODE -ne 0) { throw "Signature verification failed for $Path" }
    $digest = $result | Where-Object { $_ -match '^Signer #1 certificate SHA-256 digest:' }
    if (!$digest) { throw "No certificate for $Path" }
    return $digest
}

function Get-ApkEntries([string]$Path) {
    $archive = [System.IO.Compression.ZipFile]::OpenRead($Path)
    try { $archive.Entries.FullName } finally { $archive.Dispose() }
}

if ((Get-ApkCertificate $main) -ne (Get-ApkCertificate $plugin)) {
    throw 'The two APKs have different signing certificates'
}
$unexpected = Get-ApkEntries $main | Where-Object {
    $_ -match 'ffmpeg|ffprobe|python|libqjs|quickjs|yt-dlp|youtubedl'
}
if ($unexpected) { throw "Engine artifacts found in app: $unexpected" }

$entries = Get-ApkEntries $plugin
foreach ($abi in 'armeabi-v7a', 'arm64-v8a') {
    foreach ($lib in 'ffmpeg', 'ffmpeg.zip', 'ffprobe', 'python', 'python.zip', 'qjs') {
        $entry = "lib/$abi/lib$lib.so"
        if ($entries -cnotcontains $entry) { throw "Missing $entry" }
    }
}
$unexpectedAbis = $entries | Where-Object { $_ -match '^lib/(x86|x86_64)/' }
if ($unexpectedAbis) { throw "Unexpected x86 native libraries in plugin: $unexpectedAbis" }
Get-Item -LiteralPath $main, $plugin | Select-Object FullName, Length
