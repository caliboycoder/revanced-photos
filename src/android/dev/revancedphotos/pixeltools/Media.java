package dev.revancedphotos.pixeltools;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * What counts as a photo or a video, decided by MIME type and file extension, and how a name from
 * the outside world is made safe to use as a file name. No Android classes, so a plain JVM can test it.
 */
final class Media {
    private Media() {}

    private static final Set<String> IMAGE_EXTENSIONS = new HashSet<String>(Arrays.asList(
            "jpg", "jpeg", "jpe", "jfif", "png", "gif", "webp", "heic", "heif", "avif", "bmp", "tif", "tiff",
            "dng", "arw", "cr2", "cr3", "nef", "nrw", "orf", "rw2", "raf", "srw", "pef", "raw"));
    private static final Set<String> VIDEO_EXTENSIONS = new HashSet<String>(Arrays.asList(
            "mp4", "m4v", "mov", "3gp", "3g2", "mkv", "webm", "avi", "mpg", "mpeg", "mts", "m2ts", "ts",
            "wmv", "asf", "mod", "tod", "mxf", "ogv", "flv"));

    /** The extension of a file name in lower case, without the dot; empty when there is none. */
    static String extensionOf(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return "";
        return name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    static boolean hasImageExtension(String name) {
        return IMAGE_EXTENSIONS.contains(extensionOf(name));
    }

    static boolean hasVideoExtension(String name) {
        return VIDEO_EXTENSIONS.contains(extensionOf(name));
    }

    /** The media type without parameters and in lower case; empty when there is none. */
    static String baseType(String contentType) {
        if (contentType == null) return "";
        int semicolon = contentType.indexOf(';');
        String type = semicolon >= 0 ? contentType.substring(0, semicolon) : contentType;
        return type.trim().toLowerCase(Locale.ROOT);
    }

    static boolean isImage(String mime, String name) {
        String type = baseType(mime);
        if (type.startsWith("image/")) return true;
        return (type.isEmpty() || isGeneric(type)) && hasImageExtension(name);
    }

    static boolean isVideo(String mime, String name) {
        String type = baseType(mime);
        if (type.startsWith("video/")) return true;
        return (type.isEmpty() || isGeneric(type)) && hasVideoExtension(name);
    }

    /** A photo or a video that Google Photos can take. */
    static boolean isMedia(String mime, String name) {
        return isImage(mime, name) || isVideo(mime, name);
    }

    /** Types that say nothing about the content, so the extension decides. */
    private static boolean isGeneric(String type) {
        return type.equals("application/octet-stream") || type.equals("binary/octet-stream")
                || type.equals("application/x-unknown") || type.equals("application/download");
    }

    /** A MIME type for a file name, from its extension; application/octet-stream when unknown. */
    static String mimeFor(String name) {
        String ext = extensionOf(name);
        switch (ext) {
            case "jpg": case "jpeg": case "jpe": case "jfif": return "image/jpeg";
            case "png": return "image/png";
            case "gif": return "image/gif";
            case "webp": return "image/webp";
            case "heic": return "image/heic";
            case "heif": return "image/heif";
            case "avif": return "image/avif";
            case "bmp": return "image/bmp";
            case "tif": case "tiff": return "image/tiff";
            case "dng": return "image/x-adobe-dng";
            case "mp4": case "m4v": return "video/mp4";
            case "mov": return "video/quicktime";
            case "3gp": return "video/3gpp";
            case "3g2": return "video/3gpp2";
            case "mkv": return "video/x-matroska";
            case "webm": return "video/webm";
            case "avi": return "video/x-msvideo";
            case "mpg": case "mpeg": return "video/mpeg";
            case "mts": case "m2ts": case "ts": return "video/mp2t";
            case "wmv": return "video/x-ms-wmv";
            default:
                if (IMAGE_EXTENSIONS.contains(ext)) return "image/x-" + ext;
                if (VIDEO_EXTENSIONS.contains(ext)) return "video/x-" + ext;
                return "application/octet-stream";
        }
    }

    /** The usual extension of an image or video MIME type, or an empty string. */
    static String extensionFor(String mime) {
        switch (baseType(mime)) {
            case "image/jpeg": case "image/jpg": case "image/pjpeg": return "jpg";
            case "image/png": return "png";
            case "image/gif": return "gif";
            case "image/webp": return "webp";
            case "image/heic": return "heic";
            case "image/heif": return "heif";
            case "image/avif": return "avif";
            case "image/bmp": return "bmp";
            case "image/tiff": return "tif";
            case "image/x-adobe-dng": return "dng";
            case "video/mp4": return "mp4";
            case "video/quicktime": return "mov";
            case "video/3gpp": return "3gp";
            case "video/webm": return "webm";
            case "video/x-matroska": return "mkv";
            case "video/x-msvideo": return "avi";
            case "video/mpeg": return "mpg";
            default: return "";
        }
    }

    /**
     * A name that is safe as a display name: no path parts, no control characters, no characters that file
     * systems reject, no leading dots, at most 120 characters with the extension kept. A name that is
     * nothing but such characters becomes "file".
     */
    static String cleanName(String name) {
        String n = name == null ? "" : name;
        int slash = Math.max(n.lastIndexOf('/'), n.lastIndexOf('\\'));
        if (slash >= 0) n = n.substring(slash + 1);
        StringBuilder out = new StringBuilder(n.length());
        for (int i = 0; i < n.length(); i++) {
            char c = n.charAt(i);
            boolean bad = c < 0x20 || c == 0x7f || "<>:\"|?*".indexOf(c) >= 0;
            out.append(bad ? '_' : c);
        }
        String s = out.toString().trim();
        while (s.startsWith(".")) s = s.substring(1);
        s = s.trim();
        if (s.isEmpty()) return "file";
        if (s.length() > 120) {
            String ext = extensionOf(s);
            String suffix = ext.isEmpty() || ext.length() > 10 ? "" : "." + ext;
            s = s.substring(0, 120 - suffix.length()) + suffix;
        }
        return s;
    }

    /**
     * True for names that are not the person's own photos or videos: anything that starts with a dot (macOS
     * "._name" companions, Android's ".trashed-" and ".pending-" files, ".thumbnails" folders) and the
     * "Thumbs.db" and "desktop.ini" files Windows leaves behind.
     */
    static boolean isJunkName(String name) {
        if (name == null || name.isEmpty()) return true;
        return name.startsWith(".") || name.equalsIgnoreCase("Thumbs.db") || name.equalsIgnoreCase("desktop.ini");
    }
}
