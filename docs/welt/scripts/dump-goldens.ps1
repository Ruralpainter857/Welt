# dump-goldens.ps1 - Compiles and runs the standalone golden file generators
#
# Usage (from anywhere; paths are resolved relative to the script):
#   powershell -ExecutionPolicy Bypass -File docs\welt\scripts\dump-goldens.ps1
#
# The tools in docs/welt/golden-tools/*.java are compiled with javac (UTF-8, --release 17,
# Utils-2.2.0.jar on the classpath) into a temporary directory. The known generators are then
# run with their explicit output files, after which VerifyGolden replays the generated files
# and the existing example fixture.

$ErrorActionPreference = 'Stop'

# --- Paths: docs/welt/scripts -> docs/welt -> repository root
$scriptDir = $PSScriptRoot
$weltDir   = (Get-Item $scriptDir).Parent.FullName
$repoRoot  = (Get-Item $scriptDir).Parent.Parent.Parent.FullName

$goldenDir = Join-Path $weltDir 'golden-tools'
$utilsJar  = Join-Path $weltDir 'reference\Utils-2.2.0.jar'

# --- Find the tools
$javaFiles = @()
if (Test-Path $goldenDir) {
    $javaFiles = @(Get-ChildItem -Path $goldenDir -Filter '*.java' -File)
}

if ($javaFiles.Count -eq 0) {
    Write-Host 'No golden tools found'
    exit 0
}

if (-not (Test-Path $utilsJar)) {
    Write-Error "Utils-2.2.0.jar not found: $utilsJar"
    exit 1
}

# --- Java toolchain: JDK 17 or later, targeting Java 17
$jdkBins = @()
if ($env:JAVA_HOME) { $jdkBins += (Join-Path $env:JAVA_HOME 'bin') }
$jdkBins += (Join-Path $env:USERPROFILE '.jdks\jdk-17.0.12\bin')
$jdkBins += (Join-Path $env:USERPROFILE '.jdks\ms-21.0.9\bin')
$jdkBins += (Join-Path $env:ProgramFiles 'Java\jdk-17\bin')
$jdkBin = $jdkBins | Where-Object { Test-Path (Join-Path $_ 'javac.exe') } | Select-Object -First 1
if (-not $jdkBin) {
    $javacCommand = Get-Command javac.exe -ErrorAction SilentlyContinue
    if ($javacCommand) { $jdkBin = Split-Path $javacCommand.Source }
}
if (-not $jdkBin) { Write-Error 'No JDK found; install a JDK 17 or later, or set JAVA_HOME.'; exit 1 }
$javacExe = Join-Path $jdkBin 'javac.exe'
$javaExe = Join-Path $jdkBin 'java.exe'

# --- Temporary directory, removed at the end
$tempDir = Join-Path ([System.IO.Path]::GetTempPath()) ("welt-goldens-" + [guid]::NewGuid().ToString('N'))
$failed = 0

try {
    New-Item -ItemType Directory -Force -Path $tempDir | Out-Null

    # Compile all sources together, since the tools may refer to each other
    Write-Host "Compiling $($javaFiles.Count) tool(s) into $tempDir..."
    & $javacExe -encoding UTF-8 --release 17 -cp $utilsJar -d $tempDir @($javaFiles | ForEach-Object { $_.FullName })
    if ($LASTEXITCODE -ne 0) {
        Write-Error "javac failed (exit code $LASTEXITCODE)."
        exit 1
    }

    # Dumper outputs are written to their canonical workspace files.
    $fullCp = "$tempDir;$utilsJar"
    $goldenDir = Join-Path $repoRoot 'welt-native\golden'
    $dumpers = @(
        @{ Class = 'DumpGoldenNoise'; Output = (Join-Path $goldenDir 'perlin-golden.txt') },
        @{ Class = 'DumpGoldenRandom'; Output = (Join-Path $goldenDir 'java-random-golden.txt') },
        @{ Class = 'DumpGoldenRandomEdge'; Output = (Join-Path $goldenDir 'java-random-edge.txt') }
    )
    foreach ($dumper in $dumpers) {
        Write-Host "Generating $($dumper.Output)"
        & $javaExe -cp $fullCp $dumper.Class $dumper.Output
        if ($LASTEXITCODE -ne 0) { throw "$($dumper.Class) failed (exit code $LASTEXITCODE)." }
    }
    $verifyFiles = @(
        (Join-Path $goldenDir 'perlin-golden.txt'),
        (Join-Path $goldenDir 'java-random-golden.txt'),
        (Join-Path $goldenDir 'java-random-edge.txt'),
        (Join-Path $weltDir 'golden-tools\example-golden.txt')
    ) | Where-Object { Test-Path -LiteralPath $_ -PathType Leaf }
    Write-Host 'Verifying the golden files with Java...'
    & $javaExe -cp $fullCp VerifyGolden @verifyFiles
    if ($LASTEXITCODE -ne 0) { throw "VerifyGolden failed (exit code $LASTEXITCODE)." }
    Write-Host "Done: $($dumpers.Count) files generated and $($verifyFiles.Count) files verified."
    exit 0
}
finally {
    if (Test-Path $tempDir) {
        Remove-Item -Path $tempDir -Recurse -Force -ErrorAction SilentlyContinue
    }
}
