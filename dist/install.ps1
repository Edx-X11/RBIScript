# RBIScript installer for Windows (PowerShell 5.1+).
#   irm https://script.etworks.xyz/install.ps1 | iex
# Installs the latest rbis.jar and the rbis.cmd launcher into %LOCALAPPDATA%\RBIScript\bin, checking every download
# against the release's SHA256SUMS, adds that folder to your user PATH and lets .rbis files run with rbis (for your
# account only; no admin needed). Set $env:RBIS_INSTALL to use another folder, or $env:RBIS_NO_FILE_TYPE = '1' to skip
# the file type.
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$repo = 'Edx-X11/RBIScript'
$dest = if ($env:RBIS_INSTALL) { $env:RBIS_INSTALL } else { Join-Path $env:LOCALAPPDATA 'RBIScript\bin' }
$base = if ($env:RBIS_DOWNLOAD_BASE) { $env:RBIS_DOWNLOAD_BASE } else { "https://github.com/$repo/releases/latest/download" }

Write-Host 'RBIScript  ·  installing into ' -ForegroundColor Magenta -NoNewline
Write-Host $dest
$tmp = Join-Path ([IO.Path]::GetTempPath()) ("rbis-" + [Guid]::NewGuid())
New-Item -ItemType Directory -Path $tmp | Out-Null
try {
    Invoke-WebRequest "$base/SHA256SUMS" -OutFile "$tmp\SHA256SUMS" -UseBasicParsing
    $sums = @{}
    foreach ($line in Get-Content "$tmp\SHA256SUMS") {
        $parts = $line.Trim() -split '\s+', 2
        if ($parts.Count -eq 2) { $sums[$parts[1].TrimStart('*')] = $parts[0].ToLowerInvariant() }
    }
    function Get-Checked([string]$name) {
        Invoke-WebRequest "$base/$name" -OutFile "$tmp\$name" -UseBasicParsing
        if (-not $sums.ContainsKey($name)) { throw "$name isn't listed in SHA256SUMS. Nothing was installed." }
        $actual = (Get-FileHash "$tmp\$name" -Algorithm SHA256).Hash.ToLowerInvariant()
        if ($actual -ne $sums[$name]) { throw "Checksum mismatch for ${name}: the download was damaged or changed. Nothing was installed." }
    }
    Get-Checked 'rbis.jar'
    Get-Checked 'rbis.cmd'
    New-Item -ItemType Directory -Force -Path $dest | Out-Null
    foreach ($f in 'rbis.jar', 'rbis.cmd') { Move-Item -Force "$tmp\$f" (Join-Path $dest $f) }
} finally {
    Remove-Item -Recurse -Force $tmp -ErrorAction SilentlyContinue
}
Write-Host 'Installed rbis. Checksums OK.'

if (-not $env:RBIS_NO_FILE_TYPE) {
    $classes = 'HKCU:\Software\Classes'
    $launcher = Join-Path $dest 'rbis.cmd'
    function Set-Default([string]$path, [string]$value) {
        New-Item -Path $path -Force | Out-Null
        Set-ItemProperty -Path $path -Name '(default)' -Value $value
    }
    Set-Default "$classes\.rbis" 'RBIScript.File'
    Set-ItemProperty -Path "$classes\.rbis" -Name 'Content Type' -Value 'text/x-rbiscript'
    Set-ItemProperty -Path "$classes\.rbis" -Name 'PerceivedType' -Value 'text'
    Set-Default "$classes\RBIScript.File" 'RBIScript file'
    Set-Default "$classes\RBIScript.File\shell" 'open'
    Set-Default "$classes\RBIScript.File\shell\run" 'Run with RBIScript'
    Set-Default "$classes\RBIScript.File\shell\run\command" "cmd.exe /k `"`"$launcher`" `"%1`"`""
    Set-Default "$classes\RBIScript.File\shell\open\command" "notepad.exe `"%1`""
    Write-Host 'Registered .rbis files: right-click one and choose Run with RBIScript.'
}

$userPath = [Environment]::GetEnvironmentVariable('Path', 'User')
if (-not (($userPath -split ';') -contains $dest)) {
    [Environment]::SetEnvironmentVariable('Path', ($userPath.TrimEnd(';') + ';' + $dest).TrimStart(';'), 'User')
    Write-Host "Added $dest to your PATH. Open a new terminal, then run: rbis"
} else {
    Write-Host 'Run: rbis'
}
if (-not (Get-Command java -ErrorAction SilentlyContinue)) {
    Write-Host 'Next: install Java 21 or newer:  winget install EclipseAdoptium.Temurin.21.JDK'
}
