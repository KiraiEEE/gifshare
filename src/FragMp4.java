package com.kiraieee.gifsave;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Minimal fragmented-MP4 (H.264) reader. X's "GIF" videos are fMP4 files that
 * some devices' platform extractor rejects, so we pull the samples out ourselves.
 */
final class FragMp4 {
    byte[] data;
    int width, height;
    byte[] sps, pps;
    int nalLen = 4;
    /** per sample: {offset, size, ptsUs} */
    final List<long[]> samples = new ArrayList<>();
    long durationUs;
    private long timescale = 1000;

    static FragMp4 parse(File f) {
        try {
            if (f.length() > 64L * 1024 * 1024) return null;
            FragMp4 m = new FragMp4();
            m.data = new byte[(int) f.length()];
            FileInputStream in = new FileInputStream(f);
            try {
                int off = 0, n;
                while (off < m.data.length && (n = in.read(m.data, off, m.data.length - off)) > 0) off += n;
            } finally {
                in.close();
            }
            m.boxes(0, m.data.length, 0);
            if (m.samples.isEmpty()) m.buildFromTables();
            if (m.sps == null || m.pps == null || m.samples.isEmpty()) return null;
            return m;
        } catch (Throwable t) {
            return null;
        }
    }

    private int u16(int p) { return ((data[p] & 0xFF) << 8) | (data[p + 1] & 0xFF); }
    private long u32(int p) { return ((long) u16(p) << 16) | u16(p + 2); }
    private int s32(int p) { return (int) u32(p); }

    private int stts = -1, ctts = -1, stsc = -1, stsz = -1, stco = -1, co64 = -1;

    /** Plain (non-fragmented) mp4: build the sample list from the stbl tables. */
    private void buildFromTables() {
        if (stsz < 0 || stsc < 0 || (stco < 0 && co64 < 0) || stts < 0) return;
        int n = s32(stsz + 8);
        long fixed = u32(stsz + 4);
        long[] size = new long[n];
        for (int i = 0; i < n; i++) size[i] = fixed != 0 ? fixed : u32(stsz + 12 + 4 * i);
        long[] dts = new long[n], cto = new long[n];
        int k;
        k = 0;
        long t = 0;
        for (int e = 0, ne = s32(stts + 4); e < ne && k < n; e++) {
            long cnt = u32(stts + 8 + 8 * e), d = u32(stts + 12 + 8 * e);
            for (long j = 0; j < cnt && k < n; j++, k++) { dts[k] = t; t += d; }
        }
        if (ctts >= 0) {
            k = 0;
            for (int e = 0, ne = s32(ctts + 4); e < ne && k < n; e++) {
                long cnt = u32(ctts + 8 + 8 * e);
                int off = s32(ctts + 12 + 8 * e);
                for (long j = 0; j < cnt && k < n; j++, k++) cto[k] = off;
            }
        }
        int chunks = stco >= 0 ? s32(stco + 4) : s32(co64 + 4);
        int nsc = s32(stsc + 4);
        int si = 0;
        long minPts = Long.MAX_VALUE;
        List<long[]> tmp = new ArrayList<>();
        for (int c = 0; c < chunks && si < n; c++) {
            long off = stco >= 0 ? u32(stco + 8 + 4 * c) : (u32(co64 + 8 + 8 * c) << 32) | u32(co64 + 12 + 8 * c);
            int per = 1;
            for (int e = 0; e < nsc; e++) {
                if (u32(stsc + 8 + 12 * e) <= c + 1) per = s32(stsc + 12 + 12 * e);
            }
            for (int j = 0; j < per && si < n; j++, si++) {
                long pts = dts[si] + cto[si];
                minPts = Math.min(minPts, pts);
                tmp.add(new long[]{off, size[si], pts});
                off += size[si];
            }
        }
        for (long[] sm : tmp) {
            sm[2] = (sm[2] - minPts) * 1000000L / timescale;
            samples.add(sm);
            durationUs = Math.max(durationUs, sm[2]);
        }
        if (n > 1) durationUs += durationUs / (n - 1); // add one frame of tail
    }

    private long moofStart, baseOff, decodeTime, defDur, defSize;

    private void boxes(int start, int end, int depth) {
        int p = start;
        while (p + 8 <= end) {
            long size = u32(p);
            String type = new String(data, p + 4, 4, java.nio.charset.Charset.forName("ISO-8859-1"));
            int hdr = 8;
            if (size == 1) { size = (u32(p + 8) << 32) | u32(p + 12); hdr = 16; }
            else if (size == 0) size = end - p;
            if (size < hdr || p + size > end) break;
            int body = p + hdr, bend = (int) (p + size);
            switch (type) {
                case "moov": case "trak": case "mdia": case "minf": case "stbl": case "traf":
                    boxes(body, bend, depth + 1);
                    break;
                case "moof":
                    moofStart = p;
                    boxes(body, bend, depth + 1);
                    break;
                case "mdhd":
                    timescale = u32(body + (data[body] == 1 ? 20 : 12));
                    if (timescale <= 0) timescale = 1000;
                    break;
                case "stsd":
                    boxes(body + 8, bend, depth + 1);
                    break;
                case "avc1":
                    width = u16(body + 24);
                    height = u16(body + 26);
                    boxes(body + 78, bend, depth + 1);
                    break;
                case "avcC":
                    nalLen = (data[body + 4] & 3) + 1;
                    int q = body + 6;
                    int sl = u16(q);
                    sps = java.util.Arrays.copyOfRange(data, q + 2, q + 2 + sl);
                    q += 2 + sl + 1;
                    int pl = u16(q);
                    pps = java.util.Arrays.copyOfRange(data, q + 2, q + 2 + pl);
                    break;
                case "tfhd": {
                    int fl = s32(body) & 0xFFFFFF;
                    int q2 = body + 8;
                    baseOff = moofStart;
                    if ((fl & 1) != 0) { baseOff = (u32(q2) << 32) | u32(q2 + 4); q2 += 8; }
                    if ((fl & 2) != 0) q2 += 4;
                    defDur = 0; defSize = 0;
                    if ((fl & 8) != 0) { defDur = u32(q2); q2 += 4; }
                    if ((fl & 0x10) != 0) { defSize = u32(q2); }
                    break;
                }
                case "tfdt":
                    decodeTime = data[body] == 1 ? (u32(body + 4) << 32) | u32(body + 8) : u32(body + 4);
                    break;
                case "trun": {
                    int ver = data[body] & 0xFF;
                    int fl = s32(body) & 0xFFFFFF;
                    int cnt = s32(body + 4);
                    int q3 = body + 8;
                    long off = baseOff;
                    if ((fl & 1) != 0) { off += s32(q3); q3 += 4; }
                    if ((fl & 4) != 0) q3 += 4;
                    long t = decodeTime;
                    for (int i = 0; i < cnt; i++) {
                        long d = defDur, sz = defSize, cto = 0;
                        if ((fl & 0x100) != 0) { d = u32(q3); q3 += 4; }
                        if ((fl & 0x200) != 0) { sz = u32(q3); q3 += 4; }
                        if ((fl & 0x400) != 0) q3 += 4;
                        if ((fl & 0x800) != 0) { cto = ver == 0 ? u32(q3) : s32(q3); q3 += 4; }
                        long pts = (t + cto) * 1000000L / timescale;
                        if (off + sz <= data.length) samples.add(new long[]{off, sz, pts});
                        off += sz;
                        t += d;
                    }
                    decodeTime = t;
                    durationUs = Math.max(durationUs, t * 1000000L / timescale);
                    break;
                }
                case "stts": stts = p + hdr; break;
                case "ctts": ctts = p + hdr; break;
                case "stsc": stsc = p + hdr; break;
                case "stsz": stsz = p + hdr; break;
                case "stco": stco = p + hdr; break;
                case "co64": co64 = p + hdr; break;
                default:
                    break;
            }
            p = bend;
        }
    }
}
