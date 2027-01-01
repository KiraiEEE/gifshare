package com.kiraieee.gifsave;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Minimal streaming GIF89a encoder (pure Java).
 *
 * - global color table (power of two, 4..256 entries)
 * - per-frame delay in centiseconds, disposal = do-not-restore
 * - Netscape infinite loop extension
 * - standard GIF LZW (ported from Nayuki's GifLzwCompressor)
 */
public final class GifEncoder {

    /** A single frame: raw ARGB pixel data plus its dimensions. */
    public static final class Frame {
        public final int[] pixels;
        public final int width;
        public final int height;

        public Frame(int[] pixels, int width, int height) {
            this.pixels = pixels;
            this.width = width;
            this.height = height;
        }
    }

    private GifEncoder() {
    }

    /** Streaming writer: begin() -> addFrame()* -> end(). */
    public static final class Writer {
        private final OutputStream os;
        private final int width;
        private final int height;
        private final int[] palette;
        private final int tableBits;
        private final int minCodeSize;
        private boolean headerDone;

        public Writer(OutputStream os, int width, int height, int[] palette) {
            if (width <= 0 || height <= 0 || palette == null || palette.length < 2) {
                throw new IllegalArgumentException("bad writer args");
            }
            int bits = 1;
            while ((1 << bits) < palette.length && bits < 8) bits++;
            if ((1 << bits) != palette.length) {
                throw new IllegalArgumentException("palette must be a power of two");
            }
            this.os = os;
            this.width = width;
            this.height = height;
            this.palette = palette;
            this.tableBits = bits;
            this.minCodeSize = Math.max(2, bits);
        }

        /** Writes the file header, global color table and the loop extension. */
        public void begin() throws IOException {
            if (headerDone) return;
            headerDone = true;
            os.write("GIF89a".getBytes(StandardCharsets.US_ASCII));
            writeShort(width);
            writeShort(height);
            // GCT flag | color resolution 7 | size = tableBits-1
            os.write(0x80 | 0x70 | (tableBits - 1));
            os.write(0x00); // background index
            os.write(0x00); // aspect
            for (int i = 0; i < (1 << tableBits); i++) {
                int c = i < palette.length ? palette[i] : 0;
                os.write((c >> 16) & 0xFF);
                os.write((c >> 8) & 0xFF);
                os.write(c & 0xFF);
            }
            // NETSCAPE2.0: loop forever
            os.write(0x21);
            os.write(0xFF);
            os.write(0x0B);
            os.write("NETSCAPE2.0".getBytes(StandardCharsets.US_ASCII));
            os.write(0x03);
            os.write(0x01);
            os.write(0x00);
            os.write(0x00);
            os.write(0x00);
        }

        /**
         * Appends one frame. indices must contain width*height palette indices.
         * delayCs is the display time in centiseconds (1/100 s), clamped to [1, 65535].
         */
        public void addFrame(int[] indices, int delayCs) throws IOException {
            if (!headerDone) begin();
            if (indices.length != width * height) {
                throw new IllegalArgumentException("frame size mismatch");
            }
            if (delayCs < 1) delayCs = 1;
            if (delayCs > 65535) delayCs = 65535;
            // Graphic Control Extension: disposal = 1 (leave as-is), no transparency
            os.write(0x21);
            os.write(0xF9);
            os.write(0x04);
            os.write(0x04);
            os.write(delayCs & 0xFF);
            os.write((delayCs >> 8) & 0xFF);
            os.write(0x00);
            os.write(0x00);
            // Image Descriptor
            os.write(0x2C);
            writeShort(0);
            writeShort(0);
            writeShort(width);
            writeShort(height);
            os.write(0x00); // no local color table
            // image data
            os.write(minCodeSize);
            byte[] lzw = lzwEncode(indices, minCodeSize);
            int pos = 0;
            while (pos < lzw.length) {
                int len = Math.min(255, lzw.length - pos);
                os.write(len);
                os.write(lzw, pos, len);
                pos += len;
            }
            os.write(0); // block terminator
        }

        public void end() throws IOException {
            if (!headerDone) begin();
            os.write(0x3B); // trailer
            os.flush();
        }

        private void writeShort(int v) throws IOException {
            os.write(v & 0xFF);
            os.write((v >> 8) & 0xFF);
        }
    }

    /**
     * Convenience: encode a list of ARGB frames with a uniform frame rate.
     * Palette is built from all frames (median cut, 256 colors).
     */
    public static void write(File out, List<Frame> frames, int fps) throws IOException {
        if (frames == null || frames.isEmpty()) {
            throw new IllegalArgumentException("no frames");
        }
        int w = frames.get(0).width;
        int h = frames.get(0).height;
        // sample pixels across all frames for the palette
        int stride = Math.max(1, (w * h) / 4096);
        int total = 0;
        for (Frame f : frames) total += (f.pixels.length + stride - 1) / stride;
        int[] samples = new int[total];
        int si = 0;
        for (Frame f : frames) {
            for (int i = 0; i < f.pixels.length; i += stride) {
                samples[si++] = f.pixels[i];
            }
        }
        int[] palette = Quantizer.buildPalette(samples, 256);
        Quantizer.Mapper mapper = new Quantizer.Mapper(palette);
        int delay = Math.max(1, Math.round(100f / Math.max(1, fps)));

        OutputStream fo = new BufferedOutputStream(new FileOutputStream(out));
        try {
            Writer wr = new Writer(fo, w, h, palette);
            wr.begin();
            for (Frame f : frames) {
                int[] idx = new int[f.pixels.length];
                for (int i = 0; i < f.pixels.length; i++) {
                    idx[i] = mapper.index(f.pixels[i]);
                }
                wr.addFrame(idx, delay);
            }
            wr.end();
        } finally {
            fo.close();
        }
    }

    // ------------------------------------------------------------------
    // LZW compression (GIF dialect), ported from Nayuki's GifLzwCompressor.
    // ------------------------------------------------------------------

    static byte[] lzwEncode(int[] indices, int minCodeSize) throws IOException {
        byte[] bytes = new byte[indices.length];
        for (int i = 0; i < indices.length; i++) {
            bytes[i] = (byte) indices[i];
        }
        DictionaryEncoder enc = new DictionaryEncoder(minCodeSize, -1);
        ByteBitOutputStream out = new ByteBitOutputStream();
        int i = 0;
        while (i < bytes.length) {
            i += enc.encodeNext(bytes, i, out);
        }
        // End of block: write the stop code with the current code width
        out.writeBits((1 << minCodeSize) + 1, enc.codeSize);
        return out.detach();
    }

    /** Bit sink that packs bits into bytes (little endian). */
    private static final class ByteBitOutputStream {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private int bitBuffer;
        private int bitBufferLen;

        void writeBits(int value, int width) throws IOException {
            if (width < 0 || width > 24 || (value >>> width) != 0) {
                throw new IllegalArgumentException();
            }
            bitBuffer |= value << bitBufferLen;
            bitBufferLen += width;
            while (bitBufferLen >= 8) {
                out.write(bitBuffer & 0xFF);
                bitBuffer >>>= 8;
                bitBufferLen -= 8;
            }
        }

        byte[] detach() throws IOException {
            if (bitBufferLen > 0) {
                out.write(bitBuffer);
            }
            return out.toByteArray();
        }
    }

    private static final class DictionaryEncoder {
        private static final int MAX_DICT_SIZE = 4096;

        private final int initCodeBits;
        private final int alphabetSize;
        private final int dictClear;
        private TrieNode root;
        private int size;
        public int codeSize;

        DictionaryEncoder(int codeSize, int dictClear) {
            if (codeSize < 2 || codeSize > 8) {
                throw new IllegalArgumentException();
            }
            initCodeBits = codeSize;
            alphabetSize = 1 << codeSize;
            this.dictClear = (dictClear == -1) ? (MAX_DICT_SIZE + 1) : dictClear;
            root = new TrieNode(-1, alphabetSize);
            for (int i = 0; i < root.children.length; i++) {
                root.children[i] = new TrieNode(i, alphabetSize);
            }
            clearDictionary();
        }

        int encodeNext(byte[] data, int start, ByteBitOutputStream out) throws IOException {
            TrieNode node = root;
            int i;
            for (i = start; i < data.length; i++) {
                TrieNode next = node.children[data[i] & 0xFF];
                if (next == null) {
                    break;
                }
                node = next;
            }
            if (node == root) {
                throw new IllegalArgumentException("Byte value out of range");
            }
            out.writeBits(node.symbol, codeSize);
            if (size < MAX_DICT_SIZE) {
                if (i < data.length) {
                    node.children[data[i] & 0xFF] = new TrieNode(size, alphabetSize);
                }
                if ((size & (size - 1)) == 0) { // is a power of 2
                    codeSize++;
                }
                size++;
                if (size >= dictClear) {
                    out.writeBits(1 << initCodeBits, codeSize); // clear code
                    clearDictionary();
                }
            }
            return i - start;
        }

        private void clearDictionary() {
            for (TrieNode child : root.children) {
                java.util.Arrays.fill(child.children, null);
            }
            size = alphabetSize + 2;
            codeSize = initCodeBits + 1;
        }
    }

    private static final class TrieNode {
        public final int symbol;
        public TrieNode[] children;

        TrieNode(int sym, int alphaSz) {
            symbol = sym;
            children = new TrieNode[alphaSz];
        }
    }
}
