package com.kiraieee.gifsave;

/** Conversion options. Pure data; encode/decode to a string for prefs/extras. */
public final class Options {

    /** Target width in px; 0 = keep original (capped at 1280). Never upscales. */
    public int width = 480;
    public int fps = 15;
    public int colors = 256;
    public boolean dither = true;
    /** Size budget; the encoder shrinks fps/width until the gif fits. */
    public long maxBytes = 5L * 1024 * 1024;
    /** Clip length cap in seconds; 0 = unlimited. */
    public int maxDurationSec = 30;
    /** Save the original video file as-is instead of converting to a GIF. */
    public boolean video = false;

    /** Defaults used by the plain (no-dialog) share target. */
    public static Options auto() {
        return new Options();
    }

    public String encode() {
        return "w=" + width + ";f=" + fps + ";c=" + colors + ";d=" + (dither ? 1 : 0)
                + ";b=" + (maxBytes / 1024) + ";s=" + maxDurationSec + ";v=" + (video ? 1 : 0);
    }

    public static Options decode(String s) {
        Options o = new Options();
        if (s == null) {
            return o;
        }
        for (String part : s.split(";")) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            String k = part.substring(0, eq);
            String v = part.substring(eq + 1);
            try {
                switch (k) {
                    case "w": o.width = Integer.parseInt(v); break;
                    case "f": o.fps = Integer.parseInt(v); break;
                    case "c": o.colors = Integer.parseInt(v); break;
                    case "d": o.dither = !v.equals("0"); break;
                    case "b": o.maxBytes = Long.parseLong(v) * 1024L; break;
                    case "s": o.maxDurationSec = Integer.parseInt(v); break;
                    case "v": o.video = v.equals("1"); break;
                    default: break;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        // sanity clamp
        if (o.width < 0 || o.width > 4096) o.width = 480;
        if (o.fps < 1 || o.fps > 60) o.fps = 15;
        if (o.colors != 64 && o.colors != 128 && o.colors != 256) o.colors = 256;
        if (o.maxBytes < 256 * 1024) o.maxBytes = 256 * 1024;
        if (o.maxDurationSec < 0 || o.maxDurationSec > 3600) o.maxDurationSec = 30;
        return o;
    }
}
