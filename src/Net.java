package com.kiraieee.gifsave;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Small HTTP helper: string fetch, redirect following, file download with progress. */
public final class Net {

    public interface Progress {
        /** totalBytes < 0 when unknown. */
        void onBytes(long done, long total);
    }

    private Net() {
    }

    public static final String UA =
            "Mozilla/5.0 (Linux; Android 14; Gifshare) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36";

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setInstanceFollowRedirects(true);
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", UA);
        return c;
    }

    /** GET returning the body as a UTF-8 string (capped at 4 MB). */
    public static String getString(String url) throws IOException {
        HttpURLConnection c = open(url);
        c.setRequestProperty("Accept", "application/json, */*");
        int code = c.getResponseCode();
        if (code >= 400) {
            throw new IOException("HTTP " + code);
        }
        InputStream in = c.getInputStream();
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            long total = 0;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > 4L * 1024 * 1024) {
                    throw new IOException("response too large");
                }
                bo.write(buf, 0, n);
            }
            return new String(bo.toByteArray(), "UTF-8");
        } finally {
            in.close();
        }
    }

    /**
     * Follows up to 5 redirects manually (handles http&lt;-&gt;https jumps) and
     * returns the final URL string.
     */
    public static String followRedirects(String url) throws IOException {
        String cur = url;
        for (int hop = 0; hop < 5; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(cur).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(15000);
            c.setReadTimeout(15000);
            c.setRequestProperty("User-Agent", UA);
            int code = c.getResponseCode();
            String loc = c.getHeaderField("Location");
            c.disconnect();
            if (code >= 300 && code < 400 && loc != null && !loc.isEmpty()) {
                cur = new URL(new URL(cur), loc).toString();
                continue;
            }
            return cur;
        }
        return cur;
    }

    /** Downloads url into out. */
    public static void download(String url, File out, Progress p) throws IOException {
        HttpURLConnection c = open(url);
        c.setRequestProperty("Referer", "https://x.com/");
        int code = c.getResponseCode();
        if (code >= 400) {
            throw new IOException("download failed (HTTP " + code + ")");
        }
        long total = c.getContentLengthLong();
        InputStream in = c.getInputStream();
        try {
            OutputStream fo = new FileOutputStream(out);
            try {
                byte[] buf = new byte[64 * 1024];
                int n;
                long done = 0;
                while ((n = in.read(buf)) > 0) {
                    fo.write(buf, 0, n);
                    done += n;
                    if (p != null) {
                        p.onBytes(done, total);
                    }
                }
            } finally {
                fo.close();
            }
        } finally {
            in.close();
        }
        if (out.length() == 0) {
            throw new IOException("empty download");
        }
    }
}
