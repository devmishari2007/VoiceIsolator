package com.defha.voiceisolator;

/**
 * The separation model: UVR-MDX-NET-Voc_FT from Ultimate Vocal Remover
 * (MIT license; credit to UVR and its developers Anjok07 and aufr33,
 * and to the MDX-Net authors). It is NOT bundled in the APK; the user
 * downloads it once, manually, from inside the app, and the download is
 * verified against this SHA-256 before use.
 */
public final class ModelInfo {
    private ModelInfo() {}

    public static final String MODEL_NAME = "UVR-MDX-NET-Voc_FT.onnx";
    public static final String MODEL_URL =
            "https://github.com/TRvlvr/model_repo/releases/download/"
                    + "all_public_uvr_models/UVR-MDX-NET-Voc_FT.onnx";
    public static final long MODEL_SIZE = 66762490L;
    public static final String MODEL_SHA256 =
            "534b2070fcc7df514b13ef660dc8cbb328679c2374d04354a5c42bb14ecce111";
}
