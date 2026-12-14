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
| `saves/<sha1>/<core>-<slot>.state` and `.png` | Save state and its picture |
| `skins/<CONSOLE>/` | Imported skins, and `choice.txt` with the chosen one |
| `skin-<CONSOLE>.deltaskin` | An imported skin from older versions, still read |
| `system/` | BIOS files supplied by the user, and core files |
| `metadata/` | Unpacked game and cheat databases |
| `covers/` | Custom cover art |
| `logs/` | Log files, 256 KB each with one older copy |

The library is `delta-library.db`, with one table, `games`. Changing its structure needs a migration; `onUpgrade` currently stops with an error rather than guess.

## Network use

The app's only network request in its own code is cover art, over HTTPS, for games recognised by the bundled database. Game files are never uploaded.
