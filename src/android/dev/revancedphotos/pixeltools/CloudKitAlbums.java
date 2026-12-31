package dev.revancedphotos.pixeltools;

import java.io.IOException;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * iCloud Links ("Copy iCloud Link" in Photos: share.icloud.com/photos/GUID) and the newer iCloud Shared
 * Albums (photos.icloud.com/shared/album/GUID), read through the public CloudKit endpoints iCloud.com
 * uses for people without an Apple Account. A link resolves to a zone and a token that lasts about 20
 * minutes; the items are the "master" records of the photos, with the original file. A Live Photo is
 * saved as its still image: Google Photos on Android has no Live Photo, and a separate clip would be one
 * more item in the library for every photo. No Android classes.
 */
final class CloudKitAlbums extends Albums.Source {
    private static final Pattern GUID = Pattern.compile("^[0-9A-Za-z_-]{10,64}$");
    private static final Pattern CK_HOST = Pattern.compile("^p[0-9]{1,3}-ckdatabasews\\.icloud\\.com$");
    private static final String CLOUDKIT = "https://ckdatabasews.icloud.com";
    private static final String CONTAINER = "/database/1/com.apple.photos.cloud/production/";
    /** Photos asked for per query (each comes with its master record). */
    private static final int PAGE = 100;
    private static final long MINUTE = 60_000L;

    /** A resolved link: where and with which token its records are read. */
    private static final class Share {
        final String base;
        final String scope;
        final String token;
        final Map<String, Object> zone;
        /** How many photos the album says it holds, 0 when it does not say. */
        final long count;
        final String title;
        final long expires;

        Share(String base, String scope, String token, Map<String, Object> zone, long count, String title, long expires) {
            this.base = base;
            this.scope = scope;
            this.token = token;
            this.zone = zone;
            this.count = count;
            this.title = title;
            this.expires = expires;
        }
    }

    private volatile Share share;

    CloudKitAlbums(URL url) {
        super(url);
    }

    @Override
    String kind() {
        return Albums.ICLOUD_LINK;
    }

    /** The link's GUID: in the path of share.icloud.com and photos.icloud.com links, after the "#" of icloud.com ones. */
    static String guid(URL u) throws AlbumException {
        String host = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.ROOT);
        String path = u.getPath() == null ? "" : u.getPath();
        String guid;
        if (host.equals("share.icloud.com")) {
            guid = path.startsWith("/photos/") ? path.substring("/photos/".length()) : path;
        } else if (host.equals("photos.icloud.com")) {
            // "/shared/album/GUID"
            String[] parts = path.replaceAll("^/+|/+$", "").split("/");
            guid = parts.length >= 2 && parts[0].equals("shared") ? parts[parts.length - 1] : "";
        } else {
            guid = u.getRef() == null ? "" : u.getRef();
            if (guid.startsWith("/")) guid = guid.substring(1);
        }
        for (int i = 0; i < guid.length(); i++) {
            if ("/?&#".indexOf(guid.charAt(i)) >= 0) {
                guid = guid.substring(0, i);
                break;
            }
        }
        if (!GUID.matcher(guid).matches()) throw new AlbumException(AlbumException.Reason.UNSUPPORTED);
        return guid;
    }

    // ---- records -------------------------------------------------------------------------------------------

    private static Map<String, Object> field(Object record, String name) {
        return Json.map(Json.get(Json.get(record, "fields"), name));
    }

    private static long number(Object record, String name) {
        return Json.number(field(record, name).get("value"), 0);
    }

    /** A text field; the ones iCloud encrypts ("...Enc", ENCRYPTED_BYTES) arrive as base64 of UTF-8. */
    private static String text(Object record, String name) {
        Map<String, Object> f = field(record, name);
        Object value = f.get("value");
        if (!(value instanceof String)) return "";
        String s = (String) value;
        if ("ENCRYPTED_BYTES".equals(f.get("type")) || name.endsWith("Enc")) {
            try {
                byte[] bytes = java.util.Base64.getDecoder().decode(s);
                return java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                        .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                        .decode(java.nio.ByteBuffer.wrap(bytes)).toString();
            } catch (IllegalArgumentException | java.nio.charset.CharacterCodingException e) {
                return "";
            }
        }
        return s;
    }

    /** A file of a record: its download address (with "${f}" for the file name) and its size. */
    private static final class Asset {
        final String downloadUrl;
        final long size;

        Asset(String downloadUrl, long size) {
            this.downloadUrl = downloadUrl;
            this.size = size;
        }
    }

    private static Asset asset(Object record, String name) {
        Object value = field(record, name).get("value");
        String address = Json.stringOr(Json.get(value, "downloadURL"), "");
        return address.isEmpty() ? null : new Asset(address, Json.number(Json.get(value, "size"), 0));
    }

    private static String reference(Object record, String name) {
        return Json.stringOr(Json.get(field(record, name).get("value"), "recordName"), "");
    }

    private static String recordName(Object record) {
        return Json.stringOr(Json.get(record, "recordName"), "");
    }

    private static boolean isVideoType(String type) {
        String t = type.toLowerCase(Locale.ROOT);
        return t.contains("movie") || t.contains("mpeg-4") || t.contains("video") || t.contains("m4v") || t.contains("avi");
    }

    private static AlbumException failure(String code) {
        switch (code) {
            case "NOT_FOUND":
            case "ZONE_NOT_FOUND":
            case "UNKNOWN_ITEM":
                return new AlbumException(AlbumException.Reason.NOT_FOUND);
            case "ACCESS_DENIED":
            case "AUTHENTICATION_FAILED":
            case "AUTHENTICATION_REQUIRED":
            case "PERMISSION_FAILURE":
                return new AlbumException(AlbumException.Reason.AUTH);
            default:
                return new AlbumException(AlbumException.Reason.SERVER);
        }
    }

    // ---- calls ---------------------------------------------------------------------------------------------

    private static Object post(String address, Object body, Cancel cancel) throws IOException {
        Map<String, String> headers = new HashMap<String, String>();
        headers.put("Origin", "https://www.icloud.com");
        return AlbumHttp.jsonReply(AlbumHttp.call("POST", AlbumHttp.url(address), "text/plain", AlbumHttp.jsonBody(body), headers, cancel));
    }

    /**
     * The link resolved to a zone and a token. The one resolved before is reused until it is about to run
     * out, unless it is `stale`: the one a call was refused with, which another thread may have replaced
     * already.
     */
    private synchronized Share resolve(String guid, Share stale, Cancel cancel) throws IOException {
        if (share != null && share != stale && System.currentTimeMillis() < share.expires) return share;
        Object reply = post(CLOUDKIT + CONTAINER + "public/records/resolve?remapEnums=true&getCurrentSyncToken=true",
                Json.object("shortGUIDs", Json.array(Json.object("value", guid))), cancel);
        List<Object> results = Json.list(Json.get(reply, "results"));
        if (results.size() != 1) throw new AlbumException(AlbumException.Reason.SERVER);
        Object r = results.get(0);
        String code = Json.stringOr(Json.get(r, "serverErrorCode"), "");
        // An expired link is NOT_FOUND.
        if (!code.isEmpty()) throw failure(code);
        Object access = Json.get(r, "anonymousPublicAccess");
        String token = Json.stringOr(Json.get(access, "token"), "");
        // Shared with particular people, not "anyone with the link".
        if (Json.bool(Json.get(r, "requireAppleLogin")) || !(access instanceof Map) || token.isEmpty()) {
            throw new AlbumException(AlbumException.Reason.AUTH);
        }
        String container = Json.stringOr(Json.get(r, "containerIdentifier"), "");
        if (!container.isEmpty() && !container.equals("com.apple.photos.cloud")) {
            throw new AlbumException(AlbumException.Reason.UNSUPPORTED);
        }
        String partition = Json.stringOr(Json.get(access, "databasePartition"), "");
        URL base = AlbumHttp.parseUrl(partition);
        if (base == null || !(base.getPath().isEmpty() || base.getPath().equals("/"))
                || !CK_HOST.matcher(base.getHost().toLowerCase(Locale.ROOT)).matches() || !AlbumHttp.trustedHost(base, "icloud.com")) {
            throw new AlbumException(AlbumException.Reason.SERVER);
        }
        String scope = Json.stringOr(Json.get(r, "databaseScope"), "").toLowerCase(Locale.ROOT);
        Map<String, Object> zone = Json.map(Json.get(r, "zoneID"));
        // CMM-... for iCloud Links, SharedCollection-... for Shared Albums.
        String zoneName = Json.stringOr(zone.get("zoneName"), "");
        if (!(scope.equals("shared") || scope.equals("public") || scope.equals("private"))
                || !(zoneName.startsWith("CMM") || zoneName.startsWith("SharedCollection-"))) {
            throw new AlbumException(AlbumException.Reason.SERVER);
        }
        // tokenTTL is in milliseconds (1,200,000 for 20 minutes); a value too small for that would be seconds.
        long ttlValue = Json.number(Json.get(access, "tokenTTL"), 0);
        long ttl = ttlValue;
        if (ttl < MINUTE) ttl = ttlValue * 1000;
        if (ttl <= MINUTE || ttl > 15 * MINUTE) ttl = 15 * MINUTE;
        Object root = Json.get(r, "rootRecord");
        Object shareRecord = Json.get(r, "share");
        Share resolved = new Share(partition.endsWith("/") ? partition.substring(0, partition.length() - 1) : partition, scope, token,
                zone, root == null ? 0 : number(root, "assetCount"),
                shareRecord == null ? "" : Albums.cleanTitle(text(shareRecord, "cloudkit.title")),
                System.currentTimeMillis() + ttl - 30_000);
        share = resolved;
        return resolved;
    }

    /** Posts to the link's records endpoint ("query" or "lookup") and returns the records of the answer. */
    private static List<Object> call(Share s, String endpoint, Map<String, Object> body, Cancel cancel) throws IOException {
        body.put("zoneID", s.zone);
        String address = s.base + CONTAINER + s.scope + "/records/" + endpoint + "?getCurrentSyncToken=true&publicAccessAuthToken="
                + Albums.encode(s.token) + "&remapEnums=true";
        Object reply = post(address, body, cancel);
        String code = Json.stringOr(Json.get(reply, "serverErrorCode"), "");
        if (!code.isEmpty()) throw failure(code);
        return Json.list(Json.get(reply, "records"));
    }

    private static Map<String, Object> query(int rank) {
        return Json.object(
                "query", Json.object(
                        "recordType", "CPLAssetAndMasterByAssetDateWithoutHiddenOrDeleted",
                        "filterBy", Json.array(
                                Json.object("fieldName", "direction", "comparator", "EQUALS",
                                        "fieldValue", Json.object("value", "ASCENDING", "type", "STRING")),
                                Json.object("fieldName", "startRank", "comparator", "EQUALS",
                                        "fieldValue", Json.object("value", rank, "type", "INT64")))),
                "resultsLimit", 2 * PAGE);
    }

    @Override
    Albums.Album expand(Albums.Found found, Cancel cancel) throws IOException {
        String guid = guid(url);
        Share s = resolve(guid, share, cancel);
        List<Albums.Item> items = new ArrayList<Albums.Item>();
        Set<String> seen = new HashSet<String>();
        int rank = 0;
        while (items.size() <= Albums.MAX_ITEMS) {
            cancel.check();
            List<Object> records;
            try {
                records = call(s, "query", query(rank), cancel);
            } catch (AlbumException e) {
                if (e.reason != AlbumException.Reason.AUTH) throw e;
                // The link's token lasts 20 minutes; a large album takes longer to read.
                s = resolve(guid, s, cancel);
                records = call(s, "query", query(rank), cancel);
            }
            Map<String, Object> masters = new HashMap<String, Object>();
            for (Object r : records) {
                if ("CPLMaster".equals(Json.get(r, "recordType"))) masters.put(recordName(r), r);
            }
            int assets = 0;
            for (Object r : records) {
                if (!"CPLAsset".equals(Json.get(r, "recordType"))) continue;
                assets++;
                String name = reference(r, "masterRef");
                Object master = masters.get(name);
                // Record names are base64 ("Ab+c/d..."); the reference is only sent back in JSON.
                if (master == null || seen.contains(name) || name.isEmpty() || name.length() > 255) continue;
                Asset original = asset(master, "resOriginalRes");
                if (original == null) continue;
                seen.add(name);
                String file = text(master, "filenameEnc");
                long ms = number(r, "assetDate");
                items.add(new Albums.Item(name, file.isEmpty() ? "" : Media.cleanName(file),
                        isVideoType(text(master, "resOriginalFileType")) || isVideoType(text(master, "itemType")),
                        original.size, ms > 0 ? ms / 1000 : 0));
            }
            found.onFound(items.size());
            if (assets == 0) break;
            rank += assets;
            if (s.count > 0 && rank >= s.count) break;
        }
        return capped(Albums.ICLOUD_LINK, s.title, false, items);
    }

    /** The address of a file of a master record: "${f}" in it stands for the file name. */
    private static URL downloadUrl(Asset asset, String name) throws AlbumException {
        String escaped = Albums.encode(name).replace("+", "%20");
        URL target = AlbumHttp.parseUrl(asset.downloadUrl.replace("${f}", escaped));
        if (target == null || !AlbumHttp.trustedHost(target, "icloud-content.com", "icloud.com")) {
            throw new AlbumException(AlbumException.Reason.SERVER);
        }
        return target;
    }

    @Override
    Downloader.Fetched fetch(Albums.Item item, Sink sink, Downloader.Progress progress, Cancel cancel) throws IOException {
        String guid = guid(url);
        String ref = item.ref;
        if (ref.isEmpty() || ref.length() > 4096) throw new AlbumException(AlbumException.Reason.INVALID);
        Object master = null;
        Share s = null;
        for (int attempt = 0; attempt < 2 && master == null; attempt++) {
            s = resolve(guid, s, cancel);
            List<Object> records;
            try {
                records = call(s, "lookup", Json.object("records", Json.array(Json.object("recordName", ref))), cancel);
            } catch (AlbumException e) {
                // The token ran out; resolve the link again.
                if (e.reason == AlbumException.Reason.AUTH && attempt == 0) continue;
                throw e;
            }
            if (records.size() != 1 || !ref.equals(recordName(records.get(0)))) throw new AlbumException(AlbumException.Reason.SERVER);
            String code = Json.stringOr(Json.get(records.get(0), "serverErrorCode"), "");
            if (!code.isEmpty()) throw failure(code);
            master = records.get(0);
        }
        if (master == null) throw new AlbumException(AlbumException.Reason.AUTH);
        Asset original = asset(master, "resOriginalRes");
        if (original == null) throw new AlbumException(AlbumException.Reason.NOT_FOUND, "This item is no longer in the album.");
        String file = text(master, "filenameEnc");
        String name = file.isEmpty() ? "" : Media.cleanName(file);
        if (name.isEmpty() || !Media.isMedia("", name)) {
            int dot = name.lastIndexOf('.');
            name = "IMG" + (dot >= 0 ? name.substring(dot) : "");
        }
        return Downloader.fetch(Albums.itemRequest(downloadUrl(original, name), name, false, item.date), sink, progress, cancel);
    }
}
