# Archived iOS source

`ios/` contains the original supplied Delta source, dependency declarations, resources, and Xcode projects. Its submodule directories were empty in the source archive. The Android build starts at the Gradle project in the workspace root.

The Android library reuses OpenVGDB SHA‑1 lookups and Delta's supplied app icon. Android's document picker replaces the iOS importer, SQLite replaces the Core Data library, Android input events and an on-screen controller replace GameController and UIKit, and the Libretro JNI bridge replaces the Apple DeltaCore framework. Upstream DeltaCore at `869042a5699b19df3cf9f3369a950737ff818149` was used to review the emulation and controller skin interfaces.

| iOS source area | Android implementation |
| --- | --- |
| `AppDelegate`, scenes, launch and game selection | Android activity lifecycle, game grid, console filters and recent-game launcher shortcuts |
| `Importing`, `Database` and Core Data models | Android document picker, bounded ZIP import, SHA‑1 deduplication, SQLite, OpenVGDB and CheatBase |
| `Systems`, `Cores` and `Emulation` | Console registry, Android player activity and a Libretro bridge in a dedicated emulation process |
| Pause menus, saves and cheats | Android dialogs, atomic per-game state and save files, quick actions, cheats and screenshot export |
| Controller settings and skin configuration | Touch and hardware input, keyboard and controller mapping, and compatible Delta skin archives |
| `DeltaFeatures`, `DeltaPreviews`, and Apple build resources | Original source archived with its Xcode and CocoaPods files |

The current Android feature coverage and remaining platform integrations are listed in the [Android README](../README.md).
