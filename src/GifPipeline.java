package com.kiraieee.gifsave;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;

/**
 * Turns a FrameFile into an optimized GIF: median-cut palette from sampled
 * pixels, frame-rate/width auto-shrink until the size budget is met,
 * duplicate-aware timing, optional dithering.
 */
public final class GifPipeline {

    public interface Progress {
        /** percent: 0..100, or -1 for indeterminate. */
        void onPhase(String phase, int percent);
    }

    public static final class Result {
        public final int width, height, frames;
        public final long durationMs, bytes;
        public final int attempts;

        Result(int width, int height, int frames, long durationMs, long bytes, int attempts) {
            this.width = width;
            this.height = height;
            this.frames = frames;
            this.durationMs = durationMs;
            this.bytes = bytes;
            this.attempts = attempts;
        }
    }

    private GifPipeline() {
    }

    public static Result encode(FrameFile.Reader fr, Options o, File out, Progress p) throws IOException {
        int[] palette = Quantizer.buildPalette(fr.samples(), o.colors);
        int fps = Math.max(1, o.fps);
        int tw = fr.width();
        int attempts = 0;
        long bytes;

        while (true) {
            attempts++;
            boolean last = (fps <= 8 && tw <= 240) || attempts >= 10;
            bytes = encodeOnce(fr, palette, fps, tw, out, o, p, attempts,
                    last ? Long.MAX_VALUE : o.maxBytes);
            if (bytes <= o.maxBytes || last) break;
            // shrink and retry
            if (fps > 8) {
                fps = Math.max(8, fps * 7 / 10);
            } else {
                tw = Math.max(240, tw * 3 / 4);
            }
        }

        long dur = fr.count() > 0 ? fr.endMs(fr.count() - 1) : 0;
        return new Result(tw, (int) Math.max(1, (long) fr.height() * tw / fr.width()),
                fr.count(), dur, bytes, attempts);
    }

    private static long encodeOnce(FrameFile.Reader fr, int[] palette, int fps, int tw,
                                   File out, Options o, Progress p, int attempt,
                                   long budget) throws IOException {
        int fw = fr.width(), fh = fr.height();
        int dw = tw;
        int dh = Math.max(1, (int) ((long) fh * tw / fw));
        boolean scale = (dw != fw || dh != fh);

        OutputStream os = new BufferedOutputStream(new FileOutputStream(out), 64 * 1024);
        CountingStream cs = new CountingStream(os);
        GifEncoder.Writer wr = new GifEncoder.Writer(cs, dw, dh, palette);
        wr.begin();

        int[] buf = new int[fw * fh];
        int[] cur = buf;
        long minGap = 1000L / fps;
        long lastKept = Long.MIN_VALUE;
        long lastQuant = -1;
        long durTotal = fr.count() > 0 ? fr.endMs(fr.count() - 1) : 0;
        boolean aborted = false;

        for (int i = 0; i < fr.count(); i++) {
            long st = fr.startMs(i);
            if (i > 0 && st - lastKept < minGap) continue;
            lastKept = st;
            fr.read(i, buf);
            if (scale) {
                cur = scaleBox(buf, fw, fh, dw, dh);
            } else {
                cur = buf;
            }
            // delay = time until the next *kept* frame (or end), quantized to 10ms
            long nextT;
            int nextIdx = nextKept(fr, i, minGap);
            nextT = nextIdx >= 0 ? fr.startMs(nextIdx) : fr.endMs(i);
            long q0 = Math.round((lastQuant < 0 ? st : lastQuant) / 10.0);
            long q1 = Math.round(nextT / 10.0);
            int delayCs = (int) Math.max(2, Math.min(6550, q1 - q0));
            lastQuant = nextT;

            int[] idx = Quantizer.map(cur, dw, dh, palette, o.dither);
            wr.addFrame(idx, delayCs);

            if (p != null && (i & 15) == 0) {
                int pct = (int) (100L * i / Math.max(1, fr.count()));
                p.onPhase(attempt > 1 ? "Shrinking to fit (" + attempt + ")" : "Encoding GIF", pct);
            }
            if (budget < Long.MAX_VALUE - 65536 && cs.count > budget + 64 * 1024) {
                aborted = true; // no chance of fitting, bail early
                break;
            }
        }
        if (!aborted) wr.end();
        cs.close(); // flushes + closes underlying
        if (aborted) {
            out.delete();
            return cs.count; // still over budget
        }
        if (p != null) p.onPhase("Encoding GIF", 100);
        return out.length();
    }

    /** Index of the next frame that would be kept at this fps, or -1. */
    private static int nextKept(FrameFile.Reader fr, int from, long minGap) {
        long lastKept = fr.startMs(from);
        for (int j = from + 1; j < fr.count(); j++) {
            if (fr.startMs(j) - lastKept >= minGap) return j;
        }
        return -1;
    }

    /** Box-filter downscale of ARGB (good quality for integer-ish ratios). */
    static int[] scaleBox(int[] src, int sw, int sh, int dw, int dh) {
        int[] dst = new int[dw * dh];
        float xr = (float) sw / dw, yr = (float) sh / dh;
        for (int y = 0; y < dh; y++) {
            int y0 = (int) (y * yr), y1 = Math.min(sh, Math.max(y0 + 1, (int) Math.ceil((y + 1) * yr)));
            for (int x = 0; x < dw; x++) {
                int x0 = (int) (x * xr), x1 = Math.min(sw, Math.max(x0 + 1, (int) Math.ceil((x + 1) * xr)));
                long r = 0, g = 0, b = 0;
                int n = 0;
                for (int sy = y0; sy < y1; sy++) {
                    int row = sy * sw;
                    for (int sx = x0; sx < x1; sx++) {
                        int c = src[row + sx];
                        r += (c >> 16) & 0xFF;
                        g += (c >> 8) & 0xFF;
                        b += c & 0xFF;
                        n++;
                    }
                }
                if (n == 0) n = 1;
                dst[y * dw + x] = 0xFF000000 | ((int) (r / n) << 16) | ((int) (g / n) << 8) | (int) (b / n);
            }
        }
        return dst;
    }

    private static final class CountingStream extends OutputStream {
        final OutputStream delegate;
        long count;

        CountingStream(OutputStream delegate) {
            this.delegate = delegate;
        }

        @Override public void write(int b) throws IOException {
            delegate.write(b);
            count++;
        }

        @Override public void write(byte[] b, int off, int len) throws IOException {
            delegate.write(b, off, len);
            count += len;
        }

        @Override public void flush() throws IOException {
            delegate.flush();
        }

        @Override public void close() throws IOException {
            delegate.close();
        }
    }
}
