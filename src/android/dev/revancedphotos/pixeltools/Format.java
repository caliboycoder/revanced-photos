package dev.revancedphotos.pixeltools;

import java.util.Locale;

/** Numbers and sizes as the screens show them. No Android classes. */
final class Format {
    private Format() {}

    static String size(long bytes) {
        if (bytes < 0) return "unknown size";
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format(Locale.US, "%.0f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024) return String.format(Locale.US, mb < 10 ? "%.1f MB" : "%.0f MB", mb);
        return String.format(Locale.US, "%.2f GB", mb / 1024.0);
    }

    static String count(long n) {
        return String.format(Locale.US, "%,d", n);
    }

    static String plural(long n, String one, String many) {
        return count(n) + " " + (n == 1 ? one : many);
    }

    /** "5.2 MB/s"; empty when the rate is not known yet. */
    static String speed(double bytesPerSecond) {
        if (bytesPerSecond <= 0) return "";
        return size((long) bytesPerSecond) + "/s";
    }

    /** "about 3 min"; empty when it cannot be told. */
    static String remaining(double seconds) {
        if (seconds <= 0 || Double.isInfinite(seconds) || Double.isNaN(seconds)) return "";
        if (seconds < 90) return "about " + Math.max(1, Math.round(seconds)) + " s";
        long minutes = Math.round(seconds / 60);
        if (minutes < 90) return "about " + minutes + " min";
        return String.format(Locale.US, "about %.1f h", seconds / 3600.0);
    }

    /** Shortens a middle part: "https://example.com/a/very/long/…/photo.jpg". */
    static String shorten(String s, int max) {
        if (s == null) return "";
        if (s.length() <= max) return s;
        // The end of a link is its file name, so it gets at least as much room as the start.
        int head = (max - 1) / 2;
        int tail = max - 1 - head;
        return s.substring(0, head) + "\u2026" + s.substring(s.length() - tail);
    }
}
