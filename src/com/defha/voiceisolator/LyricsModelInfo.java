package com.defha.voiceisolator;

/**
 * The offline lyrics recognizer models. Two sizes, both
 * multilingual (Arabic and English included), both running on
 * the ONNX Runtime already inside the app — so the APK gains no
 * native library at all. Neither model is bundled or downloaded
 * automatically: the user picks one, sees its exact size, and
 * taps download; every file is SHA-256 verified before use.
 *
 * Host verification (2026-12-19, build host CPU): the small
 * model transcribed a known English clip exactly and a generated
 * Arabic sentence with a few word errors; the accurate model
 * transcribed the English clip exactly and the Arabic sentence
 * with one word error. Singing will be rougher than speech.
 *
 * v1.6.2 encoder fix: the int8 encoders shipped in v1.6/v1.6.1
 * contain ConvInteger nodes, which ONNX Runtime on Android
 * (CPU and XNNPACK alike) cannot execute, so session creation
 * failed at window 1 with "Could not find an implementation for
 * ConvInteger" on a real phone. The encoder is now the fp16
 * build (float32 inputs/outputs, plain Conv/MatMul inside),
 * which is a drop-in replacement; the int8 decoder (only
 * MatMulInteger, supported on mobile) is unchanged, so an
 * existing install re-downloads only the encoder file.
 *
 * Licenses are credited only in the legal-notices page.
 */
public final class LyricsModelInfo {
    private LyricsModelInfo() {}

    public static final String VARIANT_SMALL = "small";
    public static final String VARIANT_ACCURATE = "accurate";

    public static final class ModelFile {
        public final String localName;
        public final String url;
        public final long size;
        public final String sha256;

        ModelFile(String localName, String url, long size,
                  String sha256) {
            this.localName = localName;
            this.url = url;
            this.size = size;
            this.sha256 = sha256;
        }
    }

    public static final class Variant {
        public final String id;
        /** Decoder shape: layers / heads / model width. */
        public final int decoderLayers;
        public final int decoderHeads;
        public final int modelWidth;
        public final ModelFile encoder;
        public final ModelFile decoder;
        public final ModelFile vocab;

        Variant(String id, int layers, int heads, int width,
                ModelFile encoder, ModelFile decoder, ModelFile vocab) {
            this.id = id;
            this.decoderLayers = layers;
            this.decoderHeads = heads;
            this.modelWidth = width;
            this.encoder = encoder;
            this.decoder = decoder;
            this.vocab = vocab;
        }

        public ModelFile[] files() {
            return new ModelFile[]{encoder, decoder, vocab};
        }

        public long totalSize() {
            return encoder.size + decoder.size + vocab.size;
        }

        public int headDim() {
            return modelWidth / decoderHeads;
        }
    }

    private static final String BASE_SMALL =
            "https://huggingface.co/onnx-community/whisper-tiny"
                    + "/resolve/main/";
    private static final String BASE_ACCURATE =
            "https://huggingface.co/onnx-community/whisper-base"
                    + "/resolve/main/";

    /** Small and fast: 48,275,017 bytes total. */
    public static final Variant SMALL = new Variant(
            VARIANT_SMALL, 4, 6, 384,
            new ModelFile("encoder.onnx",
                    BASE_SMALL + "onnx/encoder_model_fp16.onnx",
                    16519192L,
                    "fc4bf9f3fadc450b128c3ef0711a4e61a55797447b6a700"
                            + "abe7fb97d9f549518"),
            new ModelFile("decoder.onnx",
                    BASE_SMALL + "onnx/decoder_model_merged_int8.onnx",
                    30719241L,
                    "25e807a962b6349356d0ea5d0dfe530b7e5bf0e2a484aeca"
                            + "0359d03143faddd3"),
            new ModelFile("vocab.json",
                    BASE_SMALL + "vocab.json",
                    1036584L,
                    "50d6a919f0a0601d56a04eb583c780d18553aa388254ba3"
                            + "158eb6a00f13e2c1a"));

    /** More accurate, recommended for Arabic: 96,062,511 bytes. */
    public static final Variant ACCURATE = new Variant(
            VARIANT_ACCURATE, 6, 8, 512,
            new ModelFile("encoder.onnx",
                    BASE_ACCURATE + "onnx/encoder_model_fp16.onnx",
                    41332612L,
                    "ffba51b20185377c1b89362b1128148d0132de936a32b20"
                            + "0af973da2a11a5369"),
            new ModelFile("decoder.onnx",
                    BASE_ACCURATE + "onnx/decoder_model_merged_int8.onnx",
                    53693315L,
                    "fa3ef9902734ce5ae6f9ef2bdb2ba9a6c4b5785b09f4f420"
                            + "ce036573dc9d090b"),
            new ModelFile("vocab.json",
                    BASE_ACCURATE + "vocab.json",
                    1036584L,
                    "50d6a919f0a0601d56a04eb583c780d18553aa388254ba3"
                            + "158eb6a00f13e2c1a"));

    public static Variant variant(String id) {
        return VARIANT_SMALL.equals(id) ? SMALL : ACCURATE;
    }

    public static String validVariant(String id) {
        return VARIANT_SMALL.equals(id) ? VARIANT_SMALL
                : VARIANT_ACCURATE;
    }
}
