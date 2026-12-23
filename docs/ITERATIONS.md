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

### 26. Pick a speed by holding FF (16 Dec)
- **Request:** fast forward does not feel fast; hold FF to choose 3×, 5×, 6×, 7×, 8× or 9×.
- Holding FF opens a small box of speeds beside the key while the game goes on. A short press still switches fast forward on and off.
- The log now says which speed was chosen and which was reached. On the virtual phone FireRed tops out near 5× and Platinum near 2×, whatever is chosen: there the DS core itself is the limit.

### 27. Black, checked with a real game (16 Dec)

A player's own Black showed what made-up data had hidden: no party icons, dots for badges, no map, and Boxes and Guide not opening at all. Each had a small cause, such as two colour numbers packed in one byte or empty box slots being stored encrypted. Black now has its icons (female ones too), badges and region map from the cartridge, and HeartGold has its sixteen badges.

A player's own Black 2 then gave the sequels their region map and badges, which sit in other archives there. Its icons, names, gym leaders, league and map points were read on the PC with the app's own code; no Black 2 save or running game has been checked yet, and no White 2.

### 28. The companion on 3DS (16 Dec)

- The **EOS** button and **Game info** now work in X and Y, Omega Ruby and Alpha Sapphire, Sun and Moon, and Ultra Sun and Ultra Moon: team, dex, bag, boxes, money and play time. Upright it stands on the bottom screen, and **Game** brings that back. Sideways it opens over the paused game.
- The core gives no access to the console's memory. EOS takes a piece of each part of the save file, finds it in memory once (under a second), and then reads it there. Until then it shows the last save and says so.
- Checked with a real Ultra Sun: the team, icons of other forms, dex, bag, boxes and money. The order of the team and the place in the game were first found by comparing copies of memory.
- X and Omega Ruby were read on the PC with the app's own code: every icon, every place name and the eight badges of each. Their live team order and place use public memory addresses and have not been tried in a running game. Sun and Moon have not been opened at all.
- **Slow on the virtual phone:** the first search took most of a minute, because debug builds do not optimise native code. That file is now always optimised. The game itself runs at about 11% outdoors there, with or without the companion.
- **Not checked yet:** whether the place follows the player indoors, the team's order after a swap, a battle, and the sideways window, in the app itself. Also every other 3DS game while it runs.
- **The rest of the companion on 3DS:** the region map (Alola's islands each have their own picture), the guide, the battle tab and the Nuzlocke tracker. In a battle the companion gives the bottom screen back, as on DS. Alola has no gyms, so its guide goes by the four grand trials, each beaten once its crystal is in the bag, then the league.
- Maps and guide were checked on the PC with X, Omega Ruby and Ultra Sun: every place falls where it should, and the teams are right. Battles were only checked with a made-up memory, laid out as PokeDaisy's notes describe X, Omega Ruby and Sun. Nobody has published Ultra Sun's, so EOS looks for the fighters itself and writes what it finds to the log.
- Found on the way: live records keep their battle numbers further on than the save does, so the live team had never been accepted and the save's was shown instead. Conditions are a number in these games, not bits.
- **Share logs** is now in the pause menus too, and `-PtestBuild` makes an app called EOS Test that installs beside the real one.

### 29. Link play for the GBA Pokemon games (17 Dec)

- **Link with friends** in the pause menu, for Ruby, Sapphire, Emerald, FireRed and LeafGreen: one phone hosts, friends on the same Wi-Fi or hotspot pick it from a list or type its address, and the games meet upstairs in a Pokémon Center.
- VBA-M cannot link over a network. gpSP can: it fakes the wireless adapter (Emerald, FireRed, LeafGreen) and the cable (Ruby, Sapphire) and copes with delay. So the game restarts on gpSP from its in-game save while linked, and on VBA-M again afterwards. The two cannot read each other's states, so save states are off while linked and the automatic resume point is dropped, as it would bring back an older save. A copy of the save from before linking is kept as `battery-before-link.sav`.
- EOS passes the core's packets over TCP; the host passes on what friends send each other. The wireless adapter waits for answers inside a frame, so the network is read then too, at most once a millisecond.
- Checked on a PC only: host and three friends on one computer, a fourth refused, a 60 KB packet, 500 in order, someone leaving, the host leaving, a wrong core. **Not checked:** any of it in a game, on phones, or across real Wi-Fi.

### 30. Link play with RetroArch (17 Dec)

- EOS now speaks RetroArch's netplay protocol instead of its own, in the mode RetroArch uses for cores with the libretro packet interface. Phones with EOS still link with each other, and also with RetroArch running gpSP, on iPhone, Android or a computer, whichever hosts.
- Hosts are found as RetroArch finds them: friends ask the network, and hosts answer with their name, core and game. The host holds a Wi-Fi multicast lock while hosting, so the question reaches it. The port is RetroArch's, 55435.
- Both sides check that the other runs gpSP with the same packet protocol, and EOS says what to change when not: another core, another gpSP, a netplay password, an old RetroArch.
- Checked against RetroArch 1.22.2 for Windows on this PC, both ways, with Emerald. **Not checked:** a battle or trade, real Wi-Fi, RetroArch on iPhone.

### 31. Faster link battles, and fast forward while linked (17 Dec)

- A battle with RetroArch felt slow. gpSP's wireless adapter waits for a friend's answer inside a frame, but a phone emulates a frame in a few milliseconds and then idles, so an answer arriving a moment later was only seen a frame later, and every exchange cost whole frames. Now, at normal speed, that wait runs at the pace of real time for the first 9 ms of the frame, so an answer within that time ends it in the same frame. Ruby and Sapphire's cable does not wait this way and is unchanged.
- Fast forward works while linked, up to 2x. gpSP keeps only a short queue of a friend's packets, and the friend's game runs at normal speed, so a much faster game would outrun it. The wait above is off in fast forward.
- While linked, EOS keeps the phone's Wi-Fi in low-latency mode. To save power, phones otherwise hold back small packets, often by a tenth of a second or more, and a battle is many small exchanges.
- The log now says, every ten seconds while linked, in how many frames the game waited for friends, and every thirty seconds the round trip to each friend. A paused game does not answer, so pausing shows up as a long round trip.
- Checked against RetroArch on this PC, both ways, and EOS with EOS on two virtual phones, both ways: linking, fast forward at 2x on both for half a minute with no drop, a friend leaving. The round trip between the two virtual phones was 18 to 53 ms on average, about 100 ms at worst. **Not checked:** whether a real battle is now faster, which needs a game in the Union Room on both sides, and the Wi-Fi mode, which a virtual phone does not have.

### 32. Game data packs: fan-made games read from their own files (18 Dec)

- The GBA companion (party, bag, dex, map, sprites) only worked for games EOS had been set up for by hand: fixed memory addresses per game code, and a scan of the whole game file on every launch that looked for the original games' own text and art. A fan-made game such as Unbound got names but no sprites, no map and no places.
- Now each game's data is worked out once from the game file and kept in a data pack (`files/packs/<game>.pack`, a zip of plain entries with a format line, `GamePack`). The library builds packs in the background as soon as games are added, one at a time at low priority, so they are ready before the first play; a game opened earlier builds its own on a separate thread and never waits for it. A pack is built again only when EOS changes what it reads (`Gen3Data.FORMAT`), and is removed with its game. A file lock stops the library and the player, which are separate processes, from building the same pack twice.
- `Gen3Data` finds everything three ways, with nothing tied to one game: Game Freak's own header at 0x100 (species, moves, items, base stats, icons, and the save layout: flags, bag pockets, money, dex); the game's own code (each memory address and each map piece is found by a short run of the instructions that load it, taken from FireRed and Emerald, with call targets left out, and the value most runs agree on wins); and the shape of tables for the rest (national dex order, experience, badges, bosses). Ruby and Sapphire, which have no header, keep their known values.
- Checked on this PC with FireRed, Emerald and Unbound: the memory addresses and bag layout found match the old hand-entered ones exactly for FireRed and Emerald. Unbound gets its own Borrius map, its 109 places, 1294 species with sprites up to the eighth generation, 729 items and 930 moves. Building takes about half a second on the PC and 5 to 10 seconds on the virtual phone; loading a kept pack about 10 ms on the PC.
- On a virtual phone: packs built in the background on opening the library, Unbound opened before its pack existed still ran at full speed, a second launch reused the pack, and Emerald with its save still shows its town, map and marker. **Not checked:** Unbound's party, bag and dex with a real save (there was none), and its larger dex, which it keeps outside the original save layout; its map has no player marker, as the male head art was not found.

### 33. Data packs for the DS games (18 Dec)

- The fourth-generation reader already read named files from the cartridge and found the party by its shape in memory, so it mostly worked on fan-made games. But it read the cartridge again on every launch, on the emulator's worker, and some checks relied on the original text.
- Now its data is kept in a pack, like the GBA games' (`Gen4Reader.FORMAT`): names, base data, icons, the map's archives, badges, the battle code, and the bosses' trainer data and learnsets. The library builds it in the background; the player reads it on a thread of its own.
- For fan-made games: the number of species is the game's own (where its "Egg" is); the move and item tables may be longer; a table that was renamed is found by its place in the base game's message archive (items, species, places, trainer classes, moves, trainer names); recoloured icons find their palette table as the run of 0, 1 and 2 that ends where the table of one entry per icon file does; the regional dex need not start with the original starter.
- Checked on this PC with Platinum and RNGPLAT 1.3.0 (a fan-made game on Platinum): both read in full. RNGPLAT's leaders show its own teams (six members, its new moves). RNGPLAT has more trainers than Platinum, so its trainer names are found by their place. With the text checks made to fail on purpose, the fallbacks found the same tables, and the icons came out the same. Pack built in about 0.2 s on the PC and 1 to 9 s on the virtual phone; loaded in about 30 ms on the PC.
- On a virtual phone: packs built by the library in the background, RNGPLAT opened before its pack existed, relaunch reused it, no crashes. Speed at startup was the same as 2.0's when run alternately (the virtual phone was short of memory, which slowed both). **Not checked:** a save of either game, so the party, bag and dex screens with real data; Black and White (generation 5) still read their cartridge on each launch.

### 34. Data packs for Black, White and the 3DS games; 3DS mods and homebrew data (18 Dec)

- The fifth-generation reader (Black, White, Black 2, White 2) and the 3DS reader read the cartridge on the emulator's side the first time each screen asked. Both now keep a data pack (`Gen5Reader.FORMAT`, `ThreeDsReader.FORMAT`), built by the library in the background and read in the player on a thread of its own, as the fourth generation's is. The fifth generation's base data is checked by its shape only, so a fan-made game that changes the first species still reads.
- 3DS mods: a 3DS game's menu in the library has Add a mod, Replace mod and Remove mod. The ZIP's "romfs" and "exefs" folders, wherever they are in it (such as luma/titles/(title)/), go to the core's mod folder, `load/mods/(title)/`, which Azahar reads as LayeredFS; a lone code.ips goes in exefs. A ZIP for another copy of the game says so. The companion reads the mod's files in place of the cartridge's (romfs/a/x/y/z), and the mod's program (exefs/code.bin, then code.ips applied), so its icons and tables follow the mod. The pack is made again when a mod is added or taken away.
- 3DS homebrew: a ZIP with a .3dsx and a "3ds" folder (at the top or one folder down) puts that folder's other files on the core's SD card, where homebrew looks for its data. Emerald3DS 0.6.0 needs its 63 MB emerald3ds.pak at sdmc:/3ds/emerald3ds/.
- Checked on this PC with Black, Black 2, X, Omega Ruby and Ultra Sun: every icon (all forms, female ones) and the boss lists come out the same as before the change. Packs are built in 0.1 to 0.5 s and loaded in about 50 ms. A made-up Ultra Sun mod (X's move archive in place of Ultra Sun's, and a code.ips giving species 100 Pikachu's icon) was read as made.
- On a virtual phone: Emerald3DS imported, its data went on the SD card, and it ran at full speed, but the virtual phone's graphics driver (ANGLE on the PC's graphics card, behind ARM translation) crashed in a texture copy after about 20 seconds, with normal and compatibility graphics alike, before anything was drawn. Black's pack was built by the library 215 ms after import, and the game reused it. **Not checked:** Emerald3DS on a real phone; a real 3DS mod; Black and the 3DS games with a save; homebrew's SD card files and mods are not in backups.

### 35. Games rebuilt from the decompilation, Unbound's team, bag and dex, firmer buttons (22 Dec)

- Recharged Yellow (a game rebuilt from the FireRed decompilation) showed nothing in the companion: its code was laid out anew by another compiler, so none of the runs of FireRed's instructions that give the memory addresses and the map pieces were there. Unbound showed its map but not its team.
- Games rebuilt from the decompilation (`Gen3Data`, `Gen3Reader`, `KantoMap`, pack format "gen3 v6"):
  - Items: the entry size and name length are found by their shape (Recharged Yellow's are 48 bytes with 20-letter names), so all 410 read.
  - Places: the table whose first two names are Pallet Town and Viridian City, in capitals or not.
  - Region map: found through the code's pools of pointers, which point side by side to the four screens and the tiles; the palette is the last thing they point to before the tiles, and the corners and sizes are two tables pointed to side by side, counted from the first section of all or from Kanto's. On FireRed this finds the same pieces as the code runs do.
  - Money: at the offset the code adds to the first save block most often, just before the PC's items (Recharged Yellow keeps it 8 bytes earlier than FireRed). A game whose code seldom uses the money key keeps money and item counts plain.
  - The original games' first places are matched in any case ("Pallet Town" as well as "PALLET TOWN"), so the Kanto dex order is found.
  - Memory addresses: when the code gives none, the running game is searched every 3 seconds until found: the party by its records' checksums, the second save block by the player's name and number, the cells that point to the save blocks and the boxes beside each other in IWRAM, the map's header as a copy of the cartridge's. The search is logged when what it found changes.
- Unbound keeps its Pokémon plain (the four parts unscrambled, in their first order, no checksum); such a record is now read, and must hold one of the game's species. Its money may reach 999,999,999, which was thrown away as a misread.
- Games that move the bag out of the first save block (Unbound): the game file holds a table of the pockets, five pairs of an address in memory and a slot count, each pocket starting where the one before ends; it is found by that shape and the pockets are read from there (Unbound: 450, 75, 50, 128 and 75 slots). The dex then takes the bag's old place: two flag arrays, one after the other, counted by the national dex (905 numbers for Unbound). The arrays are longer than the species need (Unbound's hold 999), so their length is found from the flags: the one at which one array lies within the other and nothing is set past the last number.
- The companion's buttons, tabs and cards, and the EOS button, give a firm tap (the long-press feedback) under the finger, when the haptics setting is on.
- Checked on this PC: FireRed and Unbound read as before (375 and 729 items, 109 places, all addresses, map); Recharged Yellow reads 410 items, 125 places and its map. On a virtual phone with each game's save: Recharged Yellow shows Pikachu, Ash, $3,040, the dex, the bag pockets, Pallet Town and the region map; Unbound shows its four Lv 100 members, Kadhem, $999,994,499, 999:59, 8 of 8 badges, its map, its bag (Max Repel ×999 and so on) and a dex of 905 with 872 caught (the game's own screen counts 809, up to number 809). **Not done:** the haptics on a real phone (the virtual phone has no motor); Unbound's badge art (its trainer card draws the badges into its background, not as a sheet of badges), so plain badges show; Recharged Yellow's battle screen and bosses (its battle addresses are not found, and its trainer table keeps the names elsewhere).

### 36. Where the wild ones are, from the game file (23 Dec)

- The companion now says where each species is found in the wild, for every game on FireRed's or Emerald's engine, and the fan-made games built on them, read from the game file's own encounter tables (`Gen3Data`, pack format "gen3 v7"; `GameInfo.Wild`; `Gen3Reader.wild`; `CompanionView`).
  - The tables: terminated lists of 20-byte entries (a map's group and number, then grass, water, rock smash and fishing lists), found by their shape: each list a rate and slots of sane levels and species. The longest is the main one. A shorter one whose maps all are in the main one adds encounters at some times of day (Unbound's night table, with Hoothoot and Spinarak). A short one whose maps are not (Recharged Yellow's leftover test table) is left out.
  - Each slot's chance is the game's own: grass 20, 20, 10, 10, 10, 10, 5, 5, 4, 4, 1, 1; water and rock smash 60, 30, 5, 4, 1; the old, good and super rod with their own slots. A species in several slots adds them up; a place made of several maps (a cave's floors) keeps the best.
  - The maps lead to their place through the map groups table: found through FireRed's code that reads it. Unbound moved that code and scrambles the group pointers with a key, kept in the word after the table's address in the new code, so other uses of the address are tried with the word after them as a key. A game rebuilt from the decompilation (Recharged Yellow) has no such code, so the table is found by its shape, all maps leading to a header, and of those the one the code points to (one starting a word earlier leads too, with the groups shifted by one).
- Dex: tap a species for the places it is found, how (grass, water, a rod), its levels and the chance; Back returns to the same place in the list. A species not found in the wild says it may come from a gift, a trade, an evolution or an event.
- Map and Guide: a "Wild Pokémon here" card for where the player is, by method; tap one for its places. The guide shows it even in a game whose bosses are not read.
- Checked on this PC: FireRed reads 720 encounters in 132 maps (Route 1: Pidgey Lv 2–5 and Rattata Lv 2–4, 50% each; Pikachu in Viridian Forest 5% and the Power Plant 25%); Emerald 616 in 124 maps (Route 101: Wurmple and Poochyena 45%, Zigzagoon 10%; Ralts on Route 102, 4%); Recharged Yellow 821 in 132 maps (Route 1: Pidgey 40%, Rattata 30%, Oddish and Bellsprout 15%; Viridian Forest as the game has it); Unbound 1,074 in 165 maps with its night table (Route 1: Snorunt, Vanillite, Delibird, Minior; Ralts on Route 4, 5%).

## Lessons

- Test what the player experiences: measure the sound, look at the screen.
- A real phone finds what the emulator accepts.
- Test data can mislead. A quiet test game looks like broken audio, and a saved per-game setting can hide a new default.
- Ask when a request can be read two ways. "Second screen" was one.
- Fetch before starting work, not only before pushing.
- Watch a live value for a minute. A frozen play time gave away a reader that looked right in every screenshot.
