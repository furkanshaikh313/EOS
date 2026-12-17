# EOS for Android

This workspace builds EOS, an Android port of Delta, for Android 8.0 or newer on 64-bit ARM or x86-64. The app uses an Android game library, the system file picker, and a native Libretro player. [The original Delta repository](https://github.com/rileytestut/Delta) is the upstream reference. The supplied Apple source and Xcode projects are archived under [legacy/ios](legacy/ios/README.md).

The full project context, including architecture, design, development history and working instructions, is in [docs](docs/README.md).

## Build and install

On Windows, run the following from PowerShell. The build script uses the workspace's JDK 21 and Android SDK when available. On a fresh checkout, set `JAVA_HOME` to JDK 17 or 21 and point `ANDROID_HOME` to an Android SDK with Platform 36, Build Tools 35.0.0, NDK 28.2.13676358, CMake 3.22.1, and Platform-Tools.

```powershell
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File ./tools/fetch-android-cores.ps1
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File ./tools/build-android.ps1
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

If `adb` is unavailable on your PATH, use `& ./.android-toolchain/sdk/platform-tools/adb.exe install -r app/build/outputs/apk/debug/app-debug.apk` with the workspace SDK.

The Gradle wrapper version is 8.14.3. If a direct `gradlew` invocation reports `Unsupported class file major version 69`, set `JAVA_HOME` to JDK 17 or 21 in that shell. Set the same JDK under **Gradle JDK** if you build from Android Studio.

On macOS or Linux, use `./gradlew :app:assembleDebug :app:lintDebug` with that JDK. The core fetcher also runs under PowerShell 7 on macOS and Linux with `curl` installed. It installs eight Libretro libraries for each ABI under `app/src/main/jniLibs`, and the 3DS core, which is 64-bit ARM only, in `modules/threeds-core`. The debug build packages those libraries and can run offline after installation.

## Play and manage games

- Use **Import** for ROMs and ZIPs, **Search games** to filter by title, and the console buttons to browse one system.
- Long-press a game to rename it, replace its cover, transfer an in-game save, or remove the ROM while keeping your saves.
- The pause menu has unlimited save states with previews, names, locks and backups, one-file backup and restore for moving to a new install, a quick slot, automatic saves, a cheat list with CheatBase lookup, fast-forward from 1.5× to 9×, hold buttons, and controller remapping.
- You can save the current gameplay frame as a PNG from the pause menu or reopen recent games from Android launcher shortcuts.
- Install compatible BIOS files and controller skins via **Settings → Files**. Pick between built-in and imported skins, per game or per console, from the pause menu. Standard phone and tablet layouts support PNG or PDF artwork and mapped controls. The built-in controls are used for unsupported layouts.
- The physical-controller defaults follow Android controller events. Keyboard defaults include arrows, **Z/X** for **A/B**, **Enter** for **Start**, **F5** for quick save, **F8** for quick load, and **Tab** for fast-forward.
- Nintendo DS has a **Mic** button. It simulates blowing by default, and Settings can enable the device microphone. Settings can also enable Game Boy Advance motion controls on devices with motion sensors.
- Encrypted Nintendo DS ROMs require matching DS BIOS files. Nintendo 64 requires OpenGL ES 3.0.
- In-game save transfer accepts raw files supported by the selected core. Use in-game saves for an iOS migration. Importing iOS save states is currently unavailable.

| System | Android core | File extensions |
| --- | --- | --- |
| NES | [Nestopia UE](https://github.com/libretro/nestopia) | `.nes` |
| SNES | [Snes9x](https://github.com/libretro/snes9x) | `.smc`, `.sfc`, `.fig` |
| Nintendo 64 | [Mupen64Plus-Next](https://github.com/libretro/mupen64plus-libretro-nx), GLES 3 | `.n64`, `.z64`, `.v64` |
| Game Boy / Color | [Gambatte](https://github.com/libretro/gambatte-libretro) | `.gb`, `.gbc` |
| Game Boy Advance | [VBA-M](https://github.com/libretro/vbam-libretro); [gpSP](https://github.com/libretro/gpsp) for link play, also with RetroArch | `.gba` |
| Nintendo DS | [melonDS DS](https://github.com/JesseTG/melonds-ds) | `.nds` |
| Nintendo 3DS | [Azahar](https://azahar-emu.org) | `.3ds`, `.cci`, `.cxi`, `.3dsx` (decrypted) |
| Genesis / Mega Drive | [Genesis Plus GX](https://github.com/libretro/Genesis-Plus-GX) | `.gen`, `.bin`, `.md`, `.smd` |

This port covers the local library and gameplay. Delta Sync and its version history, RetroAchievements, app icon variants, AirPlay, Handoff, marketplace and Patreon integrations, event downloads, and Nintendo DS online services are outside the current implementation.

The Delta source license is in [COPYING](COPYING). The separately fetched emulator cores have their own upstream licenses. The [Libretro build catalog](https://buildbot.libretro.com/nightly/android/latest/arm64-v8a/) provides the Android binaries used for local development.
