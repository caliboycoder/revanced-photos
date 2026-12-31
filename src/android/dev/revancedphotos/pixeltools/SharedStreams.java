package dev.revancedphotos.pixeltools;

import java.io.IOException;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * iCloud Shared Albums with a public website (www.icloud.com/sharedalbum/#TOKEN), read through the "shared
 * streams" endpoints iCloud.com uses for people without an Apple Account. The album lists each item with
 * the copies iCloud keeps of it. The service keeps smaller copies, not the originals (photos up to about
 * 2048 pixels on the long side, videos at 720p). A download address lasts about an hour, so each item
 * asks for a new one. No Android classes.
 */
final class SharedStreams extends Albums.Source {
    private static final Pattern TOKEN = Pattern.compile("^[A-Za-z0-9]{10,64}$");
    private static final Pattern STREAM_HOST = Pattern.compile("^p[0-9]{1,3}-sharedstreams\\.icloud\\.com$");
    private static final String DIGITS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";

    /** The address the server named for this album (it answers 330 when the guess is wrong). */
    private volatile String base;

    SharedStreams(URL url) {
        super(url);
    }

    @Override
    String kind() {
        return Albums.ICLOUD_SHARED_ALBUM;
    }

    /** The album's token, which is the part of the link after the "#". */
    static String token(URL u) throws AlbumException {
        String token = u.getRef() == null ? "" : u.getRef();
        if (token.startsWith("/")) token = token.substring(1);
        for (int i = 0; i < token.length(); i++) {
            if (";?&/".indexOf(token.charAt(i)) >= 0) {
                token = token.substring(0, i);
                break;
            }
        }
        if (!TOKEN.matcher(token).matches()) throw new AlbumException(AlbumException.Reason.UNSUPPORTED);
        return token;
    }

    /**
     * The server partition a token names, as iCloud.com works it out: base 62 of the second character
     * ("A..." tokens) or of the second and third.
     */
    static int partition(String token) {
        String part = token.charAt(0) == 'A' ? token.substring(1, 2) : token.substring(1, 3);
        int n = 0;
        for (int i = 0; i < part.length(); i++) n = n * 62 + DIGITS.indexOf(part.charAt(i));
        // The server answers with the right one (330).
        return n < 1 || n > 999 ? 23 : n;
    }

    static String baseFor(String token) {
        return String.format(Locale.ROOT, "https://p%02d-sharedstreams.icloud.com/%s/sharedstreams", partition(token), token);
    }

    /** Posts to one of the album's endpoints, following one move to another partition. */
    private Object call(String token, String endpoint, Object body, Cancel cancel) throws IOException {
        String address = base != null ? base : baseFor(token);
        byte[] payload = AlbumHttp.jsonBody(body);
        Map<String, String> headers = new HashMap<String, String>();
        headers.put("Origin", "https://www.icloud.com");
        for (int attempt = 0; attempt < 2; attempt++) {
            URL target = AlbumHttp.parseUrl(address + "/" + endpoint);
            if (target == null || !STREAM_HOST.matcher(target.getHost().toLowerCase(Locale.ROOT)).matches()
                    || !AlbumHttp.trustedHost(target, "icloud.com")) {
                throw new AlbumException(AlbumException.Reason.SERVER);
            }
            AlbumHttp.Reply reply = AlbumHttp.call("POST", target, "text/plain", payload, headers, cancel);
            if (reply.status == 330) {
                // The album lives in another partition.
                String host;
                try {
                    host = Json.string(Json.get(Json.parse(reply.text()), "X-Apple-MMe-Host"));
                } catch (Json.ParseException e) {
                    throw new AlbumException(AlbumException.Reason.SERVER);
                }
                if (host == null || !STREAM_HOST.matcher(host).matches()) throw new AlbumException(AlbumException.Reason.SERVER);
                address = "https://" + host + "/" + token + "/sharedstreams";
                continue;
            }
            Object json = AlbumHttp.jsonReply(reply);
            base = address;
            return json;
        }
        throw new AlbumException(AlbumException.Reason.SERVER);
    }

    /** The copy of an item with the most bytes (never a video's poster frame): {checksum, fileSize}, or null. */
    static String[] bestDerivative(Map<String, Object> derivatives) {
        List<String> keys = new ArrayList<String>(derivatives.keySet());
        Collections.sort(keys);
        String[] best = null;
        long bestSize = -1;
        for (String key : keys) {
            Object d = derivatives.get(key);
            String checksum = Json.stringOr(Json.get(d, "checksum"), "");
            if (key.equals("PosterFrame") || checksum.isEmpty()) continue;
            Object raw = Json.get(d, "fileSize");
            long size = raw instanceof String ? parseLong((String) raw) : Json.number(raw, 0);
            if (size > bestSize) {
                best = new String[] {checksum, Long.toString(size)};
                bestSize = size;
            }
        }
        return best;
    }

    private static long parseLong(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static long seconds(String rfc3339) {
        if (rfc3339 == null) return 0;
        try {
            long t = java.time.OffsetDateTime.parse(rfc3339).toEpochSecond();
            return t > 0 ? t : 0;
        } catch (java.time.format.DateTimeParseException e) {
            return 0;
        }
    }

    @Override
    Albums.Album expand(Albums.Found found, Cancel cancel) throws IOException {
        String token = token(url);
        Object stream = call(token, "webstream", Json.object("streamCtag", null), cancel);
        List<Albums.Item> items = new ArrayList<Albums.Item>();
        Set<String> seen = new HashSet<String>();
        for (Object photo : Json.list(Json.get(stream, "photos"))) {
            String guid = Json.stringOr(Json.get(photo, "photoGuid"), "");
            String[] best = bestDerivative(Json.map(Json.get(photo, "derivatives")));
            if (best == null || guid.isEmpty() || seen.contains(guid) || containsAny(guid + best[0], "/ ")) continue;
            seen.add(guid);
            items.add(new Albums.Item(guid + "/" + best[0], "", "video".equals(Json.get(photo, "mediaAssetType")),
                    parseLong(best[1]), seconds(Json.string(Json.get(photo, "dateCreated")))));
        }
        found.onFound(items.size());
        return capped(Albums.ICLOUD_SHARED_ALBUM, Albums.cleanTitle(Json.string(Json.get(stream, "streamName"))), true, items);
    }

    private static boolean containsAny(String s, String chars) {
        for (int i = 0; i < chars.length(); i++) if (s.indexOf(chars.charAt(i)) >= 0) return true;
        return false;
    }

    @Override
    Downloader.Fetched fetch(Albums.Item item, Sink sink, Downloader.Progress progress, Cancel cancel) throws IOException {
        String token = token(url);
        int slash = item.ref.indexOf('/');
        if (slash <= 0 || slash == item.ref.length() - 1) throw new AlbumException(AlbumException.Reason.INVALID);
        String guid = item.ref.substring(0, slash);
        String checksum = item.ref.substring(slash + 1);
        // Download addresses last about an hour, so each item gets a fresh one.
        Object assets = call(token, "webasseturls", Json.object("photoGuids", Json.array(guid)), cancel);
        Object asset = Json.get(Json.get(assets, "items"), checksum);
        // Removed from the album since it was listed.
        if (asset == null) throw new AlbumException(AlbumException.Reason.NOT_FOUND, "This item is no longer in the album.");
        String location = Json.stringOr(Json.get(asset, "url_location"), "");
        String path = Json.stringOr(Json.get(asset, "url_path"), "");
        URL target = AlbumHttp.parseUrl("https://" + location + path);
        if (target == null || !path.startsWith("/") || !AlbumHttp.trustedHost(target, "icloud-content.com")) {
            throw new AlbumException(AlbumException.Reason.SERVER);
        }
        return Downloader.fetch(Albums.itemRequest(target, item.video ? "video" : "photo", false, item.date), sink, progress, cancel);
    }
}
