# rebuild-native.ps1 - Rebuilds the native libraries and copies them into the WPCore resources.
#
# Usage (from anywhere; paths are resolved relative to the script):
#   powershell -ExecutionPolicy Bypass -File docs\welt\scripts\rebuild-native.ps1
#
# Steps:
#   1. Find cargo on the PATH, in CARGO_HOME, or in the default rustup installation.
#   2. Run cargo build --release on the welt-native workspace.
#   3. Copy the libraries to the native resources of the current platform.
#
# Does not clean, use git or install anything. RUSTUP_HOME, CARGO_HOME and
# CARGO_TARGET_DIR are respected when set.

$ErrorActionPreference = 'Stop'

# --- Paths: docs/welt/scripts -> repository root, three levels up
$scriptDir = $PSScriptRoot
$repoRoot  = (Get-Item $scriptDir).Parent.Parent.Parent.FullName

$manifestPath = Join-Path $repoRoot 'welt-native\Cargo.toml'
if (-not (Test-Path $manifestPath)) {
    Write-Error "Manifest not found: $manifestPath"
    exit 1
}

# --- Find cargo: PATH, CARGO_HOME, then the default rustup installation
$cargoCommand = Get-Command cargo -CommandType Application -ErrorAction SilentlyContinue
if ($cargoCommand) {
    $cargoExe = $cargoCommand.Source
} else {
    $cargoHome = if ($env:CARGO_HOME) { $env:CARGO_HOME } else { Join-Path $env:USERPROFILE '.cargo' }
    $cargoExe = Join-Path $cargoHome 'bin\cargo.exe'
    if (-not (Test-Path -LiteralPath $cargoExe -PathType Leaf)) {
        $toolsRust = Join-Path $env:SystemDrive 'tools\rust'
        $toolsCargo = Join-Path $toolsRust 'cargo\bin\cargo.exe'
        if (Test-Path -LiteralPath $toolsCargo -PathType Leaf) {
            $cargoExe = $toolsCargo
            if ((-not $env:RUSTUP_HOME) -and (Test-Path (Join-Path $toolsRust 'rustup'))) {
                $env:RUSTUP_HOME = Join-Path $toolsRust 'rustup'
            }
            if (-not $env:CARGO_HOME) {
                $env:CARGO_HOME = Join-Path $toolsRust 'cargo'
            }
        }
    }
}
if (-not (Test-Path -LiteralPath $cargoExe -PathType Leaf)) {
    Write-Error "Cargo not found. Install Rust with rustup or add its bin directory to the PATH. Looked for: $cargoExe"
    exit 1
}

# --- Target platform, for the NativeLoader resource path
if ($env:OS -ne 'Windows_NT') {
    Write-Error 'This script only copies Windows libraries. On Linux and macOS, use the Maven -Pnative profile.'
    exit 1
}
$nativeArch = switch ($env:PROCESSOR_ARCHITECTURE.ToLowerInvariant()) {
    'amd64' { 'x86_64' }
    'arm64' { 'aarch64' }
    default { Write-Error "Unsupported Windows architecture: $env:PROCESSOR_ARCHITECTURE"; exit 1 }
}

# --- Release build of the workspace
Write-Host "Building welt-native in release mode ($manifestPath)..."
& $cargoExe build --release --manifest-path $manifestPath
if ($LASTEXITCODE -ne 0) {
    Write-Error "cargo build failed (exit code $LASTEXITCODE); nothing was copied."
    exit 1
}

# --- Find the library that was built
if ($env:CARGO_TARGET_DIR) {
    $dllSource = Join-Path $env:CARGO_TARGET_DIR 'release\welt_core.dll'
} else {
    $dllSource = Join-Path $repoRoot 'welt-native\target\release\welt_core.dll'
}
if (-not (Test-Path $dllSource)) {
    Write-Error "Library not found after a successful build: $dllSource"
    exit 1
}

# --- Copy to the WPCore resources, creating the directory if needed
$dllDest = Join-Path $repoRoot ("WorldPainter\WPCore\src\main\resources\natives\windows-{0}\welt_core.dll" -f $nativeArch)
$destDir = Split-Path $dllDest -Parent
if (-not (Test-Path $destDir)) {
    New-Item -ItemType Directory -Force -Path $destDir | Out-Null
}
Copy-Item -Path $dllSource -Destination $dllDest -Force

$slicesSource = Join-Path (Split-Path $dllSource -Parent) 'welt_slices.dll'
if (-not (Test-Path $slicesSource)) {
    Write-Error "Library not found after a successful build: $slicesSource"
    exit 1
}
$slicesDest = Join-Path $destDir 'welt_slices.dll'
Copy-Item -Path $slicesSource -Destination $slicesDest -Force

Write-Host "Copied welt_core.dll and welt_slices.dll to $destDir"
exit 0
