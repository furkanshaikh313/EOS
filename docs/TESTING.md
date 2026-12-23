# Testing

There are no automated unit tests. Checks run on an Android emulator or phone, with small free test programs. No commercial games were used in emulator tests.

## Checklist for layout changes

For each of the seven consoles:

- [ ] Upright, panel open
- [ ] Upright, collapsed
- [ ] Sideways, panel open
- [ ] Sideways, collapsed
- [ ] DS: one screen, in each of the above
- [ ] Rotate while playing
- [ ] Nothing overlaps; every button responds

`tools/testing/skin_sheet.py` takes the 28 main screenshots and joins them into four sheets. It needs a debug build on a **test device**, with at least one game per console. It changes that device's skin, speed and collapse choices, so do not use a phone you play on.

```powershell
python tools/testing/skin_sheet.py --skin retro --out sheets
```

## Checklist for sound changes

```powershell
python tools/testing/tone_games.py tones
```

This writes tiny programs for NES, SNES, GBA, DS and Genesis that play a constant tone. Import them, start one, and look for these log lines:

```
Audio started at 32728 Hz, buffer 5960 frames
Audio: game peak 16785, speed 99%, dropouts 2, played 163400, media volume 5/15, output type 2
```

| Value | Meaning |
| --- | --- |
| `game peak` 0 | The game itself is silent |
| `speed` well under 100% | The device cannot keep up |
| `dropouts` climbing | Sound is being interrupted |
| `media volume` 0 | The phone is turned down |

`adb shell dumpsys media.audio_flinger` shows the mixer's signal level. Also check sound after pausing, leaving and returning, fast forward and restarting.

## Verified on the emulator

| Area | Result |
| --- | --- |
| All seven systems open | Yes |
| Save states, backups, undo | Yes, on N64 |
| N64 restart | Four times in a row, in-game save unchanged |
| Cheats on and off, kept after reopening | Yes, on SNES |
| Fast forward | SNES reached 7.6× at the 8× setting; N64 about 1.5× at most |
| Skins, opacity, per-game choice | Yes |
| Collapse, both orientations, remembered | Yes, all seven |
| DS one-screen mode | Yes |
| Share logs | Report created and share sheet opened |
| Sound | Measured on NES, SNES, Game Boy, GBA, DS and Genesis |
| Retro skin | All seven consoles in all four layouts, DS one-screen mode, and a button press |
| Dawn and Neon | All seven consoles upright and sideways; Dawn also collapsed sideways |
| Arcade, Walnut, Candy | SNES, NES, N64, GBA, DS and Genesis upright; N64 and DS sideways; GBA collapsed |
| The five newer skins | Chosen from the menu; A and the D-pad show presses |
| DS touch panel | Taps within about 1 DS pixel on Dawn, Retro, Candy and Clear, and on Neon collapsed; turning and switching back |
| Update from 1.1 to 1.2 | All 62 files unchanged |
| Back up, uninstall, install, restore | Saves, dates, names, locks, cheats and settings unchanged |
| Restore with different progress on both sides | Both choices; no save state lost |
| Restore twice; cut-off, altered and unrelated files | Nothing added or changed |
| Saves-only backup, then importing the game | Saves attached to the game |
| Uninstall with "Keep app data" | Yes, on the emulator; phone makers may differ |

| Companion in Platinum | Place, play time and map marker stay live while walking and through battles; the bottom screen returns for a wild battle and the companion comes back after running |
| Battle tab | Platinum, three wild battles: name, level, types, HP and moves |
| Guide | FireRed and Platinum, on saves that had beaten the league |
| Nuzlocke | Platinum: starting a run, a first encounter noted, and marked missed after running |
| Companion and FF sideways | Platinum (two screens, one screen, touch panel) and the FireRed controls |
| Speed box on FF | FireRed and Platinum upright, FireRed sideways: opening, every speed on DS, four on GBA, and closing by touching elsewhere |
| 3DS | A homebrew program with compatibility graphics: both screens, touch, B, fast forward, collapse, Classic and Retro, both orientations, Home and return, leaving and reopening three times |
| 3DS companion | Ultra Sun on the virtual phone, upright: all five tabs, a boxed member's details, opening and closing. Not sideways. X and Omega Ruby only on a PC, without a save: icons, place names and badges. Region maps and guide on a PC for those two and Ultra Sun; battles only with a made-up memory |
| Companion in Black 2 | Only on a PC, without a save: icons, names, guide teams, badges and map points |
| Link play | Only the connection, on a PC with a made-up core: joining, refusing, passing packets on, leaving. Not in a game or on phones |
| Link with RetroArch | RetroArch 1.22.2 for Windows with gpSP and Emerald, against EOS on the virtual phone: RetroArch hosting and EOS joining, EOS hosting and RetroArch joining (both reach "joined as player 2"), and each answering the other's question for hosts on the network. Not a battle or trade, not across real Wi-Fi, not RetroArch on iPhone |
| Fast forward while linked | Against RetroArch on this PC, EOS joining and EOS hosting: fast forward reaches 2x and the link holds for half a minute; RetroArch leaving is noticed. Whether real battles got faster is not checked |
| Black, White and 3DS data packs | Black, Black 2, X, Omega Ruby and Ultra Sun on this PC (every icon and the bosses the same as before; a made-up Ultra Sun mod read with its files and its code.ips), and Black on a virtual phone (built in the background after import, reused when played). Not with a save |
| 3DS homebrew and mods | Emerald3DS 0.6.0 on a virtual phone: imported, its data put on the SD card, ran at full speed; nothing drawn, as the virtual phone's graphics driver crashed. Adding a mod only on this PC. Not on a real phone |
| DS data packs | Platinum and RNGPLAT on this PC (names, sprites, map, bosses, and every fallback with the text checks made to fail), and on a virtual phone (built in the background, first launch without a pack, reuse, speed against 2.0). Not with a save; not Black and White |
| Wild encounters | FireRed, Emerald, Recharged Yellow and Unbound on this PC: the tables, chances, levels and places against the games (each first route adds up to 100%; Unbound's night table). Not Ruby or Sapphire; not the screens on a phone |
| Game data packs | FireRed, Emerald and Unbound on this PC (names, sprites, map, places, addresses against the old fixed ones), and Unbound and Emerald on a virtual phone (built in the background, first launch without a pack at full speed, reuse on relaunch). With saves on a virtual phone: Recharged Yellow (team, trainer, money, dex, bag, place, region map) and Unbound (team, trainer, money, badges, map, bag, dex). Not Unbound's badge art, nor Recharged Yellow's battle screen and bosses |
| EOS with EOS | Two virtual phones on this PC, each hosting once: linking, fast forward at 2x on both, the round-trip log (18 to 53 ms), a friend stopping. Not a battle or trade, not real Wi-Fi |
| 3DS imports | Zips: good, repeated, 367 MB, damaged, cut short, locked, `.cia`, no game; an encrypted game gives a warning |
| 3DS saves in a backup | Made-up save files: both conflict choices, and a restore after deleting everything. A backup without 3DS data also restores every save |
| 1.5 next to 1.4.5 | Same picture and controls on the seven older systems upright, and the same controls on DS, SNES, GBA, N64 and Game Boy sideways |

## Not verified

- 3DS: real games, real speed, sound, normal graphics, physical controllers, and any real phone
- NES and Genesis sideways in 1.5
- Game info and the EOS button: checked on an Android 15 emulator with the owner's saves. FireRed (US 1.0): "No team yet" before the starter; a team of three with icons, gender, level and HP; Map: Indigo Plateau (the game's region map with the player's head on it), the trainer name, 8/8 badges, money and 39:24, as on the game's Continue screen. Platinum (US): all six members with the right nicknames, species, types, gender, HP, moves and icons; PP against each move's base (Flamethrower 15, Blast Burn 5) and a used move in FireRed (String Shot 36/40); Map: Survival Area (as the game shows), the trainer name, 8/8 badges, money and play time. The EOS button replaces Mic in Platinum and sits between the pad and B in FireRed; it pauses, and the close box resumes. Not yet run: Diamond, Pearl, HeartGold, SoulSilver, the Game Boy games, the other GBA games, an egg, a fainted or poisoned member, a full team on GBA or Game Boy, a hack that moved its memory, and Ruby or Sapphire names found without a header
- Docked companion: checked on the same emulator in portrait. FireRed: the game full width on top, the companion between it and the controller, refreshing live (play time ticked on its own); the EOS button hides it and gives the full-size layout back. Bag matched the save (Escape Rope x3, Elixir x1, Rare Candy x13 and the rest); Dex 214 seen, 153 caught of 386, the same as PokeDaisy showed; Boxes: Box 1 full with icons; badges in the game's own (grey) trainer-card art. Platinum: the Sinnoh map with the marker at Survival Area, all bag pockets, Box 1 with 30. Not yet run: a live battle in FireRed, a trainer or double battle in Platinum, a Nuzlocke catch or faint, the Gen 5 games, Emerald, Ruby, Sapphire, Diamond, Pearl, HeartGold, SoulSilver and the Game Boy games (written from public sources, no ROMs to test with), and a real phone
- The cartridge clock (built but not yet run): a GBC clock game keeping its time across relaunches, a GBA hack showing the clock, a save with an appended clock, and the clock in a backup
- N64 sound
- Backups on a real phone, between two phones, to cloud folders, or with very large libraries
- The sound fix on a real phone
- DS touch in the two-screen view while the panel is collapsed
- The DS touch panel on a real phone
- Tablets, Chromebooks, and a range of real phones
- CheatBase results for a recognised commercial game, and cheats on consoles other than SNES
- The one-color themed icon
- Real physical controllers
