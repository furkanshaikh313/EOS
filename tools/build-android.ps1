param(
    [switch] $Offline
)

$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot
$toolchain = Join-Path $root '.android-toolchain'
$bundledJdk = Get-ChildItem -LiteralPath $toolchain -Directory -Filter 'jdk-21*' -ErrorAction SilentlyContinue |
    Where-Object { Test-Path -LiteralPath (Join-Path $_.FullName 'bin/java.exe') -PathType Leaf } |
    Select-Object -First 1

$previousJava = $env:JAVA_HOME
$previousAndroid = $env:ANDROID_HOME
$previousGradle = $env:GRADLE_USER_HOME

Push-Location -LiteralPath $root
try {
    if ($bundledJdk) { $env:JAVA_HOME = $bundledJdk.FullName }
    $java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin/java.exe' } else { 'java.exe' }
    if (!(Get-Command $java -CommandType Application -ErrorAction SilentlyContinue)) {
        throw 'Set JAVA_HOME to a JDK 17 or 21 installation to build Delta.'
    }
    $javaVersion = & $java --version | Select-Object -First 1
    if ($javaVersion -notmatch '^(?:openjdk|java) (?<major>\d+)' -or [int]$Matches.major -notin (17..24)) {
        throw 'Delta uses Gradle 8.14.3. Set JAVA_HOME to JDK 17 or 21. Java 25 cannot run this build.'
    }

    $sdk = Join-Path $toolchain 'sdk'
    if (!$env:ANDROID_HOME -and !$env:ANDROID_SDK_ROOT -and (Test-Path -LiteralPath $sdk -PathType Container)) {
        $env:ANDROID_HOME = $sdk
    }
    $cache = Join-Path $toolchain 'gradle-home'
    if (!$env:GRADLE_USER_HOME -and (Test-Path -LiteralPath $cache -PathType Container)) {
        $env:GRADLE_USER_HOME = $cache
    }

    $gradle = Join-Path $root 'gradlew.bat'
    $distribution = Select-String -LiteralPath 'gradle/wrapper/gradle-wrapper.properties' -Pattern '^distributionUrl=.*?/gradle-(.+)-bin\.zip$'
    if ($distribution) {
        $gradleVersion = $distribution.Matches[0].Groups[1].Value
        $cachedGradle = Join-Path $toolchain "gradle-$gradleVersion/bin/gradle.bat"
        if (Test-Path -LiteralPath $cachedGradle -PathType Leaf) { $gradle = $cachedGradle }
    }

    $arguments = @(':app:assembleDebug', ':app:lintDebug')
    if ($Offline) { $arguments += '--offline' }
    & $gradle @arguments
    if ($LASTEXITCODE) { throw "Gradle exited with code $LASTEXITCODE." }
} finally {
    Pop-Location
    $env:JAVA_HOME = $previousJava
    $env:ANDROID_HOME = $previousAndroid
    $env:GRADLE_USER_HOME = $previousGradle
}
