# Builds the 3DS speed test with EOS's own tools. Cores go in app/src/main/jniLibs/ and stay out of Git.
$ErrorActionPreference = 'Stop'
$toolchain = Join-Path (Split-Path (Split-Path $PSScriptRoot)) '.android-toolchain'
$env:JAVA_HOME = (Get-ChildItem -LiteralPath $toolchain -Directory -Filter 'jdk-21*' | Select-Object -First 1).FullName
$env:ANDROID_HOME = Join-Path $toolchain 'sdk'
$env:GRADLE_USER_HOME = Join-Path $toolchain 'gradle-home'
$gradle = (Get-ChildItem -Path (Join-Path $toolchain 'gradle-*/bin/gradle.bat') | Select-Object -First 1).FullName
& $gradle -p $PSScriptRoot ':app:assembleDebug' ':app:lintDebug' ':zip-import:check' ':threeds-core:assembleRelease' --offline
exit $LASTEXITCODE
