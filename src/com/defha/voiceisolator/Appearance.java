package com.defha.voiceisolator;

/**
 * Language / appearance / style / accent choices (pure, unit-testable).
 * Values are validated here so a corrupt or future preference can never
 * break the UI; unknown values fall back to Arabic, system appearance,
 * the formal style, and blue.
 *
 * Styles (v1.4): "formal" is the clean v1.3 look, "glass" is a
 * translucent iPhone-like look over a soft blurred backdrop, and
 * "electronic" is a technical look with glowing edges. Every style
 * works with light / dark / system appearance and every accent color;
 * palettes below carry the effective (composited) card color so tests
 * can verify readable contrast for every combination.
 */
public final class Appearance {
    private Appearance() {}

    public static final String LANG_AR = "ar";
    public static final String LANG_EN = "en";

    public static final String THEME_SYSTEM = "system";
    public static final String THEME_LIGHT = "light";
    public static final String THEME_DARK = "dark";

    public static final String STYLE_FORMAL = "formal";
    public static final String STYLE_GLASS = "glass";
    public static final String STYLE_ELECTRONIC = "electronic";
    public static final String[] STYLES = {
            STYLE_FORMAL, STYLE_GLASS, STYLE_ELECTRONIC};
    /** Arabic style names, translated through Strings at display time. */
    public static final String[] STYLE_NAME_KEYS = {
            "رسمي", "زجاجي", "إلكتروني"};

    public static String validStyle(String style) {
        if (STYLE_GLASS.equals(style) || STYLE_ELECTRONIC.equals(style)) {
            return style;
        }
        return STYLE_FORMAL;
    }

    /** One resolved palette: style x darkness, colors as #RRGGBB. */
    public static final class Palette {
        public final String bgTop;
        public final String bgBottom;
        /** Card fill actually drawn (may carry alpha in glass). */
        public final String cardFill;
        /** Effective card color after compositing, for contrast tests. */
        public final String cardEffective;
        public final String text;
        public final String secondary;
        public final String separator;
        public final String danger;
        public final String success;
        public final float cardRadiusDp;
        public final float buttonRadiusDp;

        Palette(String bgTop, String bgBottom, String cardFill,
                String cardEffective, String text, String secondary,
                String separator, String danger, String success,
                float cardRadiusDp, float buttonRadiusDp) {
            this.bgTop = bgTop;
            this.bgBottom = bgBottom;
            this.cardFill = cardFill;
            this.cardEffective = cardEffective;
            this.text = text;
            this.secondary = secondary;
            this.separator = separator;
            this.danger = danger;
            this.success = success;
            this.cardRadiusDp = cardRadiusDp;
            this.buttonRadiusDp = buttonRadiusDp;
        }
    }

    public static Palette palette(String style, boolean dark) {
        String s = validStyle(style);
        if (STYLE_GLASS.equals(s)) {
            return dark
                    ? new Palette("#0B1220", "#1B1030", "#59FFFFFF",
                            "#2A3448", "#FFFFFF", "#C7D2E0", "#4A5870",
                            "#FF6961", "#30D158", 22f, 16f)
                    : new Palette("#DCE9F7", "#F6E9F2", "#B3FFFFFF",
                            "#EDF3FA", "#14202E", "#43566B", "#C4D2E0",
                            "#D70015", "#1E7A34", 22f, 16f);
        }
        if (STYLE_ELECTRONIC.equals(s)) {
            return dark
                    ? new Palette("#02070D", "#04101E", "#071522",
                            "#071522", "#E6F7FF", "#9FC6D8", "#14405A",
                            "#FF6B6B", "#2EE6A8", 10f, 10f)
                    : new Palette("#E8F6F8", "#DFF0F7", "#FFFFFF",
                            "#FFFFFF", "#062A33", "#33565F", "#BFE0E8",
                            "#C62828", "#1B7A43", 10f, 10f);
        }
        return dark
                ? new Palette("#000000", "#000000", "#1C1C1E",
                        "#1C1C1E", "#FFFFFF", "#A7A7AD", "#38383A",
                        "#FF6961", "#30D158", 16f, 14f)
                : new Palette("#F2F2F7", "#F2F2F7", "#FFFFFF",
                        "#FFFFFF", "#000000", "#6E6E73", "#E5E5EA",
                        "#D70015", "#248A3D", 16f, 14f);
    }

    public static final class Accent {
        public final String id;
        /** Arabic name key; translated through Strings at display time. */
        public final String nameKey;
        /** Accent for text/icons on a light background. */
        public final String light;
        /** Accent for text/icons on a dark background. */
        public final String dark;
        /** Filled-button background (white text stays readable). */
        public final String buttonLight;
        public final String buttonDark;

        Accent(String id, String nameKey, String light, String dark,
               String buttonLight, String buttonDark) {
            this.id = id;
            this.nameKey = nameKey;
            this.light = light;
            this.dark = dark;
            this.buttonLight = buttonLight;
            this.buttonDark = buttonDark;
        }
    }

    public static final Accent[] ACCENTS = {
            new Accent("blue", "أزرق",
                    "#0066D6", "#4DA3FF", "#0066D6", "#0A6CFF"),
            new Accent("purple", "بنفسجي",
                    "#8E2FB8", "#D38CFF", "#8E2FB8", "#9B3FD1"),
            new Accent("pink", "وردي",
                    "#C2184B", "#FF7A9C", "#C2184B", "#D81B60"),
            new Accent("orange", "برتقالي",
                    "#B34700", "#FF9F5A", "#B34700", "#C75000"),
            new Accent("green", "أخضر",
                    "#1B7A43", "#4CD07D", "#1B7A43", "#1B7A43"),
            new Accent("teal", "فيروزي",
                    "#00707A", "#3EC6D3", "#00707A", "#00838F"),
            new Accent("red", "أحمر",
                    "#C62828", "#FF8A80", "#C62828", "#C62828"),
            new Accent("indigo", "نيلي",
                    "#3949AB", "#8C9EFF", "#3949AB", "#3949AB"),
            new Accent("cyan", "سماوي",
                    "#01579B", "#4FC3F7", "#0277BD", "#0277BD"),
            new Accent("amber", "كهرماني",
                    "#7A5C00", "#FFD54F", "#8D6E00", "#8D6E00"),
            new Accent("magenta", "أرجواني",
                    "#AD1457", "#F48FB1", "#AD1457", "#AD1457"),
            new Accent("slate", "رمادي مزرق",
                    "#455A64", "#B0BEC5", "#455A64", "#455A64"),
    };

    public static String validLanguage(String lang) {
        return LANG_EN.equals(lang) ? LANG_EN : LANG_AR;
    }

    public static boolean isEnglish(String lang) {
        return LANG_EN.equals(validLanguage(lang));
    }

    public static String validTheme(String theme) {
        if (THEME_LIGHT.equals(theme) || THEME_DARK.equals(theme)) return theme;
        return THEME_SYSTEM;
    }

    /** Effective darkness for a theme choice and the system's night flag. */
    public static boolean isDark(String theme, boolean systemNight) {
        String t = validTheme(theme);
        if (THEME_DARK.equals(t)) return true;
        if (THEME_LIGHT.equals(t)) return false;
        return systemNight;
    }

    public static Accent accent(String id) {
        if (id != null) {
            for (Accent a : ACCENTS) {
                if (a.id.equals(id)) return a;
            }
        }
        return ACCENTS[0];
    }

    public static String validAccentId(String id) {
        return accent(id).id;
    }

    /** First-run setup shows exactly once, until it is completed. */
    public static boolean needsOnboarding(boolean completed) {
        return !completed;
    }

    /** WCAG relative luminance of a #RRGGBB color (for contrast tests). */
    public static double luminance(String hex) {
        int r = Integer.parseInt(hex.substring(1, 3), 16);
        int g = Integer.parseInt(hex.substring(3, 5), 16);
        int b = Integer.parseInt(hex.substring(5, 7), 16);
        return 0.2126 * channel(r) + 0.7152 * channel(g) + 0.0722 * channel(b);
    }

    private static double channel(int v) {
        double c = v / 255.0;
        return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    /** WCAG contrast ratio between two #RRGGBB colors. */
    public static double contrast(String a, String b) {
        double la = luminance(a);
        double lb = luminance(b);
        double hi = Math.max(la, lb);
        double lo = Math.min(la, lb);
        return (hi + 0.05) / (lo + 0.05);
    }
}
