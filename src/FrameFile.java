package com.kiraieee.gifsave;

import java.io.Closeable;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.Arrays;
import java.util.Random;

/**
 * On-disk frame store: fixed-stride RGB pixel data (.pix) plus a small meta
 * sidecar (.meta) holding timing and palette samples. Consecutive identical
 * frames are merged on the fly (timing preserved), and a reservoir sample of
 * pixels is kept for palette building. Keeps memory flat regardless of length.
 */
public final class FrameFile {

    public static final class Writer implements Closeable {
        private final File pixFile;
        private final File metaFile;
        private final FileOutputStream pix;
        private final int width, height;
        private final int stride;
        private final int[] prev;
        private long[] starts = new long[64];
        private long[] ends = new long[64];
        private int count;
        private final int[] samples;
        private int sampleCount;
        private long seen;
        private final Random rng = new Random(12345);
        private final int sampleCap = 120000;

        public Writer(File base, int width, int height) throws IOException {
            this.width = width;
            this.height = height;
            this.stride = width * height * 3;
            this.pixFile = new File(base.getPath() + ".pix");
            this.metaFile = new File(base.getPath() + ".meta");
            this.pix = new FileOutputStream(pixFile);
            this.prev = new int[width * height];
            this.samples = new int[sampleCap];
        }

        /** Adds a frame; merges it into the previous one when pixel-identical. */
        public void add(int[] argb, long startMs, long endMs) throws IOException {
            if (count > 0 && Arrays.equals(argb, prev)) {
                if (endMs > ends[count - 1]) ends[count - 1] = endMs;
                return;
            }
            // reservoir sample ~every 4th pixel for the palette
            for (int i = 0; i < argb.length; i += 4) {
                seen++;
                int c = argb[i] & 0xFFFFFF;
                if (sampleCount < sampleCap) {
                    samples[sampleCount++] = c;
                } else {
                    long r = (long) (rng.nextDouble() * seen);
                    if (r < sampleCap) samples[(int) r] = c;
                }
            }
            if (count == starts.length) {
                starts = Arrays.copyOf(starts, count * 2);
                ends = Arrays.copyOf(ends, count * 2);
            }
            starts[count] = startMs;
            ends[count] = endMs;
            count++;
            System.arraycopy(argb, 0, prev, 0, argb.length);
            byte[] row = new byte[stride];
            for (int i = 0, p = 0; i < argb.length; i++, p += 3) {
                int c = argb[i];
                row[p] = (byte) (c >> 16);
                row[p + 1] = (byte) (c >> 8);
                row[p + 2] = (byte) c;
            }
            pix.write(row);
        }

        public int frameCount() {
            return count;
        }

        /** Writes the meta sidecar and closes both files. */
        public void close() throws IOException {
            pix.close();
            DataOutputStream d = new DataOutputStream(new FileOutputStream(metaFile));
            try {
                d.writeInt(0x47465231); // "GFR1"
                d.writeInt(width);
                d.writeInt(height);
                d.writeInt(count);
                for (int i = 0; i < count; i++) {
                    d.writeLong(starts[i]);
                    d.writeLong(ends[i]);
                }
                d.writeInt(sampleCount);
                for (int i = 0; i < sampleCount; i++) {
                    d.writeInt(samples[i]);
                }
            } finally {
                d.close();
            }
        }

        public void abort() {
            try { pix.close(); } catch (IOException ignored) { }
            pixFile.delete();
            metaFile.delete();
        }
    }

    public static final class Reader implements Closeable {
        private final RandomAccessFile pix;
        private final int width, height, count;
        private final long[] starts, ends;
        private final int[] samples;
        private final long pixBase;
        private final File pixFile;

        public Reader(File base) throws IOException {
            File metaFile = new File(base.getPath() + ".meta");
            FileInputStream in = new FileInputStream(metaFile);
            java.io.DataInputStream d = new java.io.DataInputStream(in);
            try {
                if (d.readInt() != 0x47465231) throw new IOException("bad frame meta");
                width = d.readInt();
                height = d.readInt();
                count = d.readInt();
                starts = new long[count];
                ends = new long[count];
                for (int i = 0; i < count; i++) {
                    starts[i] = d.readLong();
                    ends[i] = d.readLong();
                }
                int sc = d.readInt();
                samples = new int[sc];
                for (int i = 0; i < sc; i++) samples[i] = d.readInt();
            } finally {
                d.close();
            }
            this.pixFile = new File(base.getPath() + ".pix");
            pix = new RandomAccessFile(pixFile, "r");
            pixBase = pix.getFilePointer();
        }

        public int width() { return width; }
        public int height() { return height; }
        public int count() { return count; }
        public int[] samples() { return samples; }
        public long startMs(int i) { return starts[i]; }
        public long endMs(int i) { return ends[i]; }

        /** Reads frame i (ARGB, alpha forced opaque) into buf. */
        public int[] read(int i, int[] buf) throws IOException {
            long off = pixBase + (long) i * width * height * 3;
            pix.seek(off);
            byte[] row = new byte[width * height * 3];
            pix.readFully(row);
            for (int p = 0, k = 0; k < buf.length; k++, p += 3) {
                buf[k] = 0xFF000000 | ((row[p] & 0xFF) << 16) | ((row[p + 1] & 0xFF) << 8) | (row[p + 2] & 0xFF);
            }
            return buf;
        }

        public void close() throws IOException {
            pix.close();
        }

        /** Deletes both underlying files. */
        public void delete() {
            pixFile.delete();
            new File(pixFile.getPath().substring(0, pixFile.getPath().length() - 4) + ".meta").delete();
        }
    }

    private FrameFile() {
    }
}
