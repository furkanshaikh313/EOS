# Modules

Two modules that can be used in any Android project. Neither needs EOS, the other module, or any outside library.

| Module | What it does | Needs |
|---|---|---|
| [`threeds-core`](threeds-core/README.md) | Runs 3DS games with the Azahar core | Android 8.0, 64-bit ARM, OpenGL ES 3.2 |
| [`zip-import`](zip-import/README.md) | Copies a game into a folder, straight from a .zip or as a plain file | Java 8, or any Android version that supports it |

## Add them to a project

**From source.** Copy the module folders into the project, for example under `modules/`.

`settings.gradle`:
```groovy
include ':threeds-core', ':zip-import'
project(':threeds-core').projectDir = file('modules/threeds-core')
project(':zip-import').projectDir = file('modules/zip-import')
```

`app/build.gradle`:
```groovy
dependencies {
    implementation project(':threeds-core')
    implementation project(':zip-import')
}
```

For Kotlin build files, use double quotes and write `include(":zip-import")`, `implementation(project(":zip-import"))`.

**From ready-built files.** Put `threeds-core-release.aar` and `zip-import.jar` in `app/libs/`, then:
```groovy
dependencies { implementation files('libs/threeds-core-release.aar', 'libs/zip-import.jar') }
```

`tools/3ds-test` in this repository is a complete, small app that uses both. EOS itself uses `threeds-core`; it has its own zip import in `GameStore`.

## Licenses

The module code follows this repository's AGPL-3.0 (`COPYING`). The Azahar core is GPLv3, and `libretro.h` is MIT. An app shared with the core inside must therefore be open source under compatible terms.
