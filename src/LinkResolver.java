package com.kiraieee.gifsave;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves a shared Twitter/X link to downloadable media.
 *
 * Order:
 *   1. direct media URL (video.twimg.com / pbs.twimg.com / *.mp4|gif|jpg|...)
 *   2. status URL -> fxtwitter API (rich: type, size, duration, formats)
 *   3. status URL -> vxtwitter API (fallback)
 *
 * t.co short links are followed first.
 */
public final class LinkResolver {

    private static final Pattern STATUS = Pattern.compile("/status/(\\d{5,25})");
    private static final Pattern URL = Pattern.compile("https?://[^\\s<>\"']+");

    private LinkResolver() {
    }

    /** Extracts the first usable link out of shared text. Null when none. */
    public static String extractLink(String text) {
        if (text == null) {
            return null;
        }
        Matcher m = URL.matcher(text);
        if (m.find()) {
            String u = m.group();
            // trim trailing punctuation that is not part of the url
            u = u.replaceAll("[.,;:!?)\\]}'\"]+$", "");
            return u;
        }
        // no absolute url, but maybe a bare status path
        Matcher s = STATUS.matcher(text);
        if (s.find()) {
            return "https://x.com/i/status/" + s.group(1);
        }
        return null;
    }

    /** Resolves a link (status, t.co or direct media) to a MediaInfo. */
    public static MediaInfo resolve(String link) throws IOException {
        if (link == null) {
            return null;
        }
        String s = link.trim();
        if (s.isEmpty()) {
            return null;
        }

        // follow t.co style shorteners
        if (s.contains("t.co/") && !s.contains("twitter.com") && !s.contains("x.com")) {
            try {
                s = Net.followRedirects(s);
            } catch (IOException ignored) {
                // keep original and try anyway
            }
        }

        Matcher m = STATUS.matcher(s);
        if (m.find()) {
            MediaInfo mi = resolveViaFx(m.group(1));
            if (mi != null) {
                return mi;
            }
            mi = resolveViaVx(m.group(1));
            if (mi != null) {
                return mi;
            }
            throw new IOException("post not found or has no media");
        }

        if (isDirectMedia(s)) {
            return new MediaInfo(kindFromUrl(s), s, 0, 0, 0);
        }
        return null;
    }

    // ------------------------------------------------------------------
    // fxtwitter
    // ------------------------------------------------------------------

    private static MediaInfo resolveViaFx(String id) throws IOException {
        String json;
        try {
            json = Net.getString("https://api.fxtwitter.com/status/" + id);
        } catch (IOException e) {
            return null; // network / rate limit -> caller falls back
        }
        Object root = Json.parse(json);
        if (root == null || Json.intNum(Json.at(root, "code"), 0) != 200) {
            return null;
        }
        Object media = Json.at(root, "tweet.media");
        if (media == null) {
            return null; // valid post, no media
        }

        Object video = firstItem(Json.at(media, "videos"));
        if (video != null) {
            String url = bestVideoUrl(video);
            if (url == null) {
                return null;
            }
            String type = Json.str(Json.at(video, "type"));
            String kind = "gif".equals(type) ? "gif" : "video";
            return new MediaInfo(kind, url,
                    Json.intNum(Json.at(video, "width"), 0),
                    Json.intNum(Json.at(video, "height"), 0),
                    (long) Json.num(Json.at(video, "duration"), 0) * 1000L);
        }

        Object photo = firstItem(Json.at(media, "photos"));
        if (photo != null) {
            String url = Json.str(Json.at(photo, "url"));
            if (url != null) {
                String type = Json.str(Json.at(photo, "type"));
                String kind = "gif".equals(type) ? "gif" : "photo";
                return new MediaInfo(kind, url,
                        Json.intNum(Json.at(photo, "width"), 0),
                        Json.intNum(Json.at(photo, "height"), 0), 0);
            }
        }
        return null;
    }

    /** Picks the best mp4 out of formats[] / variants[] / bare url. */
    private static String bestVideoUrl(Object video) {
        String best = null;
        long bestBitrate = -1;

        Object formats = Json.at(video, "formats");
        if (formats instanceof List) {
            for (Object f : (List<?>) formats) {
                String container = Json.str(Json.at(f, "container"));
                String url = Json.str(Json.at(f, "url"));
                if (url == null) continue;
                boolean mp4 = "mp4".equals(container) || url.contains(".mp4");
                if (!mp4) continue;
                long br = (long) Json.num(Json.at(f, "bitrate"), 0);
                if (best == null || br > bestBitrate) {
                    best = url;
                    bestBitrate = br;
                }
            }
        }
        Object variants = Json.at(video, "variants");
        if (variants instanceof List) {
            for (Object v : (List<?>) variants) {
                String ct = Json.str(Json.at(v, "content_type"));
                String url = Json.str(Json.at(v, "url"));
                if (url == null || (ct != null && !ct.contains("mp4") && !url.contains(".mp4"))) continue;
                long br = (long) Json.num(Json.at(v, "bitrate"), 0);
                if (best == null || br > bestBitrate) {
                    best = url;
                    bestBitrate = br;
                }
            }
        }
        if (best != null) {
            return best;
        }
        String url = Json.str(Json.at(video, "url"));
        if (url != null && !url.contains(".m3u8")) {
            return url;
        }
        return null;
    }

    // ------------------------------------------------------------------
    // vxtwitter fallback
    // ------------------------------------------------------------------

    private static MediaInfo resolveViaVx(String id) throws IOException {
        String json;
        try {
            json = Net.getString("https://api.vxtwitter.com/status/" + id);
        } catch (IOException e) {
            return null;
        }
        Object root = Json.parse(json);
        if (root == null) {
            return null;
        }
        if (!Boolean.TRUE.equals(Json.at(root, "hasMedia"))) {
            Object urls = Json.at(root, "mediaURLs");
            if (!(urls instanceof List) || ((List<?>) urls).isEmpty()) {
                return null;
            }
        }
        Object ext = firstItem(Json.at(root, "media_extended"));
        if (ext != null) {
            String url = Json.str(Json.at(ext, "url"));
            if (url != null) {
                String type = Json.str(Json.at(ext, "type"));
                String kind = "gif".equals(type) ? "gif" : ("video".equals(type) ? "video" : "photo");
                Object size = Json.at(ext, "size");
                return new MediaInfo(kind, url,
                        Json.intNum(Json.at(size, "width"), 0),
                        Json.intNum(Json.at(size, "height"), 0),
                        (long) Json.num(Json.at(ext, "duration_millis"), 0));
            }
        }
        Object urls = Json.at(root, "mediaURLs");
        if (urls instanceof List && !((List<?>) urls).isEmpty()) {
            String url = Json.str(((List<?>) urls).get(0));
            if (url != null) {
                return new MediaInfo(kindFromUrl(url), url, 0, 0, 0);
            }
        }
        return null;
    }

    // ------------------------------------------------------------------

    private static Object firstItem(Object arr) {
        if (arr instanceof List && !((List<?>) arr).isEmpty()) {
            return ((List<?>) arr).get(0);
        }
        return null;
    }

    static boolean isDirectMedia(String s) {
        if (s == null || !s.startsWith("http")) {
            return false;
        }
        String path = s;
        int q = path.indexOf('?');
        if (q >= 0) {
            path = path.substring(0, q);
        }
        int dot = path.lastIndexOf('.');
        if (dot > 0 && dot < path.length() - 1) {
            String ext = path.substring(dot + 1).toLowerCase();
            if (ext.equals("mp4") || ext.equals("gif") || ext.equals("jpg")
                    || ext.equals("jpeg") || ext.equals("png") || ext.equals("webp")) {
                return true;
            }
        }
        return s.contains("twimg.com") || s.contains("pic.x.com");
    }

    static String kindFromUrl(String s) {
        String path = s;
        int q = path.indexOf('?');
        if (q >= 0) path = path.substring(0, q);
        path = path.toLowerCase();
        if (path.endsWith(".mp4") || path.endsWith(".webm")) return "video";
        if (path.endsWith(".gif")) return "gif";
        return "photo";
    }
}
