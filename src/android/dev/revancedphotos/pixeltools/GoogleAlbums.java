package dev.revancedphotos.pixeltools;

import java.io.IOException;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Google Photos shared albums and links (photos.app.goo.gl/..., photos.google.com/share/...?key=...), read
 * the way photos.google.com reads them for a visitor who is not signed in: the "snAcKc" call of its
 * batchexecute endpoint, a page of items at a time. Each item's address is the base address of a photo
 * on Google's photo servers; "=d" after it is the original photo and "=dv" the original video, as the
 * Download button gives them. No Android classes.
 */
final class GoogleAlbums extends Albums.Source {
    private static final Pattern KEY = Pattern.compile("^[A-Za-z0-9_-]{10,300}$");
    private static final String BATCH_URL = "https://photos.google.com/_/PhotosUi/data/batchexecute";
    /** Marks the metadata of a video (its duration) among the fields of an item. */
    private static final String VIDEO_FIELD = "76647426";
    private static final long REFRESH_AFTER_MS = 10 * 60 * 1000L;
    private static final int MAX_PAGES = Albums.MAX_ITEMS / 100;

    /** The parts of a photos.google.com share address. */
    static final class Share {
        final String album;
        final String key;
        /** The key of one photo of the album, or empty when the link is to the whole album. */
        final String photo;

        Share(String album, String key, String photo) {
            this.album = album;
            this.key = key;
            this.photo = photo;
        }
    }

    /** The album's items and their addresses as of the last listing, for photos whose address ran out. */
    private Map<String, String> fresh;
    private long freshAt;

    GoogleAlbums(URL url) {
        super(url);
    }

    @Override
    String kind() {
        return Albums.GOOGLE_PHOTOS;
    }

    /**
     * The album key, the access key and (for one photo of an album) the photo's key of a photos.google.com
     * share address, or null when the address is not one.
     */
    static Share share(URL u) {
        String path = u.getPath() == null ? "" : u.getPath();
        String[] parts = trimSlashes(path).split("/");
        // "/u/1/share/..." is the address of a second signed-in account.
        if (parts.length >= 2 && parts[0].equals("u")) {
            String[] rest = new String[parts.length - 2];
            System.arraycopy(parts, 2, rest, 0, rest.length);
            parts = rest;
        }
        if (parts.length < 2 || !parts[0].equals("share") || !KEY.matcher(parts[1]).matches()) return null;
        String key = Albums.queryValue(u, "key");
        if (!KEY.matcher(key).matches()) return null;
        String photo = "";
        if (parts.length >= 4 && parts[2].equals("photo")) {
            if (!KEY.matcher(parts[3]).matches()) return null;
            photo = parts[3];
        } else if (parts.length != 2) {
            return null;
        }
        return new Share(parts[1], key, photo);
    }

    private static String trimSlashes(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && s.charAt(start) == '/') start++;
        while (end > start && s.charAt(end - 1) == '/') end--;
        return s.substring(start, end);
    }

    /** Follows a short link (photos.app.goo.gl) to the share address it names. */
    private URL shareUrl(Cancel cancel) throws IOException {
        if ("photos.google.com".equalsIgnoreCase(url.getHost())) return url;
        String query = url.getQuery();
        String base = "https://" + url.getHost() + (url.getPort() > 0 ? ":" + url.getPort() : "") + url.getPath();
        for (int attempt = 0; attempt < 2; attempt++) {
            // Browsers get a page; the second try asks for the redirect itself.
            String address = attempt == 0
                    ? base + (query == null ? "" : "?" + query)
                    : base + "?" + (query == null ? "" : query + "&") + "_imcp=1";
            AlbumHttp.Reply reply = AlbumHttp.call("GET", AlbumHttp.url(address), null, null, null, cancel);
            if (reply.status == 404 || reply.status == 410) throw new AlbumException(AlbumException.Reason.NOT_FOUND);
            if (reply.status >= 300 && reply.status < 400) {
                String location = reply.header("Location");
                URL target = location == null ? null : AlbumHttp.parseUrl(location);
                if (target == null || !AlbumHttp.trustedHost(target, "photos.google.com") || share(target) == null) {
                    throw new AlbumException(AlbumException.Reason.UNSUPPORTED);
                }
                return target;
            }
        }
        throw new AlbumException(AlbumException.Reason.SERVER);
    }

    /** One page of an album: its items, the token of the next page ("" at the end) and the album's title. */
    private static final class Page {
        final List<Object> items;
        final String next;
        final String title;

        Page(List<Object> items, String next, String title) {
            this.items = items;
            this.next = next;
            this.title = title;
        }
    }

    private static Page page(String album, String key, String token, Cancel cancel) throws IOException {
        String inner = Json.write(Json.array(album, token.isEmpty() ? null : token, null, key));
        String envelope = Json.write(Json.array(Json.array(Json.array("snAcKc", inner, null, "generic"))));
        String address = BATCH_URL + "?rpcids=snAcKc&source-path=" + Albums.encode("/share/" + album);
        byte[] form = ("f.req=" + Albums.encode(envelope)).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Map<String, String> headers = new HashMap<String, String>();
        headers.put("Origin", "https://photos.google.com");
        AlbumHttp.Reply reply = AlbumHttp.call("POST", AlbumHttp.url(address), "application/x-www-form-urlencoded;charset=UTF-8",
                form, headers, cancel);
        if (reply.status != 200) throw AlbumException.forStatus(reply.status);
        String text = reply.text().trim();
        if (text.startsWith(")]}'")) text = text.substring(4);
        Object envelopes;
        try {
            envelopes = Json.parseFirst(text);
        } catch (Json.ParseException e) {
            throw new AlbumException(AlbumException.Reason.SERVER);
        }
        for (Object e : Json.list(envelopes)) {
            if (!"wrb.fr".equals(Json.at(e, 0)) || !"snAcKc".equals(Json.at(e, 1))) continue;
            String payload = Json.string(Json.at(e, 2));
            // No payload: the album is gone, or the link was turned off.
            if (payload == null) throw new AlbumException(AlbumException.Reason.NOT_FOUND);
            Object content;
            try {
                content = Json.parse(payload);
            } catch (Json.ParseException ex) {
                throw new AlbumException(AlbumException.Reason.SERVER);
            }
            return new Page(Json.list(Json.at(content, 1)), Json.stringOr(Json.at(content, 2), ""),
                    Json.stringOr(Json.at(Json.at(content, 3), 1), ""));
        }
        throw new AlbumException(AlbumException.Reason.SERVER);
    }

    /** True when the value, or anything nested in it up to a few levels, is an object with this key. */
    private static boolean hasKey(Object value, String key, int depth) {
        if (depth > 6) return false;
        if (value instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) value;
            if (map.containsKey(key)) return true;
            for (Object child : map.values()) if (hasKey(child, key, depth + 1)) return true;
        } else if (value instanceof List) {
            for (Object child : (List<?>) value) if (hasKey(child, key, depth + 1)) return true;
        }
        return false;
    }

    /** The address of a photo on Google's photo servers, or null for any other: a base address has no query and no "=". */
    static URL mediaUrl(String raw) {
        if (raw == null || raw.length() > 2048 || raw.indexOf('?') >= 0 || raw.indexOf('#') >= 0) return null;
        URL u = AlbumHttp.parseUrl(raw);
        if (u == null || !AlbumHttp.trustedHost(u, "googleusercontent.com")) return null;
        if (u.getPath() == null || u.getPath().indexOf('=') >= 0) return null;
        return u;
    }

    @Override
    Albums.Album expand(Albums.Found found, Cancel cancel) throws IOException {
        URL shareUrl = shareUrl(cancel);
        Share share = share(shareUrl);
        if (share == null) throw new AlbumException(AlbumException.Reason.UNSUPPORTED);
        List<Albums.Item> items = new ArrayList<Albums.Item>();
        Set<String> seen = new HashSet<String>();
        String title = "";
        String token = "";
        for (int pages = 0; pages < MAX_PAGES; pages++) {
            cancel.check();
            Page page = page(share.album, share.key, token, cancel);
            if (pages == 0) title = Albums.cleanTitle(page.title);
            int added = 0;
            for (Object raw : page.items) {
                String id = Json.stringOr(Json.at(raw, 0), "");
                URL base = mediaUrl(Json.string(Json.at(Json.at(raw, 1), 0)));
                if (id.isEmpty() || base == null || seen.contains(id) || (!share.photo.isEmpty() && !id.equals(share.photo))) continue;
                seen.add(id);
                added++;
                boolean video = hasKey(raw, VIDEO_FIELD, 0);
                long ms = Json.number(Json.at(raw, 2), 0);
                long date = ms > 0 && ms < 4_102_444_800_000L ? ms / 1000 : 0;
                items.add(new Albums.Item((video ? "v:" : "p:") + id + ":" + base, "", video, 0, date));
            }
            found.onFound(items.size());
            if (page.next.isEmpty() || page.next.equals(token) || items.size() > Albums.MAX_ITEMS
                    || (added == 0 && share.photo.isEmpty()) || (!share.photo.isEmpty() && !items.isEmpty())) {
                break;
            }
            token = page.next;
        }
        if (!share.photo.isEmpty() && items.isEmpty()) throw new AlbumException(AlbumException.Reason.NOT_FOUND);
        return capped(Albums.GOOGLE_PHOTOS, title, false, items);
    }

    /** The album is listed again, at most every ten minutes, for the address of a photo that stopped working. */
    private synchronized String freshAddress(String id, Cancel cancel) throws IOException {
        if (fresh == null || System.currentTimeMillis() - freshAt >= REFRESH_AFTER_MS) {
            Albums.Album album = expand(new Albums.Found() {
                @Override
                public void onFound(int count) {}
            }, cancel);
            Map<String, String> addresses = new HashMap<String, String>();
            for (Albums.Item item : album.items) {
                int first = item.ref.indexOf(':');
                int second = item.ref.indexOf(':', first + 1);
                addresses.put(item.ref.substring(first + 1, second), item.ref.substring(second + 1));
            }
            fresh = addresses;
            freshAt = System.currentTimeMillis();
        }
        return fresh.get(id);
    }

    @Override
    Downloader.Fetched fetch(Albums.Item item, Sink sink, Downloader.Progress progress, Cancel cancel) throws IOException {
        String ref = item.ref;
        int first = ref.indexOf(':');
        int second = first < 0 ? -1 : ref.indexOf(':', first + 1);
        if (second < 0) throw new AlbumException(AlbumException.Reason.INVALID);
        String kind = ref.substring(0, first);
        String id = ref.substring(first + 1, second);
        String raw = ref.substring(second + 1);
        if ((!kind.equals("p") && !kind.equals("v")) || !KEY.matcher(id).matches() || mediaUrl(raw) == null) {
            throw new AlbumException(AlbumException.Reason.INVALID);
        }
        // "=d" is the original photo, "=dv" the original video.
        String suffix = kind.equals("v") ? "=dv" : "=d";
        for (int attempt = 0; ; attempt++) {
            URL base = mediaUrl(raw);
            if (base == null) throw new AlbumException(AlbumException.Reason.SERVER);
            URL target = AlbumHttp.url(base + suffix);
            try {
                return Downloader.fetch(Albums.itemRequest(target, kind.equals("v") ? "video" : "photo", true, item.date), sink,
                        progress, cancel);
            } catch (Downloader.HttpStatusException e) {
                boolean ranOut = e.code == 401 || e.code == 403 || e.code == 404 || e.code == 410;
                if (attempt == 0 && ranOut) {
                    // The address from the listing may have run out: ask the album for a new one.
                    String renewed = freshAddress(id, cancel);
                    if (renewed != null && !renewed.equals(raw)) {
                        raw = renewed;
                        continue;
                    }
                }
                if (e.code == 404 || e.code == 410) {
                    throw new AlbumException(AlbumException.Reason.NOT_FOUND, "This " + (kind.equals("v") ? "video" : "photo")
                            + " is no longer in the album.");
                }
                throw e;
            }
        }
    }
}
