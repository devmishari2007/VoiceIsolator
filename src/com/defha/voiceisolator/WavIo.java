package com.defha.voiceisolator;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/** Minimal 16-bit PCM WAV writer/reader (stereo 44.1 kHz in this app). */
public final class WavIo {
    private WavIo() {}

    public static final class Writer {
        private final RandomAccessFile raf;
        private final int sampleRate;
        private final int channels;
        private long frames;
        private final byte[] buf = new byte[8192 * 2 * 2];
        private int bufLen;

        public Writer(File file, int sampleRate, int channels) throws IOException {
            this.sampleRate = sampleRate;
            this.channels = channels;
            raf = new RandomAccessFile(file, "rw");
            raf.setLength(0);
            raf.write(new byte[44]); // header patched on close
        }

        /** Interleaved float samples in [-1, 1]; clipped, never wrapped. */
        public void writeInterleaved(float[] samples, int count) throws IOException {
            for (int i = 0; i < count; i++) {
                int v = Math.round(samples[i] * 32767f);
                if (v > 32767) v = 32767;
                else if (v < -32768) v = -32768;
                buf[bufLen++] = (byte) (v & 0xFF);
                buf[bufLen++] = (byte) ((v >> 8) & 0xFF);
                if (bufLen == buf.length) {
                    raf.write(buf);
                    bufLen = 0;
                }
            }
            frames += count / channels;
        }

        public long frames() { return frames; }

        public void close() throws IOException {
            if (bufLen > 0) raf.write(buf, 0, bufLen);
            long dataBytes = frames * channels * 2L;
            raf.seek(0);
            raf.writeBytes("RIFF");
            writeIntLE((int) (36 + dataBytes));
            raf.writeBytes("WAVE");
            raf.writeBytes("fmt ");
            writeIntLE(16);
            writeShortLE(1); // PCM
            writeShortLE(channels);
            writeIntLE(sampleRate);
            writeIntLE(sampleRate * channels * 2);
            writeShortLE(channels * 2);
            writeShortLE(16);
            raf.writeBytes("data");
            writeIntLE((int) dataBytes);
            raf.close();
        }

        private void writeIntLE(int v) throws IOException {
            raf.write(v & 0xFF);
            raf.write((v >> 8) & 0xFF);
            raf.write((v >> 16) & 0xFF);
            raf.write((v >> 24) & 0xFF);
        }

        private void writeShortLE(int v) throws IOException {
            raf.write(v & 0xFF);
            raf.write((v >> 8) & 0xFF);
        }
    }

    public static final class Info {
        public int sampleRate;
        public int channels;
        public int bitsPerSample;
        public long dataOffset;
        public long dataBytes;
        public long frames() {
            int frameBytes = Math.max(1, channels * bitsPerSample / 8);
            return dataBytes / frameBytes;
        }
    }

    public static Info readInfo(File file) throws IOException {
        RandomAccessFile raf = new RandomAccessFile(file, "r");
        try {
            byte[] head = new byte[12];
            raf.readFully(head);
            if (!ascii(head, 0, "RIFF") || !ascii(head, 8, "WAVE")) {
                throw new IOException("not a WAV file");
            }
            Info info = new Info();
            while (raf.getFilePointer() + 8 <= raf.length()) {
                byte[] ch = new byte[8];
                raf.readFully(ch);
                long size = u32le(ch, 4);
                long start = raf.getFilePointer();
                if (ascii(ch, 0, "fmt ")) {
                    byte[] fmt = new byte[(int) Math.min(size, 40)];
                    raf.readFully(fmt);
                    info.channels = u16le(fmt, 2);
                    info.sampleRate = (int) u32le(fmt, 4);
                    info.bitsPerSample = u16le(fmt, 14);
                } else if (ascii(ch, 0, "data")) {
                    info.dataOffset = start;
                    info.dataBytes = Math.min(size, raf.length() - start);
                    return info;
                }
                raf.seek(start + size + (size & 1));
            }
            throw new IOException("no data chunk");
        } finally {
            raf.close();
        }
    }

    private static boolean ascii(byte[] b, int off, String s) {
        for (int i = 0; i < s.length(); i++) {
            if (b[off + i] != (byte) s.charAt(i)) return false;
        }
        return true;
    }

    private static int u16le(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static long u32le(byte[] b, int off) {
        return (b[off] & 0xFFL) | ((b[off + 1] & 0xFFL) << 8)
                | ((b[off + 2] & 0xFFL) << 16) | ((b[off + 3] & 0xFFL) << 24);
    }
}
