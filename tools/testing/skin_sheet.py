"""Screenshots every console upright and sideways, with the panel open and collapsed.

Use a test device with a debug build: this replaces its playback settings and skin choices.
"""
import argparse, io, pathlib, re, subprocess, time
from PIL import Image

PACKAGE = 'org.delta.android'
CONSOLES = ('NES', 'SNES', 'N64', 'GBC', 'GBA', 'DS', 'GENESIS')


def shell(command):
    return subprocess.run([args.adb, 'shell', command], capture_output=True, text=True,
                          encoding='utf-8', errors='replace').stdout


def private(command):
    return shell(f"run-as {PACKAGE} sh -c '{command}'")


def library():
    """One game per console, the most recently played first."""
    rows = shell(f"run-as {PACKAGE} sqlite3 databases/delta-library.db "
                 "'select console, id from games order by played desc'")
    games = {}
    for console, game in re.findall(r'^(\w+)\|([0-9a-f]{40})', rows, re.M):
        games.setdefault(console, game)
    return games


def prepare(games, collapsed):
    shell(f'am force-stop {PACKAGE}')
    for console, game in games.items():
        private(f'mkdir -p files/skins/{console}; printf {args.skin} > files/skins/{console}/choice.txt')
        private(f'rm -f shared_prefs/game-{game}.xml')  # It may hold its own skin or screen choice.
    values = ''.join(f'<boolean name="collapsed-{console}-{way}" value="{str(collapsed).lower()}" />'
                     for console in CONSOLES for way in ('upright', 'sideways'))
    xml = f'<?xml version="1.0" encoding="utf-8" standalone="yes" ?><map>{values}</map>'
    subprocess.run([args.adb, 'shell', f'run-as {PACKAGE} sh -c "cat > shared_prefs/playback.xml"'],
                   input=xml.encode(), check=True)


def capture(game, sideways):
    """Opens a game, turns the device and waits until the game is ready before taking the picture."""
    for _ in range(3):
        shell(f'am force-stop {PACKAGE}; rm -f /sdcard/eos.xml; am start -W -n {PACKAGE}/.LibraryActivity '
              f'-a {PACKAGE}.PLAY --es game {game}')
        time.sleep(2)
        shell(f'wm user-rotation lock {int(sideways)}')
        for _ in range(8):
            time.sleep(2)
            if 'text="Pause"' in shell('uiautomator dump /sdcard/eos.xml >/dev/null 2>&1; cat /sdcard/eos.xml'):
                time.sleep(1)
                png = subprocess.run([args.adb, 'exec-out', 'screencap', '-p'], capture_output=True).stdout
                image = Image.open(io.BytesIO(png)).convert('RGB')
                if (image.width > image.height) == sideways:
                    return image
    return None


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--adb', default='adb')
parser.add_argument('--skin', default='retro', help='a built-in skin in small letters, such as retro or neon')
parser.add_argument('--out', type=pathlib.Path, default=pathlib.Path('sheets'))
args = parser.parse_args()
args.out.mkdir(parents=True, exist_ok=True)
games = library()
missing = [console for console in CONSOLES if console not in games]
if missing:
    raise SystemExit('Add a game for: ' + ', '.join(missing))
failed = []
for collapsed in (False, True):
    prepare(games, collapsed)
    for sideways in (False, True):
        size, columns = ((780, 360), 2) if sideways else ((360, 780), 4)
        rows = -(-len(CONSOLES) // columns)
        name = f"{args.skin}-{'sideways' if sideways else 'upright'}-{'collapsed' if collapsed else 'open'}"
        sheet = Image.new('RGB', (size[0] * columns, size[1] * rows), '#555')
        for index, console in enumerate(CONSOLES):
            image = capture(games[console], sideways)
            if image is None:
                failed.append(f'{name} {console}')
                continue
            place = index % columns * size[0], index // columns * size[1]
            sheet.paste(image.resize((size[0] - 6, size[1] - 6)), place)
        sheet.save(args.out / f'{name}.png')
        print('Saved', name, flush=True)
shell(f'am force-stop {PACKAGE}; wm user-rotation free')
print('Failed: ' + ', '.join(failed) if failed else 'All screenshots taken')
