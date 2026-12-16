package org.eos.zipimport;

import java.io.IOException;
import java.util.Collections;
import java.util.List;

/** Why a game could not be imported. Show your own words for each {@link Reason}. */
public final class ImportException extends IOException {
    private static final long serialVersionUID = 1;

    public enum Reason {
        /** The zip opened, but nothing in it has a wanted extension. See {@link #names}. */
        NO_GAME,
        /** No game, but there is another .zip, .7z or .rar inside. */
        NESTED_ARCHIVE,
        PASSWORD,
        DAMAGED,
        /** See {@link #neededBytes}. */
        NO_SPACE
    }

    public final Reason reason;
    /** The file names found in the zip (at most 1000), for NO_GAME and NESTED_ARCHIVE. */
    public final transient List<String> names;
    /** Free space the import needs, or -1 when the zip does not say. */
    public final long neededBytes;

    ImportException(Reason reason, String message, List<String> names, long neededBytes, Throwable cause) {
        super(message, cause);
        this.reason = reason;
        this.names = Collections.unmodifiableList(names);
        this.neededBytes = neededBytes;
    }
}
