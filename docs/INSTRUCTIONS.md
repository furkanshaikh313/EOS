# Working instructions

For anyone, human or AI, changing this project.

## Before starting

1. Run `git fetch` and check for new commits. Work has come from more than one place, and changes to `PlayerView.java` have already overlapped once.
2. Read [CODEBASE.md](CODEBASE.md), especially **Traps**.
3. For anything visual, read [DESIGN.md](DESIGN.md).

## Rules

- **Protect players' data.** Do not change the application ID, save paths, save file names or preference keys without a migration. New versions must install over old ones.
- **Keep old choices working.** When a setting changes format, still read the old one.
- **Use the existing style.** Plain Java, views built in code, no new libraries without a strong reason. Comments explain *why*.
- **Never commit** games, saves, BIOS files, signing keys, `.android-toolchain/`, built APKs or the core binaries in `jniLibs/`.
- **Nothing personal** in the repository: no private email addresses, computer names, device logs or tokens. `eos-log.txt` reports can contain file names, so do not commit them.

## Checking a change

- Build with lint. Expect 0 errors. The current baseline is 3 warnings and 1 hint.
- A layout change affects **seven systems × upright and sideways × panel open and collapsed**, plus one-screen mode on DS. Check them all; see [TESTING.md](TESTING.md).
- For sound, measure the signal. "No error in the log" is not proof of sound.
- State what was not tested.

## Commits and branches

- `main` holds the released code.
- `project-context` holds these documents together with the newest code changes.
- Write *what changed*, then *why* if it is not obvious.
- **Do not add AI co-author or session lines** to commits or pull requests.
- Fetch again right before pushing. If there are new commits, combine them and rebuild. Never force-push over someone else's work.

## Releasing

1. Merge and push the code first, so the source matches the APK.
2. Raise `versionCode` and `versionName` in `app/build.gradle`.
3. Build, and install **over** the previous version to confirm that games and saves survive.
4. Until there is a release key, mark GitHub releases as pre-releases.
5. Do not charge for builds that contain the non-commercial cores.

## Working with the project owner

Keep replies short and plain, lead with the result, and give an exact file path when an APK is ready. Say clearly what is uncertain.
