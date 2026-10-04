<#
.SYNOPSIS
    Grab a screenshot from a connected Android device with adb.

.DESCRIPTION
    Resolves an adb binary (PATH, ANDROID_HOME, ANDROID_SDK_ROOT, local.properties,
    or the default SDK location), picks a device, and writes a PNG into the repo's
    scratch ``screenshot/`` directory.  The file is then read by the agent and,
    once confirmed, moved into the unit-test validation directory.

    ``adb exec-out screencap`` is deliberately not used: PowerShell can mangle a
    binary pipeline, so the capture is taken on-device and pulled as a file.

.PARAMETER Name
    File name without a directory, with or without ``.png``.  Defaults to a
    timestamp so repeated captures never clobber each other.

.PARAMETER Serial
    Device serial.  Defaults to $env:ADB_SERIAL, else the only connected device.

.PARAMETER Connect
    ``host:port`` to ``adb connect`` when no device is present (wireless debugging).

.PARAMETER OutDir
    Destination directory, relative to the repository root.  Default ``screenshot``.

.PARAMETER List
    Only print the connected devices, then exit.

.PARAMETER StartServer
    Run ``adb start-server`` first.
#>
[CmdletBinding()]
param(
    [string]$Name,
    [string]$Serial = $env:ADB_SERIAL,
    [string]$Connect,
    [string]$OutDir = "screenshot",
    [switch]$List,
    [switch]$StartServer
)

$ErrorActionPreference = "Stop"

function Get-RepoRoot {
    $dir = (Get-Location).Path
    while ($dir) {
        if (Test-Path (Join-Path $dir ".git")) { return $dir }
        $parent = Split-Path $dir -Parent
        if (-not $parent -or $parent -eq $dir) { break }
        $dir = $parent
    }
    throw "not inside a git repository (no .git found)"
}

function Resolve-Adb {
    $onPath = Get-Command adb -ErrorAction SilentlyContinue
    if ($onPath) { return $onPath.Source }

    $candidates = New-Object System.Collections.Generic.List[string]
    foreach ($root in @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT)) {
        if ($root) { $candidates.Add((Join-Path $root "platform-tools\adb.exe")) }
    }

    # local.properties is gitignored and holds sdk.dir with backslashes and ':'
    # escaped, e.g. ``sdk.dir=C\:\\Users\\me\\AppData\\Local\\Android\\Sdk``.
    $repoRoot = Get-RepoRoot
    $local = Join-Path $repoRoot "local.properties"
    if (Test-Path $local) {
        $line = Get-Content $local | Where-Object { $_ -match '^\s*sdk\.dir\s*=' } | Select-Object -First 1
        if ($line) {
            $sdk = ($line -replace '^\s*sdk\.dir\s*=\s*', '') -replace '\\\\', '\' -replace '\\:', ':'
            if ($sdk) { $candidates.Add((Join-Path $sdk "platform-tools\adb.exe")) }
        }
    }
    if ($env:LOCALAPPDATA) {
        $candidates.Add((Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"))
    }

    foreach ($candidate in $candidates) {
        if ($candidate -and (Test-Path $candidate)) { return $candidate }
    }
    throw "adb not found. Set ANDROID_HOME or put platform-tools on PATH."
}

function Get-Devices($adb) {
    # ``adb devices`` prints a header, then '<serial>\t<state>' lines.
    & $adb devices 2>$null |
        Select-Object -Skip 1 |
        ForEach-Object {
            $parts = $_ -split '\s+'
            if ($parts.Count -ge 2 -and $parts[1] -eq "device") { $parts[0] }
        }
}

$adb = Resolve-Adb

if ($List) {
    Write-Host "adb: $adb"
    $all = & $adb devices 2>$null
    $all | ForEach-Object { Write-Host $_ }
    return
}

if ($StartServer) {
    & $adb start-server | Out-Null
}

$devices = @(Get-Devices $adb)
if ($devices.Count -eq 0 -and $Connect) {
    Write-Host "connecting to $Connect ..."
    & $adb connect $Connect
    $devices = @(Get-Devices $adb)
}
if ($devices.Count -eq 0) {
    throw "no device in 'device' state. Connect one, enable wireless debugging, or pass -Connect host:port."
}

if (-not $Serial) {
    if ($devices.Count -ne 1) {
        throw "multiple devices ($($devices -join ', ')); pass -Serial."
    }
    $Serial = $devices[0]
}
if ($devices -notcontains $Serial) {
    throw "device '$Serial' is not among: $($devices -join ', ')"
}

$repoRoot = Get-RepoRoot
if (-not [System.IO.Path]::IsPathRooted($OutDir)) {
    $OutDir = Join-Path $repoRoot $OutDir
}

if (-not $Name) {
    $Name = "shot_" + (Get-Date -Format "yyyyMMdd_HHmmss") + ".png"
}
if (-not $Name.EndsWith(".png")) { $Name += ".png" }
$dest = Join-Path $OutDir $Name

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$remote = "/sdcard/xiangqi_screenshot.png"
Write-Host "device:   $Serial"
Write-Host "capturing to $dest"
& $adb -s $Serial shell screencap -p $remote
if ($LASTEXITCODE -ne 0) { throw "adb screencap failed ($LASTEXITCODE)" }
& $adb -s $Serial pull $remote $dest
if ($LASTEXITCODE -ne 0) { throw "adb pull failed ($LASTEXITCODE)" }
& $adb -s $Serial shell rm -f $remote | Out-Null

$size = (Get-Item $dest).Length
if ($size -le 0) { throw "capture is empty: $dest" }

Write-Host "wrote $dest ($size bytes)"
Write-Output $dest
