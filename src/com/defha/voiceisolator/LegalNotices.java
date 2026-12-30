package com.defha.voiceisolator;

/**
 * Third-party legal notices. These are required by the model
 * publisher's MIT terms, so they must ship with the app — but they
 * live in exactly one place: the small «إشعارات قانونية» entry at the
 * end of About, and notices.txt inside the exported model ZIP.
 * No normal screen or client-visible file name mentions them.
 */
public final class LegalNotices {
    private LegalNotices() {}

    /** Shown only from «حول التطبيق ← إشعارات قانونية». */
    public static final String APP_TEXT =
            "إشعارات قانونية\n\n"
            + "نموذج الفصل الصوتي المستخدم في هذا التطبيق هو "
            + "UVR-MDX-NET-Voc_FT من مشروع Ultimate Vocal Remover، "
            + "ويُستخدم وفق رخصة MIT. حقوق النشر لأصحابها: "
            + "Ultimate Vocal Remover ومطوّروه Anjok07 وaufr33، "
            + "ومؤلفو MDX-Net.\n\n"
            + "يعمل التطبيق بمكتبة ONNX Runtime من Microsoft، "
            + "وفق رخصة MIT.\n\n"
            + "نموذج استخراج الكلمات هو Whisper من OpenAI "
            + "(الأحجام الصغيرة متعددة اللغات)، بصيغة ONNX مكممة "
            + "من مشروع onnx-community، ويُستخدم وفق رخصتي MIT "
            + "وApache-2.0. حقوق النشر لأصحابها.\n\n"
            + "تُقدَّم هذه المكونات «كما هي» دون أي ضمان من أي نوع، "
            + "وفق نصوص رخص MIT الخاصة بها.";

    /** English version of the same required notices. */
    public static final String APP_TEXT_EN =
            "Legal notices\n\n"
            + "The audio separation model used in this app is "
            + "UVR-MDX-NET-Voc_FT from the Ultimate Vocal Remover "
            + "project, used under the MIT License. Copyright belongs "
            + "to its owners: Ultimate Vocal Remover and its developers "
            + "Anjok07 and aufr33, and the MDX-Net authors.\n\n"
            + "This app uses the ONNX Runtime library from Microsoft, "
            + "under the MIT License.\n\n"
            + "The lyrics recognition model is Whisper by OpenAI "
            + "(small multilingual sizes), in quantized ONNX form "
            + "from the onnx-community project, used under the MIT "
            + "and Apache-2.0 licenses. Copyright belongs to its "
            + "owners.\n\n"
            + "These components are provided \u201cas is\u201d without "
            + "warranty of any kind, under their respective MIT licenses.";

    /** Notices in the current UI language. */
    public static String appText() {
        return Strings.isEnglish() ? APP_TEXT_EN : APP_TEXT;
    }

    /** notices.txt inside the exported lyrics model ZIP. */
    public static String lyricsNoticesFileText() {
        return "Legal notices\n"
                + "=============\n\n"
                + "This archive contains the Whisper speech recognition "
                + "model by OpenAI (small multilingual size), in "
                + "quantized ONNX form from the onnx-community "
                + "project, used under the MIT and Apache-2.0 "
                + "licenses. Copyright belongs to its owners.\n\n"
                + "To import: open the app, then Settings, then the "
                + "lyrics model section, and choose this file.\n"
                + "للاستيراد: افتح التطبيق ثم الإعدادات ثم قسم "
                + "نموذج الكلمات واختر هذا الملف.\n";
    }

    /** notices.txt inside the exported model ZIP. */
    public static String noticesFileText() {
        return "Legal notices\n"
                + "=============\n\n"
                + "This archive contains the UVR-MDX-NET-Voc_FT model from "
                + "the Ultimate Vocal Remover project, used under the MIT "
                + "License. Copyright belongs to its owners: Ultimate Vocal "
                + "Remover and its developers Anjok07 and aufr33, and the "
                + "MDX-Net authors.\n\n"
                + "To import: open the app, then Settings, then "
                + "\u00abRestore/import model from file\u00bb and choose "
                + "this file.\n"
                + "للاستيراد: افتح التطبيق ثم الإعدادات ثم "
                + "«استرداد/استيراد النموذج من ملف» واختر هذا الملف.\n\n"
                + "Model size: " + ModelInfo.MODEL_SIZE + " bytes\n"
                + "SHA-256: " + ModelInfo.MODEL_SHA256 + "\n";
    }
}
