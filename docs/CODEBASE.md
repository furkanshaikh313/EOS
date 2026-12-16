# Codebase guide

```
app/                    the Android app
  src/main/java/org/delta/android/
  src/main/cpp/         the bridge to Libretro cores
  src/main/assets/      OpenVGDB (titles, covers) and CheatBase
  src/main/res/         icon, theme, backup rules
  src/main/jniLibs/     downloaded cores, not in Git
legacy/ios/             Delta's original iOS source, for reference only
modules/                standalone modules: threeds-core (EOS uses it for 3DS), zip-import (only the 3DS test app uses it)
tools/                  build, core download and test scripts
  3ds-test/             separate app that measures 3DS speed; not part of EOS
docs/                   these documents
```

## Java files

| File | Responsibility |
| --- | --- |
| `LibraryActivity` | Library screen, search, filters, import, settings, BIOS and skin files, covers, shortcuts |
| `GameStore` | Game database, import with size limits, save paths, metadata and cheat lookup |
| `Backup` | One-file backup, checking it, and merging it into this install |
| `Console` | The eight systems: names, cores, colors, file extensions |
| `PlayerActivity` | Game screen, pause menu, keyboard and controller input, sensors, skin picker, collapse and one-screen buttons |
| `ThreeDsActivity` | The game screen for 3DS games, in its own process |
| `PlayerView` | Draws the picture and controls, lays them out, and turns touches into input |
| `EmulatorSession` | The worker: runs the core, timing, audio, microphone, saves, cheats |
| `FramePacer` | Turns screen refreshes into game frames |
| `BuiltInSkin` | Colors of the built-in skins for each console |
| `SkinStore` | Installed skins and each console's choice |
| `ControllerSkin` | Reads `.deltaskin` files |
| `SaveStatesDialog` | Save and load screens, backups |
| `CheatList`, `CheatsDialog` | Stored cheats; the cheat editor and search |
| `GameInfo` | Live details read from a recognised game's memory; picks the reader by cartridge header |
| `GameBoyReader`, `Gen3Reader`, `Gen4Reader`, `Gen5Reader` | Live details in Red/Blue/Yellow and Gold/Silver/Crystal; Ruby to LeafGreen; Diamond to SoulSilver; Black to White 2: the team, the player, the bag, the dex, the PC boxes, the battle in progress and badge art |
| `KantoMap`, `HoennMap`, `SinnohMap`, `JohtoMap`, `TownMap`, `DsImage` | The region maps drawn from the player's ROM (FireRed/LeafGreen, Ruby/Sapphire/Emerald, Diamond/Pearl/Platinum, HeartGold/SoulSilver, the Game Boy games), and a reader for the DS games' palette, tile and tile-map files |
| `CompanionView` | The companion: docked under the game in portrait and refreshed live, or full screen from the pause menu; Home, Party, Dex, Map, Bag, More (Boxes, Guide, Nuzlocke) and Battle tabs in rounded cards |
| `NuzlockeRun` | One game's challenge run: first encounters, catches and faints, filled in from the live reads |
| `Logs`, `LogProvider`, `EosApp` | Log files, the shared report, startup |
| `Ui` | Shared colors, buttons, text and layout helpers |

`retro_session.cpp` implements the Libretro callbacks: video, audio, input, options, OpenGL and microphone. `libretro.h` is the upstream header; do not edit it.

## Where settings live

| Store | Keys |
| --- | --- |
| `settings` (library process) | `mute`, `smooth`, `haptics`, `motion`, `mic` |
| `playback` (player) | `speed-<CONSOLE>`, `skin-opacity`, `companion-docked`, `companion-docked-ds`, `collapsed-<CONSOLE>-upright`, `collapsed-<CONSOLE>-sideways` |
| `game-<sha1>` (player) | `cheat-list`, `skin`, `top-screen-only`, `nuzlocke-on`, `nuzlocke-run`, save names and locks; `cheats` is an older format that is still read |
| `playback-3ds` (3DS player) | Whether the controls are collapsed in 3DS games. A 3DS game's `game-<sha1>` also has `compatible` |
| `controller-mappings` (player) | Button remapping |
| `files/skins/<CONSOLE>/choice.txt` | The console's skin |

## Inside `PlayerView`

- `layoutControls` divides the screen, `placeControls` positions each button, and `placeMenu` positions Pause, the collapse tab and the screens button.
- `drawDeck` draws the body, and `drawControl` each button.
- `look()` gives the skin actually in use: a collapsed panel uses Clear, except for Retro, which keeps its own buttons.
- `usingSkin()` is true for an imported skin, and false while collapsed or in one-screen mode. Those modes use the built-in layout, because a skin's artwork has a fixed shape.

## Recipes

**Add a built-in skin:** add a value to `BuiltInSkin`, then give it a `theme` and `face` and `faceInk` colors. The picker lists it automatically. Anything beyond colors is drawn in `PlayerView`; follow the `retro()` checks.

**Move a button:** change `placeControls`, then check every combination in [TESTING.md](TESTING.md).

**Add a pause menu item:** add the label and the matching `case` in `PlayerActivity`. The numbers depend on position.

**Change a core option:** see `Session::open` in `retro_session.cpp`.

**Add a system:** add it to `Console`, add its core to `tools/fetch-android-cores.ps1`, then add colors in `BuiltInSkin` and a layout in `PlayerView`.

## Traps

- **Overlay buttons must be `INVISIBLE`, not `GONE`.** They can be updated in the middle of layout, and a `GONE` view stays unmeasured and never appears.
- **Cheat length:** some cores copy a code into a 256-byte buffer and crash beyond it. `CheatList.active` splits long codes. Cheats are reapplied at launch, so a bad one would crash the game every time.
- **Button IDs follow Libretro.** On Genesis, the A, B and C labels map to `Y`, `B` and `A`.
- **The DS picture** is both screens in one image, with the top one first. The bottom half is the touch screen.
- **Modes combine.** Check one-screen mode wherever `collapsed` is checked.
- **Line endings:** this code is edited on Windows. Scripts that change files should keep each file's existing line endings.
- **`Delta` names** remain in the package, log tag, database, theme and some messages. They are harmless. Do not rename the package.
