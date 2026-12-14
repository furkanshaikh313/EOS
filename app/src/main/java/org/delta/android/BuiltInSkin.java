package org.delta.android;

/** Colors for the controllers EOS draws itself. */
enum BuiltInSkin {
    CLASSIC("Classic"), RETRO("Retro"), MIDNIGHT("Midnight"), CLEAR("Clear");

    final String title;

    BuiltInSkin(String title) { this.title = title; }

    String id() { return name().toLowerCase(java.util.Locale.ROOT); }

    static BuiltInSkin find(String id) {
        for (BuiltInSkin skin : values()) if (skin.id().equals(id)) return skin;
        return null;
    }

    /** A zero deck, panel, well or ring color means that part is not drawn. */
    record Theme(int deckTop, int deckBottom, int panel, int well, int ring, int pad, int arrow, int key, int keyInk) {}

    private static final Theme DARK = new Theme(0xff2b2937, 0xff131219, 0, 0, 0,
            0xff45414f, 0xffb9b5c6, 0xff45414f, 0xffd9d6e4);
    private static final Theme SEE_THROUGH = new Theme(0, 0, 0, 0, 0, 0xff55525f, 0xffffffff, 0xff55525f, 0xffffffff);

    /** Retro's light frame, plates and trays, and the red lettering on its dark panel. */
    static final int PLATE = 0xffdedbd4, LETTER = 0xfff25555;
    private static final Theme RETRO_BODY = new Theme(0xffe6e3dc, 0xffc2beb6, 0xff1d1c20, 0, 0,
            0xff2c2b30, 0xff8e8b97, 0xff2c2b30, LETTER);

    Theme theme(Console console) {
        if (this == RETRO) return RETRO_BODY;
        if (this == MIDNIGHT) return DARK;
        if (this == CLEAR) return SEE_THROUGH;
        return switch (console) {
            case NES -> new Theme(0xffe2e0db, 0xffbdbab4, 0xff26252a, 0xff3d3c42, 0,
                    0xff47464d, 0xffc9c6d0, 0xff55535b, 0xffffffff);
            case SNES -> new Theme(0xffd6d4de, 0xffb3b0be, 0, 0xffa7a3b5, 0,
                    0xff4a4754, 0xffc9c6d4, 0xff6b677c, 0xffffffff);
            case N64 -> new Theme(0xff8f9299, 0xff6b6e75, 0, 0xff5f6269, 0,
                    0xff3c3e44, 0xffc9cad0, 0xff3f4148, 0xfff0f0f4);
            case GBC -> new Theme(0xffd3d0c6, 0xffb0ada3, 0, 0xffbab7ac, 0,
                    0xff2f2e34, 0xffb9b5c6, 0xff6a6870, 0xffffffff);
            case GBA -> new Theme(0xff5a4da8, 0xff3b3180, 0, 0xff463a92, 0,
                    0xffbfc0ce, 0xff3a3570, 0xffbfc0ce, 0xff2d2960);
            case DS -> new Theme(0xffd9dce1, 0xffb4b8bf, 0, 0xffc3c7cd, 0,
                    0xffd2d5db, 0xff50535c, 0xffd2d5db, 0xff33363d);
            case GENESIS -> new Theme(0xff2a2a2e, 0xff101012, 0, 0xff1b1b1f, 0xffc4262e,
                    0xff3a3a40, 0xffd0d0d6, 0xff3a3a40, 0xfff0f0f4);
        };
    }

    /** Color of a round button. Negative ids are the N64 C buttons. */
    int face(Console console, int id) {
        if (this == CLEAR) return 0xff55525f;
        if (id < 0) return 0xffc99a1e;
        if (this == RETRO) return id == PlayerView.X || id == PlayerView.Y && console != Console.GENESIS
                ? 0xff4b4952 : 0xffd3202b;
        return switch (console) {
            case NES -> 0xffc62f3a;
            case SNES -> switch (id) {
                case PlayerView.A -> 0xffc63b4a;
                case PlayerView.B -> 0xffd39b22;
                case PlayerView.X -> 0xff3466c4;
                default -> 0xff2f9457;
            };
            case N64 -> id == PlayerView.A ? 0xff2f62c9 : 0xff2f9457;
            case GBC -> 0xff9c2f6b;
            case GBA -> this == CLASSIC ? 0xffbfc0ce : 0xff5b4bb5;
            case DS -> this == CLASSIC ? 0xffd2d5db : 0xff4a4658;
            case GENESIS -> 0xff4a4658;
        };
    }

    int faceInk(Console console) {
        if (this != CLASSIC) return 0xffffffff;
        return switch (console) {
            case GBA -> 0xff2d2960;
            case DS -> 0xff33363d;
            default -> 0xffffffff;
        };
    }
}
