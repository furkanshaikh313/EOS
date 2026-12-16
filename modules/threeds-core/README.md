# threeds-core

Runs one 3DS game with the [Azahar](https://azahar-emu.org) Libretro core. It draws both screens, plays sound, and takes button, circle pad and touch input. The buttons on screen are up to the app.

## Set up

1. Run `fetch-core.ps1` once. It downloads Azahar 2127.1.1 (12 MB) and checks it. The core is not kept in Git. The ready-built `.aar` already contains it.
2. Building from source needs the Android Gradle plugin 8.9 or newer, NDK 28.2.13676358 and CMake 3.22.1.
3. Give the game screen **its own process** in `AndroidManifest.xml`:

```xml
<activity android:name=".GameActivity" android:process=":threeds"
    android:configChanges="orientation|screenSize|screenLayout|keyboardHidden|smallestScreenSize" />
```

## Use

```java
import org.eos.threeds.ThreeDs;

// onCreate
SurfaceView view = new SurfaceView(this);
setContentView(view);
ThreeDs.attach(view);
ThreeDs.picture(left, top, right, bottom);  // pixels on the view; 400:480 fits both screens
ThreeDs.open(gameFile, new File(getFilesDir(), "threeds"), new File(getFilesDir(), "threeds.log"), false);

// whenever the player's fingers change
ThreeDs.input(1 << ThreeDs.BUTTON_A, circleX, circleY, touching, touchX, touchY);

// every half second or so
ThreeDs.Stats now = ThreeDs.stats();        // ready, ended, speedPercent
if (now.ended) { String why = ThreeDs.failure(); }

// onPause / onResume
ThreeDs.pause(true);

// onDestroy
super.onDestroy();
ThreeDs.close();
System.exit(0);                             // ends only the game's process
```

## Good to know

- `ThreeDs.mute(true)` turns the sound off.
- The core opens **once per process**. That is why the process of its own and `System.exit(0)` matter.
- Games must be decrypted. `ThreeDs.encrypted(file)` checks the header. A `.cia` does not work.
- If the picture is black, open with `compatible` set to `true`. It is slower.
- It uses OpenGL. The core also offers Vulkan, which this module does not support.
- Saves are in the `data` folder given to `open`. Keep using the same folder.
- There are no save states, cheats or microphone yet.
- **Tested:** a homebrew program on a virtual phone, with `compatible` on. **Not tested:** real games, sound, and the normal graphics mode.
