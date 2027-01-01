package com.kiraieee.gifsave;

import android.graphics.Bitmap;
import android.graphics.Rect;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.io.File;
import java.nio.ByteBuffer;

/**
 * Fallback sequential video decoder (MediaExtractor + MediaCodec) for files
 * MediaMetadataRetriever cannot seek/decode. Frames must be requested with
 * non-decreasing timestamps. Returns unrotated frames.
 */
final class SeqDecoder {
    private final MediaExtractor ex;   // null when reading a fragmented mp4 ourselves
    private final FragMp4 frag;
    private int fragIdx;
    private final MediaCodec codec;
    private final MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
    private boolean inEos, outEos;
    final int rotation;
    long lastPtsUs;
    /** Smaller side we need in the output; lets us subsample big frames cheaply. */
    int targetMin;

    private SeqDecoder(MediaExtractor ex, FragMp4 frag, MediaCodec codec, int rotation) {
        this.ex = ex;
        this.frag = frag;
        this.codec = codec;
        this.rotation = rotation;
    }

    static SeqDecoder open(File f) {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec codec = null;
        try {
            ex.setDataSource(f.getAbsolutePath());
            int track = -1;
            MediaFormat fmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat m = ex.getTrackFormat(i);
                String mime = m.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/")) {
                    track = i;
                    fmt = m;
                    break;
                }
            }
            if (track < 0) throw new IllegalStateException("no video track");
            ex.selectTrack(track);
            int rot = fmt.containsKey(MediaFormat.KEY_ROTATION) ? fmt.getInteger(MediaFormat.KEY_ROTATION) : 0;
            fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME));
            codec.configure(fmt, null, null, 0);
            codec.start();
            return new SeqDecoder(ex, null, codec, rot);
        } catch (Throwable t) {
            try { if (codec != null) codec.release(); } catch (Throwable ignored) { }
            try { ex.release(); } catch (Throwable ignored) { }
            return openFrag(f);
        }
    }

    private static SeqDecoder openFrag(File f) {
        FragMp4 m = FragMp4.parse(f);
        if (m == null) return null;
        MediaCodec codec = null;
        try {
            MediaFormat fmt = MediaFormat.createVideoFormat("video/avc", m.width, m.height);
            byte[] sc = {0, 0, 0, 1};
            fmt.setByteBuffer("csd-0", ByteBuffer.wrap(concat(sc, m.sps)));
            fmt.setByteBuffer("csd-1", ByteBuffer.wrap(concat(sc, m.pps)));
            codec = MediaCodec.createDecoderByType("video/avc");
            codec.configure(fmt, null, null, 0);
            codec.start();
            return new SeqDecoder(null, m, codec, 0);
        } catch (Throwable t) {
            try { if (codec != null) codec.release(); } catch (Throwable ignored) { }
            return null;
        }
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] r = new byte[a.length + b.length];
        System.arraycopy(a, 0, r, 0, a.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    /** Length in ms for fragmented files (0 if not one). */
    long fragDurationMs() {
        return frag == null ? 0 : frag.durationUs / 1000L;
    }

    /** Copies the next fragmented-mp4 sample into the codec as Annex-B. */
    private boolean feedFrag(int ii) {
        if (fragIdx >= frag.samples.size()) {
            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            return true;
        }
        long[] sm = frag.samples.get(fragIdx++);
        ByteBuffer b = codec.getInputBuffer(ii);
        b.clear();
        int p = (int) sm[0], end = (int) (sm[0] + sm[1]);
        while (p + frag.nalLen <= end) {
            int len = 0;
            for (int k = 0; k < frag.nalLen; k++) len = (len << 8) | (frag.data[p + k] & 0xFF);
            p += frag.nalLen;
            if (len <= 0 || p + len > end) break;
            b.put((byte) 0).put((byte) 0).put((byte) 0).put((byte) 1);
            b.put(frag.data, p, len);
            p += len;
        }
        codec.queueInputBuffer(ii, 0, b.position(), sm[2], 0);
        return false;
    }

    /** First decoded frame with pts >= tMs, or null at end of stream. */
    Bitmap frameAt(long tMs) {
        return frameAtUs(tMs * 1000L);
    }

    /** Same, in microseconds. Earlier frames are decoded but never converted (cheap). */
    Bitmap frameAtUs(long tUs) {
        int idle = 0;
        while (!outEos) {
            if (!inEos) {
                int ii = codec.dequeueInputBuffer(0);
                if (ii >= 0 && frag != null) {
                    inEos = feedFrag(ii);
                } else if (ii >= 0) {
                    ByteBuffer b = codec.getInputBuffer(ii);
                    int n = ex.readSampleData(b, 0);
                    if (n < 0) {
                        codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        inEos = true;
                    } else {
                        codec.queueInputBuffer(ii, 0, n, ex.getSampleTime(), 0);
                        ex.advance();
                    }
                }
            }
            int oi = codec.dequeueOutputBuffer(bi, 10000);
            if (oi >= 0) {
                idle = 0;
                boolean eos = (bi.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                Bitmap res = null;
                if (bi.size > 0 && bi.presentationTimeUs >= tUs) {
                    Image img = codec.getOutputImage(oi);
                    if (img != null) {
                        res = toBitmap(img, targetMin);
                        img.close();
                    }
                }
                if (res != null) lastPtsUs = bi.presentationTimeUs;
                codec.releaseOutputBuffer(oi, false);
                if (eos) outEos = true;
                if (res != null) return res;
            } else if (++idle > 1500) {
                android.util.Log.w("gifshare", "decoder stalled");
                return null; // decoder stalled
            }
        }
        return null;
    }

    void close() {
        try { codec.stop(); } catch (Throwable ignored) { }
        try { codec.release(); } catch (Throwable ignored) { }
        try { if (ex != null) ex.release(); } catch (Throwable ignored) { }
    }

    private static Bitmap toBitmap(Image img, int targetMin) {
        Rect c = img.getCropRect();
        int fullW = c.width(), fullH = c.height();
        int step = targetMin > 0 ? Math.max(1, Math.min(fullW, fullH) / targetMin) : 1;
        int w = fullW / step, h = fullH / step;
        Image.Plane[] p = img.getPlanes();
        ByteBuffer yb = p[0].getBuffer(), ub = p[1].getBuffer(), vb = p[2].getBuffer();
        int ys = p[0].getRowStride();
        int us = p[1].getRowStride(), up = p[1].getPixelStride();
        int vs = p[2].getRowStride(), vp = p[2].getPixelStride();
        int[] out = new int[w * h];
        for (int y = 0; y < h; y++) {
            int sy = y * step + c.top;
            for (int x = 0; x < w; x++) {
                int sx = x * step + c.left;
                int Y = (yb.get(sy * ys + sx) & 0xFF) - 16;
                int U = (ub.get((sy >> 1) * us + (sx >> 1) * up) & 0xFF) - 128;
                int V = (vb.get((sy >> 1) * vs + (sx >> 1) * vp) & 0xFF) - 128;
                if (Y < 0) Y = 0;
                int r = (298 * Y + 409 * V + 128) >> 8;
                int g = (298 * Y - 100 * U - 208 * V + 128) >> 8;
                int b = (298 * Y + 516 * U + 128) >> 8;
                r = r < 0 ? 0 : (r > 255 ? 255 : r);
                g = g < 0 ? 0 : (g > 255 ? 255 : g);
                b = b < 0 ? 0 : (b > 255 ? 255 : b);
                out[y * w + x] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        }
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888);
    }
}
