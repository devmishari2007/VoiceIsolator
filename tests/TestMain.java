import com.defha.voiceisolator.Dsp;
import com.defha.voiceisolator.Fft;
import com.defha.voiceisolator.MixMath;
import com.defha.voiceisolator.ModelArchive;
import com.defha.voiceisolator.Names;
import com.defha.voiceisolator.OutFormats;
import com.defha.voiceisolator.Trim;
import com.defha.voiceisolator.TrimSelection;
import com.defha.voiceisolator.WavePeaks;
import com.defha.voiceisolator.Appearance;
import com.defha.voiceisolator.DownloadPlan;
import com.defha.voiceisolator.LegalNotices;
import com.defha.voiceisolator.Strings;
import com.defha.voiceisolator.WorkState;
import com.defha.voiceisolator.ModelInfo;
import com.defha.voiceisolator.Resampler;
import com.defha.voiceisolator.Sha256;
import com.defha.voiceisolator.WavIo;
import com.defha.voiceisolator.SavePlan;
import com.defha.voiceisolator.Enhance;
import com.defha.voiceisolator.BatchQueue;
import com.defha.voiceisolator.Lyrics;
import com.defha.voiceisolator.VideoExportPlan;
import com.defha.voiceisolator.ResultVideoPlan;
import com.defha.voiceisolator.Fx;
import com.defha.voiceisolator.ClipPlan;
import com.defha.voiceisolator.BurnPlan;
import com.defha.voiceisolator.MelSpectrogram;
import com.defha.voiceisolator.WhisperTokenizer;
import com.defha.voiceisolator.LyricsModelInfo;
import com.defha.voiceisolator.LyricsRecovery;

import java.io.File;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** JVM unit tests for the pure DSP core. Run via tests/run.sh. */
public class TestMain {
    static int passed = 0, failed = 0;

    static void check(String name, boolean ok, String detail) {
        if (ok) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name + " :: " + detail); }
    }

    public static void main(String[] args) throws Exception {
        testFftVsDft();
        testFftRoundtrip7680();
        testStftRoundtrip();
        testWavRoundtrip();
        testMixMath();
        testResampler();
        testSha256();
        testNames();
        testSavePlan();
        testTrim();
        testTrimSelection();
        testWavePeaks();
        testResultWavePeaks();
        testLegalNotices();
        testOutFormats();
        testModelArchive();
        testAppearance();
        testWorkState();
        testDownloadPlan();
        testStrings();
        testNoEmoji();
        testChunkCount();
        testEnhance();
        testBatchQueue();
        testLyrics();
        testLyricsV17();
        testLyricsV171();
        testVideoExportPlan();
        testResultVideoPlan();
        testV19();
        testWhisperPieces();
        testLyricsRecovery();
        System.out.println("== " + passed + " passed, " + failed + " failed ==");
        if (failed > 0) System.exit(1);
    }

    static void testFftVsDft() {
        int[] sizes = {1, 2, 3, 5, 7, 12, 30, 64, 100, 360, 7680};
        Random rnd = new Random(42);
        for (int n : sizes) {
            float[] re = new float[n], im = new float[n];
            double[] xr = new double[n], xi = new double[n];
            for (int i = 0; i < n; i++) {
                xr[i] = rnd.nextGaussian();
                xi[i] = rnd.nextGaussian();
                re[i] = (float) xr[i];
                im[i] = (float) xi[i];
            }
            new Fft(n).forward(re, im, 0);
            double maxErr = 0, maxMag = 0;
            for (int k = 0; k < n; k++) {
                double sr = 0, si = 0;
                for (int t = 0; t < n; t++) {
                    double a = -2 * Math.PI * k * t / n;
                    double c = Math.cos(a), s = Math.sin(a);
                    sr += xr[t] * c - xi[t] * s;
                    si += xr[t] * s + xi[t] * c;
                }
                maxErr = Math.max(maxErr, Math.hypot(sr - re[k], si - im[k]));
                maxMag = Math.max(maxMag, Math.hypot(sr, si));
            }
            double rel = maxErr / Math.max(1e-9, maxMag);
            check("fft-vs-dft n=" + n, rel < 1e-3, "relErr=" + rel);
        }
    }

    static void testFftRoundtrip7680() {
        int n = Dsp.N_FFT;
        Random rnd = new Random(7);
        float[] re = new float[n], im = new float[n];
        float[] origRe = new float[n], origIm = new float[n];
        for (int i = 0; i < n; i++) {
            origRe[i] = re[i] = (float) rnd.nextGaussian();
            origIm[i] = im[i] = (float) rnd.nextGaussian();
        }
        Fft fft = new Fft(n);
        long t0 = System.nanoTime();
        for (int rep = 0; rep < 20; rep++) fft.forward(re, im, 0);
        double msPer = (System.nanoTime() - t0) / 1e6 / 20;
        // restore then one roundtrip
        System.arraycopy(origRe, 0, re, 0, n);
        System.arraycopy(origIm, 0, im, 0, n);
        fft.forward(re, im, 0);
        fft.inverse(re, im, 0);
        double maxErr = 0;
        for (int i = 0; i < n; i++) {
            maxErr = Math.max(maxErr, Math.abs(re[i] - origRe[i]));
            maxErr = Math.max(maxErr, Math.abs(im[i] - origIm[i]));
        }
        check("fft-roundtrip-7680", maxErr < 1e-3,
                "maxErr=" + maxErr + " msPerFft(host)=" + msPer);
        System.out.println("     host FFT-7680: " + msPer + " ms each");
    }

    static void testStftRoundtrip() {
        // Band-limited signal (below bin 3072) must survive STFT->ISTFT,
        // scaled by the compensation factor.
        float[][] mix = new float[2][Dsp.CHUNK];
        for (int i = 0; i < Dsp.CHUNK; i++) {
            double t = (double) i / Dsp.SAMPLE_RATE;
            mix[0][i] = (float) (0.4 * Math.sin(2 * Math.PI * 440 * t)
                    + 0.2 * Math.sin(2 * Math.PI * 1234 * t));
            mix[1][i] = (float) (0.3 * Math.sin(2 * Math.PI * 330 * t + 0.5)
                    + 0.15 * Math.sin(2 * Math.PI * 5000 * t));
        }
        Dsp dsp = new Dsp();
        float[] tensor = new float[Dsp.TENSOR_SIZE];
        long t0 = System.nanoTime();
        dsp.stft(mix, tensor);
        float[][] out = new float[2][Dsp.CHUNK];
        dsp.istft(tensor, out);
        double ms = (System.nanoTime() - t0) / 1e6;
        double maxErr = 0;
        for (int ch = 0; ch < 2; ch++) {
            for (int i = 4000; i < Dsp.CHUNK - 4000; i++) {
                double expected = mix[ch][i] * Dsp.COMPENSATION;
                maxErr = Math.max(maxErr, Math.abs(out[ch][i] - expected));
            }
        }
        check("stft-istft-roundtrip", maxErr < 2e-3,
                "maxErr=" + maxErr + " stft+istftMs(host)=" + ms);
        System.out.println("     host STFT+ISTFT per chunk: " + ms + " ms");
    }

    static void testWavRoundtrip() throws Exception {
        File f = File.createTempFile("vi-test", ".wav");
        f.deleteOnExit();
        int frames = 10000;
        float[] data = new float[frames * 2];
        Random rnd = new Random(3);
        for (int i = 0; i < data.length; i++) data[i] = (float) (rnd.nextDouble() * 2 - 1);
        data[0] = 1.5f;  // must clip to 32767, not wrap
        data[1] = -1.5f; // must clip to -32768
        WavIo.Writer w = new WavIo.Writer(f, 44100, 2);
        w.writeInterleaved(data, 5000);
        w.writeInterleaved(java.util.Arrays.copyOfRange(data, 5000, data.length),
                data.length - 5000);
        w.close();
        check("wav-file-size", f.length() == 44 + frames * 4L, "len=" + f.length());
        WavIo.Info info = WavIo.readInfo(f);
        check("wav-info", info.sampleRate == 44100 && info.channels == 2
                && info.bitsPerSample == 16 && info.frames() == frames
                && info.dataOffset == 44,
                info.sampleRate + "/" + info.channels + "/" + info.frames());
        RandomAccessFile raf = new RandomAccessFile(f, "r");
        raf.seek(info.dataOffset);
        byte[] raw = new byte[frames * 4];
        raf.readFully(raw);
        raf.close();
        int first = (raw[0] & 0xFF) | (raw[1] << 8);
        int second = (raw[2] & 0xFF) | (raw[3] << 8);
        check("wav-clipping", first == 32767 && second == -32768,
                first + "," + second);
        double maxErr = 0;
        for (int i = 2; i < data.length; i++) {
            int v = (raw[i * 2] & 0xFF) | (raw[i * 2 + 1] << 8);
            maxErr = Math.max(maxErr, Math.abs(v / 32767.0 - data[i]));
        }
        check("wav-roundtrip", maxErr < 1.0 / 32767, "maxErr=" + maxErr);
    }

    static void testMixMath() {
        float[] vocal = {0.5f, -0.5f, 0.25f, 0.25f};
        float[] instr = {0.5f, 0.5f, -0.25f, 0.75f};
        byte[] out = new byte[8];
        // vocal only
        MixMath.mixToPcm16(vocal, instr, 2, 1, 1, 0, 0, out);
        check("mix-vocal-only", pcm(out, 0) == Math.round(0.5f * 32767)
                && pcm(out, 1) == Math.round(-0.5f * 32767), pcm(out, 0) + "");
        // both at full = sum, clipped
        MixMath.mixToPcm16(vocal, instr, 2, 1, 1, 1, 1, out);
        check("mix-sum-clip", pcm(out, 0) == 32767 && pcm(out, 1) == 0,
                pcm(out, 0) + "," + pcm(out, 1));
        // gain ramp: first frame instr gain 0, last frame gain 1
        MixMath.mixToPcm16(vocal, instr, 2, 0, 0, 0, 1, out);
        check("mix-ramp", pcm(out, 0) == 0
                && pcm(out, 2) == Math.round(-0.25f * 32767),
                pcm(out, 0) + "," + pcm(out, 2));
        check("slider-gain", MixMath.sliderToGain(0) == 0
                && Math.abs(MixMath.sliderToGain(50) - 0.5f) < 1e-6
                && MixMath.sliderToGain(100) == 1f
                && MixMath.sliderToGain(150) == 1f, "");
    }

    static int pcm(byte[] b, int sample) {
        return (b[sample * 2] & 0xFF) | (b[sample * 2 + 1] << 8);
    }

    static void testResampler() {
        // 48k -> 44.1k sine: length and frequency preserved
        final List<Float> collected = new ArrayList<Float>();
        Resampler rs = new Resampler(48000, 44100, new Resampler.Sink() {
            public void accept(float[] interleaved, int frames) {
                for (int i = 0; i < frames; i++) collected.add(interleaved[i * 2]);
            }
        });
        int inFrames = 48000;
        float[] block = new float[4096 * 2];
        int done = 0;
        while (done < inFrames) {
            int n = Math.min(4096, inFrames - done);
            for (int i = 0; i < n; i++) {
                float s = (float) Math.sin(2 * Math.PI * 440 * (done + i) / 48000.0);
                block[i * 2] = s;
                block[i * 2 + 1] = s;
            }
            rs.feed(block, n);
            done += n;
        }
        rs.flush();
        check("resample-length", Math.abs(collected.size() - 44100) <= 2,
                "got " + collected.size());
        int crossings = 0;
        for (int i = 5000; i < 39000; i++) {
            if (collected.get(i) < 0 && collected.get(i + 1) >= 0) crossings++;
        }
        double estHz = crossings * 44100.0 / 34000;
        check("resample-freq", Math.abs(estHz - 440) < 3, "est=" + estHz);
        double peak = 0;
        for (int i = 5000; i < 39000; i++) peak = Math.max(peak, Math.abs(collected.get(i)));
        check("resample-amplitude", peak > 0.95 && peak < 1.05, "peak=" + peak);

        // passthrough
        final int[] count = {0};
        Resampler pt = new Resampler(44100, 44100, new Resampler.Sink() {
            public void accept(float[] interleaved, int frames) { count[0] += frames; }
        });
        pt.feed(new float[200], 100);
        pt.flush();
        check("resample-passthrough", count[0] == 100, count[0] + "");
    }

    static void testSha256() throws Exception {
        String empty = Sha256.ofBytes(new byte[0]);
        check("sha256-empty", empty.equals(
                "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"), empty);
        String abc = Sha256.ofBytes("abc".getBytes("UTF-8"));
        check("sha256-abc", abc.equals(
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"), abc);
        File f = File.createTempFile("vi-sha", ".bin");
        f.deleteOnExit();
        RandomAccessFile raf = new RandomAccessFile(f, "rw");
        raf.write("abc".getBytes("UTF-8"));
        raf.close();
        check("sha256-file", Sha256.ofFile(f).equals(abc), Sha256.ofFile(f));
        // The model fingerprint constant must be a well-formed SHA-256.
        String modelSha = ModelInfo.MODEL_SHA256;
        check("model-sha-format", modelSha.length() == 64
                && modelSha.matches("[0-9a-f]{64}"), modelSha);
    }

    static void testNames() {
        check("name-output", Names.outputName("أغنية.mp4", "صوت", "m4a")
                .equals("صوت - أغنية.m4a"), Names.outputName("أغنية.mp4", "صوت", "m4a"));
        check("name-music-prefix", Names.outputName("أغنية.mp3", "موسيقى", "m4a")
                .equals("موسيقى - أغنية.m4a"), "");
        check("name-extracted", Names.outputName("video.mkv", "صوت مستخرج", "ogg")
                .equals("صوت مستخرج - video.ogg"), "");
        check("name-english-prefix",
                Names.outputName("song.mp3", "Vocals", "m4a")
                        .equals("Vocals - song.m4a")
                && Names.outputName("song.mp3", "Instrumental", "m4a")
                        .equals("Instrumental - song.m4a")
                && Names.outputName("clip.mp4", "Extracted audio", "m4a")
                        .equals("Extracted audio - clip.m4a"), "");
        check("name-no-stacked-prefix",
                Names.outputName("صوت - أغنية.m4a", "صوت", "m4a")
                        .equals("صوت - أغنية.m4a")
                && Names.outputName("vocals - song.m4a", "Vocals", "ogg")
                        .equals("Vocals - song.ogg"), "");
        check("name-editable",
                Names.editableName("  اسمي الجديد.mp3 ", "m4a")
                        .equals("اسمي الجديد.m4a")
                && Names.editableName("a/b:c", "wav").equals("b c.wav")
                && Names.editableName("", "m4a").equals("ملف صوت.m4a"), "");
        check("name-replace-extension",
                Names.replaceExtension("صوت - أغنية.m4a", "wav")
                        .equals("صوت - أغنية.wav")
                && Names.extensionOf("x.M4A").equals("m4a")
                && Names.extensionOf("noext").equals(""), "");
        check("name-sanitize", Names.sanitize("a/b\\c:d*e?f\"g<h>i|j")
                .equals("a b c d e f g h i j"), Names.sanitize("a/b\\c:d*e?f\"g<h>i|j"));
        check("name-trailing-dots", Names.sanitize("song...  ").equals("song"), "");
        check("name-empty", Names.sanitize("///").equals("ملف صوت"), "");
        check("name-long-capped", Names.sanitize(new String(new char[200])
                .replace('\0', 'x')).length() == 80, "");
        java.util.Set<String> existing = new java.util.HashSet<String>();
        existing.add("صوت - song.m4a");
        existing.add("صوت - song (2).m4a");
        check("name-unique", Names.uniqueName("صوت - song.m4a", existing)
                .equals("صوت - song (3).m4a"), Names.uniqueName("صوت - song.m4a", existing));
        check("name-unique-free", Names.uniqueName("new.m4a", existing)
                .equals("new.m4a"), "");
        check("name-base-noext", Names.baseName("archive.tar.gz").equals("archive.tar"), "");
    }

    static void testTrim() {
        check("trim-parse-sec", Trim.parseToMs("90") == 90000, "");
        check("trim-parse-mmss", Trim.parseToMs("1:30") == 90000, "");
        check("trim-parse-hmmss", Trim.parseToMs("1:02:30") == 3750000, "");
        check("trim-parse-fraction", Trim.parseToMs("0:30.5") == 30500, "");
        check("trim-parse-arabic-digits", Trim.parseToMs("١:٣٠") == 90000, "");
        check("trim-parse-bad", Trim.parseToMs("abc") == -1
                && Trim.parseToMs("") == -1 && Trim.parseToMs("1:2:3:4") == -1
                && Trim.parseToMs("-5") == -1, "");
        check("trim-format", Trim.formatMs(90000).equals("1:30")
                && Trim.formatMs(3750000).equals("1:02:30")
                && Trim.formatMs(0).equals("0:00"), "");
        Trim.Range full = Trim.resolve("", "", 180000);
        check("trim-full", full.startMs == 0 && full.endMs == 180000
                && !full.trimmed, "");
        Trim.Range part = Trim.resolve("0:30", "1:00", 180000);
        check("trim-part", part.startMs == 30000 && part.endMs == 60000
                && part.trimmed && part.lengthMs() == 30000, "");
        Trim.Range clamped = Trim.resolve("2:30", "9:99", 180000);
        check("trim-clamp-end", clamped.endMs == 180000, clamped.endMs + "");
        check("trim-invalid-start", throwsTrim("abc", "", 180000), "");
        check("trim-invalid-order", throwsTrim("1:00", "0:30", 180000), "");
        check("trim-too-short", throwsTrim("0:30", "0:30", 180000), "");
        check("trim-start-past-end", throwsTrim("4:00", "", 180000), "");
        Trim.Range unknown = Trim.resolve("", "", 0);
        check("trim-unknown-duration", unknown.startMs == 0 && unknown.endMs == 0
                && !unknown.trimmed && unknown.lengthMs() == 0, "");
        Trim.Range unknownStart = Trim.resolve("0:30", "", 0);
        check("trim-unknown-start-only", unknownStart.startMs == 30000
                && unknownStart.trimmed, "");
    }

    static boolean throwsTrim(String a, String b, long dur) {
        try {
            Trim.resolve(a, b, dur);
            return false;
        } catch (IllegalArgumentException e) {
            return e.getMessage() != null && !e.getMessage().isEmpty();
        }
    }


    static void testTrimSelection() {
        TrimSelection sel = new TrimSelection(180000);
        check("sel-full", sel.isFull() && sel.startMs() == 0
                && sel.endMs() == 180000 && sel.lengthMs() == 180000, "");
        sel.moveStart(30000);
        sel.moveEnd(60000);
        check("sel-range", sel.startMs() == 30000 && sel.endMs() == 60000
                && sel.lengthMs() == 30000 && !sel.isFull()
                && sel.playheadMs() == 60000, sel.startMs() + "-" + sel.endMs());
        // handles cannot cross or shrink below the minimum
        sel.moveStart(59500);
        check("sel-min-length", sel.endMs() - sel.startMs() == 1000
                && sel.startMs() == 59000, sel.startMs() + "");
        sel.moveEnd(1000);
        check("sel-end-clamped", sel.endMs() == sel.startMs() + 1000,
                sel.endMs() + "");
        // handles clamp to file bounds
        sel.moveStart(-5000);
        sel.moveEnd(999999);
        check("sel-bounds", sel.startMs() == 0 && sel.endMs() == 180000, "");
        // playhead + fraction mapping roundtrip
        sel.movePlayhead(45000);
        check("sel-playhead", sel.playheadMs() == 45000
                && Math.abs(sel.fractionOf(45000) - 0.25f) < 1e-6
                && sel.msAtFraction(0.25f) == 45000
                && sel.msAtFraction(-1f) == 0
                && sel.msAtFraction(2f) == 180000, "");
        // restore clamps garbage
        sel.restore(170000, 1000, 999999);
        check("sel-restore-clamp", sel.lengthMs() >= 1000
                && sel.endMs() <= 180000 && sel.playheadMs() == 180000,
                sel.startMs() + "-" + sel.endMs());
        sel.resetToFull();
        check("sel-reset", sel.isFull() && sel.playheadMs() == 0, "");
        Trim.Range r = sel.toRange();
        check("sel-range-full", !r.trimmed && r.startMs == 0
                && r.endMs == 180000, "");
        sel.moveStart(10000);
        check("sel-range-trimmed", sel.toRange().trimmed
                && sel.toRange().startMs == 10000, "");
        // short file: minimum is the whole file
        TrimSelection tiny = new TrimSelection(600);
        tiny.moveStart(300);
        check("sel-tiny", tiny.startMs() == 0 && tiny.endMs() == 600
                && tiny.minLengthMs() == 600, "");
        // unknown duration stays inert
        TrimSelection unknown = new TrimSelection(0);
        unknown.moveStart(5000);
        check("sel-unknown", unknown.startMs() == 0 && unknown.endMs() == 0
                && unknown.fractionOf(100) == 0f, "");
        // filmstrip thumb center times
        long[] thumbs = TrimSelection.thumbTimesMs(120000, 12);
        check("sel-thumbs", thumbs.length == 12 && thumbs[0] == 5000
                && thumbs[11] == 115000, thumbs[0] + "," + thumbs[11]);
        check("sel-thumbs-empty",
                TrimSelection.thumbTimesMs(120000, 0).length == 0
                && TrimSelection.thumbTimesMs(0, 4)[3] == 0, "");
    }

    static void testWavePeaks() {
        WavePeaks peaks = new WavePeaks(10, 10000);
        check("peaks-bucket", peaks.bucketAt(0) == 0
                && peaks.bucketAt(999) == 0 && peaks.bucketAt(1000) == 1
                && peaks.bucketAt(99999) == 9 && peaks.bucketAt(-5) == 0, "");
        // loud block in bucket 2 (2s..3s), quiet in bucket 5
        float[] loud = new float[44100 * 2];
        for (int i = 0; i < 44100; i++) {
            loud[i * 2] = 0.8f;
            loud[i * 2 + 1] = -0.4f;
        }
        peaks.addBlock(2000, loud, 44100, 44100);
        float[] quiet = new float[4410 * 2];
        for (int i = 0; i < 4410; i++) quiet[i * 2] = 0.2f;
        peaks.addBlock(5000, quiet, 4410, 44100);
        float[] norm = peaks.normalized();
        check("peaks-normalized", norm.length == 10
                && Math.abs(norm[2] - 1f) < 1e-6
                && Math.abs(norm[5] - 0.25f) < 1e-6
                && norm[0] == 0f, norm[2] + "," + norm[5]);
        WavePeaks silent = new WavePeaks(4, 4000);
        silent.addBlock(0, new float[200], 100, 44100);
        check("peaks-silence", silent.normalized()[0] == 0f
                && silent.max() == 0f, "");
    }

    static void testResultWavePeaks() throws Exception {
        // Vocals loud in the first half, music loud in the second:
        // the two result waveforms must differ accordingly.
        File vocal = File.createTempFile("vocal", ".wav");
        File instr = File.createTempFile("instr", ".wav");
        writeTestWav(vocal, true);
        writeTestWav(instr, false);
        float[] vp = WavePeaks.fromWav(vocal, 10);
        float[] ip = WavePeaks.fromWav(instr, 10);
        check("peaks-result-vocal", vp.length == 10
                && Math.abs(vp[1] - 1f) < 0.01f && vp[8] < 0.05f,
                vp[1] + "," + vp[8]);
        check("peaks-result-instr", ip.length == 10
                && ip[1] < 0.05f && Math.abs(ip[8] - 1f) < 0.01f,
                ip[1] + "," + ip[8]);
        vocal.delete();
        instr.delete();
    }

    static void writeTestWav(File file, boolean loudFirst)
            throws Exception {
        WavIo.Writer writer = new WavIo.Writer(file, 44100, 2);
        float[] block = new float[4410 * 2];
        for (int tenth = 0; tenth < 10; tenth++) {
            float amp = (tenth < 5) == loudFirst ? 0.9f : 0.01f;
            for (int i = 0; i < block.length; i++) block[i] = amp;
            writer.writeInterleaved(block, block.length);
        }
        writer.close();
    }

    static void testSavePlan() {
        check("saveplan-no-conflict",
                SavePlan.decide(SavePlan.POLICY_ASK, false)
                        == SavePlan.Action.SAVE
                && SavePlan.decide(SavePlan.POLICY_REPLACE, false)
                        == SavePlan.Action.SAVE
                && SavePlan.decide(SavePlan.POLICY_NEW_NAME, false)
                        == SavePlan.Action.SAVE, "");
        check("saveplan-conflict-ask",
                SavePlan.decide(SavePlan.POLICY_ASK, true)
                        == SavePlan.Action.ASK, "");
        check("saveplan-conflict-replace",
                SavePlan.decide(SavePlan.POLICY_REPLACE, true)
                        == SavePlan.Action.REPLACE, "");
        check("saveplan-conflict-new-name",
                SavePlan.decide(SavePlan.POLICY_NEW_NAME, true)
                        == SavePlan.Action.NEW_NAME, "");
        check("saveplan-valid-policy",
                SavePlan.validPolicy(99) == SavePlan.POLICY_ASK
                && SavePlan.validPolicy(-1) == SavePlan.POLICY_ASK
                && SavePlan.validPolicy(SavePlan.POLICY_REPLACE)
                        == SavePlan.POLICY_REPLACE, "");
        check("saveplan-needs-question",
                SavePlan.needsQuestion(SavePlan.POLICY_ASK,
                        new boolean[]{false, true})
                && !SavePlan.needsQuestion(SavePlan.POLICY_ASK,
                        new boolean[]{false, false})
                && !SavePlan.needsQuestion(SavePlan.POLICY_REPLACE,
                        new boolean[]{true, true}), "");
        long wav = SavePlan.estimatedBytes("wav", 60000, 1, 10584000);
        long flac = SavePlan.estimatedBytes("flac", 60000, 1, 10584000);
        long m4a = SavePlan.estimatedBytes("m4a", 60000, 1, 10584000);
        check("saveplan-estimates", wav == 10584000
                && flac > 0 && flac < wav
                && m4a > 0 && m4a < flac, wav + "," + flac + "," + m4a);
        java.util.Set<String> names = new java.util.HashSet<String>();
        names.add("صوت - أغنية.m4a");
        names.add("song - instrumental.m4a");
        check("saveplan-saved-current", SavePlan.isSaved(names,
                "Download/عزل الصوت/صوت - أغنية.m4a", "صوت - أغنية"), "");
        check("saveplan-saved-legacy-stem", SavePlan.isSaved(names, "",
                "موسيقى - song", "Instrumental - song",
                "song - موسيقى", "song - instrumental"), "");
        check("saveplan-not-saved", !SavePlan.isSaved(names,
                "Download/عزل الصوت/موسيقى - أغنية.m4a",
                "موسيقى - أغنية", "Instrumental - أغنية"), "");
        check("saveplan-saved-empty", !SavePlan.isSaved(
                new java.util.HashSet<String>(), "", "صوت - x"), "");
    }

    static void testLegalNotices() {
        String app = LegalNotices.APP_TEXT;
        check("legal-app-text", app.contains("Ultimate Vocal Remover")
                && app.contains("Anjok07") && app.contains("aufr33")
                && app.contains("MDX-Net") && app.contains("ONNX Runtime")
                && app.contains("MIT"), "");
        String file = LegalNotices.noticesFileText();
        check("legal-notices-file", file.contains("Anjok07")
                && file.contains(ModelInfo.MODEL_SHA256)
                && file.contains(String.valueOf(ModelInfo.MODEL_SIZE)), "");
        check("legal-neutral-names",
                ModelArchive.EXPORT_MODEL_NAME.equals("voice-model.onnx")
                && ModelArchive.NOTICES_NAME.equals("notices.txt"), "");
    }

    static void testOutFormats() {
        java.util.Set<String> none = new java.util.HashSet<String>();
        check("formats-wav-always",
                OutFormats.available(26, none).size() == 1
                && OutFormats.available(34, none).get(0).id.equals(OutFormats.WAV), "");
        java.util.Set<String> aacOnly = new java.util.HashSet<String>();
        aacOnly.add(OutFormats.MIME_AAC);
        check("formats-m4a", OutFormats.isAvailable(OutFormats.M4A, 26, aacOnly)
                && !OutFormats.isAvailable(OutFormats.OGG_OPUS, 34, aacOnly), "");
        java.util.Set<String> all = new java.util.HashSet<String>();
        all.add(OutFormats.MIME_AAC);
        all.add(OutFormats.MIME_OPUS);
        all.add(OutFormats.MIME_FLAC);
        check("formats-ogg-needs-sdk29",
                !OutFormats.isAvailable(OutFormats.OGG_OPUS, 28, all)
                && OutFormats.isAvailable(OutFormats.OGG_OPUS, 29, all)
                && OutFormats.isAvailable(OutFormats.FLAC, 34, all), "");
        check("formats-bitrates",
                OutFormats.bitRate(OutFormats.M4A, OutFormats.QUALITY_BALANCED) == 160000
                && OutFormats.bitRate(OutFormats.M4A, OutFormats.QUALITY_HIGH) == 256000
                && OutFormats.bitRate(OutFormats.OGG_OPUS, OutFormats.QUALITY_ECONOMY) == 64000
                && OutFormats.bitRate(OutFormats.WAV, OutFormats.QUALITY_HIGH) == 0
                && OutFormats.bitRate(OutFormats.FLAC, OutFormats.QUALITY_HIGH) == 0, "");
        check("formats-opus-rate", OutFormats.encoderSampleRate(OutFormats.OGG_OPUS) == 48000
                && OutFormats.encoderSampleRate(OutFormats.M4A) == 44100, "");
        check("formats-byid-fallback", OutFormats.byId("mp3").id.equals(OutFormats.WAV), "");
    }

    static void testModelArchive() throws Exception {
        // Fake small "model" so the test is fast; size/sha parameterized.
        byte[] model = new byte[123456];
        new Random(9).nextBytes(model);
        String sha = Sha256.ofBytes(model);
        File modelFile = File.createTempFile("vi-model", ".onnx");
        modelFile.deleteOnExit();
        java.io.FileOutputStream fos = new java.io.FileOutputStream(modelFile);
        fos.write(model);
        fos.close();

        ModelArchive.Progress noProgress = new ModelArchive.Progress() {
            public void onProgress(long done, long total) {}
            public boolean isCancelled() { return false; }
        };

        // export -> import roundtrip
        File zip = File.createTempFile("vi-model", ".zip");
        zip.deleteOnExit();
        ModelArchive.exportZip(modelFile, zip, noProgress);
        check("archive-export-nonempty", zip.length() > 0, zip.length() + "");
        // new export: neutral model name + notices.txt, no legacy readme
        java.util.zip.ZipFile zf = new java.util.zip.ZipFile(zip);
        boolean hasNotices = zf.getEntry(ModelArchive.NOTICES_NAME) != null;
        boolean hasModel = zf.getEntry(ModelArchive.EXPORT_MODEL_NAME) != null;
        boolean hasLegacy = zf.getEntry(ModelArchive.LEGACY_README_NAME) != null;
        boolean hasOriginalName = zf.getEntry(ModelInfo.MODEL_NAME) != null;
        zf.close();
        check("archive-entries", hasNotices && hasModel && !hasLegacy
                && !hasOriginalName,
                hasNotices + "/" + hasModel + "/" + hasLegacy);

        File imported = File.createTempFile("vi-imported", ".onnx");
        imported.deleteOnExit();
        ModelArchive.importModel(zip, imported, model.length, sha, noProgress);
        check("archive-import-zip", imported.length() == model.length
                && Sha256.ofFile(imported).equals(sha), "");

        // bare ONNX import
        File imported2 = File.createTempFile("vi-imported2", ".onnx");
        imported2.deleteOnExit();
        ModelArchive.importModel(modelFile, imported2, model.length, sha, noProgress);
        check("archive-import-onnx", Sha256.ofFile(imported2).equals(sha), "");

        // v1.1 legacy zip (original name + Arabic readme) still imports
        File legacyZip = File.createTempFile("vi-legacy", ".zip");
        legacyZip.deleteOnExit();
        java.util.zip.ZipOutputStream lzos = new java.util.zip.ZipOutputStream(
                new java.io.FileOutputStream(legacyZip));
        lzos.putNextEntry(new java.util.zip.ZipEntry(ModelInfo.MODEL_NAME));
        lzos.write(model);
        lzos.closeEntry();
        lzos.putNextEntry(new java.util.zip.ZipEntry(
                ModelArchive.LEGACY_README_NAME));
        lzos.write("legacy".getBytes("UTF-8"));
        lzos.closeEntry();
        lzos.close();
        File imported3 = File.createTempFile("vi-imported3", ".onnx");
        imported3.deleteOnExit();
        ModelArchive.importModel(legacyZip, imported3, model.length, sha,
                noProgress);
        check("archive-import-legacy-zip",
                Sha256.ofFile(imported3).equals(sha), "");

        // wrong hash rejected and temp cleaned
        File bad = File.createTempFile("vi-bad", ".onnx");
        bad.deleteOnExit();
        check("archive-wrong-hash", throwsImport(zip, bad, model.length,
                Sha256.ofBytes(new byte[]{1, 2, 3}), noProgress) && !bad.exists(), "");

        // truncated model rejected
        File trunc = File.createTempFile("vi-trunc", ".onnx");
        trunc.deleteOnExit();
        java.io.FileOutputStream tf = new java.io.FileOutputStream(trunc);
        tf.write(model, 0, model.length - 10);
        tf.close();
        File truncOut = File.createTempFile("vi-trunc-out", ".onnx");
        truncOut.deleteOnExit();
        check("archive-truncated", throwsImport(trunc, truncOut, model.length,
                sha, noProgress), "");

        // zip-slip entry rejected
        File evil = File.createTempFile("vi-evil", ".zip");
        evil.deleteOnExit();
        java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(
                new java.io.FileOutputStream(evil));
        zos.putNextEntry(new java.util.zip.ZipEntry("../" + ModelInfo.MODEL_NAME));
        zos.write(model);
        zos.closeEntry();
        zos.close();
        File evilOut = File.createTempFile("vi-evil-out", ".onnx");
        evilOut.deleteOnExit();
        check("archive-zip-slip", throwsImport(evil, evilOut, model.length,
                sha, noProgress), "");

        // zip without a model rejected
        File noModel = File.createTempFile("vi-nomodel", ".zip");
        noModel.deleteOnExit();
        java.util.zip.ZipOutputStream zos2 = new java.util.zip.ZipOutputStream(
                new java.io.FileOutputStream(noModel));
        zos2.putNextEntry(new java.util.zip.ZipEntry("hello.txt"));
        zos2.write("hi".getBytes("UTF-8"));
        zos2.closeEntry();
        zos2.close();
        File noModelOut = File.createTempFile("vi-nomodel-out", ".onnx");
        noModelOut.deleteOnExit();
        check("archive-no-model", throwsImport(noModel, noModelOut,
                model.length, sha, noProgress), "");

        // oversized entry (zip bomb guard) rejected
        File bomb = File.createTempFile("vi-bomb", ".zip");
        bomb.deleteOnExit();
        java.util.zip.ZipOutputStream zos3 = new java.util.zip.ZipOutputStream(
                new java.io.FileOutputStream(bomb));
        zos3.putNextEntry(new java.util.zip.ZipEntry(ModelInfo.MODEL_NAME));
        byte[] chunk = new byte[65536];
        for (int i = 0; i < 10; i++) zos3.write(chunk);
        zos3.closeEntry();
        zos3.close();
        File bombOut = File.createTempFile("vi-bomb-out", ".onnx");
        bombOut.deleteOnExit();
        check("archive-oversized", throwsImport(bomb, bombOut, model.length,
                sha, noProgress), "");
    }

    static boolean throwsImport(File src, File dest, long size, String sha,
                                ModelArchive.Progress progress) {
        try {
            ModelArchive.importModel(src, dest, size, sha, progress);
            return false;
        } catch (java.io.IOException e) {
            return e.getMessage() != null && !e.getMessage().isEmpty();
        }
    }

    static void testAppearance() {
        check("appearance-language-fallback",
                Appearance.validLanguage("en").equals("en")
                && Appearance.validLanguage("fr").equals("ar")
                && Appearance.validLanguage(null).equals("ar"), "");
        check("appearance-theme-matrix",
                Appearance.isDark("dark", false)
                && !Appearance.isDark("light", true)
                && Appearance.isDark("system", true)
                && !Appearance.isDark("system", false)
                && !Appearance.isDark("bogus", false), "");
        check("appearance-accent-fallback",
                Appearance.validAccentId("teal").equals("teal")
                && Appearance.validAccentId("nope").equals("blue")
                && Appearance.validAccentId(null).equals("blue"), "");
        check("appearance-onboarding-once",
                Appearance.needsOnboarding(false)
                && !Appearance.needsOnboarding(true), "");
        boolean contrastOk = true;
        String worst = "";
        for (Appearance.Accent a : Appearance.ACCENTS) {
            double light = Appearance.contrast(a.light, "#FFFFFF");
            double dark = Appearance.contrast(a.dark, "#000000");
            double btnLight = Appearance.contrast(a.buttonLight, "#FFFFFF");
            double btnDark = Appearance.contrast(a.buttonDark, "#FFFFFF");
            if (light < 4.5 || dark < 4.5 || btnLight < 4.5 || btnDark < 4.5) {
                contrastOk = false;
                worst = a.id + " " + light + "/" + dark + "/"
                        + btnLight + "/" + btnDark;
            }
        }
        check("appearance-accent-contrast", contrastOk, worst);
        check("appearance-style-fallback",
                Appearance.validStyle("glass").equals("glass")
                && Appearance.validStyle("electronic").equals("electronic")
                && Appearance.validStyle("formal").equals("formal")
                && Appearance.validStyle("bogus").equals("formal")
                && Appearance.validStyle(null).equals("formal"), "");
        check("appearance-accent-count",
                Appearance.ACCENTS.length >= 10,
                "" + Appearance.ACCENTS.length);
        // Every style x darkness palette: readable text, and every
        // accent readable on that style's card.
        boolean paletteOk = true;
        String paletteWorst = "";
        for (String style : Appearance.STYLES) {
            for (boolean dark : new boolean[]{false, true}) {
                Appearance.Palette pal = Appearance.palette(style, dark);
                double text = Appearance.contrast(pal.text, pal.cardEffective);
                double sec = Appearance.contrast(
                        pal.secondary, pal.cardEffective);
                double textBg = Appearance.contrast(pal.text, pal.bgTop);
                if (text < 4.5 || sec < 4.5 || textBg < 4.5) {
                    paletteOk = false;
                    paletteWorst = style + "/" + dark + " " + text
                            + "/" + sec + "/" + textBg;
                }
                for (Appearance.Accent a : Appearance.ACCENTS) {
                    double acc = Appearance.contrast(
                            dark ? a.dark : a.light, pal.cardEffective);
                    if (acc < 4.5) {
                        paletteOk = false;
                        paletteWorst = style + "/" + dark + "/" + a.id
                                + " " + acc;
                    }
                }
            }
        }
        check("appearance-palette-contrast", paletteOk, paletteWorst);
    }

    static void testWorkState() {
        WorkState w = new WorkState(WorkState.Kind.SEPARATE);
        check("work-initial", w.isRunning() && w.percent() == 0
                && !w.isDataSync(), "");
        check("work-download-datasync",
                new WorkState(WorkState.Kind.DOWNLOAD).isDataSync(), "");
        boolean first = w.report(0.10f, "stage", 1000);
        boolean throttled = w.report(0.104f, "stage", 1100);
        boolean percentStep = w.report(0.12f, "stage", 1150);
        check("work-notify-throttle", first && !throttled && percentStep,
                first + "/" + throttled + "/" + percentStep);
        w.report(0.05f, "stage", 2000);
        check("work-progress-never-backwards", w.percent() == 12,
                "" + w.percent());
        w.report(1.5f, "stage", 3000);
        check("work-progress-clamped", w.percent() == 100, "" + w.percent());
        check("work-cancel-idempotent",
                w.requestCancel() && !w.requestCancel()
                && w.isCancelRequested(), "");
        check("work-finish-once",
                w.finish(WorkState.Status.CANCELLED)
                && !w.finish(WorkState.Status.DONE)
                && w.status() == WorkState.Status.CANCELLED, "");
        check("work-no-report-after-terminal",
                !w.report(0.5f, "late", 4000) && w.percent() == 100, "");
        WorkState done = new WorkState(WorkState.Kind.DOWNLOAD);
        done.report(0.4f, "x", 0);
        done.finish(WorkState.Status.DONE);
        check("work-done-is-100", done.percent() == 100 && done.isTerminal(),
                "" + done.percent());
        // Heartbeat + elapsed/ETA + detail (v1.4: never looks stuck).
        WorkState hb = new WorkState(WorkState.Kind.SEPARATE);
        hb.markStarted(10000);
        hb.report(0.10f, "stage", 10000);
        check("work-eta-unknown-early", hb.etaMs(11000) == -1,
                "" + hb.etaMs(11000));
        hb.report(0.30f, "stage", 30000);
        long eta = hb.etaMs(30000);
        check("work-eta-estimate", eta > 60000 && eta < 80000, "" + eta);
        check("work-elapsed", hb.elapsedMs(45000) == 35000,
                "" + hb.elapsedMs(45000));
        check("work-heartbeat-throttle",
                !hb.heartbeat(30500) && hb.heartbeat(32500)
                && !hb.heartbeat(33000), "");
        hb.setDetail("segment 3 of 12");
        check("work-detail", hb.detail().equals("segment 3 of 12"), "");
        hb.finish(WorkState.Status.DONE);
        check("work-heartbeat-terminal", !hb.heartbeat(99999), "");
    }

    static void testDownloadPlan() {
        check("download-range-header",
                DownloadPlan.rangeHeader(0) == null
                && "bytes=123-".equals(DownloadPlan.rangeHeader(123)), "");
        check("download-content-range-parse",
                DownloadPlan.contentRangeStart("bytes 123-999/1000") == 123
                && DownloadPlan.contentRangeStart("bytes */1000") == -1
                && DownloadPlan.contentRangeStart(null) == -1
                && DownloadPlan.contentRangeStart("nonsense") == -1, "");
        check("download-decide-append",
                DownloadPlan.decide(123, 206, "bytes 123-999/1000")
                        == DownloadPlan.Action.APPEND, "");
        check("download-decide-mismatch-fails",
                DownloadPlan.decide(123, 206, "bytes 0-999/1000")
                        == DownloadPlan.Action.FAIL
                && DownloadPlan.decide(0, 206, "bytes 0-999/1000")
                        == DownloadPlan.Action.FAIL, "");
        check("download-decide-restart-on-200",
                DownloadPlan.decide(123, 200, null)
                        == DownloadPlan.Action.RESTART
                && DownloadPlan.decide(0, 200, null)
                        == DownloadPlan.Action.RESTART, "");
        check("download-decide-http-fail",
                DownloadPlan.decide(0, 404, null) == DownloadPlan.Action.FAIL
                && DownloadPlan.decide(10, 416, null)
                        == DownloadPlan.Action.FAIL, "");
        check("download-retry-policy",
                DownloadPlan.shouldRetry(1, 0, false)
                && DownloadPlan.shouldRetry(1, 503, false)
                && DownloadPlan.shouldRetry(1, 429, false)
                && !DownloadPlan.shouldRetry(1, 404, false)
                && !DownloadPlan.shouldRetry(1, 0, true)
                && !DownloadPlan.shouldRetry(
                        DownloadPlan.MAX_ATTEMPTS, 0, false), "");
        check("download-backoff",
                DownloadPlan.backoffMs(1) == 1000
                && DownloadPlan.backoffMs(2) == 2000
                && DownloadPlan.backoffMs(3) == 4000, "");
        check("download-resumable-window",
                DownloadPlan.isResumable(10, 100)
                && !DownloadPlan.isResumable(0, 100)
                && !DownloadPlan.isResumable(100, 100)
                && !DownloadPlan.isResumable(101, 100), "");
    }

    static void testStrings() throws Exception {
        Strings.setLanguage("ar");
        check("strings-arabic-is-key",
                Strings.t("الإعدادات").equals("الإعدادات")
                && !Strings.isEnglish(), "");
        Strings.setLanguage("en");
        check("strings-english",
                Strings.t("الإعدادات").equals("Settings")
                && Strings.t("صوت").equals("Vocals")
                && Strings.t("موسيقى").equals("Instrumental")
                && Strings.t("صوت مستخرج").equals("Extracted audio")
                && Strings.t("الملف موجود بالفعل، هل تريد استبداله؟")
                        .contains("already exists")
                && Strings.t("عند وجود ملف بالاسم نفسه")
                        .contains("same name")
                && Strings.isEnglish(), Strings.t("الإعدادات"));
        Strings.setLanguage("ar");

        // Every Arabic UI literal in the sources must have an English
        // translation (whitelist: fixed internal names and the language
        // selector's own labels). Scanner respects string literals, so
        // "audio/*" cannot swallow code as a comment.
        java.util.Set<String> whitelist = new java.util.HashSet<String>();
        whitelist.add("عزل الصوت");       // Downloads folder name (stable)
        whitelist.add("اقرأني.txt");      // legacy model-zip entry name
        whitelist.add("العربية");          // language selector label
        whitelist.add("d MMM، h:mm a");   // date pattern
        java.util.List<String> missing = new java.util.ArrayList<String>();
        java.util.List<String> dialect = new java.util.ArrayList<String>();
        String[] dialectWords = {"تقدر", "جوالك", "يطلع", "ما لقيت",
                "انحفظ", "جرّب", "مكان ثاني", "ما قدرت", "خلّي",
                "انلغى", "بينحذف", "فيه عملية", "انتظرها", "حفظته",
                "اننسخ", "تنحفظ", "ما تأثر", "بدون نت", "مرة وحدة",
                "عشان", "مو موجود", "ما اكتمل", "ما طابقت", "انستورد",
                "على ذوقك", "فاضي", "مو نموذج", "صار خطأ", "كمّل",
                "ما تطلع", "بتحتاج", "حذفته", "مرة ثانية", "شغالة"};
        File srcRoot = new File("src/com/defha/voiceisolator");
        File[] files = srcRoot.listFiles();
        check("strings-src-found", files != null && files.length > 10, "");
        if (files != null) {
            for (File f : files) {
                if (!f.getName().endsWith(".java")
                        || f.getName().equals("Strings.java")
                        || f.getName().equals("LegalNotices.java")) {
                    continue;
                }
                String code = new String(java.nio.file.Files.readAllBytes(
                        f.toPath()), "UTF-8");
                for (String literal : stringLiterals(code)) {
                    if (!hasArabic(literal)) continue;
                    if (!whitelist.contains(literal)
                            && Strings.englishFor(literal) == null) {
                        missing.add(f.getName() + ": " + literal);
                    }
                    for (String word : dialectWords) {
                        if (literal.contains(word)) {
                            dialect.add(f.getName() + ": " + literal);
                        }
                    }
                }
            }
        }
        check("strings-all-translated", missing.isEmpty(),
                missing.toString());
        check("strings-formal-arabic", dialect.isEmpty(),
                dialect.toString());
        boolean allEnglishNonEmpty = true;
        for (String key : Strings.translatedKeys()) {
            String en = Strings.englishFor(key);
            if (en == null || en.isEmpty()) allEnglishNonEmpty = false;
        }
        check("strings-english-nonempty", allEnglishNonEmpty
                && Strings.translatedKeys().size() > 200,
                "" + Strings.translatedKeys().size());
        Strings.setLanguage("en");
        check("legal-notices-english",
                LegalNotices.appText().contains("Legal notices")
                && LegalNotices.appText().contains("Anjok07"), "");
        Strings.setLanguage("ar");
        check("legal-notices-arabic",
                LegalNotices.appText().contains("إشعارات قانونية"), "");
    }

    static Enhance.Settings enhSettings(boolean enabled, int clean, int tone,
                                       boolean trim, boolean norm) {
        Enhance.Settings s = new Enhance.Settings();
        s.enabled = enabled;
        s.clean = clean;
        s.tone = tone;
        s.trimSilence = trim;
        s.normalize = norm;
        return s;
    }

    static void testEnhance() throws Exception {
        Enhance.Settings def = new Enhance.Settings();
        check("enhance-defaults", !def.enabled && def.clean == 50
                && def.tone == 0 && def.trimSilence && def.normalize, "");
        Enhance.Settings round = Enhance.Settings.decode(
                enhSettings(true, 70, -40, false, true).encode());
        check("enhance-settings-roundtrip", round.enabled
                && round.clean == 70 && round.tone == -40
                && !round.trimSilence && round.normalize
                && !Enhance.Settings.decode("junk").enabled
                && Enhance.Settings.decode(null).clean == 50, "");
        Enhance.Processor half = new Enhance.Processor(
                enhSettings(true, 50, 0, false, false), 44100);
        Enhance.Processor full = new Enhance.Processor(
                enhSettings(true, 100, 0, false, false), 44100);
        Enhance.Processor off = new Enhance.Processor(
                enhSettings(true, 0, 0, false, false), 44100);
        check("enhance-gate-targets",
                half.targetGain(0.5f) == 1f
                && off.targetGain(0f) == 1f
                && half.targetGain(0f) < 0.3f
                && full.targetGain(0f) < half.targetGain(0f),
                half.targetGain(0f) + "/" + full.targetGain(0f));
        check("enhance-normalize-gain",
                Math.abs(Enhance.normalizeGain(0.25f) - 3.56f) < 0.01f
                && Enhance.normalizeGain(0.01f) == 4f
                && Enhance.normalizeGain(1f) == 0.89f
                && Enhance.normalizeGain(0f) == 1f, "");

        // Measured DSP: quiet residue between loud phrases must drop a
        // lot, the loud phrase itself must keep (nearly) its level.
        int sr = 44100;
        float[] inter = new float[sr * 3 * 2];
        for (int i = 0; i < sr * 3; i++) {
            double t = (double) i / sr;
            double amp = (i >= sr && i < sr * 2) ? 0.7 : 0.02;
            float v = (float) (amp * Math.sin(2 * Math.PI * 300 * t));
            inter[i * 2] = v;
            inter[i * 2 + 1] = v;
        }
        float[] before = inter.clone();
        full.process(inter, sr * 3);
        double quietBefore = rmsInter(before, sr / 2, sr);
        double quietAfter = rmsInter(inter, sr / 2, sr);
        double loudBefore = rmsInter(before, sr + sr / 2, sr * 2);
        double loudAfter = rmsInter(inter, sr + sr / 2, sr * 2);
        check("enhance-gate-measured",
                quietAfter < quietBefore * 0.25
                && loudAfter > loudBefore * 0.97
                && loudAfter < loudBefore * 1.03,
                quietBefore + "->" + quietAfter + " " + loudBefore
                        + "->" + loudAfter);

        float[] peaks = new float[sr * 2];
        for (int i = sr / 2; i < sr * 3 / 2; i++) peaks[i] = 0.5f;
        long[] range = Enhance.silenceTrimRange(peaks, sr);
        check("enhance-trim-range",
                range[0] > sr / 4 && range[0] <= sr / 2
                && range[1] >= sr * 3 / 2 && range[1] < sr * 7 / 4,
                range[0] + ".." + range[1]);
        check("enhance-trim-all-silence",
                Enhance.silenceTrimRange(new float[sr], sr)[1] == sr, "");

        float[] hi = interleave(sine(8000, sr, sr, 0.4));
        float hiBefore = (float) rmsInter(hi, sr / 2, sr);
        new Enhance.Processor(enhSettings(true, 0, 100, false, false), sr)
                .process(hi, sr);
        check("enhance-eq-clarity", rmsInter(hi, sr / 2, sr) > hiBefore * 1.3,
                hiBefore + "->" + rmsInter(hi, sr / 2, sr));
        float[] lo = interleave(sine(120, sr, sr, 0.4));
        float loBefore = (float) rmsInter(lo, sr / 2, sr);
        new Enhance.Processor(enhSettings(true, 0, -100, false, false), sr)
                .process(lo, sr);
        check("enhance-eq-warmth", rmsInter(lo, sr / 2, sr) > loBefore * 1.2,
                loBefore + "->" + rmsInter(lo, sr / 2, sr));

        // Whole file: trim + normalize; returns duration ms.
        File in = File.createTempFile("enh-in", ".wav");
        File out = File.createTempFile("enh-out", ".wav");
        WavIo.Writer w = new WavIo.Writer(in, sr, 2);
        float[] block = new float[sr * 2];
        for (int i = 0; i < sr; i++) {
            float v = (float) (0.2 * Math.sin(2 * Math.PI * 440 * i / sr));
            block[i * 2] = v;
            block[i * 2 + 1] = v;
        }
        float[] silence = new float[sr];
        w.writeInterleaved(silence, sr);
        w.writeInterleaved(block, sr * 2);
        w.writeInterleaved(silence, sr);
        w.close();
        long durationMs = Enhance.enhanceWav(in, out,
                enhSettings(true, 0, 0, true, true), null);
        check("enhance-file-trimmed", durationMs > 1000 && durationMs < 1500,
                "" + durationMs);
        WavIo.Info info = WavIo.readInfo(out);
        check("enhance-file-info", info.sampleRate == sr && info.channels == 2
                && info.frames() > sr && info.frames() < sr * 3 / 2,
                "" + info.frames());
        in.delete(); out.delete();
    }

    static float[] sine(double freq, int sr, int frames, double amp) {
        float[] out = new float[frames];
        for (int i = 0; i < frames; i++) {
            out[i] = (float) (amp * Math.sin(2 * Math.PI * freq * i / sr));
        }
        return out;
    }

    static float[] interleave(float[] mono) {
        float[] out = new float[mono.length * 2];
        for (int i = 0; i < mono.length; i++) {
            out[i * 2] = mono[i];
            out[i * 2 + 1] = mono[i];
        }
        return out;
    }

    static double rmsInter(float[] inter, int fromFrame, int toFrame) {
        double sum = 0;
        for (int i = fromFrame; i < toFrame; i++) {
            sum += (double) inter[i * 2] * inter[i * 2];
        }
        return Math.sqrt(sum / Math.max(1, toFrame - fromFrame));
    }

    static void testBatchQueue() {
        BatchQueue q = new BatchQueue();
        BatchQueue.Item a = q.add("a.mp3");
        BatchQueue.Item b = q.add("b.mp4");
        BatchQueue.Item c = q.add("c.wav");
        check("batch-starts-pending", q.size() == 3
                && q.count(BatchQueue.Status.PENDING) == 3
                && q.overallFraction() == 0f && !q.isFinished(), "");
        check("batch-first-running", q.next() == a
                && a.status == BatchQueue.Status.RUNNING
                && q.currentIndex() == 1, "");
        q.report(a, 0.5f);
        check("batch-overall-mid",
                Math.abs(q.overallFraction() - 0.5f / 3f) < 1e-6f,
                "" + q.overallFraction());
        q.done(a, "r1");
        check("batch-second-next", q.next() == b, "");
        q.failed(b, "bad file");
        check("batch-failure-skipped", q.next() == c
                && q.count(BatchQueue.Status.FAILED) == 1
                && "bad file".equals(b.error), "");
        q.cancelled(c);
        check("batch-finished-counts", q.isFinished()
                && q.count(BatchQueue.Status.DONE) == 1
                && q.count(BatchQueue.Status.CANCELLED) == 1
                && q.overallFraction() == 1f, "");

        BatchQueue q2 = new BatchQueue();
        BatchQueue.Item first = q2.add("1");
        BatchQueue.Item second = q2.add("2");
        BatchQueue.Item third = q2.add("3");
        q2.add("4");
        check("batch-cancel-pending", q2.next() == first
                && q2.cancelPending(third)
                && third.status == BatchQueue.Status.CANCELLED
                && !q2.cancelPending(third)
                && !q2.cancelPending(first), "");
        q2.cancelAll();
        check("batch-cancel-all", q2.isCancelAllRequested()
                && q2.next() == null
                && second.status == BatchQueue.Status.CANCELLED
                && q2.count(BatchQueue.Status.CANCELLED) == 3, "");
        q2.cancelled(first);
        check("batch-cancel-all-finished", q2.isFinished(), "");
    }

    static void testLyrics() {
        java.util.List<Lyrics.Line> segments =
                new java.util.ArrayList<Lyrics.Line>();
        segments.add(new Lyrics.Line(0, 4000,
                "First line here and it is sung. Second one follows now"));
        segments.add(new Lyrics.Line(4000, 4000, "  "));
        segments.add(new Lyrics.Line(4500, 8000, "أغنية جميلة في الصباح"));
        java.util.List<Lyrics.Line> lines = Lyrics.fromSegments(segments, 9000);
        check("lyrics-split-and-drop-empty", lines.size() == 3
                && lines.get(0).text.equals("First line here and it is sung.")
                && lines.get(2).startMs == 4500, lines.toString());
        check("lyrics-times-ordered", lines.get(0).endMs
                <= lines.get(1).startMs + 1
                && lines.get(1).endMs <= 4000, lines.toString());

        String longText = "one two three four five six seven eight nine ten "
                + "eleven twelve thirteen fourteen fifteen sixteen";
        java.util.List<Lyrics.Line> split = Lyrics.fromSegments(
                java.util.Collections.singletonList(
                        new Lyrics.Line(0, 16000, longText)), 16000);
        StringBuilder joined = new StringBuilder();
        for (Lyrics.Line l : split) {
            if (joined.length() > 0) joined.append(' ');
            joined.append(l.text);
        }
        check("lyrics-long-split-keeps-words", split.size() >= 2
                && joined.toString().equals(longText), split.toString());

        check("lyrics-active-index",
                Lyrics.activeIndex(lines, 0) == 0
                && Lyrics.activeIndex(lines, 4600) == 2
                && Lyrics.activeIndex(lines, 999999) == 2
                && Lyrics.activeIndex(lines, -5) == -1
                && Lyrics.activeIndex(
                        new java.util.ArrayList<Lyrics.Line>(), 0) == -1, "");

        java.util.List<Lyrics.Line> edited = deepCopyLines(lines);
        Lyrics.editLine(edited, 2, "نص جديد", 1000, 2000);
        check("lyrics-edit-resorts", edited.size() == 3
                && edited.get(1).text.equals("نص جديد")
                && edited.get(1).startMs == 1000, edited.toString());
        java.util.List<Lyrics.Line> clamped = deepCopyLines(lines);
        Lyrics.editLine(clamped, 0, "x", 5000, 4000);
        boolean clampOk = false;
        for (Lyrics.Line l : clamped) {
            if ("x".equals(l.text)) clampOk = l.endMs >= l.startMs + 100;
        }
        check("lyrics-edit-clamps", clampOk, clamped.toString());

        check("lyrics-txt", Lyrics.toTxt(lines)
                .equals("First line here and it is sung.\nSecond one follows now\n"
                        + "أغنية جميلة في الصباح\n"), Lyrics.toTxt(lines));
        String srt = Lyrics.toSrt(lines);
        check("lyrics-srt", srt.startsWith("1\n00:00:00,000 --> ")
                && srt.contains("\n\n2\n")
                && srt.contains("00:00:04,500 --> 00:00:08,000"), srt);
        String lrc = Lyrics.toLrc(lines, "song");
        check("lyrics-lrc", lrc.startsWith("[ti:song]\n[00:00.00]")
                && lrc.contains("[00:04.50]"), lrc);
        java.util.List<Lyrics.Line> round =
                Lyrics.deserialize(Lyrics.serialize(lines));
        check("lyrics-serialize-roundtrip", round.size() == lines.size()
                && round.get(2).text.equals(lines.get(2).text)
                && round.get(1).startMs == lines.get(1).startMs, "");
        check("lyrics-serialize-escapes", Lyrics.deserialize(
                Lyrics.serialize(java.util.Collections.singletonList(
                        new Lyrics.Line(1, 2, "a\tb\nc"))))
                .get(0).text.equals("a\tb\nc"), "");
    }

    static void testLyricsV17() {
        // Short lines: at most 7 words each.
        java.util.List<Lyrics.Line> lines = Lyrics.fromSegments(
                java.util.Collections.singletonList(new Lyrics.Line(
                        0, 12000,
                        "one two three four five six seven eight "
                                + "nine ten eleven twelve")), 12000);
        boolean shortOk = lines.size() == 2;
        for (Lyrics.Line l : lines) {
            if (l.text.split(" ").length > 7) shortOk = false;
        }
        check("lyrics-v17-short-lines", shortOk, lines.toString());
        // Word timing English: ordered, inside the line, spans map
        // back to the exact characters.
        Lyrics.Line en = new Lyrics.Line(1000, 5000,
                "hello brave new world");
        java.util.List<Lyrics.Word> ws = Lyrics.words(en);
        boolean wordsOk = ws.size() == 4
                && ws.get(0).startMs == 1000
                && ws.get(3).endMs == 5000;
        for (int i = 0; i < ws.size(); i++) {
            Lyrics.Word w = ws.get(i);
            if (!en.text.substring(w.charStart, w.charEnd)
                    .equals(w.text)) wordsOk = false;
            if (i > 0 && w.startMs < ws.get(i - 1).endMs) {
                wordsOk = false;
            }
        }
        check("lyrics-v17-word-timing-en", wordsOk, "");
        check("lyrics-v17-active-word",
                Lyrics.activeWordIndex(en, 1000) == 0
                        && Lyrics.activeWordIndex(en, 4999) == 3
                        && Lyrics.activeWordIndex(en, 500) == -1, "");
        // Arabic words with diacritics/suffixes stay intact.
        Lyrics.Line ar = new Lyrics.Line(0, 4000,
                "أُغنّي لقلبكِ كلَّ صباحٍ");
        java.util.List<Lyrics.Word> aws = Lyrics.words(ar);
        boolean arOk = aws.size() == 4
                && aws.get(0).text.equals("أُغنّي")
                && aws.get(3).endMs == 4000;
        for (Lyrics.Word w : aws) {
            if (!ar.text.substring(w.charStart, w.charEnd)
                    .equals(w.text)) arOk = false;
        }
        check("lyrics-v17-word-timing-ar", arOk, "");
        // Gaps between lines and at the edges.
        java.util.List<Lyrics.Line> gapped =
                new java.util.ArrayList<Lyrics.Line>();
        gapped.add(new Lyrics.Line(5000, 8000, "a b"));
        gapped.add(new Lyrics.Line(15000, 18000, "c d"));
        java.util.List<long[]> gaps = Lyrics.gaps(gapped, 24000,
                2500);
        check("lyrics-v17-gaps", gaps.size() == 3
                && gaps.get(0)[0] == 0 && gaps.get(0)[1] == 5000
                && gaps.get(1)[0] == 8000 && gaps.get(1)[1] == 15000
                && gaps.get(2)[1] == 24000, "");
        check("lyrics-v17-covered", Lyrics.coveredMs(gapped) == 6000,
                "");
        long[] win = LyricsRecovery.gapWindow(8000, 15000, 24000);
        check("lyrics-v17-gap-window", win[0] == 5000
                && win[1] == 18000, "");
        // Gap merge: duplicate dropped, missed phrase kept.
        java.util.List<Lyrics.Line> found =
                new java.util.ArrayList<Lyrics.Line>();
        found.add(new Lyrics.Line(5100, 7900, "a b"));
        found.add(new Lyrics.Line(10000, 13000, "missed phrase here"));
        java.util.List<Lyrics.Line> merged = LyricsRecovery
                .mergeGapLines(gapped, found);
        check("lyrics-v17-gap-merge", merged.size() == 3
                && merged.get(1).text.equals("missed phrase here"),
                merged.toString());
        // LRC is whole-line timed (word coloring dropped).
        String lrc = Lyrics.toLrc(
                java.util.Collections.singletonList(en), "t");
        check("lyrics-v17-lrc-line", lrc.contains(
                "[00:01.00]hello brave new world")
                && !lrc.contains("<00:"), lrc);
        // Coverage candidates: gap + sparse long line.
        java.util.List<Lyrics.Line> sparse =
                new java.util.ArrayList<Lyrics.Line>();
        sparse.add(new Lyrics.Line(0, 20000, "only three words"));
        sparse.add(new Lyrics.Line(30000, 34000, "a b c d e f"));
        java.util.List<long[]> cand = Lyrics.coverageCandidates(
                sparse, 40000);
        boolean candOk = cand.size() >= 2
                && cand.get(0)[0] == 0;
        check("lyrics-v17-coverage-candidates", candOk, "");
        java.util.List<Integer> loop =
                java.util.Arrays.asList(1, 2, 3, 4, 1, 2, 3);
        check("lyrics-v17-no-repeat-4gram",
                LyricsRecovery.noRepeatBanned(loop).contains(4)
                        && LyricsRecovery.noRepeatBanned(
                                java.util.Arrays.asList(1, 2))
                                .isEmpty(), "");
        // Old long saved lines split for display.
        java.util.List<Lyrics.Line> old = Lyrics.displayLines(
                java.util.Collections.singletonList(new Lyrics.Line(
                        0, 9000,
                        "aa bb cc dd ee ff gg hh ii jj")), 9000);
        check("lyrics-v17-old-lines-split", old.size() == 2, "");
    }


    static void testLyricsV171() {
        // Collapsed first segment: 82 words crammed into 0-2 s
        // (the user's video) split into dense short lines, then
        // calibration redistributes them over a plausible span.
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 82; i++) {
            if (i > 0) many.append(' ');
            many.append("word").append(i);
        }
        java.util.List<Lyrics.Line> dense = Lyrics.fromSegments(
                java.util.Collections.singletonList(
                        new Lyrics.Line(0, 2000, many.toString())),
                242300);
        check("lyrics-v171-dense-before", dense.size() >= 10
                && dense.get(dense.size() - 1).startMs < 2000,
                "lines=" + dense.size());
        java.util.List<Lyrics.Line> fixed = Lyrics.calibrate(
                dense, null, 100, 242300);
        boolean spread = fixed.size() == dense.size()
                && fixed.get(0).startMs == 0
                && fixed.get(fixed.size() - 1).startMs > 20000
                && fixed.get(fixed.size() - 1).endMs <= 30000;
        for (int i = 1; i < fixed.size(); i++) {
            if (fixed.get(i).startMs < fixed.get(i - 1).endMs) {
                spread = false;
            }
        }
        check("lyrics-v171-dense-redistributed", spread,
                "last=" + fixed.get(fixed.size() - 1).startMs);
        // Onset snap: quiet intro then loud singing at 5 s.
        float[] energy = new float[200];
        for (int i = 50; i < energy.length; i++) energy[i] = 0.3f;
        java.util.List<Lyrics.Line> early =
                new java.util.ArrayList<Lyrics.Line>();
        early.add(new Lyrics.Line(0, 9000,
                "first sung phrase here now"));
        early.add(new Lyrics.Line(10000, 14000,
                "second phrase follows on"));
        java.util.List<Lyrics.Line> snapped = Lyrics.calibrate(
                early, energy, 100, 20000);
        check("lyrics-v171-onset-snap",
                snapped.get(0).startMs >= 4500
                        && snapped.get(0).startMs <= 5100
                        && snapped.get(1).startMs == 10000,
                "start=" + snapped.get(0).startMs);
        check("lyrics-v171-onset-loud-intro",
                Lyrics.onsetMs(energy, 100, 6000, 9000) == 6000
                        && Lyrics.onsetMs(new float[10], 100,
                                0, 900) == -1, "");
        // Later balanced lines are not disturbed.
        java.util.List<Lyrics.Line> balanced =
                new java.util.ArrayList<Lyrics.Line>();
        balanced.add(new Lyrics.Line(30000, 34000,
                "a balanced line here"));
        balanced.add(new Lyrics.Line(35000, 39000,
                "another balanced line here"));
        java.util.List<Lyrics.Line> kept = Lyrics.calibrate(
                balanced, null, 100, 60000);
        check("lyrics-v171-balanced-kept",
                kept.get(0).startMs == 30000
                        && kept.get(1).startMs == 35000
                        && kept.get(1).endMs == 39000, "");
        // Manual offset: clamp, steps, export shift.
        check("lyrics-v171-offset-clamp",
                Lyrics.clampOffsetMs(1234) == 1000
                        && Lyrics.clampOffsetMs(99999) == 10000
                        && Lyrics.clampOffsetMs(-99999) == -10000
                        && Lyrics.clampOffsetMs(0) == 0, "");
        String srt = Lyrics.toSrt(balanced, 1500);
        String lrc = Lyrics.toLrc(balanced, "t", -5000);
        check("lyrics-v171-offset-export",
                srt.contains("00:00:31,500")
                        && lrc.contains("[00:25.00]"), srt + lrc);
        // Whole-line active index with offset applied by caller.
        check("lyrics-v171-whole-line-active",
                Lyrics.activeIndex(balanced, 31500 - 1500) == 0
                        && Lyrics.activeIndex(balanced,
                                36500 - 1500) == 1, "");
    }

    static java.util.List<Lyrics.Line> deepCopyLines(
            java.util.List<Lyrics.Line> lines) {
        java.util.List<Lyrics.Line> out =
                new java.util.ArrayList<Lyrics.Line>();
        for (Lyrics.Line l : lines) {
            out.add(new Lyrics.Line(l.startMs, l.endMs, l.text));
        }
        return out;
    }

    static void testLyricsRecovery() {
        check("lyrics-window-count",
                LyricsRecovery.windowCount(44100L * 125, 30) == 5
                && LyricsRecovery.windowCount(44100L * 30, 30) == 1
                && LyricsRecovery.windowCount(0, 30) == 1, "");
        check("lyrics-resume-clamp",
                LyricsRecovery.resumeWindow(3, 5) == 3
                && LyricsRecovery.resumeWindow(9, 5) == 5
                && LyricsRecovery.resumeWindow(-2, 5) == 0
                && LyricsRecovery.percent(2, 4) == 50, "");
        check("lyrics-classify-oom",
                LyricsRecovery.classify(new OutOfMemoryError("x"))
                        == LyricsRecovery.Cause.MEMORY
                && LyricsRecovery.classify(new RuntimeException(
                        "onnx bad_alloc"))
                        == LyricsRecovery.Cause.MEMORY
                && LyricsRecovery.classify(new java.io.IOException(
                        "cancelled"))
                        == LyricsRecovery.Cause.CANCELLED, "");
        check("lyrics-retry-light-once",
                LyricsRecovery.shouldRetryLight(
                        LyricsRecovery.Cause.MEMORY, false)
                && !LyricsRecovery.shouldRetryLight(
                        LyricsRecovery.Cause.MEMORY, true)
                && !LyricsRecovery.shouldRetryLight(
                        LyricsRecovery.Cause.CANCELLED, false), "");
        // v1.6.2: the real phone failure message must classify
        // as UNSUPPORTED, never UNKNOWN.
        check("lyrics-classify-convinteger-unsupported",
                LyricsRecovery.classify(new RuntimeException(
                        "Could not find an implementation for "
                                + "ConvInteger(10) node with name "
                                + "'/conv1/Conv_quant'"))
                        == LyricsRecovery.Cause.UNSUPPORTED
                && LyricsRecovery.classify(new RuntimeException(
                        "ConvInteger is not a registered function/op"))
                        == LyricsRecovery.Cause.UNSUPPORTED
                && LyricsRecovery.classify(new RuntimeException(
                        "something else entirely"))
                        == LyricsRecovery.Cause.UNKNOWN, "");
        check("lyrics-session-profile-chain",
                LyricsRecovery.nextProfile(
                        LyricsRecovery.SessionProfile.XNNPACK)
                        == LyricsRecovery.SessionProfile.LIGHT
                && LyricsRecovery.nextProfile(
                        LyricsRecovery.SessionProfile.LIGHT)
                        == LyricsRecovery.SessionProfile.CPU_PURE
                && LyricsRecovery.nextProfile(
                        LyricsRecovery.SessionProfile.CPU_PURE) == null
                && LyricsRecovery.shouldRetryProfile(
                        LyricsRecovery.Cause.UNSUPPORTED,
                        LyricsRecovery.SessionProfile.XNNPACK)
                && LyricsRecovery.shouldRetryProfile(
                        LyricsRecovery.Cause.UNSUPPORTED,
                        LyricsRecovery.SessionProfile.LIGHT)
                && !LyricsRecovery.shouldRetryProfile(
                        LyricsRecovery.Cause.UNSUPPORTED,
                        LyricsRecovery.SessionProfile.CPU_PURE)
                && !LyricsRecovery.shouldRetryProfile(
                        LyricsRecovery.Cause.CANCELLED,
                        LyricsRecovery.SessionProfile.XNNPACK), "");
        String tech = LyricsRecovery.techSummary(new RuntimeException(
                "outer", new IllegalStateException(
                        "Could not find an implementation for "
                                + "ConvInteger(10)")));
        check("lyrics-tech-summary",
                tech.startsWith("IllegalStateException: ")
                && tech.contains("ConvInteger")
                && tech.indexOf('\n') < 0, tech);
        check("lyrics-tech-from-diagnostic",
                LyricsRecovery.techFromDiagnostic(
                        "VoiceIsolator 1.6.1 lyrics\n"
                                + "error=OrtException: ConvInteger "
                                + "not implemented\n")
                        .equals("OrtException: ConvInteger "
                                + "not implemented")
                && LyricsRecovery.techFromDiagnostic(null).isEmpty()
                && LyricsRecovery.techFromDiagnostic("x").isEmpty(),
                "");

        // Simulated mid-way failure: window 2 of 5 fails with OOM
        // on every session profile; windows 0-1 must survive
        // and the resume point must be window 2, not zero.
        final java.util.List<Integer> savedAt =
                new java.util.ArrayList<Integer>();
        final int[] attempts = new int[1];
        LyricsRecovery.Outcome failed = LyricsRecovery.runWindows(
                0, 5, null, new LyricsRecovery.WindowRunner() {
            @Override public java.util.List<Lyrics.Line> run(
                    int window,
                    LyricsRecovery.SessionProfile profile)
                    throws Exception {
                if (window == 2) {
                    attempts[0]++;
                    throw new OutOfMemoryError("simulated");
                }
                java.util.List<Lyrics.Line> lines =
                        new java.util.ArrayList<Lyrics.Line>();
                lines.add(new Lyrics.Line(window * 30000L,
                        window * 30000L + 2000, "line " + window));
                return lines;
            }
        }, new LyricsRecovery.WindowListener() {
            @Override public void onWindowSaved(int nextWindow,
                    java.util.List<Lyrics.Line> allLines) {
                savedAt.add(nextWindow);
            }
        });
        check("lyrics-midway-failure-keeps-partial",
                !failed.complete && failed.nextWindow == 2
                && failed.lines.size() == 2 && failed.retriedLight
                && attempts[0] == 3
                && savedAt.size() == 2 && savedAt.get(1) == 2,
                failed.nextWindow + "/" + failed.lines.size());
        check("lyrics-failure-cause-memory",
                failed.cause == LyricsRecovery.Cause.MEMORY, "");

        // Resume from the saved point completes without duplicates.
        LyricsRecovery.Outcome resumed = LyricsRecovery.runWindows(
                failed.nextWindow, 5, failed.lines,
                new LyricsRecovery.WindowRunner() {
            @Override public java.util.List<Lyrics.Line> run(
                    int window,
                    LyricsRecovery.SessionProfile profile) {
                java.util.List<Lyrics.Line> lines =
                        new java.util.ArrayList<Lyrics.Line>();
                lines.add(new Lyrics.Line(window * 30000L,
                        window * 30000L + 2000, "line " + window));
                return lines;
            }
        }, null);
        check("lyrics-resume-completes-no-duplicates",
                resumed.complete && resumed.nextWindow == 5
                && resumed.lines.size() == 5,
                resumed.lines.size() + "");

        // One light retry can also succeed on the same window.
        final int[] flaky = new int[1];
        LyricsRecovery.Outcome recovered = LyricsRecovery.runWindows(
                0, 2, null, new LyricsRecovery.WindowRunner() {
            @Override public java.util.List<Lyrics.Line> run(
                    int window,
                    LyricsRecovery.SessionProfile profile)
                    throws Exception {
                if (window == 1 && profile
                        == LyricsRecovery.SessionProfile.XNNPACK) {
                    flaky[0]++;
                    throw new RuntimeException("onnx run failed");
                }
                return java.util.Collections.singletonList(
                        new Lyrics.Line(window * 30000L,
                                window * 30000L + 1000,
                                "w" + window));
            }
        }, null);
        check("lyrics-light-retry-succeeds",
                recovered.complete && recovered.retriedLight
                && flaky[0] == 1 && recovered.lines.size() == 2, "");

        String diag = LyricsRecovery.diagnostic("1.6.1", "accurate",
                "decoder", 2, 5, LyricsRecovery.Cause.MEMORY,
                new OutOfMemoryError("simulated"), null);
        check("lyrics-diagnostic-no-filename",
                diag.contains("window=3/5")
                && diag.contains("cause=MEMORY")
                && !diag.contains("file="), diag);
        String diagNamed = LyricsRecovery.diagnostic("1.6.1",
                "small", "read", 0, 2, LyricsRecovery.Cause.FILE,
                null, "song.mp4");
        check("lyrics-diagnostic-optional-filename",
                diagNamed.contains("file=song.mp4"), diagNamed);
        Strings.setLanguage("ar");
        check("lyrics-cause-text-formal",
                LyricsRecovery.causeText(
                        LyricsRecovery.Cause.MEMORY, true)
                        .contains("النموذج الصغير")
                && LyricsRecovery.causeText(
                        LyricsRecovery.Cause.UNSUPPORTED, true)
                        .contains("غير متوافق"), "");
    }

    static void testVideoExportPlan() {
        Strings.setLanguage("ar");
        check("video-names-arabic",
                VideoExportPlan.fileName("أغنية.mp4",
                        VideoExportPlan.AudioChoice.VOCALS)
                        .equals("فيديو صوت - أغنية.mp4")
                && VideoExportPlan.fileName("أغنية.mp4",
                        VideoExportPlan.AudioChoice.MUSIC)
                        .equals("فيديو موسيقى - أغنية.mp4")
                && VideoExportPlan.fileName("أغنية.mp4",
                        VideoExportPlan.AudioChoice.MIX)
                        .equals("فيديو مزيج - أغنية.mp4"), "");
        Strings.setLanguage("en");
        check("video-names-english",
                VideoExportPlan.fileName("song.mp4",
                        VideoExportPlan.AudioChoice.VOCALS)
                        .equals("Video vocals - song.mp4")
                && VideoExportPlan.fileName("song.mp4",
                        VideoExportPlan.AudioChoice.MUSIC)
                        .equals("Video music - song.mp4"), "");
        Strings.setLanguage("ar");
        check("video-codec-copyable",
                VideoExportPlan.canCopyIntoMp4("video/avc")
                && VideoExportPlan.canCopyIntoMp4("video/hevc")
                && !VideoExportPlan.canCopyIntoMp4("video/x-vnd.on2.vp9")
                && !VideoExportPlan.canCopyIntoMp4(null), "");
        check("video-trim-inclusion",
                VideoExportPlan.sampleInRange(5000000, 5000, 9000)
                && VideoExportPlan.sampleInRange(8999000, 5000, 9000)
                && !VideoExportPlan.sampleInRange(9000000, 5000, 9000)
                && !VideoExportPlan.sampleInRange(4000000, 5000, 9000)
                && VideoExportPlan.sampleInRange(99999000, 5000, 0), "");
        check("video-pts-rebase",
                VideoExportPlan.outputPtsUs(6500000, 5000) == 1500000
                && VideoExportPlan.outputPtsUs(1000, 5000) == 0, "");
        long est = VideoExportPlan.estimatedBytes(10L * 1024 * 1024, 60000,
                60000, 160000);
        check("video-size-estimate", est > 10L * 1024 * 1024
                && est < 12L * 1024 * 1024, "" + est);
        check("video-size-estimate-trimmed",
                VideoExportPlan.estimatedBytes(10L * 1024 * 1024, 60000,
                        30000, 160000) < est, "");
    }

    static void testResultVideoPlan() {
        // Trimmed result: preview lives inside [10s, 40s] of source.
        check("result-video-range-trim",
                ResultVideoPlan.rangeStartMs(10000) == 10000
                && ResultVideoPlan.rangeEndMs(10000, 40000, 30000,
                        242000) == 40000
                && ResultVideoPlan.rangeLengthMs(10000, 40000, 30000,
                        242000) == 30000, "");
        check("result-video-range-full",
                ResultVideoPlan.rangeEndMs(0, 0, 242000, 242300) == 242000
                && ResultVideoPlan.rangeEndMs(5000, 0, 30000, 0) == 35000
                && ResultVideoPlan.rangeEndMs(0, 0, 0, 60000) == 60000, "");
        check("result-video-map",
                ResultVideoPlan.resultToSourceMs(0, 10000, 40000,
                        30000, 242000) == 10000
                && ResultVideoPlan.resultToSourceMs(15000, 10000, 40000,
                        30000, 242000) == 25000
                && ResultVideoPlan.resultToSourceMs(999999, 10000, 40000,
                        30000, 242000) == 40000
                && ResultVideoPlan.sourceToResultMs(25000, 10000, 40000,
                        30000, 242000) == 15000
                && ResultVideoPlan.sourceToResultMs(0, 10000, 40000,
                        30000, 242000) == 0, "");
        check("result-video-resync",
                !ResultVideoPlan.needsResync(10200, 10000)
                && ResultVideoPlan.needsResync(10500, 10000)
                && ResultVideoPlan.needsResync(9000, 10000), "");
        check("result-video-choice",
                ResultVideoPlan.choiceForSliders(100, 0)
                        == VideoExportPlan.AudioChoice.VOCALS
                && ResultVideoPlan.choiceForSliders(0, 100)
                        == VideoExportPlan.AudioChoice.MUSIC
                && ResultVideoPlan.choiceForSliders(100, 100)
                        == VideoExportPlan.AudioChoice.MIX
                && ResultVideoPlan.choiceForSliders(70, 30)
                        == VideoExportPlan.AudioChoice.MIX
                && ResultVideoPlan.choiceForSliders(0, 0)
                        == VideoExportPlan.AudioChoice.MIX
                && ResultVideoPlan.clampPercent(140) == 100
                && ResultVideoPlan.clampPercent(-5) == 0, "");
        check("result-video-relink",
                ResultVideoPlan.relinkMatches(0, 0, 242000, true, 242300)
                && !ResultVideoPlan.relinkMatches(0, 0, 242000, true, 60000)
                && !ResultVideoPlan.relinkMatches(0, 0, 242000, false, 242300)
                && ResultVideoPlan.relinkMatches(10000, 40000, 30000,
                        true, 242000)
                && !ResultVideoPlan.relinkMatches(10000, 40000, 30000,
                        true, 30000), "");
        check("result-video-poster-watchdog",
                ResultVideoPlan.posterTimeUs(0) == 0
                && ResultVideoPlan.posterTimeUs(10000) == 10000000L
                && ResultVideoPlan.posterTimeUs(-5) == 0
                && ResultVideoPlan.shouldRetryFirstFrame(false, true, 0)
                && ResultVideoPlan.shouldRetryFirstFrame(false, true, 1)
                && !ResultVideoPlan.shouldRetryFirstFrame(false, true, 2)
                && !ResultVideoPlan.shouldRetryFirstFrame(true, true, 0)
                && !ResultVideoPlan.shouldRetryFirstFrame(false, false, 0),
                "");
        float[] fitWide = ResultVideoPlan.textureFitScale(
                800, 800, 854, 480, 0);
        float[] fitTall = ResultVideoPlan.textureFitScale(
                800, 400, 480, 854, 0);
        float[] fitRot = ResultVideoPlan.textureFitScale(
                400, 800, 854, 480, 90);
        float[] fitUnknown = ResultVideoPlan.textureFitScale(
                800, 400, 0, 0, 0);
        check("result-video-texture-fit",
                fitWide[0] == 1f && fitWide[1] < 0.57f && fitWide[1] > 0.55f
                && fitTall[1] == 1f && fitTall[0] < 0.29f
                && fitRot[0] == 1f && fitRot[1] < 0.9f
                && fitUnknown[0] == 1f && fitUnknown[1] == 1f,
                fitWide[0] + "," + fitWide[1]);
        check("result-video-aspect",
                ResultVideoPlan.previewHeight(800, 854, 480, 0, 170, 420)
                        == 420
                && ResultVideoPlan.previewHeight(400, 854, 480, 0, 170, 420)
                        == 224
                && ResultVideoPlan.previewHeight(400, 1920, 1080, 90,
                        170, 640) == 640
                && ResultVideoPlan.previewHeight(400, 0, 0, 0, 170, 420)
                        == 225, "");
    }

    static void testV19() {
        // Echo/reverb: zero is exact pass-through.
        float[] dry = new float[4410 * 2];
        for (int i = 0; i < dry.length; i++) dry[i] = 0.3f;
        float[] copy = dry.clone();
        new Fx.Processor(0, 0, 44100).process(copy, 4410);
        boolean same = true;
        for (int i = 0; i < dry.length; i++) {
            if (copy[i] != dry[i]) same = false;
        }
        check("fx-zero-passthrough", same, "");
        // Impulse produces a decaying echo tail, bounded output.
        Fx.Processor fx = new Fx.Processor(100, 100, 44100);
        float[] impulse = new float[44100 * 2];
        impulse[0] = 0.9f;
        impulse[1] = 0.9f;
        fx.process(impulse, 44100);
        float peak = 0, tail = 0;
        for (int i = 0; i < impulse.length; i++) {
            peak = Math.max(peak, Math.abs(impulse[i]));
            if (i > 20000) tail = Math.max(tail,
                    Math.abs(impulse[i]));
        }
        check("fx-bounded", peak <= 1f, "peak=" + peak);
        check("fx-tail-audible", tail > 0.001f, "tail=" + tail);
        check("fx-softclip", Fx.softClip(0.5f) == 0.5f
                && Fx.softClip(5f) == 1f
                && Fx.softClip(-5f) == -1f, "");
        check("fx-wet", Fx.echoWet(0) == 0
                && Fx.echoWet(100) == 0.5f
                && Fx.reverbWet(100) == 0.45f, "");
        // Enhance settings carry fx, old encodings still decode.
        Enhance.Settings settings = new Enhance.Settings();
        settings.echo = 40;
        settings.reverb = 65;
        Enhance.Settings back = Enhance.Settings.decode(
                settings.encode());
        check("enhance-fx-roundtrip", back.echo == 40
                && back.reverb == 65 && back.hasFx()
                && back.needsProcessing(), back.encode());
        Enhance.Settings old = Enhance.Settings.decode("1,50,0,1,1");
        check("enhance-old-decode", old.enabled && old.echo == 0
                && old.reverb == 0, old.encode());
        // Mix normalize: raises quiet, never lowers, capped.
        check("mix-normalize", Enhance.mixNormalizeGain(0f) == 1f
                && Enhance.mixNormalizeGain(0.95f) == 1f
                && Math.abs(Enhance.mixNormalizeGain(0.445f)
                        - 2f) < 0.01f
                && Enhance.mixNormalizeGain(0.01f) == 4f, "");
        // Clip range and fades.
        long[] range = ClipPlan.clampRange(-100, 999999, 60000);
        check("clip-clamp", range[0] == 0 && range[1] == 60000,
                range[0] + "-" + range[1]);
        long[] tiny = ClipPlan.clampRange(59000, 59100, 60000);
        check("clip-min-length",
                tiny[1] - tiny[0] >= ClipPlan.MIN_CLIP_MS,
                tiny[0] + "-" + tiny[1]);
        check("clip-fade-clamp",
                ClipPlan.clampFadeSeconds(9, 60000) == 5
                && ClipPlan.clampFadeSeconds(3, 4000) == 2
                && ClipPlan.clampFadeSeconds(-1, 60000) == 0, "");
        check("clip-fade-factor",
                ClipPlan.fadeFactor(0, 0, 44100, 4410, 4410) == 0f
                && ClipPlan.fadeFactor(22050, 0, 44100, 4410,
                        4410) == 1f
                && ClipPlan.fadeFactor(44100, 0, 44100, 4410,
                        4410) == 0f
                && ClipPlan.fadeFactor(100, -1, -1, 0, 0) == 1f,
                "");

        // Burned lyrics timing, style and output size.
        java.util.List<Lyrics.Line> burnLines =
                new ArrayList<Lyrics.Line>();
        burnLines.add(new Lyrics.Line(1000, 3000, "first"));
        burnLines.add(new Lyrics.Line(4000, 6000, "second"));
        check("burn-active-line",
                BurnPlan.activeLineIndex(burnLines, 500, 0) == -1
                && BurnPlan.activeLineIndex(burnLines, 1000, 0) == 0
                && BurnPlan.activeLineIndex(burnLines, 2999, 0) == 0
                && BurnPlan.activeLineIndex(burnLines, 3000, 0) == -1
                && BurnPlan.activeLineIndex(burnLines, 4500, 500) == 1
                && BurnPlan.activeLineIndex(null, 1000, 0) == -1,
                "");
        BurnPlan.Style style = new BurnPlan.Style(1.3f,
                0xFFFFD60A, true);
        BurnPlan.Style styleBack = BurnPlan.Style.decode(
                style.encode());
        check("burn-style-roundtrip", styleBack.sizeScale == 1.3f
                && styleBack.colorArgb == 0xFFFFD60A
                && styleBack.middle
                && BurnPlan.Style.decode("junk").sizeScale == 1f,
                style.encode());
        int[] outSize = BurnPlan.outputSize(1080, 1920, 90);
        check("burn-output-size", outSize[0] == 1920
                && outSize[1] == 1080
                && BurnPlan.outputSize(854, 480, 0)[0] % 2 == 0,
                outSize[0] + "x" + outSize[1]);
        check("burn-text-size",
                BurnPlan.styledTextSizePx(1920, 1080, 1.3f)
                        > BurnPlan.styledTextSizePx(1920, 1080, 0.8f)
                && BurnPlan.bottomMarginPx(1080) > 0, "");
        check("clip-names", ClipPlan.fileName("song.mp4", true,
                "mp4").contains("song.mp4")
                && ClipPlan.burnedFileName("song.mp4")
                        .endsWith(".mp4"), "");
    }


    static void testWhisperPieces() {
        MelSpectrogram melGen = new MelSpectrogram();
        float[] melSilence = melGen.compute(new float[16000]);
        boolean allFinite = melSilence.length == 80 * 3000;
        double maxSilence = -1e9;
        for (float v : melSilence) {
            if (Float.isNaN(v) || Float.isInfinite(v)) allFinite = false;
            maxSilence = Math.max(maxSilence, v);
        }
        check("mel-shape-finite", allFinite, "" + melSilence.length);
        float[] melTone = melGen.compute(sine(440, 16000, 16000, 0.5));
        double maxTone = -1e9;
        for (float v : melTone) maxTone = Math.max(maxTone, v);
        check("mel-tone-above-silence", maxTone > maxSilence + 0.5,
                maxTone + " vs " + maxSilence);

        check("tokenizer-timestamps",
                WhisperTokenizer.isTimestamp(50364)
                && WhisperTokenizer.timestampMs(50364) == 0
                && WhisperTokenizer.timestampMs(50364 + 250) == 5000
                && !WhisperTokenizer.isTimestamp(50257), "");
        check("tokenizer-language-tokens",
                WhisperTokenizer.languageToken("ar") == 50272
                && WhisperTokenizer.languageToken("en") == 50259
                && WhisperTokenizer.languageToken("auto") == -1, "");
        String vocabJson = "{\"\\u0120hello\": 1, \"\\u00d8\\u00a7\": 2,"
                + " \"a\\\"b\": 3}";
        WhisperTokenizer tok = WhisperTokenizer.fromVocabJson(vocabJson);
        check("tokenizer-vocab-parse", tok.vocabSize() == 3,
                "" + tok.vocabSize());
        check("tokenizer-decode-space",
                tok.decode(java.util.Arrays.asList(1)).equals(" hello"),
                tok.decode(java.util.Arrays.asList(1)));
        check("tokenizer-decode-arabic-bytes",
                tok.decode(java.util.Arrays.asList(2)).equals("ا"),
                tok.decode(java.util.Arrays.asList(2)));
        check("tokenizer-decode-unknown", tok.decode(
                java.util.Arrays.asList(99999)).isEmpty(), "");

        check("lyrics-model-sizes",
                LyricsModelInfo.SMALL.totalSize() == 48275017L
                && LyricsModelInfo.ACCURATE.totalSize() == 96062511L
                && LyricsModelInfo.ACCURATE.decoderLayers == 6
                && LyricsModelInfo.SMALL.decoderLayers == 4
                && LyricsModelInfo.ACCURATE.headDim() == 64, "");
        check("lyrics-model-variants",
                LyricsModelInfo.validVariant("small").equals("small")
                && LyricsModelInfo.validVariant("junk").equals("accurate")
                && LyricsModelInfo.variant("small")
                        == LyricsModelInfo.SMALL
                && LyricsModelInfo.variant(null)
                        == LyricsModelInfo.ACCURATE, "");
        boolean hashesOk = true;
        for (LyricsModelInfo.Variant v : new LyricsModelInfo.Variant[]{
                LyricsModelInfo.SMALL, LyricsModelInfo.ACCURATE}) {
            for (LyricsModelInfo.ModelFile f : v.files()) {
                if (f.sha256.length() != 64 || f.size <= 0
                        || !f.url.startsWith("https://")) hashesOk = false;
            }
        }
        check("lyrics-model-file-metadata", hashesOk, "");
        check("legal-lyrics-credits",
                LegalNotices.APP_TEXT.contains("Whisper")
                && LegalNotices.APP_TEXT.contains("OpenAI")
                && LegalNotices.lyricsNoticesFileText().contains("Whisper"),
                "");
    }

    static void testChunkCount() {
        int stepHigh = Dsp.CHUNK - 2 * 30720;
        int stepFast = Dsp.CHUNK - 2 * 7680;
        check("chunk-count",
                Dsp.chunkCount(0, stepHigh) == 0
                && Dsp.chunkCount(1, stepHigh) == 1
                && Dsp.chunkCount(stepHigh, stepHigh) == 1
                && Dsp.chunkCount(stepHigh + 1, stepHigh) == 2
                && Dsp.chunkCount(44100L * 180, stepHigh) == 40
                && Dsp.chunkCount(44100L * 180, stepFast) == 33,
                "" + Dsp.chunkCount(44100L * 180, stepHigh));
    }

    /** No emoji or pictograph glyphs anywhere in UI sources/strings. */
    static void testNoEmoji() throws Exception {
        java.util.List<String> found = new java.util.ArrayList<String>();
        File srcRoot = new File("src/com/defha/voiceisolator");
        File[] files = srcRoot.listFiles();
        if (files != null) {
            for (File f : files) {
                if (!f.getName().endsWith(".java")) continue;
                String code = new String(java.nio.file.Files.readAllBytes(
                        f.toPath()), "UTF-8");
                for (int i = 0; i < code.length(); i++) {
                    int cp = code.codePointAt(i);
                    if (isEmoji(cp)) {
                        found.add(f.getName() + ": U+"
                                + Integer.toHexString(cp));
                        break;
                    }
                    if (cp > 0xFFFF) i++;
                }
            }
        }
        for (String key : Strings.translatedKeys()) {
            String en = Strings.englishFor(key);
            for (String v : new String[]{key, en}) {
                if (v == null) continue;
                for (int i = 0; i < v.length(); i++) {
                    int cp = v.codePointAt(i);
                    if (isEmoji(cp)) found.add("Strings: U+"
                            + Integer.toHexString(cp));
                    if (cp > 0xFFFF) i++;
                }
            }
        }
        check("no-emoji-anywhere", found.isEmpty(), found.toString());
    }

    static boolean isEmoji(int cp) {
        return (cp >= 0x1F000 && cp <= 0x1FAFF)
                || (cp >= 0x2600 && cp <= 0x27BF)
                || cp == 0xFE0F || cp == 0x23F8 || cp == 0x23F5
                || cp == 0x25B6 || cp == 0x275A || cp == 0x2713
                || cp == 0x2714 || cp == 0x2B50;
    }

    static boolean hasArabic(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '\u0600' && c <= '\u06FF') return true;
        }
        return false;
    }

    /** Extracts Java string literals, skipping comments correctly. */
    static java.util.List<String> stringLiterals(String code) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        int i = 0;
        int n = code.length();
        while (i < n) {
            char c = code.charAt(i);
            if (c == '/' && i + 1 < n && code.charAt(i + 1) == '/') {
                while (i < n && code.charAt(i) != '\n') i++;
            } else if (c == '/' && i + 1 < n && code.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < n
                        && !(code.charAt(i) == '*'
                        && code.charAt(i + 1) == '/')) {
                    i++;
                }
                i += 2;
            } else if (c == '"') {
                StringBuilder sb = new StringBuilder();
                i++;
                while (i < n && code.charAt(i) != '"') {
                    if (code.charAt(i) == '\\' && i + 1 < n) {
                        char esc = code.charAt(i + 1);
                        if (esc == 'n') sb.append('\n');
                        else if (esc == 't') sb.append('\t');
                        else if (esc == 'r') sb.append('\r');
                        else sb.append(esc);
                        i += 2;
                    } else {
                        sb.append(code.charAt(i));
                        i++;
                    }
                }
                i++;
                out.add(sb.toString());
            } else if (c == '\'') {
                i++;
                while (i < n && code.charAt(i) != '\'') {
                    if (code.charAt(i) == '\\') i++;
                    i++;
                }
                i++;
            } else {
                i++;
            }
        }
        return out;
    }
}
