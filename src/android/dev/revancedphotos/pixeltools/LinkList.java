package dev.revancedphotos.pixeltools;

import java.net.MalformedURLException;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Turns pasted text into the list of links to fetch. Links are separated by whitespace; punctuation that
 * chat apps and sentences put around a link is removed, anything that is not an http or https link is
 * reported instead of being dropped silently, and a link that appears twice is kept once. No Android
 * classes, so a plain JVM can test it.
 */
final class LinkList {
    private LinkList() {}

    /** The outcome of parsing: the usable links in order of appearance, and what was refused and why. */
    static final class Result {
        final List<String> links = new ArrayList<String>();
        final List<String> refused = new ArrayList<String>();
        int duplicates;
    }

    static Result parse(String text) {
        Result result = new Result();
        if (text == null) return result;
        Set<String> seen = new LinkedHashSet<String>();
        for (String token : text.split("\\s+")) {
            String candidate = trimDecoration(token);
            if (candidate.isEmpty()) continue;
            String problem = problemWith(candidate);
            if (problem != null) {
                result.refused.add(shorten(candidate) + " \u2013 " + problem);
                continue;
            }
            if (!seen.add(candidate)) {
                result.duplicates++;
                continue;
            }
            result.links.add(candidate);
        }
        return result;
    }

    /** Removes the quotes, brackets and sentence punctuation that surround a pasted link. */
    static String trimDecoration(String token) {
        String s = token.trim();
        int start = 0;
        while (start < s.length() && "<\"'(\u201c\u2018[".indexOf(s.charAt(start)) >= 0) start++;
        int end = s.length();
        while (end > start) {
            char c = s.charAt(end - 1);
            boolean punctuation = ".,;:!?>\"'\u201d\u2019]".indexOf(c) >= 0;
            // A closing parenthesis belongs to the link only while it closes one the link opened.
            boolean unmatchedParenthesis = c == ')' && closingOutnumbersOpening(s, start, end);
            if (!punctuation && !unmatchedParenthesis) break;
            end--;
        }
        return s.substring(start, end);
    }

    private static boolean closingOutnumbersOpening(String s, int start, int end) {
        int opening = 0;
        int closing = 0;
        for (int i = start; i < end; i++) {
            char c = s.charAt(i);
            if (c == '(') opening++;
            else if (c == ')') closing++;
        }
        return closing > opening;
    }

    /** Why a candidate cannot be fetched, or null when it can. */
    static String problemWith(String candidate) {
        String lower = candidate.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return "not an http or https link";
        URL url;
        try {
            url = new URL(candidate);
        } catch (MalformedURLException e) {
            return "not a valid link";
        }
        String host = url.getHost();
        if (host == null || host.isEmpty()) return "has no host name";
        if (url.getUserInfo() != null) return "contains a user name or password";
        return null;
    }

    private static String shorten(String s) {
        return s.length() <= 60 ? s : s.substring(0, 57) + "\u2026";
    }
}
