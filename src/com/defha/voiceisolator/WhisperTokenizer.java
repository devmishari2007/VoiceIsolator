package com.defha.voiceisolator;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Decodes recognizer token ids to text (pure, unit-testable).
 * The vocabulary file maps token strings to ids; token strings
 * use the GPT-2 byte-to-unicode alphabet, so decoding reverses
 * that mapping and interprets the bytes as UTF-8 — which is how
 * Arabic text comes back intact. Special tokens (language, task,
 * timestamps) are handled by the engine, never shown as text.
 */
public final class WhisperTokenizer {
    public static final int END_OF_TEXT = 50257;
    public static final int START_OF_TRANSCRIPT = 50258;
    public static final int LANG_ENGLISH = 50259;
    public static final int LANG_ARABIC = 50272;
    public static final int TRANSCRIBE = 50359;
    public static final int NO_TIMESTAMPS = 50363;
    public static final int TIMESTAMP_BEGIN = 50364;
    /** Each timestamp token step is 0.02 seconds. */
    public static final long TIMESTAMP_STEP_MS = 20;

    private final Map<Integer, String> byId;

    public WhisperTokenizer(Map<Integer, String> byId) {
        this.byId = byId;
    }

    public static WhisperTokenizer fromVocabFile(File file)
            throws IOException {
        InputStream in = new FileInputStream(file);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return fromVocabJson(new String(out.toByteArray(),
                    Charset.forName("UTF-8")));
        } finally {
            in.close();
        }
    }

    /**
     * Parses vocab.json (a flat {"token": id, ...} object) without
     * a JSON library. Handles the standard string escapes.
     */
    public static WhisperTokenizer fromVocabJson(String json) {
        Map<Integer, String> map = new HashMap<Integer, String>();
        int i = 0;
        int len = json.length();
        while (i < len) {
            int quote = json.indexOf('"', i);
            if (quote < 0) break;
            StringBuilder token = new StringBuilder();
            int j = quote + 1;
            boolean closed = false;
            while (j < len) {
                char c = json.charAt(j);
                if (c == '\\' && j + 1 < len) {
                    char e = json.charAt(j + 1);
                    if (e == 'u' && j + 5 < len) {
                        token.append((char) Integer.parseInt(
                                json.substring(j + 2, j + 6), 16));
                        j += 6;
                    } else if (e == 'n') { token.append('\n'); j += 2; }
                    else if (e == 't') { token.append('\t'); j += 2; }
                    else if (e == 'r') { token.append('\r'); j += 2; }
                    else if (e == 'b') { token.append('\b'); j += 2; }
                    else if (e == 'f') { token.append('\f'); j += 2; }
                    else { token.append(e); j += 2; }
                } else if (c == '"') {
                    closed = true;
                    j++;
                    break;
                } else {
                    token.append(c);
                    j++;
                }
            }
            if (!closed) break;
            int colon = json.indexOf(':', j);
            if (colon < 0) break;
            int k = colon + 1;
            while (k < len && Character.isWhitespace(json.charAt(k))) k++;
            int start = k;
            while (k < len && (Character.isDigit(json.charAt(k))
                    || json.charAt(k) == '-')) {
                k++;
            }
            if (start < k) {
                try {
                    int id = Integer.parseInt(json.substring(start, k));
                    map.put(id, token.toString());
                } catch (NumberFormatException ignored) {
                }
            }
            i = k;
        }
        return new WhisperTokenizer(map);
    }

    public int vocabSize() {
        return byId.size();
    }

    /** GPT-2 byte alphabet: printable bytes map to themselves. */
    static int unicodeToByte(char c) {
        if ((c >= '!' && c <= '~') || (c >= '¡' && c <= '¬')
                || (c >= '®' && c <= 'ÿ')) {
            return c;
        }
        // Remaining bytes were shifted into 256.. in order.
        int[] shifted = SHIFTED_BYTES;
        int idx = c - 256;
        if (idx >= 0 && idx < shifted.length) return shifted[idx];
        return c & 0xFF;
    }

    private static final int[] SHIFTED_BYTES = buildShifted();

    private static int[] buildShifted() {
        boolean[] printable = new boolean[256];
        for (int b = '!'; b <= '~'; b++) printable[b] = true;
        for (int b = '¡'; b <= '¬'; b++) printable[b] = true;
        for (int b = '®'; b <= 'ÿ'; b++) printable[b] = true;
        int count = 0;
        for (boolean p : printable) if (!p) count++;
        int[] out = new int[count];
        int i = 0;
        for (int b = 0; b < 256; b++) {
            if (!printable[b]) out[i++] = b;
        }
        return out;
    }

    /** Decodes text token ids (special tokens are skipped). */
    public String decode(List<Integer> ids) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (Integer idBox : ids) {
            int id = idBox;
            if (id >= END_OF_TEXT) continue;
            String token = byId.get(id);
            if (token == null) continue;
            for (int i = 0; i < token.length(); i++) {
                bytes.write(unicodeToByte(token.charAt(i)));
            }
        }
        return new String(bytes.toByteArray(),
                Charset.forName("UTF-8"));
    }

    /** Short code for a language token (ar/en/other). */
    public static String languageCode(int token) {
        if (token == LANG_ARABIC) return "ar";
        if (token == LANG_ENGLISH) return "en";
        return "other";
    }

    public static boolean isTimestamp(int id) {
        return id >= TIMESTAMP_BEGIN;
    }

    public static long timestampMs(int id) {
        return (id - TIMESTAMP_BEGIN) * TIMESTAMP_STEP_MS;
    }

    /** Language token for a user choice: ar / en / auto (-1). */
    public static int languageToken(String choice) {
        if ("ar".equals(choice)) return LANG_ARABIC;
        if ("en".equals(choice)) return LANG_ENGLISH;
        return -1;
    }

    public static boolean isLanguageToken(int id) {
        return id >= LANG_ENGLISH && id <= 50358;
    }
}
