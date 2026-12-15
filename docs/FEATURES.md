# Features

## Working today

**Library**
- Import games and ZIP files through the system file picker; duplicates are detected by content
- Automatic titles and covers, custom covers, rename, search, filter by console
- Shortcuts to recent games from the app icon
- Import and export of in-game saves

**Playing**
- NES, SNES, N64, Game Boy / Color, GBA, DS and Genesis
- Touch controls, physical controllers and keyboards, with button remapping
- Hold buttons, touch feedback, GBA motion controls
- DS touch screen, simulated or real microphone, one-screen mode, and a touch panel beside the big top screen
- Fast forward at 1.5×, 2×, 3×, 4× or 8×, remembered per console
- Screenshots, optional video smoothing

**Saves**
- Unlimited save states with pictures, names and locks
- Quick save and load, automatic saves
- Backups of replaced saves, and undo for the last load
- Back up games, saves, skins and settings to one file, and restore it on a new install or another phone

**Cheats**
- A list with a switch for each cheat, names, and multi-line codes
- Search in the bundled CheatBase

**Look**
- Nine built-in skins plus imported skins, per game or per console, with adjustable opacity
- Collapsible controls, upright and sideways

**Problems**
- Share logs, from Settings or from the "Emulation stopped" message
- A notice when sound is muted or the media volume is at zero

[TESTING.md](TESTING.md) lists which of these have been checked, and where.

## Missing compared with Delta

| Feature | Status |
| --- | --- |
| Cloud sync (Google Drive, Dropbox) | Not started; offered |
| RetroAchievements | Not started; offered |
| Game Boy color palettes, per-core settings | Not started |
| Artwork browser | Not started; automatic and custom covers only |
| Home screen shortcuts of your choice | Recent games only |
| Alternate app icons | Not started |
| DS online play, AirPlay, Handoff | Out of scope |
| iOS save states | Not supported; in-game saves can be moved instead |

## Ideas and known gaps

- A release signing key, needed before wide sharing
- Faster N64 graphics, by avoiding the picture read-back
- Automatic backups; today the player starts them
- Testing on more real phones and on tablets
