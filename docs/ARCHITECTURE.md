# Architecture

```
┌──────────── main process ────────────┐      ┌───────────── ":emulation" process ─────────────┐
│ LibraryActivity                      │Intent│ PlayerActivity                                 │
│  game grid, import, settings, files  │─────▶│  pause menu, overlay buttons, keys, sensors    │
│                                      │      │   ├─ PlayerView       touch controls + picture │
│ GameStore (SQLite + files)           │      │   ├─ SaveStatesDialog / CheatsDialog           │
└──────────────────────────────────────┘      │   └─ EmulatorSession  worker thread            │
            ▲                                 │        │ JNI                                   │
            └──── shared private files ──────▶│   retro_session.cpp ──▶ lib<core>_libretro     │
                                              └────────────────────────────────────────────────┘
```

## Two processes

Games run in a separate process, so a crash inside an emulator core closes the game and not the library.

**Consequence:** a `SharedPreferences` file must not be shared between the two, because each process keeps its own cached copy. Settings reach the player as Intent extras. A console's chosen skin, which both sides use, is stored in a small file. Each process also writes its own log file.

## 3DS games

`ThreeDsActivity` plays them, in a third process, `:threeds`, through [`modules/threeds-core`](../modules/threeds-core/README.md).

- The Azahar core draws its own picture and opens only once per process. So the process ends with the game, and `LibraryActivity` waits for the last one to end before it starts another.
- The controller is the same `PlayerView`. `picturePlacement` tells the core where to draw.
- There are no save states, so leaving or restarting asks first.
- All 3DS saves are in `files/threeds/`, in the core's own layout. `Backup` copies whole saves and never mixes two. The one that does not continue is kept in `threeds/replaced/`.
- Its settings are in `playback-3ds`, as a preferences file must not be shared between processes.
- The core exists only for `arm64-v8a`. To test on an `x86_64` virtual phone, install with `adb install --abi arm64-v8a`, use Android's ANGLE with `debug.angle.feature_overrides_enabled=exposeES32ForTesting`, and turn on compatibility graphics.

## Threads in the player

| Thread | Work |
| --- | --- |
| Main | Touch, menus, and counting due frames on each screen refresh |
| Emulation worker (one) | Everything that touches the core: opening, running, saving, loading, cheats, audio |
| Skin loader (one) | Decoding imported skin artwork |

Libretro cores keep global state, so **only the worker may call into the core**, and only one session may be open at a time.

## Starting a game

1. `LibraryActivity` starts `PlayerActivity` with the game ID and settings.
2. `EmulatorSession.start` closes any earlier session, then loads the core with `dlopen`, the game, and its in-game save.
3. One silent frame runs, because some cores finish setting up only then.
4. The automatic save state is restored, cheats are applied, and playback begins.

## Frames

1. `Choreographer` signals each screen refresh, and `FramePacer` decides how many game frames are due.
   - Consoles run at about 59.7 or 60.1 frames per second. Rates within 0.6% of the display are locked to it, which avoids a regular hitch.
   - After a stall, the backlog is dropped rather than rushed through.
2. Work is queued only when the worker is idle, so a slow phone skips pictures instead of falling behind.
3. The core runs through JNI and returns pixels, which are drawn to a `SurfaceView`.
4. `PlayerView` sits above that surface with a hole where the picture shows, so it redraws only when buttons change.

Fast forward runs several frames per refresh, with a fractional remainder for speeds such as 1.5×. A 25 ms limit keeps the picture and buttons responsive if the phone cannot reach the chosen speed. Sound is off during fast forward.

N64 uses OpenGL ES 3. The core draws to an off-screen buffer, and the picture is read back with `glReadPixels`, which is a known cost on N64.

## Audio

`EmulatorSession.acceptAudio` receives each frame's samples and writes them to an `AudioTrack` without blocking.

- About 1/14 second is kept queued. Playback starts with that much silence, so one late frame is not heard.
- The speed is nudged by up to 0.8% to match the display clock.
- If a game cannot keep up and the queue runs low, playback slows with it instead of cutting out.
- On Android 12 and newer, the start threshold is set to the same short cushion. By default, Android waits for the *whole* buffer to fill, at the start and after every dropout, which turned each small stutter into about 0.2 seconds of silence.
- Buffer sizes are rounded to whole frames: 4 bytes for stereo output, 2 for the microphone. Android rejects anything else. The DS rate of 32,728 Hz exposed this.
- After an output error it tries again a few times before giving up. The game keeps running either way.
- Every few seconds at first, then once a minute, it logs signal level, speed, dropouts, volume and output type.

## Saving

- Save writes are atomic, so a crash while saving keeps the previous file.
- **In-game save** (the cartridge battery): checked every 30 seconds and written when changed, and on pause or exit.
- **Cartridge clock:** Game Boy Color clock games (Gambatte, MBC3) keep the clock apart from save RAM. It is written with the in-game save as `clock.rtc` and restored at launch, so time passes while the game is closed. A save with a clock appended by another emulator (up to 48 bytes: VBA and mGBA on Game Boy, mGBA's 16-byte footer on GBA) is accepted; its save RAM is used. GBA clocks read the phone's time; VBA-M turns them on by game code, and EOS forces them for the Ruby, Sapphire, Emerald, FireRed and LeafGreen codes so ROM hacks get one too.
- **Automatic state:** written when leaving. The previous session's copy is kept.
- **Manual states:** unlimited, each with a picture, name and lock. Replacing one keeps a backup, and loading one keeps an undo copy.
- If a core rejects an in-game save, EOS leaves the file alone rather than overwriting it.
- N64 "Restart" is a full power cycle that saves first. The core's soft reset could leave a game stuck.

## Moving to another install

Installing a newer EOS over an older one keeps everything, as long as both have the same signing key. `Backup` covers the rest: uninstalling, another phone, or a future change of signing key.

- The backup is a ZIP. Its first entry, `eos-backup.json`, lists every file with its size and date, plus the library and settings.
- Restoring unpacks into `files/restoring/` and checks everything first. A damaged file changes nothing.
- Restoring adds and does not erase. If both sides have progress in a game, the player picks which continues, and the other automatic save becomes a normal save. The other in-game save stays in the game's folder as `battery-<time>.sav`, which the app does not show.
- Only known paths and setting types are accepted, and games must match their content hash.
- The player process is stopped first, because it would write its old copy of the settings over the restored ones.
- **A new setting must be added to `Backup.accepts`**, or it is left out. The log says so.
- The microphone setting is left out, because a new install has not been given permission.
- Android may also offer to keep app data when uninstalling (`hasFragileUserData`). Kept data only works with a build that has the same signing key.

## Files on the phone

Inside the app's private `files/` folder:

| Path | Contents |
| --- | --- |
| `roms/<sha1>.<ext>` | Imported games, named by content hash, which prevents duplicates |
| `saves/<sha1>/battery.sav` | In-game save |
| `saves/<sha1>/clock.rtc` | Cartridge clock, for Game Boy Color clock games |
| `saves/<sha1>/<core>-<slot>.state` and `.png` | Save state and its picture |
| `skins/<CONSOLE>/` | Imported skins, and `choice.txt` with the chosen one |
| `skin-<CONSOLE>.deltaskin` | An imported skin from older versions, still read |
| `system/` | BIOS files supplied by the user, and core files |
| `metadata/` | Unpacked game and cheat databases |
| `covers/` | Custom cover art |
| `logs/` | Log files, 256 KB each with one older copy |

The library is `delta-library.db`, with one table, `games`. Changing its structure needs a migration; `onUpgrade` currently stops with an error rather than guess.

## Reading game memory

Cores publish their address space with `RETRO_ENVIRONMENT_SET_MEMORY_MAPS`; the bridge keeps it, and `readMemory` copies a range from it. Only the worker may call it. VBA-M publishes GBA RAM at its usual addresses (work RAM at `0x02000000`, fast RAM at `0x03000000`, ROM at `0x08000000`); melonDS DS publishes the DS main RAM at `0x02000000`. The same map is what RetroAchievements would need.

`GameInfo` uses it for **Game info** in the pause menu and the **EOS** button on the controller, only in the monster-collecting series; every other game keeps the usual menu and controller. Japanese releases are not read. In portrait the EOS button shows or hides `CompanionView` docked in the room `PlayerView` leaves between the picture and the controller; `PlayerActivity` refreshes it about once a second through `EmulatorSession.team`, on the worker between frames, asking for the bag, the dex or the boxes only while their tab is open. Elsewhere it opens full screen and pauses the game. Each reader also reads the player, bag, dex, PC boxes, battle in progress and badge art, each checked and left out when it does not check out. `Gen5Reader` handles the DS games `Gen4Reader` does not recognise (Black, White, Black 2, White 2).

- **GBA** (`Gen3Reader`): recognised by the code at `0xAC` (Ruby, Sapphire, Emerald, FireRed, LeafGreen). Each record is decrypted and must pass the game's own checksum, with a sane level and HP, so a hack that moved its memory shows a short notice instead of nonsense. Names come through the header at `0x100` that FireRed, LeafGreen and Emerald carry or, for Ruby and Sapphire, by finding the tables.
- **Game Boy** (`GameBoyReader`): recognised by the title at `0x134` (Red, Blue, Yellow, Gold, Silver, Crystal). Gambatte maps work RAM at `0xC000`. Records have no checksum, so each must match the party's species list and have a sane level and HP. Color games switch work-RAM banks; a read that lands on another bank fails those checks and asks to try again.
- Party addresses come from pret's decompilation symbol files. Names are read from the player's own ROM, never bundled.
- **Art**: on the GBA, the party icons, their palettes and the base stats (types, share of females) are found in the player's ROM by their shape, not by fixed addresses, so other revisions and hacks that keep them work too. About half a megabyte is kept; EOS ships no game art. The DS games' icons come from their icon archive. The Game Boy games show a letter instead of an icon for now.
- **DS** (`Gen4Reader`): recognised by the code at `0x0C` (Diamond, Pearl, Platinum, HeartGold, SoulSilver; English releases). The party is found by its shape in the 4 MB of main RAM (a capacity of 6, a count, then 236-byte records), as its place moves; each record is decrypted with the games' own generator and must pass their checksum. Names come from the encrypted message archive, types from the base-data archive, each move's base PP from the move archive, and icons from the icon archive, all read through the cartridge's file table (only those files, not the 100+ MB image); which palette each icon uses is a table in the ARM9 program, found by its first values.
  - The game leaves behind the save block it loaded at startup. The block in use is the one whose play time runs, so the reader starts with the longest time and looks again when the clock stands still.
  - In the field the game decrypts and encrypts records constantly, so a read often catches one halfway. That member is shown as last read whole.
  - The battle code and records stay in memory after a battle. The game's list of loaded overlays says whether the battle overlay is in use.
- **Player details** (the Map page): on the GBA from the current map header and the two save blocks, at addresses from pret's symbol files (US Ruby and Sapphire only, for those two), with location names from the ROM's region-map table; in Platinum from the save block just before the party, with each map's location from the ARM9 map table. Values that look wrong (a read in the middle of a reload) are left out. The region maps of Diamond, Pearl, HeartGold, SoulSilver and the Game Boy games are checked only against pret's data, not in a running game. Black, White and their sequels have no region map.
- The idea came from studying PokeDaisy (GPL-3.0). EOS's code is its own, written from public sources; no PokeDaisy code is used.

## Network use

The app's only network request in its own code is cover art, over HTTPS, for games recognised by the bundled database. Game files are never uploaded.
