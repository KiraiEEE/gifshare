package com.kiraieee.gifsave;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * Color quantization for GIF: median-cut palette over sampled pixels plus
 * nearest-color mapping (with optional Floyd-Steinberg dithering).
 */
public final class Quantizer {

    private Quantizer() {
    }

    /**
     * Median cut. samples are packed 0xRRGGBB values (any count), targetColors
     * must be a power of two (64/128/256). Returns exactly targetColors entries.
     */
    public static int[] buildPalette(int[] samples, int targetColors) {
        if (targetColors < 2) targetColors = 2;
        if (Integer.bitCount(targetColors) != 1) {
            targetColors = Integer.highestOneBit(targetColors);
        }
        int[] unique = dedupe(samples);
        int[] pal = new int[targetColors];
        if (unique.length <= targetColors) {
            System.arraycopy(unique, 0, pal, 0, unique.length);
            for (int i = unique.length; i < targetColors; i++) {
                pal[i] = unique.length > 0 ? unique[unique.length - 1] : 0;
            }
            return pal;
        }

        // median cut over index ranges
        int[] data = unique;
        int[] idx = new int[data.length];
        for (int i = 0; i < idx.length; i++) idx[i] = i;

        Box[] boxes = new Box[targetColors];
        int boxCount = 1;
        boxes[0] = new Box(idx, 0, idx.length, data);
        boxes[0].computeRange(data);

        while (boxCount < targetColors) {
            // pick the box with the largest channel range (ties -> more pixels)
            int pick = -1;
            long bestScore = -1;
            for (int i = 0; i < boxCount; i++) {
                Box b = boxes[i];
                if (b.hi - b.lo < 2) continue;
                long score = (long) b.maxRange * (b.hi - b.lo);
                if (score > bestScore) {
                    bestScore = score;
                    pick = i;
                }
            }
            if (pick < 0) break;
            Box b = boxes[pick];
            int ch = b.maxChannel;
            // sort the subrange by channel value using long keys
            int n = b.hi - b.lo;
            long[] keys = new long[n];
            for (int i = 0; i < n; i++) {
                int c = data[b.idxArr[b.lo + i]];
                int v = (c >> ((2 - ch) * 8)) & 0xFF;
                keys[i] = ((long) v << 32) | i;
            }
            Arrays.sort(keys);
            int mid = n / 2;
            int[] left = new int[mid];
            int[] right = new int[n - mid];
            for (int i = 0; i < mid; i++) left[i] = b.idxArr[b.lo + (int) (keys[i] & 0xFFFFFFFFL)];
            for (int i = mid; i < n; i++) right[i - mid] = b.idxArr[b.lo + (int) (keys[i] & 0xFFFFFFFFL)];

            Box nb = boxes[boxCount];
            if (nb == null) {
                nb = new Box(null, 0, 0, data);
                boxes[boxCount] = nb;
            }
            b.init(left, data);
            nb.init(right, data);
            b.computeRange(data);
            nb.computeRange(data);
            boxCount++;
        }

        for (int i = 0; i < boxCount; i++) {
            pal[i] = boxes[i].mean(data);
        }
        for (int i = boxCount; i < targetColors; i++) {
            pal[i] = pal[boxCount - 1];
        }
        return pal;
    }

    private static int[] dedupe(int[] samples) {
        Map<Integer, Boolean> seen = new HashMap<>();
        int[] tmp = new int[samples.length];
        int n = 0;
        for (int s : samples) {
            int c = s & 0xFFFFFF;
            if (seen.put(c, Boolean.TRUE) == null) {
                tmp[n++] = c;
            }
        }
        return Arrays.copyOf(tmp, n);
    }

    private static final class Box {
        int[] idxArr;
        int lo, hi;
        int maxRange, maxChannel;

        Box(int[] idxArr, int lo, int hi, int[] data) {
            init(idxArr == null ? new int[0] : Arrays.copyOfRange(idxArr, lo, hi), data);
        }

        void init(int[] members, int[] data) {
            idxArr = members;
            lo = 0;
            hi = members.length;
        }

        void computeRange(int[] data) {
            int minR = 255, maxR = 0, minG = 255, maxG = 0, minB = 255, maxB = 0;
            for (int i = lo; i < hi; i++) {
                int c = data[idxArr[i]];
                int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
                if (r < minR) minR = r;
                if (r > maxR) maxR = r;
                if (g < minG) minG = g;
                if (g > maxG) maxG = g;
                if (b < minB) minB = b;
                if (b > maxB) maxB = b;
            }
            int rR = maxR - minR, rG = maxG - minG, rB = maxB - minB;
            if (rR >= rG && rR >= rB) {
                maxChannel = 0; maxRange = rR;
            } else if (rG >= rB) {
                maxChannel = 1; maxRange = rG;
            } else {
                maxChannel = 2; maxRange = rB;
            }
        }

        int mean(int[] data) {
            long r = 0, g = 0, b = 0;
            int n = hi - lo;
            if (n <= 0) return 0;
            for (int i = lo; i < hi; i++) {
                int c = data[idxArr[i]];
                r += (c >> 16) & 0xFF;
                g += (c >> 8) & 0xFF;
                b += c & 0xFF;
            }
            return ((int) (r / n) << 16) | ((int) (g / n) << 8) | (int) (b / n);
        }
    }

    // ------------------------------------------------------------------
    // mapping
    // ------------------------------------------------------------------

    /** Nearest-color mapper with a 16-bit direct cache. */
    public static final class Mapper {
        private final int[] palette;
        private final int[] cache; // keyed by rgb565, -1 = empty

        public Mapper(int[] palette) {
            this.palette = palette;
            this.cache = new int[1 << 16];
            Arrays.fill(cache, -1);
        }

        public int index(int rgb) {
            int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
            int key = ((r >> 3) << 10) | ((g >> 3) << 5) | (b >> 3);
            int hit = cache[key];
            if (hit >= 0) {
                return hit;
            }
            int best = 0, bestDist = Integer.MAX_VALUE;
            for (int j = 0; j < palette.length; j++) {
                int p = palette[j];
                int dr = r - ((p >> 16) & 0xFF);
                int dg = g - ((p >> 8) & 0xFF);
                int db = b - (p & 0xFF);
                int dist = dr * dr + dg * dg + db * db;
                if (dist < bestDist) {
                    bestDist = dist;
                    best = j;
                    if (dist == 0) break;
                }
            }
            cache[key] = best;
            return best;
        }
    }

    /**
     * Maps ARGB pixels to palette indices. When dither is on, applies
     * Floyd-Steinberg error diffusion (in-place visual result, returns indices).
     */
    public static int[] map(int[] pixels, int width, int height, int[] palette, boolean dither) {
        Mapper m = new Mapper(palette);
        int[] out = new int[pixels.length];
        if (!dither) {
            for (int i = 0; i < pixels.length; i++) {
                out[i] = m.index(pixels[i]);
            }
            return out;
        }
        // error buffers: current + next row, RGB as floats, 2 guard columns
        int stride = width + 2;
        float[] curR = new float[stride], curG = new float[stride], curB = new float[stride];
        float[] nextR = new float[stride], nextG = new float[stride], nextB = new float[stride];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int i = y * width + x;
                int c = pixels[i];
                int px = x + 1;
                float fr = ((c >> 16) & 0xFF) + curR[px];
                float fg = ((c >> 8) & 0xFF) + curG[px];
                float fb = (c & 0xFF) + curB[px];
                fr = fr < 0 ? 0 : (fr > 255 ? 255 : fr);
                fg = fg < 0 ? 0 : (fg > 255 ? 255 : fg);
                fb = fb < 0 ? 0 : (fb > 255 ? 255 : fb);
                int q = ((int) fr << 16) | ((int) fg << 8) | (int) fb;
                int idx = m.index(q);
                out[i] = idx;
                int p = palette[idx];
                float er = fr - ((p >> 16) & 0xFF);
                float eg = fg - ((p >> 8) & 0xFF);
                float eb = fb - (p & 0xFF);
                curR[px + 1] += er * 7f / 16f;
                curG[px + 1] += eg * 7f / 16f;
                curB[px + 1] += eb * 7f / 16f;
                nextR[px - 1] += er * 3f / 16f;
                nextG[px - 1] += eg * 3f / 16f;
                nextB[px - 1] += eb * 3f / 16f;
                nextR[px] += er * 5f / 16f;
                nextG[px] += eg * 5f / 16f;
                nextB[px] += eb * 5f / 16f;
                nextR[px + 1] += er * 1f / 16f;
                nextG[px + 1] += eg * 1f / 16f;
                nextB[px + 1] += eb * 1f / 16f;
            }
            float[] t;
            t = curR; curR = nextR; nextR = t;
            t = curG; curG = nextG; nextG = t;
            t = curB; curB = nextB; nextB = t;
            Arrays.fill(nextR, 0f);
            Arrays.fill(nextG, 0f);
            Arrays.fill(nextB, 0f);
        }
        return out;
    }
}
