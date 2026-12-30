package com.defha.voiceisolator;

import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Developer credits and contact (Dev Mishari), in the same order as
 * My Phone: WhatsApp first (name only, no number shown), then
 * Telegram and Instagram with their usernames, and a bottom row of
 * YouTube, the Telegram channel and this app's GitHub repository.
 * Every row opens its link in the user's browser or app; nothing is
 * sent anywhere by this section itself. The social icons are bundled
 * offline and never tinted (full official colours); the brands and
 * names belong to their owners.
 */
public final class DevInfo {
    private DevInfo() {}

    private static String t(String arabic) {
        return Strings.t(arabic);
    }

    private static int dp(Context ctx, int v) {
        return (int) (v * ctx.getResources().getDisplayMetrics().density + 0.5f);
    }

    private static GradientDrawable rounded(int color, int radiusDp, Context ctx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(ctx, radiusDp));
        return d;
    }

    private static TextView text(Context ctx, String s, float size, int color,
                                 boolean bold) {
        TextView v = new TextView(ctx);
        v.setText(s);
        v.setTextSize(size);
        v.setTextColor(color);
        if (bold) v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setLineSpacing(0, 1.25f);
        return v;
    }

    private static void open(final Context ctx, final String url) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Exception e) {
            Toast.makeText(ctx, t("تعذّر فتح الرابط"), Toast.LENGTH_LONG).show();
        }
    }

    private static ImageView icon(Context ctx, int res, String desc) {
        ImageView iv = new ImageView(ctx);
        iv.setImageResource(res);
        iv.setContentDescription(desc);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        return iv;
    }

    /** Full-width contact row: coloured icon, name, optional username. */
    private static View contactRow(final Context ctx, int rowBg, int textColor,
                                   int mutedColor, int iconRes, String name,
                                   String username, final String url) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(rounded(rowBg, 16, ctx));
        int pad = dp(ctx, 12);
        row.setPadding(pad, pad, pad, pad);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(ctx, 10);
        row.setLayoutParams(lp);
        row.addView(icon(ctx, iconRes, name),
                new LinearLayout.LayoutParams(dp(ctx, 42), dp(ctx, 42)));
        LinearLayout texts = new LinearLayout(ctx);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tlp.setMarginStart(dp(ctx, 12));
        texts.setLayoutParams(tlp);
        texts.addView(text(ctx, name, 16, textColor, true));
        if (username != null) {
            TextView u = text(ctx, username, 13, mutedColor, false);
            u.setTextDirection(View.TEXT_DIRECTION_LTR);
            texts.addView(u);
        }
        row.addView(texts);
        row.setClickable(true);
        row.setFocusable(true);
        row.setContentDescription(name);
        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { open(ctx, url); }
        });
        return row;
    }

    /** Bottom-row tile: icon over name only. */
    private static View tile(final Context ctx, int rowBg, int textColor,
                             int iconRes, String name, final String url,
                             boolean first) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setBackground(rounded(rowBg, 16, ctx));
        box.setPadding(dp(ctx, 6), dp(ctx, 12), dp(ctx, 6), dp(ctx, 10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        if (!first) lp.setMarginStart(dp(ctx, 10));
        box.setLayoutParams(lp);
        box.addView(icon(ctx, iconRes, name),
                new LinearLayout.LayoutParams(dp(ctx, 42), dp(ctx, 42)));
        TextView label = text(ctx, name, 13, textColor, true);
        label.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        llp.topMargin = dp(ctx, 6);
        label.setLayoutParams(llp);
        box.addView(label);
        box.setClickable(true);
        box.setFocusable(true);
        box.setContentDescription(name);
        box.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { open(ctx, url); }
        });
        return box;
    }

    /**
     * The whole section as one card in the host app's own colours.
     * The caller adds its own section heading above it.
     */
    public static View card(Context ctx, int cardBg, int rowBg, int textColor,
                            int mutedColor, int radiusDp) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        card.setBackground(rounded(cardBg, radiusDp, ctx));
        int pad = dp(ctx, 16);
        card.setPadding(pad, pad, pad, pad);
        card.addView(text(ctx, "Dev Mishari", 20, textColor, true));
        card.addView(text(ctx, t("مطوّر هذا التطبيق — للتواصل والمتابعة:"),
                13, mutedColor, false));
        card.addView(contactRow(ctx, rowBg, textColor, mutedColor,
                R.drawable.ic_social_whatsapp, t("واتساب"), null,
                "https://wa.me/967784419191"));
        card.addView(contactRow(ctx, rowBg, textColor, mutedColor,
                R.drawable.ic_social_telegram, t("تيليغرام"),
                "@TheLoneSpider", "https://t.me/TheLoneSpider"));
        card.addView(contactRow(ctx, rowBg, textColor, mutedColor,
                R.drawable.ic_social_instagram, t("إنستغرام"),
                "@dev_mishari", "https://instagram.com/dev_mishari"));
        LinearLayout bottom = new LinearLayout(ctx);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(ctx, 10);
        bottom.setLayoutParams(blp);
        bottom.addView(tile(ctx, rowBg, textColor,
                R.drawable.ic_social_youtube, t("يوتيوب"),
                "https://youtube.com/@thelonespiderdev", true));
        bottom.addView(tile(ctx, rowBg, textColor,
                R.drawable.ic_social_telegram, t("قناة تيليغرام"),
                "https://t.me/TheLoneSpiderDev", false));
        bottom.addView(tile(ctx, rowBg, textColor,
                R.drawable.ic_social_github, "GitHub",
                "https://github.com/devmishari2007/VoiceIsolator", false));
        card.addView(bottom);
        return card;
    }
}
