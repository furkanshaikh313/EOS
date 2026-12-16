# Downloads Azahar's official Android core and checks it. Pass -Zip to use a copy you already have.
param([string] $Zip)

$ErrorActionPreference = 'Stop'
$version = '2127.1.1'
$expected = '15d2fbd0832268f5c5ddb978b4a72394825d938e547837e0b620154936a371f0'
$output = Join-Path $PSScriptRoot 'src/main/jniLibs/arm64-v8a'
$work = Join-Path ([IO.Path]::GetTempPath()) ([Guid]::NewGuid())
New-Item -ItemType Directory -Path $work | Out-Null
try {
    if (!$Zip) {
        $Zip = Join-Path $work 'core.zip'
        $ProgressPreference = 'SilentlyContinue'
        Invoke-WebRequest -UseBasicParsing -OutFile $Zip -Uri "https://github.com/azahar-emu/azahar/releases/download/$version/azahar-libretro-android-arm64-v8a-$version.zip"
    }
    $actual = (Get-FileHash -LiteralPath $Zip -Algorithm SHA256).Hash
    if ($actual -ne $expected) { throw "The core does not match the published checksum: $actual" }
    Expand-Archive -LiteralPath $Zip -DestinationPath (Join-Path $work 'core')
    New-Item -ItemType Directory -Force -Path $output | Out-Null
    Copy-Item -Force -LiteralPath (Join-Path $work 'core/azahar_libretro.so') -Destination (Join-Path $output 'libazahar_libretro.so')
    Write-Output "Azahar $version is ready."
} finally {
    Remove-Item -LiteralPath $work -Recurse -Force
}
