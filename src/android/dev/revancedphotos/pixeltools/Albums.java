package dev.revancedphotos.pixeltools;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Shared albums: one link that stands for many photos and videos. This class says which links are albums
 * and gives the types the services share; {@link GoogleAlbums}, {@link SharedStreams} and
 * {@link CloudKitAlbums} read each service. The services are read the way their own web pages read them
 * for a visitor who is not signed in, so only albums that anyone with the link can open work. No Android
 * classes, so a plain JVM can test it.
 */
final class Albums {
    private Albums() {}

    static final String GOOGLE_PHOTOS = "google_photos";
    static final String ICLOUD_SHARED_ALBUM = "icloud_shared_album";
    static final String ICLOUD_LINK = "icloud_link";

    /**
     * A guard against a service that never stops paging; it is not a limit anyone meets (a Google Photos
     * album holds at most 20,000 items, and iCloud albums are bounded by the owner's storage).
     */
    static final int MAX_ITEMS = 100_000;
    private static final int MAX_LINK_LENGTH = 4096;
    /**
     * How long a download of an album item waits for the server. Google Photos can take over half a minute
     * to start sending the original of a large video (35 seconds were seen for a 1.2 GB one), so the
     * 30 seconds that do for an ordinary link are not enough.
     */
    static final int ITEM_READ_TIMEOUT_MS = 120_000;

    /** One photo or video of an album. */
    static final class Item {
        /** What the service needs to fetch it; opaque to everyone else. */
        final String ref;
        /** The file name when the listing has it, otherwise empty (the download names the file). */
        final String name;
        final boolean video;
        /** Bytes, 0 when the listing does not say. */
        final long size;
        /** Capture date in Unix seconds, 0 when unknown. */
        final long date;

        Item(String ref, String name, boolean video, long size, long date) {
            this.ref = ref;
            this.name = name == null ? "" : name;
            this.video = video;
            this.size = size;
            this.date = date;
        }
    }

    /** The content of a shared album. */
    static final class Album {
        final String kind;
        final String title;
        /** The service keeps smaller copies, not the originals. */
        final boolean reduced;
        final List<Item> items;
        /** The album has more than MAX_ITEMS; `items` holds the first ones. */
        final boolean truncated;

        Album(String kind, String title, boolean reduced, List<Item> items, boolean truncated) {
            this.kind = kind;
            this.title = title;
            this.reduced = reduced;
            this.items = items;
            this.truncated = truncated;
        }
    }

    /** Told how many items have been found so far while a large album is read. */
    interface Found {
        void onFound(int count);
    }

    /** One album link: what it lists, and how each of its items is fetched. */
    abstract static class Source {
        final URL url;

        Source(URL url) {
            this.url = url;
        }

        abstract String kind();

        /** Lists the album. Throws AlbumException for a reason the person can act on. */
        abstract Album expand(Found found, Cancel cancel) throws IOException;

        /**
         * Downloads one item of the listing into the sink. Services that hand out download addresses that
         * run out get a fresh one for each item.
         */
        abstract Downloader.Fetched fetch(Item item, Sink sink, Downloader.Progress progress, Cancel cancel) throws IOException;

        /** `album` cut to MAX_ITEMS. */
        static Album capped(String kind, String title, boolean reduced, List<Item> items) {
            if (items.size() <= MAX_ITEMS) return new Album(kind, title, reduced, items, false);
            return new Album(kind, title, reduced, new ArrayList<Item>(items.subList(0, MAX_ITEMS)), true);
        }
    }

    /** The request that downloads one item of an album. `dateSeconds` is its capture date, 0 when not known. */
    static Downloader.Request itemRequest(URL url, String nameHint, boolean percentEncodedNames, long dateSeconds) {
        return new Downloader.Request(url, null, nameHint, percentEncodedNames, dateSeconds * 1000, ITEM_READ_TIMEOUT_MS);
    }

    /** The service of an album link, or null for a link to anything else. */
    static String kindOf(URL url) {
        String host = url.getHost() == null ? "" : url.getHost().toLowerCase(Locale.ROOT);
        String path = url.getPath() == null ? "" : url.getPath();
        switch (host) {
            case "photos.app.goo.gl":
                return GOOGLE_PHOTOS;
            case "goo.gl":
                return path.startsWith("/photos/") ? GOOGLE_PHOTOS : null;
            case "photos.google.com":
                return GoogleAlbums.share(url) != null ? GOOGLE_PHOTOS : null;
            case "www.icloud.com":
            case "icloud.com":
                if (path.startsWith("/sharedalbum")) return ICLOUD_SHARED_ALBUM;
                if (path.startsWith("/photos")) return ICLOUD_LINK;
                return null;
            case "share.icloud.com":
                return path.startsWith("/photos/") ? ICLOUD_LINK : null;
            case "photos.icloud.com":
                // The newer Shared Albums (photos.icloud.com/shared/album/GUID) are read like iCloud Links:
                // the same records in a "SharedCollection" zone.
                return path.startsWith("/shared/") ? ICLOUD_LINK : null;
            default:
                return null;
        }
    }

    /** The source of an album link, or null when the link is to a single file (or is not usable). */
    static Source sourceFor(String link) {
        if (link == null || link.length() > MAX_LINK_LENGTH) return null;
        URL url;
        try {
            url = new URL(link.trim());
        } catch (MalformedURLException e) {
            return null;
        }
        String protocol = url.getProtocol();
        if ((!"https".equals(protocol) && !"http".equals(protocol)) || url.getUserInfo() != null) return null;
        String kind = kindOf(url);
        if (kind == null) return null;
        switch (kind) {
            case GOOGLE_PHOTOS: return new GoogleAlbums(url);
            case ICLOUD_SHARED_ALBUM: return new SharedStreams(url);
            default: return new CloudKitAlbums(url);
        }
    }

    // ---- small helpers the services share ---------------------------------------------------------------------

    private static final Pattern WHITE_SPACE = Pattern.compile("[\\s\\u00a0\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000]+");

    /** An album title that can be shown: one line, at most 200 bytes. */
    static String cleanTitle(String s) {
        if (s == null) return "";
        String title = WHITE_SPACE.matcher(s).replaceAll(" ").trim();
        while (title.getBytes(StandardCharsets.UTF_8).length > 200) {
            int cut = title.length() - 1;
            if (cut > 0 && Character.isLowSurrogate(title.charAt(cut)) && Character.isHighSurrogate(title.charAt(cut - 1))) cut--;
            title = title.substring(0, cut);
        }
        return title.trim();
    }

    /** The value of a query parameter (the first one with that name), or "". */
    static String queryValue(URL url, String name) {
        String query = url.getQuery();
        if (query == null) return "";
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            String key = eq < 0 ? pair : pair.substring(0, eq);
            if (!key.equals(name)) continue;
            String value = eq < 0 ? "" : pair.substring(eq + 1);
            try {
                return java.net.URLDecoder.decode(value, "UTF-8");
            } catch (java.io.UnsupportedEncodingException | IllegalArgumentException e) {
                return "";
            }
        }
        return "";
    }

    /** Percent-encodes a value for a query or form field. */
    static String encode(String value) {
        try {
            return java.net.URLEncoder.encode(value, "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }
}
