# Design

## Principles

1. **The game comes first.** Give spare space to the picture.
2. **Controls look like objects:** top-lit, with a soft shadow and a visible press.
3. **Drawn in code.** Built-in skins contain no images, so they fit any screen and every layout.
4. **Nothing overlaps.** Neighbouring buttons need a visible gap.
5. **Remember choices** at the level where they make sense.

The app uses a dark purple base with soft text. Each console has its own accent color, defined in `Console`.

## Layouts

| | Panel open | Panel collapsed |
| --- | --- | --- |
| **Upright** | Picture above a full-width controller | Picture centered where possible, with see-through buttons below |
| **Sideways** | A panel on each side | Full-height picture, with see-through buttons at the sides |

- The tab beside Pause collapses the panel: ▼/▲ upright, ◀/▶ sideways. It is remembered per console *and* per orientation.
- Sideways and collapsed, the pad and buttons sit lower, nearer the thumbs. On N64 the stick goes above the D-pad, and Z moves beside R.
- **DS one-screen mode** hides the bottom screen and enlarges the top one. It is remembered per game, because some games need touch. The biggest picture is sideways, one screen, panel collapsed.
- On the test phone, sideways, collapsing gave SNES about twice the picture area. On DS, one screen alone gave about twice, and about four times with the panel collapsed too.
- **DS touch panel:** sideways in one-screen mode, the Touch button replaces X, Y, A and B with the bottom screen. The top screen keeps its size while the side panels are open, because the D-pad's panel gives up its spare width. With the panels collapsed, the top screen shrinks to make room. It is not remembered, since it belongs to a moment such as a battle menu. The bottom screen is shown whole: a game draws it as one picture, so menus and their results cannot be separated.

### Spacing

- Pause (76 dp) and the tab (44 dp) sit 10 dp apart as a centered pair upright, and L and R keep 12 dp clear of them.
- On SNES and DS the four face buttons are 8% smaller than the standard button and spread wider, so they neither touch nor reach R.
- Upright, Mic sits midway between the D-pad and Y, with the screens button below it. In games with Game info the **EOS** button takes that place (on DS, Mic's), and opens the companion screen, with **FF** above it.
- GBA and DS upright, with the panel open, use three separate rows (shoulders, play buttons, Select and Start), so nothing touches.
- Sideways, the bottom keys are matching pairs: Select and EOS on the left, FF and Start on the right.

## Skins

| Skin | Look |
| --- | --- |
| **Classic** | Colored after each console. Default, except on NES |
| **Retro** | Light frame, dark recessed panel with ridges, red dished buttons on light plates, red lettering. Default on NES |
| **Dawn** | EOS's own colors: a purple to orange sky with a rising sun |
| **Neon** | Near-black with a faint grid; lit outlines that fill with light when pressed |
| **Arcade** | Blue cabinet with racing stripes and glossy domed buttons |
| **Walnut** | Wood grain, a brass edge, brass and ivory buttons |
| **Candy** | Pastel pink to blue with white dots |
| **Midnight** | Dark body with colored buttons |
| **Clear** | See-through buttons with adjustable opacity |
| **Imported** | `.deltaskin` files, several per console |

Players choose for one game or for all games on that console.

Retro and the five after it keep their own button colors, see-through, when the panel is collapsed. Classic and Midnight switch to Clear's look. Pause, the tab and the screens button take the skin's colors while its body is visible; see `BuiltInSkin.overlay`.

![Dawn, Neon, Arcade, Walnut and Candy](images/new-skins.png)

To add a skin: give it a value, a theme, button colors and overlay colors in `BuiltInSkin`, and a pattern in `PlayerView.decorate`. Letters must stay readable on every button color, and the pressed state must be visible. Then check it with `tools/testing/skin_sheet.py`.

### Retro

![The Retro skin upright on NES and SNES, sideways on NES, and collapsed on SNES](images/retro-skin.png)

It began with a request: the look of an imported NES skin, but following EOS's newer layouts. An imported skin is one fixed picture, so it cannot collapse, spread to the sides or make room for one-screen mode. Retro is original drawing code in that general style.

- NES, Game Boy and GBA have level buttons on square plates with the letters underneath. Other consoles keep their own arrangement, with round plates and letters on the buttons.
- Start and Select share a light tray upright, and have one each sideways.
- Pause, the collapse tab and the screens button become light plates while the body is visible.
- When collapsed, the buttons keep the Retro look but are see-through. Small lettering turns white, because dim red was hard to read.
- The name "EOS" appears on the upright panel on consoles without shoulder buttons.

### Imported skins

Skins use Delta's format: a ZIP with `info.json` and PNG or PDF artwork, for phones or tablets. Each is made for one console. If a skin has its own menu button, EOS hides Pause. The collapse tab goes where it does not cover the skin's buttons.

## Icon

A sun with the shape of an **E** cut from it and a round button as the dot, on deep purple. An earlier version, a sunrise with D-pad arrows, was rejected and redrawn. A one-color version exists for themed icons.

## Game-specific features

EOS stays a general game player. Features for particular games use neutral names (**Game info**, **EOS**, **Party**, **Map**), appear only when EOS recognises a supported game, and are never announced with franchise or console brands. Text shown inside them, such as names, is read from the player's own game.

The companion follows the clean split layout the owner liked in PokeDaisy, in EOS's own colours: the game on top, the companion under it, the controller below. Rounded cards on EOS's dark background, a header bar in EOS's lavender accent with the place, money and play time, and a tab bar. The games' all-capitals names are shown in ordinary case (short forms such as PP and TM01 keep their capitals). It uses no franchise symbols (icons sit on a plain disc in their first type's colour); the only game art is what it reads from the player's ROM: icons, badges and region maps.

## Wording

Short and plain. Say what happened and what to do, for example: *Sound is off. Turn off "Mute audio" in Settings.*
