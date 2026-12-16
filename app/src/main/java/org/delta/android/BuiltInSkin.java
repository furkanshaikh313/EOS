package org.delta.android;

/** Colors for the controllers EOS draws itself. */
enum BuiltInSkin {
    CLASSIC("Classic"), RETRO("Retro"), DAWN("Dawn"), NEON("Neon"), ARCADE("Arcade"), WALNUT("Walnut"),
    CANDY("Candy"), MIDNIGHT("Midnight"), CLEAR("Clear");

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

    private static final Theme DAWN_BODY = new Theme(0xff2b1455, 0xffffa94f, 0, 0x4d180830, 0,
            0xff3a1d63, 0xffffd9a0, 0xff3a1d63, 0xffffe9cf);
    private static final Theme NEON_BODY = new Theme(0xff10101d, 0xff07070d, 0, 0, 0,
            0xff00d5f0, 0xff9ff6ff, 0xffff2e88, 0xffffc2dc);
    private static final Theme ARCADE_BODY = new Theme(0xff2450bd, 0xff10266b, 0, 0xff0b1a45, 0xfff5b800,
            0xff24242b, 0xfff5b800, 0xff24242b, 0xffffd65c);
    private static final Theme WALNUT_BODY = new Theme(0xff80502d, 0xff4d2c17, 0, 0x59200e04, 0xffc99b4f,
            0xff33211a, 0xffe3bd74, 0xffc99b4f, 0xff2a1708);
    private static final Theme CANDY_BODY = new Theme(0xffffcfe2, 0xffc3e9ff, 0, 0x73ffffff, 0,
            0xfff4e9f3, 0xffb0589a, 0xfff4e9f3, 0xff8a3d78);

    /** Colors down the body, top first. */
    int[] deck(Theme theme) {
        return this == DAWN ? new int[]{0xff2b1455, 0xff7d2c7c, 0xffe5643f, 0xffffa94f}
                : new int[]{theme.deckTop(), theme.deckBottom()};
    }

    /** Whether the buttons keep their own colors, see-through, when the panel is collapsed. */
    boolean keepsButtons() { return this != CLASSIC && this != MIDNIGHT; }

    /** Background and lettering of the app's own buttons while this body is behind them, or null for the usual ones. */
    int[] overlay() {
        return switch (this) {
            case RETRO -> new int[]{PLATE, 0xff26252a};
            case DAWN -> new int[]{0xb3291250, 0xffffe9cf};
            case NEON -> new int[]{0xff1b1b2e, 0xff8ff3ff};
            case ARCADE -> new int[]{0xfff5b800, 0xff1b1b20};
            case WALNUT -> new int[]{0xffc99b4f, 0xff2a1708};
            case CANDY -> new int[]{0xfffdf6fb, 0xff8a3d78};
            default -> null;
        };
    }

    Theme theme(Console console) {
        switch (this) {
            case DAWN: return DAWN_BODY;
            case NEON: return NEON_BODY;
            case ARCADE: return ARCADE_BODY;
            case WALNUT: return WALNUT_BODY;
            case CANDY: return CANDY_BODY;
            default: break;
        }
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
            case N3DS -> new Theme(0xff35404f, 0xff171c25, 0, 0xff10141b, 0,
                    0xff454f5e, 0xffc6cdd8, 0xff454f5e, 0xfff0f3f8);
            case GENESIS -> new Theme(0xff2a2a2e, 0xff101012, 0, 0xff1b1b1f, 0xffc4262e,
                    0xff3a3a40, 0xffd0d0d6, 0xff3a3a40, 0xfff0f0f4);
        };
    }

    /** Color of a round button. Negative ids are the N64 C buttons. */
    int face(Console console, int id) {
        if (this == CLEAR) return 0xff55525f;
        // Order: A, B, X, Y, then the N64 C buttons.
        int[] own = switch (this) {
            case DAWN -> new int[]{0xfff0603f, 0xffe08a24, 0xffd1437f, 0xff8352cf, 0xffe0a02c};
            case NEON -> new int[]{0xffff2e88, 0xff00d5f0, 0xffb56bff, 0xff4df08a, 0xffffd23e};
            case ARCADE -> new int[]{0xffe5262b, 0xfff5b800, 0xff2f7df0, 0xff1fa84f, 0xfff5b800};
            case WALNUT -> new int[]{0xff9c3328, 0xffeedfc0, 0xffeedfc0, 0xffeedfc0, 0xffc99b4f};
            case CANDY -> new int[]{0xffff86b3, 0xff74cdf5, 0xffffd071, 0xff8fdcae, 0xffffd071};
            default -> null;
        };
        if (own != null) {
            return own[id < 0 ? 4 : id == PlayerView.A ? 0 : id == PlayerView.B ? 1 : id == PlayerView.X ? 2 : 3];
        }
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
            case N3DS -> this == CLASSIC ? 0xff5b6677 : 0xff4a4658;
            case GENESIS -> 0xff4a4658;
        };
    }

    int faceInk(Console console, int id) {
        if (this == CANDY) return 0xff5a2a55;
        if (this == WALNUT) return id == PlayerView.A ? 0xfffbeed2 : 0xff3a2010;
        if (this == ARCADE && face(console, id) == 0xfff5b800) return 0xff2a2008;
        if (this != CLASSIC) return 0xffffffff;
        return switch (console) {
            case GBA -> 0xff2d2960;
            case DS -> 0xff33363d;
            default -> 0xffffffff;
        };
    }
}
