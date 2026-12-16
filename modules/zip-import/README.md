# zip-import

Copies a game into a folder, straight from a .zip or as a plain file. The zip is unpacked while it is read, so no extra copy is made. It works for any file type, not only 3DS.

```java
import org.eos.zipimport.GameImport;
import org.eos.zipimport.ImportException;

// On a background thread. The stream can come from ContentResolver.openInputStream(uri).
GameImport importer = new GameImport(folder, "3ds", "cci", "cxi")
        .progress((percent, bytes) -> { /* percent is -1 when the size is unknown */ });
try {
    File game = importer.fromZip(stream, sizeOrMinusOne);
    // or: importer.fromFile(stream, "Game.3ds", sizeOrMinusOne)
} catch (ImportException error) {
    switch (error.reason) { /* NO_GAME, NESTED_ARCHIVE, PASSWORD, DAMAGED, NO_SPACE */ }
}
```

- It takes the **first** file with a wanted extension, at any folder depth.
- The game appears only when complete. After a failure, existing games are untouched.
- A file with the same name is replaced.
- A zip cannot write outside the folder.
- It leaves 300 MB free unless `spare(bytes)` says otherwise. `makeRoom(bytes, action)` can free space first.
- Interrupt the thread to cancel.
- `.7z`, `.rar` and zips with a password are not supported.

Run the checks with `gradlew :zip-import:check`.
