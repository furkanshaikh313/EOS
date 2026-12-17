# Development kit

## What you need

| Tool | Version |
| --- | --- |
| JDK | 17 or 21 (Java 25 does not work with this Gradle) |
| Gradle | 8.14.3, through the wrapper |
| Android platform | 36 |
| Build Tools | 35.0.0 |
| NDK | 28.2.13676358 |
| CMake | 3.22.1 |
| Platform-Tools | any recent version, for `adb` |
| Python 3 with Pillow | only for the scripts in `tools/testing` |

`tools/build-android.ps1` uses a private copy of these tools from `.android-toolchain/` if that folder exists, and otherwise your own `JAVA_HOME` and `ANDROID_HOME`. Git ignores the folder. It reached about 15 GB on the original machine, of which the virtual phone and its system image were about 10 GB.

```
.android-toolchain/
  jdk-21…/          Java
  gradle-8.14.3/    Gradle, so that no download is needed
  gradle-home/      Gradle's cache, which makes offline builds possible
  sdk/              Android SDK, NDK, CMake, emulator, adb
  android-user/avd/ the virtual phone
```

## First build

```powershell
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File ./tools/fetch-android-cores.ps1
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File ./tools/build-android.ps1
```

The first script downloads the eight emulator cores for both processor types into `app/src/main/jniLibs/`. They are Libretro's *nightly* builds, so downloads from different days can differ. Add `-Offline` to the second script once everything has been downloaded.

On macOS or Linux, run `./gradlew :app:assembleDebug :app:lintDebug`.

Results:

- APK: `app/build/outputs/apk/debug/app-debug.apk` (about 25 MB)
- Lint report: `app/build/reports/lint-results-debug.txt`

## Installing

```powershell
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

`-r` keeps games and saves. Never uninstall first. A build made on another computer has a different debug key, so Android will refuse to install it over this one.

## Debugging

```powershell
adb logcat -s Delta DeltaCore AndroidRuntime
```

- `Delta` is the app, and `DeltaCore` is output from the emulator cores.
- Without a cable, use **Settings → Share logs** in the app.
- The debug build allows `adb shell run-as org.delta.android` to look at private files.
- Start a game directly, using its 40-character ID from the library database:

```powershell
adb shell am start -n org.delta.android/.LibraryActivity -a org.delta.android.PLAY --es game <id>
```

## Virtual phone tips

- Start the emulator with `-gpu host`; software graphics are too slow to judge smoothness.
- `-no-audio` only disconnects the PC's speakers. Android still mixes the sound, so it can be measured.
- Rotate with `adb shell wm user-rotation lock 0` (upright) or `1` (sideways), **while a game is open**.
- If it becomes sluggish, for example after the PC sleeps, restart it. Results from an overloaded emulator are misleading.
- In Git Bash, set `MSYS_NO_PATHCONV=1`, or paths such as `/sdcard` are rewritten.
- Gradle's background process can keep a build command waiting after it has finished. `gradle --stop` ends it.
