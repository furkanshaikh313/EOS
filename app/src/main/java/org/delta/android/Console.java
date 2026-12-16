package org.delta.android;

import java.util.Locale;

enum Console {
    NES("NES", "Nintendo Entertainment System", "nestopia", 0xfff68a90, "nes"),
    SNES("SNES", "Super Nintendo", "snes9x", 0xffb7a3ff, "smc sfc fig"),
    N64("N64", "Nintendo 64", "mupen64plus_next_gles3", 0xff9de7a6, "n64 z64 v64"),
    GBC("GB / GBC", "Game Boy and Game Boy Color", "gambatte", 0xffdbdf92, "gb gbc"),
    GBA("GBA", "Game Boy Advance", "vbam", 0xff99baff, "gba"),
    DS("DS", "Nintendo DS", "melondsds", 0xff88dfd7, "ds nds"),
    N3DS("3DS", "Nintendo 3DS", "azahar", 0xffff9f9f, "3ds cci cxi 3dsx zcci zcxi z3dsx"),
    GENESIS("Genesis", "Sega Genesis", "genesis_plus_gx", 0xffffba94, "gen bin md smd");

    final String label, title, core;
    final int accent;
    private final String extensions;

    Console(String label, String title, String core, int accent, String extensions) {
        this.label = label;
        this.title = title;
        this.core = core;
        this.accent = accent;
        this.extensions = " " + extensions + " ";
    }

    /** The largest game file. 3DS cartridges go up to 4 GB. */
    long maxSize() { return this == N3DS ? 5L << 30 : 512L << 20; }

    String libraryName() {
        return "lib" + core + "_libretro_android.so";
    }

    static String extension(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    static Console forFile(String name) {
        String extension = extension(name);
        for (Console console : values()) {
            if (console.extensions.contains(" " + extension + " ")) return console;
        }
        return null;
    }
}
