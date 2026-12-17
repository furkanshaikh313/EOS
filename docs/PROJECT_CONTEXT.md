# Project context

## What EOS is

EOS is an open-source retro gaming app for Android. People add game files they own, and EOS keeps them in one library with save states, cheats, fast forward, controller support and controller skins.

It began as an Android port of [Delta](https://github.com/rileytestut/Delta), the iOS app. The iOS screens were not translated: the Android app is written in Java, and emulation comes from [Libretro](https://www.libretro.com/) cores. The name and icon are EOS's own. Eos is the Greek goddess of dawn, which is why the icon is a rising sun.

| | |
| --- | --- |
| App name | EOS |
| Application ID | `org.delta.android` |
| Version | 2.0 (version code 11) |
| Android | 8.0 (API 26) and newer, target API 36 |
| Processors | `arm64-v8a`, `x86_64` |
| Language | Java 17, plus one C++ file for the core bridge |
| Systems | NES, SNES, N64, GB/GBC, GBA, DS, 3DS, Genesis |

**The application ID still says `delta` on purpose.** Changing it would make Android treat EOS as a different app, so existing users would lose their games and saves.

## Goals

1. Look and feel as polished as Delta. Looks and smoothness matter equally.
2. Cover Delta's everyday conveniences: saves, cheats, speeds, skins.
3. Make good use of the screen in every orientation.
4. Never lose a player's progress.
5. When something fails, say so plainly and make it easy to report.

## Current state

- All seven systems open and run on the Android emulator.
- It is a **debug build signed with a development key**: fine for testing, not for an app store.
- It has had limited use on a real phone. That found two problems the emulator tests had missed: a DS launch failure and missing sound. The first is fixed. The fix for the second is in this branch and **has not yet been confirmed on the phone**.

## Limits that matter

- **Signing key:** moving to a release key later forces users to uninstall, which deletes their data. Create that key before sharing EOS widely.
- **No backup:** Android backup is off, so uninstalling removes games and saves. In-game saves can be exported by hand.
- **Save states belong to a core.** They cannot move between cores, or to and from iOS. In-game saves can.

## Content and licenses

- EOS includes no games and no BIOS files. Never commit either.
- The app is under the [GNU AGPL v3](../COPYING), inherited from Delta. Anyone who receives an APK must be able to get the matching source.
- The 3DS core, Azahar, is GPLv3, which is compatible with EOS's license.
- The cores are fetched separately and have their own licenses. **Snes9x and Genesis Plus GX do not allow commercial use**, so a build containing them cannot be sold.
- Delta's own artwork, including its "Standard" skins, belongs to its creator and is not bundled in the app. The Retro skin is original drawing code.
- EOS is not affiliated with Delta or any console maker.
- Describe it publicly as a *retro game player* or *retro gaming app*, without console brands, and never as something it is not.
