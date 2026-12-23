$ErrorActionPreference = 'Stop'

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$ProjectDir = Resolve-Path (Join-Path $ScriptDir '..')
$RepoRoot = Resolve-Path (Join-Path $ProjectDir '..\..')
$SchemaDir = Join-Path $ProjectDir 'src-jmh\schemas'
$OutRoot = Join-Path $ProjectDir 'src-jmh'
$ZezeGenDir = Join-Path $ProjectDir 'src-jmh-gen'
$ZezeSrcTmpDir = Join-Path $ProjectDir 'build\tmp\codec-zeze-src'
$ToolsDir = Join-Path $ProjectDir 'build\tmp\codec-tools'

$ProtocVersion = '4.30.2'
$FlatcVersion = '25.2.10'
$GenProjectDir = Join-Path $RepoRoot 'Gen'
$ProtocExe = Join-Path $ToolsDir "protoc-$ProtocVersion-windows-x86_64.exe"
$FlatcZip = Join-Path $ToolsDir "flatc-$FlatcVersion-windows.zip"
$FlatcDir = Join-Path $ToolsDir "flatc-$FlatcVersion"
$FlatcExe = Join-Path $FlatcDir 'flatc.exe'

if (-not (Test-Path $GenProjectDir)) {
    throw "Missing Gen project at $GenProjectDir."
}

New-Item -ItemType Directory -Force -Path $ToolsDir | Out-Null

if (-not (Test-Path $ProtocExe)) {
    $protocUrls = @(
        "https://repo.huaweicloud.com/repository/maven/com/google/protobuf/protoc/$ProtocVersion/protoc-$ProtocVersion-windows-x86_64.exe",
        "https://repo1.maven.org/maven2/com/google/protobuf/protoc/$ProtocVersion/protoc-$ProtocVersion-windows-x86_64.exe"
    )
    $downloaded = $false
    foreach ($url in $protocUrls) {
        try {
            Write-Host "Downloading protoc $ProtocVersion from $url ..."
            Invoke-WebRequest -Uri $url -OutFile $ProtocExe -MaximumRedirection 5 -TimeoutSec 120
            $downloaded = $true
            break
        } catch {
            Write-Warning "Failed to download from $url : $_"
        }
    }
    if (-not $downloaded) {
        throw "Unable to download protoc $ProtocVersion"
    }
}

if (-not (Test-Path $FlatcExe)) {
    if (-not (Test-Path $FlatcZip)) {
        $flatcUrl = "https://github.com/google/flatbuffers/releases/download/v$FlatcVersion/Windows.flatc.binary.zip"
        Write-Host "Downloading flatc $FlatcVersion from $flatcUrl ..."
        Invoke-WebRequest -Uri $flatcUrl -OutFile $FlatcZip -MaximumRedirection 5 -TimeoutSec 120
    }
    New-Item -ItemType Directory -Force -Path $FlatcDir | Out-Null
    Expand-Archive -Path $FlatcZip -DestinationPath $FlatcDir -Force
    if (-not (Test-Path $FlatcExe)) {
        $found = Get-ChildItem -Path $FlatcDir -Filter 'flatc.exe' -Recurse | Select-Object -First 1
        if (-not $found) {
            throw "flatc.exe not found inside $FlatcZip"
        }
        $FlatcExe = $found.FullName
    }
}

Write-Host "Tool versions:"
& $ProtocExe --version
& $FlatcExe --version

if (Test-Path $ZezeGenDir) {
    Remove-Item -Recurse -Force $ZezeGenDir
}
New-Item -ItemType Directory -Force -Path $ZezeGenDir | Out-Null
if (Test-Path $ZezeSrcTmpDir) {
    Remove-Item -Recurse -Force $ZezeSrcTmpDir
}
New-Item -ItemType Directory -Force -Path $ZezeSrcTmpDir | Out-Null

$CodecBenchOut = Join-Path $OutRoot 'codecbench'
if (Test-Path $CodecBenchOut) {
    Remove-Item -Recurse -Force $CodecBenchOut
}
New-Item -ItemType Directory -Force -Path $CodecBenchOut | Out-Null

Write-Host "Generating Zeze Java beans from codec_bench.xml (using current Gen/ source) ..."
Push-Location $SchemaDir
try {
    & dotnet run --project $GenProjectDir -c Release -- 'codec_bench.xml'
    if ($LASTEXITCODE -ne 0) {
        throw "dotnet run Gen exited with code $LASTEXITCODE"
    }
} finally {
    Pop-Location
}

Write-Host "Generating Protobuf Java classes from codec_bench.proto ..."
& $ProtocExe "--proto_path=$SchemaDir" "--java_out=$OutRoot" (Join-Path $SchemaDir 'codec_bench.proto')
if ($LASTEXITCODE -ne 0) {
    throw "protoc exited with code $LASTEXITCODE"
}

Write-Host "Generating FlatBuffers Java classes from codec_bench.fbs ..."
& $FlatcExe --java -o $OutRoot (Join-Path $SchemaDir 'codec_bench.fbs')
if ($LASTEXITCODE -ne 0) {
    throw "flatc exited with code $LASTEXITCODE"
}

Write-Host "Done. Generated files under $ZezeGenDir :"
Get-ChildItem -Path $ZezeGenDir -Recurse -File | ForEach-Object {
    Write-Host ("  " + $_.FullName.Substring($ProjectDir.Path.Length + 1))
}
Write-Host "Done. Generated files under $CodecBenchOut :"
Get-ChildItem -Path $CodecBenchOut -Recurse -File | ForEach-Object {
    Write-Host ("  " + $_.FullName.Substring($ProjectDir.Path.Length + 1))
}
