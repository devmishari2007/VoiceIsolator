package com.defha.voiceisolator;

import android.content.Context;
import android.content.SharedPreferences;

/** User settings, each stored exactly once (edited only in Settings). */
public final class Prefs {
    private final SharedPreferences sp;

    public Prefs(Context context) {
        sp = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    /** Default save format id (see OutFormats). */
    public String formatId() {
        return sp.getString("format", OutFormats.M4A);
    }

    public void setFormatId(String id) {
        sp.edit().putString("format", id).apply();
    }

    /** Bitrate quality for compressed formats (OutFormats.QUALITY_*). */
    public int bitrateQuality() {
        return sp.getInt("bitrateQuality", OutFormats.QUALITY_BALANCED);
    }

    public void setBitrateQuality(int q) {
        sp.edit().putInt("bitrateQuality", q).apply();
    }

    /**
     * What to do when a save name already exists in Downloads
     * (SavePlan.POLICY_*): ask (default), always replace, or always
     * save with a new name.
     */
    public int conflictPolicy() {
        return SavePlan.validPolicy(sp.getInt("conflictPolicy",
                SavePlan.POLICY_ASK));
    }

    public void setConflictPolicy(int policy) {
        sp.edit().putInt("conflictPolicy",
                SavePlan.validPolicy(policy)).apply();
    }

    /** Separation quality mode: false = high (default), true = fast. */
    public boolean fastMode() {
        return sp.getBoolean("fastMode", false);
    }

    public void setFastMode(boolean fast) {
        sp.edit().putBoolean("fastMode", fast).apply();
    }

    // ---- language & appearance (first-run setup, then Settings) ----

    public String language() {
        return Appearance.validLanguage(sp.getString("language", Appearance.LANG_AR));
    }

    public void setLanguage(String lang) {
        sp.edit().putString("language", Appearance.validLanguage(lang)).apply();
    }

    public String themeMode() {
        return Appearance.validTheme(sp.getString("themeMode", Appearance.THEME_SYSTEM));
    }

    public void setThemeMode(String theme) {
        sp.edit().putString("themeMode", Appearance.validTheme(theme)).apply();
    }

    public String accentId() {
        return Appearance.validAccentId(sp.getString("accent", "blue"));
    }

    public void setAccentId(String id) {
        sp.edit().putString("accent", Appearance.validAccentId(id)).apply();
    }

    /** Visual style: formal / glass / electronic (see Appearance). */
    public String styleId() {
        return Appearance.validStyle(sp.getString("style", Appearance.STYLE_FORMAL));
    }

    public void setStyleId(String style) {
        sp.edit().putString("style", Appearance.validStyle(style)).apply();
    }

    /** First-run language/theme setup completed (shown once only). */
    public boolean onboarded() {
        return sp.getBoolean("onboarded", false);
    }

    public void setOnboarded(boolean done) {
        sp.edit().putBoolean("onboarded", done).apply();
    }

    /** Lyrics model size: small / accurate (accurate recommended). */
    public String lyricsVariant() {
        return LyricsModelInfo.validVariant(
                sp.getString("lyricsVariant",
                        LyricsModelInfo.VARIANT_ACCURATE));
    }

    public void setLyricsVariant(String variant) {
        sp.edit().putString("lyricsVariant",
                LyricsModelInfo.validVariant(variant)).apply();
    }

    /** Lyrics language choice: ar / en / auto. */
    public String lyricsLanguage() {
        String lang = sp.getString("lyricsLanguage", "auto");
        return "ar".equals(lang) || "en".equals(lang) ? lang : "auto";
    }

    public void setLyricsLanguage(String lang) {
        sp.edit().putString("lyricsLanguage",
                "ar".equals(lang) || "en".equals(lang) ? lang : "auto")
                .apply();
    }

    /** Lyrics: isolate vocals first for accuracy (slower). */
    public boolean lyricsIsolateFirst() {
        return sp.getBoolean("lyricsIsolateFirst", false);
    }

    public void setLyricsIsolateFirst(boolean on) {
        sp.edit().putBoolean("lyricsIsolateFirst", on).apply();
    }

    /** Notification permission was explained/requested at least once. */
    public boolean notificationAsked() {
        return sp.getBoolean("notificationAsked", false);
    }

    public void setNotificationAsked(boolean asked) {
        sp.edit().putBoolean("notificationAsked", asked).apply();
    }
}
