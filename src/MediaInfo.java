package com.kiraieee.gifsave;

/** Descriptor for a resolved piece of post media. */
public final class MediaInfo {

    /** "gif" (animated gif tweet / gif file), "video", "photo". */
    public final String kind;
    public final String url;
    public final int width;
    public final int height;
    /** Duration in milliseconds, 0 when unknown. */
    public final long durationMs;

    public MediaInfo(String kind, String url, int width, int height, long durationMs) {
        this.kind = kind;
        this.url = url;
        this.width = width;
        this.height = height;
        this.durationMs = durationMs;
    }

    @Override
    public String toString() {
        return "MediaInfo{" + kind + " " + width + "x" + height + " " + durationMs + "ms " + url + "}";
    }
}
