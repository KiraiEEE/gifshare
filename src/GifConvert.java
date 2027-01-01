package com.kiraieee.gifsave;

import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;

/**
 * Turns a downloaded media file into a GIF.
 *  - real GIF file  -> copied through untouched
 *  - static image   -> single-frame GIF
 *  - video / gif-tweet mp4 -> frames extracted, then GifPipeline encodes
 */
public final class GifConvert {

    public static final class Result {
        public final String kind; // "gif" | "image" | "video"
        public final int width, height, frames;
        public final long durationMs, bytes;
        public final int attempts;

        Result(String kind, int width, int height, int frames, long durationMs, long bytes, int attempts) {
            this.kind = kind;
            this.width = width;
            this.height = height;
            this.frames = frames;
            this.durationMs = durationMs;
            this.bytes = bytes;
            this.attempts = attempts;
        }
    }

    private GifConvert() {
    }

    public static Result convert(File src, File out, Options o, GifPipeline.Progress p) throws Exception {
        byte[] head = new byte[12];
        int hn = readHead(src, head);
        if (hn >= 6 && head[0] == 'G' && head[1] == 'I' && head[2] == 'F' && head[3] == '8') {
            copy(src, out);
            int w = (head[6] & 0xFF) | ((head[7] & 0xFF) << 8);
            int h = (head[8] & 0xFF) | ((head[9] & 0xFF) << 8);
            return new Result("gif", w, h, -1, 0, out.length(), 0);
        }

        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(src.getAbsolutePath());
            String mime = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE);
            if (mime != null && mime.startsWith("image/")) {
                return fromBitmap(r.getFrameAtTime(0), out, o, p);
            }
            return fromVideo(r, src, out, o, p);
        } finally {
            try { r.release(); } catch (Throwable ignored) { }
        }
    }

    // ------------------------------------------------------------------
    // video path
    // ------------------------------------------------------------------

    private static Result fromVideo(MediaMetadataRetriever r, File src, File out,
                                    Options o, GifPipeline.Progress p) throws Exception {
        if (p != null) p.onPhase("Reading video", -1);

        int metaW = getInt(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
        int metaH = getInt(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
        int rot = getInt(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION));
        rot = ((rot % 360) + 360) % 360;
        long durMs = getLong(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
        if (durMs <= 0) durMs = extractorDuration(src);
        if (durMs <= 0) {
            SeqDecoder t = SeqDecoder.open(src);
            if (t != null) { durMs = t.fragDurationMs(); t.close(); }
        }
        if (durMs <= 0) durMs = probeDuration(r);
        boolean durGuessed = false;
        if (durMs <= 0) {
            // metadata missing (fragmented mp4 / gif-mp4): assume the cap and
            // stop at the first run of undecodable frames
            durMs = (o.maxDurationSec > 0 ? o.maxDurationSec : 30) * 1000L;
            durGuessed = true;
        }
        if (o.maxDurationSec > 0 && durMs > o.maxDurationSec * 1000L) {
            durMs = o.maxDurationSec * 1000L;
        }

        // first frame tells real (possibly rotated) dimensions
        // Prefer the sequential MediaCodec decoder (fast, exact timestamps);
        // fall back to per-frame seeking if it can't handle the file.
        SeqDecoder sd = SeqDecoder.open(src);
        Bitmap first = null;
        if (sd != null) {
            first = sd.frameAt(0);
            int srot = sd.rotation;
            sd.close();
            sd = first == null ? null : SeqDecoder.open(src);
            if (sd == null) first = null;
            else if (rot == 0) rot = ((srot % 360) + 360) % 360;
        }
        if (first == null) {
            first = r.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST);
            if (first == null) first = r.getFrameAtTime(0);
        }
        if (first == null) throw new IOException("cannot decode video");
        int sw = first.getWidth(), sh = first.getHeight();
        boolean frameRaw = sd != null || (metaW <= 0 || (sw == metaW && sh == metaH));
        boolean doRotate = rot != 0 && (rot == 180 || (frameRaw && (rot == 90 || rot == 270)));
        if (doRotate && (rot == 90 || rot == 270)) {
            int t = sw; sw = sh; sh = t;
        }
        first.recycle();

        // target size: never upscale
        int tw = o.width > 0 ? Math.min(o.width, sw) : Math.min(sw, 1280);
        int th = Math.max(1, (int) ((long) sh * tw / sw));

        int fps = Math.max(1, o.fps);
        int n = Math.max(1, (int) Math.round(durMs * fps / 1000.0));
        if (n > 1800) n = 1800;

        File base = new File(src.getPath() + ".frames");
        FrameFile.Writer fw = new FrameFile.Writer(base, tw, th);
        boolean ok = false;
        try {
            int[] pix = new int[tw * th];
            if (sd != null) {
                // Native decode: keep every source frame with its real timestamp
                // (dropping only if the source is faster than the fps option), so
                // playback speed matches the original exactly.
                long minGapUs = (long) (1000000.0 / fps * 0.85);
                sd.targetMin = Math.min(tw, th);
                int[] pend = new int[tw * th];
                long pendStart = -1, lastKeptUs = Long.MIN_VALUE;
                long capUs = durMs * 1000L;
                Bitmap b;
                while ((b = sd.frameAtUs(lastKeptUs == Long.MIN_VALUE ? -1 : lastKeptUs + minGapUs)) != null) {
                    long ptsUs = sd.lastPtsUs;
                    if (ptsUs >= capUs) { b.recycle(); break; }
                    if (lastKeptUs != Long.MIN_VALUE && ptsUs - lastKeptUs < minGapUs) { b.recycle(); continue; }
                    b = prep(b, doRotate, rot, tw, th);
                    if (pendStart >= 0) fw.add(pend, pendStart, Math.max(pendStart + 1, ptsUs / 1000L));
                    b.getPixels(pend, 0, tw, 0, 0, tw, th);
                    b.recycle();
                    pendStart = ptsUs / 1000L;
                    lastKeptUs = ptsUs;
                    if (p != null) p.onPhase("Extracting frames", (int) Math.min(99, 100L * ptsUs / capUs));
                }
                if (pendStart >= 0) fw.add(pend, pendStart, Math.max(pendStart + 1, durMs));
            } else {
            int misses = 0;
            for (int i = 0; i < n; i++) {
                long t = (long) (i * 1000.0 / fps);
                if (t >= durMs) break;
                Bitmap b = r.getFrameAtTime(t * 1000, MediaMetadataRetriever.OPTION_CLOSEST);
                if (b == null) b = r.getFrameAtTime(t * 1000);
                if (b == null) {
                    if (i == 0) throw new IOException("cannot decode video frames");
                    if (++misses >= 3 && (durGuessed || misses >= 8)) break;
                    continue;
                }
                misses = 0;
                b = prep(b, doRotate, rot, tw, th);
                b.getPixels(pix, 0, tw, 0, 0, tw, th);
                long end = Math.min(durMs, t + (long) (1000.0 / fps));
                fw.add(pix, t, Math.max(t + 1, end));
                b.recycle();
                if (p != null && (i & 7) == 0) {
                    p.onPhase("Extracting frames", (int) (100L * t / durMs));
                }
            }
            }
            if (fw.frameCount() == 0) throw new IOException("no decodable frames");
            fw.close();
            ok = true;
        } finally {
            if (!ok) fw.abort();
            if (sd != null) sd.close();
        }

        FrameFile.Reader fr = null;
        try {
            fr = new FrameFile.Reader(base);
            GifPipeline.Result pr = GifPipeline.encode(fr, o, out, p);
            return new Result("video", pr.width, pr.height, pr.frames, pr.durationMs,
                    out.length(), pr.attempts);
        } finally {
            if (fr != null) try { fr.close(); } catch (IOException ignored) { }
            new File(base.getPath() + ".pix").delete();
            new File(base.getPath() + ".meta").delete();
        }
    }

    /** Rotate (if needed) and scale a decoded frame to the target size. */
    private static Bitmap prep(Bitmap b, boolean doRotate, int rot, int tw, int th) {
        if (doRotate) {
            Matrix m = new Matrix();
            m.postRotate(rot == 180 ? 180 : rot);
            Bitmap rb = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
            b.recycle();
            b = rb;
        }
        if (b.getWidth() != tw || b.getHeight() != th) {
            Bitmap s = Bitmap.createScaledBitmap(b, tw, th, true);
            if (s != b) b.recycle();
            b = s;
        }
        return b;
    }

    /** Static image -> one-frame GIF via the same pipeline. */
    private static Result fromBitmap(Bitmap b, File out, Options o, GifPipeline.Progress p) throws Exception {
        if (b == null) throw new IOException("cannot decode image");
        try {
            int sw = b.getWidth(), sh = b.getHeight();
            int tw = o.width > 0 ? Math.min(o.width, sw) : Math.min(sw, 1280);
            int th = Math.max(1, (int) ((long) sh * tw / sw));
            Bitmap s = (tw != sw) ? Bitmap.createScaledBitmap(b, tw, th, true) : b;
            int[] pix = new int[tw * th];
            s.getPixels(pix, 0, tw, 0, 0, tw, th);
            if (s != b) s.recycle();

            File base = new File(out.getPath() + ".frames");
            FrameFile.Writer fw = new FrameFile.Writer(base, tw, th);
            fw.add(pix, 0, 100);
            fw.close();
            FrameFile.Reader fr = new FrameFile.Reader(base);
            try {
                GifPipeline.Result pr = GifPipeline.encode(fr, o, out, p);
                return new Result("image", pr.width, pr.height, 1, 0, out.length(), pr.attempts);
            } finally {
                fr.close();
                new File(base.getPath() + ".pix").delete();
                new File(base.getPath() + ".meta").delete();
            }
        } finally {
            b.recycle();
        }
    }

    private static long extractorDuration(File f) {
        MediaExtractor ex = new MediaExtractor();
        try {
            ex.setDataSource(f.getAbsolutePath());
            long best = 0;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat mf = ex.getTrackFormat(i);
                if (mf.containsKey(MediaFormat.KEY_DURATION)) {
                    best = Math.max(best, mf.getLong(MediaFormat.KEY_DURATION) / 1000L);
                }
            }
            return best;
        } catch (Throwable t) {
            return 0;
        } finally {
            try { ex.release(); } catch (Throwable ignored) { }
        }
    }

    /** When duration metadata is missing, probe forward until frames run out. */
    private static long probeDuration(MediaMetadataRetriever r) {
        long last = 0;
        for (long t = 0; t <= 120_000; t += 1000) {
            Bitmap b = r.getFrameAtTime(t * 1000, MediaMetadataRetriever.OPTION_CLOSEST);
            if (b == null) break;
            b.recycle();
            last = t + 1000;
        }
        return last;
    }

    // ------------------------------------------------------------------

    private static int readHead(File f, byte[] buf) {
        try {
            FileInputStream in = new FileInputStream(f);
            try {
                int off = 0;
                while (off < buf.length) {
                    int n = in.read(buf, off, buf.length - off);
                    if (n <= 0) break;
                    off += n;
                }
                return off;
            } finally {
                in.close();
            }
        } catch (IOException e) {
            return 0;
        }
    }

    private static int getInt(String s) {
        if (s == null) return 0;
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private static long getLong(String s) {
        if (s == null) return 0;
        try {
            return Long.parseLong(s.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    static void copy(File src, File dst) throws IOException {
        FileInputStream in = new FileInputStream(src);
        try {
            OutputStream out = new FileOutputStream(dst);
            try {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            } finally {
                out.close();
            }
        } finally {
            in.close();
        }
    }
}
