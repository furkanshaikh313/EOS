param(
    [ValidateSet('arm64-v8a', 'x86_64')]
    [string[]] $Abi = @('arm64-v8a', 'x86_64')
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$root = Split-Path $PSScriptRoot
$cores = @('nestopia', 'snes9x', 'mupen64plus_next_gles3', 'gambatte', 'vbam', 'melondsds', 'genesis_plus_gx')
$base = 'https://buildbot.libretro.com/nightly/android/latest'
$curl = Get-Command curl.exe -ErrorAction SilentlyContinue
if (!$curl) { $curl = Get-Command curl -CommandType Application }

foreach ($architecture in $Abi) {
    $output = Join-Path $root "app/src/main/jniLibs/$architecture"
    New-Item -ItemType Directory -Force $output | Out-Null
    foreach ($core in $cores) {
        $binary = "${core}_libretro_android.so"
        $target = Join-Path $output "lib$binary"
        if (Test-Path -LiteralPath $target) { continue }
        $download = Join-Path $output "$binary.zip.part"
        $extracted = Join-Path $output "$binary.part"
        try {
            & $curl.Source --fail --silent --show-error --location --retry 2 --connect-timeout 20 --output $download "$base/$architecture/$binary.zip"
            if ($LASTEXITCODE) { throw "Download failed for $architecture/$binary" }
            $archive = [IO.Compression.ZipFile]::OpenRead($download)
            try {
                $entry = $archive.GetEntry($binary)
                if (!$entry) { throw "The archive does not contain $binary" }
                [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $extracted, $true)
            } finally {
                $archive.Dispose()
            }
            Move-Item -LiteralPath $extracted -Destination $target
            Write-Output "Installed $architecture/$binary"
        } finally {
            Remove-Item -LiteralPath $download,$extracted -ErrorAction SilentlyContinue
        }
    }
}
