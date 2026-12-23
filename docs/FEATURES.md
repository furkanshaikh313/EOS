# Features

## Working today

**Library**
- Import games and ZIP files through the system file picker; duplicates are detected by content
- Automatic titles and covers, custom covers, rename, search, filter by console
- Shortcuts to recent games from the app icon
- Import and export of in-game saves
- Cartridge clocks keep running between sessions (Game Boy Color clock games; GBA uses the phone's time)

**Playing**
- NES, SNES, N64, Game Boy / Color, GBA, DS and Genesis
- Touch controls, physical controllers and keyboards, with button remapping
- Hold buttons, touch feedback, GBA motion controls
- **3DS** (new, early): both screens, touch, circle pad, ZL and ZR, fast forward, built-in skins, and compatibility graphics for phones that show a black picture. Needs a 64-bit ARM phone with OpenGL ES 3.2 and decrypted games. The companion reads X and Y to Ultra Sun and Ultra Moon (only Ultra Sun is tested in the app). Homebrew (.3dsx) can come in a ZIP with the files it reads from the SD card (a "3ds" folder), which are put on the core's SD card. A 3DS game can have a mod (a fan-made version: a ZIP with a romfs or exefs folder), added from the game's menu in the library. No save states, cheats, microphone, C-stick, imported skins or button remapping there yet
- DS touch screen, simulated or real microphone, one-screen mode, and a touch panel beside the big top screen
- Fast forward from 1.5× to 9×, remembered per console, with an **FF** button on the controller (not on N64 or imported skins). Hold FF to pick 3×, 5×, 6×, 7×, 8× or 9×. A phone that is too slow for the chosen speed runs as fast as it can. On 3DS, FF always runs as fast as the phone can
- Screenshots, optional video smoothing
- **Link play** (new, untested on phones): Ruby, Sapphire, Emerald, FireRed and LeafGreen can battle and trade with friends' phones on the same Wi-Fi or hotspot, from **Link with friends** in the pause menu. One phone hosts and up to three join. Emerald, FireRed and LeafGreen meet as with the wireless adapter, Ruby and Sapphire as with the cable. While linked the game runs on gpSP, without save states, and fast forward goes up to 2x. EOS speaks RetroArch's netplay protocol, so friends can also use RetroArch with the gpSP core, on iPhone, Android or a computer, as host or as friend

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

**Game info**
- In the monster-collecting series on Game Boy and Color (generations 1 and 2), GBA (generation 3, and fan-made games built on FireRed, LeafGreen or Emerald, such as Unbound, and games rebuilt from FireRed's decompilation, such as Recharged Yellow: their own map, species, sprites, items and moves are read from the game file and kept, so nothing is set up by hand) DS (generations 4 and 5; fan-made games built on Diamond, Pearl, Platinum, HeartGold, SoulSilver, Black, White, Black 2 or White 2 get their own names, sprites, map and boss teams, read once from the game file and kept) and 3DS (read once from the game file, and from its mod when it has one): a companion read live from the game
- Upright, it docks between the game and the controller and refreshes about once a second as you play; the **EOS** button (in place of Mic on DS) hides or shows it. On DS it stands in for the bottom screen: the button reads **Game** while it is open, and the real bottom screen comes back by itself for a battle and gives way again afterwards. Sideways, with an imported skin, or from Game info in the pause menu, it fills the screen while the game is paused
- A header with where you are, your money and play time, and tabs:
  - Home: the team, the region map and the trainer card at a glance
  - Party: each member's icon from your own cartridge, name, level, gender, status and an HP bar that turns yellow then red; tap one for its types and moves, with the PP left out of each move's most (PP Ups counted)
  - Dex: seen and caught counts and a list by national or regional number, filtered to caught, seen or missing; tap one for where it is found in the wild, how, at what levels and how often (GBA games and the fan-made games built on them)
  - Map: the game's own region map with your icon on your area (every supported game; FireRed, Platinum, HeartGold and Black are tested, and those of Black 2 and the 3DS games have only been drawn on a PC), and your name, badges in the game's own art, money and play time; on GBA, the wild ones where you are
  - Bag: each pocket and its items with counts
  - Boxes (under More): every PC box, with icons; tap one for its details
  - Guide (under More): the gym leaders and the league with their teams, ticked as you beat them, and the wild ones where you are (GBA)
  - Nuzlocke (under More): a challenge run that notes the first wild encounter in each area, whether you caught it, and who fainted; tap an entry to correct it
  - Battle: appears during a battle, with the foe's level, types, status, HP and moves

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
