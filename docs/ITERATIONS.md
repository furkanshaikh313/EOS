# Development iterations

In order. Dates are from 2026. The first working port was made before 11 December; the main README and the code describe it.

### 1. Status check (11 Dec)
The port built cleanly and ran games for all seven systems, but it looked basic and did not feel smooth.

### 2. Look and smoothness
- Full-width picture, shaded controls, and a small Pause button instead of a title bar.
- Frames follow the screen refresh rather than a timer, and the picture has its own surface.
- Sound speed is adjusted slightly to stay in step.
- Emulator measurements were too noisy to prove a smoothness gain, and this was reported as unproven.

### 3. Save states
- Unlimited saves with pictures, names, locks, backups and undo, replacing three fixed slots. Old saves still appear.

### 4. N64 restart
- **Problem:** restarting could hang an N64 game. The oldest build did it too.
- **Cause:** the core offers only a soft reset.
- **Fix:** a full power cycle that saves first and reapplies cheats.

### 5. Cheats and speeds
- A switch per cheat, easier CheatBase search, correct multi-line codes, and five fast-forward speeds.
- **Bug found while testing:** a long SNES cheat overran a 256-byte buffer in the core and crashed the game on every launch. Long codes are now split.

### 6. Skins and the EOS name
- Classic, Midnight and Clear skins for every console, several imported skins, per-game choice and opacity.
- Renamed from Delta to EOS. The application ID stayed the same to protect saves.

### 7. Icon
- The first design was rejected, and the current "E sun" replaced it.

### 8. Collapsible controls
- A tab hides the panel and gives its space to the picture, with separate arrangements for upright and sideways.
- **Bug:** the tab sometimes did not appear, because a `GONE` view was changed during layout. Using `INVISIBLE` fixed it.

### 9. DS launch failure and Share logs
- **Problem:** a DS game stopped with "Invalid audio buffer size" on a real phone.
- **Cause:** iteration 2 chose a buffer that was not a whole number of audio frames at the DS's unusual rate. The emulator's own size had hidden it.
- **Fix:** round the size. Audio failures no longer stop a game.
- Added log files and **Share logs**.

### 10. DS one-screen mode
- The request in iteration 8 had meant the DS's *second screen*, and had been read as the control panel. Both now exist.

### 11. GitHub (12 Dec)
- First commit and first release tag. Build tools, cores and APKs stay out of Git.

### 12. Missing sound (12 Dec)
- **Report:** no music on a real phone.
- **Finding:** total silence could not be reproduced. Earlier tests had looked for errors and never for actual sound.
- Small test programs that play a constant tone were written, and Android's mixer was measured.
- **Found:** after each stutter, Android waited for the whole buffer to refill. One audio error silenced a game until it was reopened. Nothing told the player that sound was muted.
- **Fixed** all three. Lost audio fell by about 90% on DS and NES in the test, and nearly to zero on Game Boy.
- **Still open:** confirmation on the phone, and any sound test for N64.

### 13. Button spacing (13 Dec, pull request 1)
- Done in a separate session: more room between L, Pause, the tab and R; smaller, wider-spread face buttons on SNES and DS; Mic moved between the pad and Y.

### 14. Retro skin (14 Dec)
- A built-in skin in the style of a classic game pad that follows every layout. See [DESIGN.md](DESIGN.md#retro).
- Combined with iteration 13, which had changed the same lines.

### 15. Project context (14 Dec)
- These documents, the scripts in `tools/testing`, and the `project-context` branch.

### 16. Moving saves between installs (14 Dec, version 1.2)
- **Request:** bring old save states into a newly installed version.
- Updating in place already kept them. Added one-file backup and restore, and Android's "keep app data" choice.
- An empty save file stopped the first restore test partway, because a missing file also has length 0. Fixed.

### 17. Five more skins (14 Dec, version 1.3)
- **Request:** five new skins. Added Dawn, Neon, Arcade, Walnut and Candy, all drawn in code for every console and layout.

### 18. DS touch panel (15 Dec, version 1.4)
- **Request:** use battle menus without leaving the big one-screen view, with the round buttons removed to make room.
- Splitting options and responses between the two sides was considered and dropped: the game sends one picture.
- A small DS program that marks where it is touched was used to measure taps.
- Also fixed a thin line from the bottom screen at the lower edge of the top one.

### 19. 3DS speed test (15 Dec)
- **Request:** can EOS run 3DS games? Agreed to measure speed on a real phone before adding anything.
- Built a separate app in `tools/3ds-test` around Azahar's official Android core. EOS itself is unchanged.
- It runs a homebrew program on the virtual phone. Real games, sound and real speed are not tested yet.

### 20. Cartridge clock (15 Dec)
- **Report:** the clock in Pokemon games did not work.
- **Cause:** EOS saved only save RAM. Gambatte keeps the Game Boy Color clock in a separate block, which was never stored, so it restarted at every launch. VBA-M enables the GBA clock only for game codes it knows, so hacks had none.
- **Fix:** store the clock as `clock.rtc` beside the in-game save and include it in backups; force the GBA clock for the third-generation Pokemon codes; accept Game Boy saves with an appended clock.

### 21. Game info (15 Dec)
- **Request:** take the memory reading from PokeDaisy; then, study it and write EOS's own version.
- Added memory-map support to the bridge, and a **Game info** page showing the team in the series' Game Boy and GBA games, and only in those. Addresses checked against pret's symbol files; names read from the player's ROM.
- Named neutrally, after a decision to keep EOS a general player: see [DESIGN.md](DESIGN.md#game-specific-features).
- Then: party icons, types and gender from the player's ROM; the DS games (generation 4); an **EOS** button on the controller; and a companion screen in a pixel style (party grid, details, Map page with location, badges, money and time), after the owner asked for it to look like a game's party screen.

### 22. Companion like PokeDaisy (15 Dec)
- **Request:** the same support PokeDaisy has, and its clean look: similar, not a copy.
- Studied PokeDaisy running FireRed on the emulator. The companion now docks between the game and the controller and refreshes live, in rounded cards in EOS's colours, with Home, Party, Dex, Map, Bag, Boxes and Battle tabs.
- Readers gained the bag, the dex, the PC boxes, the battle, badge art and region maps (Kanto, Hoenn, Sinnoh), and a Gen 5 reader. FireRed and Platinum were checked against the owner's saves; the other games are written from pret, PKHeX and other public sources and are untested.

### 23. Guide, Nuzlocke, FF and the DS layout (16 Dec, version 1.4.5)
- **Request:** the remaining region maps, Guide, Nuzlocke and an on-screen fast-forward key; then better spacing and scrolling.
- On DS the companion now takes the bottom screen's place, as three pieces stacked left none enough room, and steps aside for battles.
- Playing real battles in Platinum found three faults that still pictures had hidden: the companion never returned after a battle, it could follow an old copy of the save, and a challenge run missed whatever happened while it was hidden. All fixed.

### 24. Zip import and standalone modules (15 Dec)
- **Request:** open .zip files in the 3DS test app, then split out the 3DS core and the zip import so they can go into another project.
- Made `modules/threeds-core` and `modules/zip-import`. The test app now uses both. EOS itself is unchanged.
- Checked in a blank project outside this repository, from source and from ready-built files, with code shrinking on.

### 25. 3DS in EOS (16 Dec, version 1.5)
- **Request:** pull the latest code and integrate the 3DS work.
- Built on top of the companion (1.4.5). EOS plays 3DS games through `modules/threeds-core` in a process of their own, with the usual controller and skins.
- EOS already opened zips, so its importer was extended for 3DS sizes instead of adding a second one: progress, a free-space check, and clear messages for locked, damaged and `.cia` files.
- Backups did not include 3DS saves at first. The core keeps them in its own layout, outside the folders that `Backup` knew.

## Lessons

- Test what the player experiences: measure the sound, look at the screen.
- A real phone finds what the emulator accepts.
- Test data can mislead. A quiet test game looks like broken audio, and a saved per-game setting can hide a new default.
- Ask when a request can be read two ways. "Second screen" was one.
- Fetch before starting work, not only before pushing.
- Watch a live value for a minute. A frozen play time gave away a reader that looked right in every screenshot.
