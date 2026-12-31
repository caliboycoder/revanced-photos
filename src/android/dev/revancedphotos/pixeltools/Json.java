package dev.revancedphotos.pixeltools;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A small JSON reader and writer, so the code that reads the answers of photo services runs the same on a
 * phone and on the plain JVM that tests it (Android's own org.json is not there). Objects are
 * {@code Map<String, Object>} in the order they came, arrays are {@code List<Object>}, numbers are
 * {@code Long} when they are whole and fit and {@code Double} otherwise, and JSON null is Java null. No
 * Android classes.
 */
final class Json {
    private Json() {}

    /** The text is not JSON, or is nested deeper than anything a service sends. */
    static final class ParseException extends Exception {
        ParseException(String message, int at) {
            super(message + " at " + at);
        }
    }

    private static final int MAX_DEPTH = 100;

    /** Reads one JSON value; anything but white space after it is an error. */
    static Object parse(String text) throws ParseException {
        return new Reader(text, false).read();
    }

    /** Reads the first JSON value and ignores whatever follows it. */
    static Object parseFirst(String text) throws ParseException {
        return new Reader(text, true).read();
    }

    // ---- reading helpers: a missing or mistyped part is null or empty, never an exception ------------------

    /** Element `index` of a JSON array, or null. */
    static Object at(Object array, int index) {
        if (!(array instanceof List)) return null;
        List<?> list = (List<?>) array;
        return index >= 0 && index < list.size() ? list.get(index) : null;
    }

    /** Member `key` of a JSON object, or null. */
    static Object get(Object object, String key) {
        return object instanceof Map ? ((Map<?, ?>) object).get(key) : null;
    }

    static String string(Object value) {
        return value instanceof String ? (String) value : null;
    }

    static String stringOr(Object value, String fallback) {
        return value instanceof String ? (String) value : fallback;
    }

    /** A number as a long (fractions are cut), or `fallback` when the value is not a number. */
    static long number(Object value, long fallback) {
        if (value instanceof Long) return (Long) value;
        if (value instanceof Double) return (long) (double) (Double) value;
        return fallback;
    }

    static boolean bool(Object value) {
        return Boolean.TRUE.equals(value);
    }

    /** The elements of a JSON array; an empty list for anything else. */
    @SuppressWarnings("unchecked")
    static List<Object> list(Object value) {
        return value instanceof List ? (List<Object>) value : new ArrayList<Object>();
    }

    /** The members of a JSON object; an empty map for anything else. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Object value) {
        return value instanceof Map ? (Map<String, Object>) value : new LinkedHashMap<String, Object>();
    }

    // ---- writing -------------------------------------------------------------------------------------------

    /** A JSON array of the arguments. */
    static List<Object> array(Object... items) {
        List<Object> list = new ArrayList<Object>(items.length);
        for (Object item : items) list.add(item);
        return list;
    }

    /** A JSON object from alternating keys and values. */
    static Map<String, Object> object(Object... keysAndValues) {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        for (int i = 0; i + 1 < keysAndValues.length; i += 2) map.put((String) keysAndValues[i], keysAndValues[i + 1]);
        return map;
    }

    /** JSON text for null, booleans, numbers, strings, {@code Map}s and {@code List}s. */
    static String write(Object value) {
        StringBuilder out = new StringBuilder();
        write(value, out);
        return out.toString();
    }

    private static void write(Object value, StringBuilder out) {
        if (value == null) {
            out.append("null");
        } else if (value instanceof Boolean) {
            out.append(((Boolean) value) ? "true" : "false");
        } else if (value instanceof Double || value instanceof Float) {
            double d = ((Number) value).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) throw new IllegalArgumentException("not a JSON number: " + d);
            out.append(d == Math.rint(d) && Math.abs(d) < 1e15 ? Long.toString((long) d) : Double.toString(d));
        } else if (value instanceof Number) {
            out.append(((Number) value).longValue());
        } else if (value instanceof CharSequence) {
            writeString(value.toString(), out);
        } else if (value instanceof Map) {
            out.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : ((Map<?, ?>) value).entrySet()) {
                if (!first) out.append(',');
                first = false;
                writeString(String.valueOf(e.getKey()), out);
                out.append(':');
                write(e.getValue(), out);
            }
            out.append('}');
        } else if (value instanceof Iterable) {
            out.append('[');
            boolean first = true;
            for (Object item : (Iterable<?>) value) {
                if (!first) out.append(',');
                first = false;
                write(item, out);
            }
            out.append(']');
        } else {
            throw new IllegalArgumentException("not a JSON value: " + value.getClass().getName());
        }
    }

    private static void writeString(String s, StringBuilder out) {
        out.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': out.append("\\\""); break;
                case '\\': out.append("\\\\"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\t': out.append("\\t"); break;
                case '\b': out.append("\\b"); break;
                case '\f': out.append("\\f"); break;
                default:
                    if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
                    else out.append(c);
            }
        }
        out.append('"');
    }

    // ---- the reader ----------------------------------------------------------------------------------------

    private static final class Reader {
        private final String s;
        private final boolean allowTrailing;
        private int pos;

        Reader(String s, boolean allowTrailing) {
            this.s = s;
            this.allowTrailing = allowTrailing;
        }

        Object read() throws ParseException {
            skipSpace();
            Object value = value(0);
            skipSpace();
            if (!allowTrailing && pos != s.length()) throw new ParseException("Unexpected text after the value", pos);
            return value;
        }

        private void skipSpace() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\n' || c == '\r' || c == '\t') pos++;
                else break;
            }
        }

        private Object value(int depth) throws ParseException {
            if (depth > MAX_DEPTH) throw new ParseException("Nested too deeply", pos);
            if (pos >= s.length()) throw new ParseException("Unexpected end", pos);
            char c = s.charAt(pos);
            switch (c) {
                case '{': return object(depth);
                case '[': return array(depth);
                case '"': return string();
                case 't': literal("true"); return Boolean.TRUE;
                case 'f': literal("false"); return Boolean.FALSE;
                case 'n': literal("null"); return null;
                default:
                    if (c == '-' || (c >= '0' && c <= '9')) return number();
                    throw new ParseException("Unexpected character '" + c + "'", pos);
            }
        }

        private void literal(String word) throws ParseException {
            if (!s.startsWith(word, pos)) throw new ParseException("Expected " + word, pos);
            pos += word.length();
        }

        private Map<String, Object> object(int depth) throws ParseException {
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            pos++;
            skipSpace();
            if (pos < s.length() && s.charAt(pos) == '}') {
                pos++;
                return map;
            }
            while (true) {
                skipSpace();
                if (pos >= s.length() || s.charAt(pos) != '"') throw new ParseException("Expected a member name", pos);
                String key = string();
                skipSpace();
                if (pos >= s.length() || s.charAt(pos) != ':') throw new ParseException("Expected ':'", pos);
                pos++;
                skipSpace();
                map.put(key, value(depth + 1));
                skipSpace();
                if (pos >= s.length()) throw new ParseException("Unexpected end", pos);
                char c = s.charAt(pos++);
                if (c == '}') return map;
                if (c != ',') throw new ParseException("Expected ',' or '}'", pos - 1);
            }
        }

        private List<Object> array(int depth) throws ParseException {
            List<Object> list = new ArrayList<Object>();
            pos++;
            skipSpace();
            if (pos < s.length() && s.charAt(pos) == ']') {
                pos++;
                return list;
            }
            while (true) {
                skipSpace();
                list.add(value(depth + 1));
                skipSpace();
                if (pos >= s.length()) throw new ParseException("Unexpected end", pos);
                char c = s.charAt(pos++);
                if (c == ']') return list;
                if (c != ',') throw new ParseException("Expected ',' or ']'", pos - 1);
            }
        }

        private String string() throws ParseException {
            pos++;
            StringBuilder out = new StringBuilder();
            while (true) {
                if (pos >= s.length()) throw new ParseException("Unterminated string", pos);
                char c = s.charAt(pos++);
                if (c == '"') return out.toString();
                if (c < 0x20) throw new ParseException("Control character in a string", pos - 1);
                if (c != '\\') {
                    out.append(c);
                    continue;
                }
                if (pos >= s.length()) throw new ParseException("Unterminated string", pos);
                char e = s.charAt(pos++);
                switch (e) {
                    case '"': out.append('"'); break;
                    case '\\': out.append('\\'); break;
                    case '/': out.append('/'); break;
                    case 'b': out.append('\b'); break;
                    case 'f': out.append('\f'); break;
                    case 'n': out.append('\n'); break;
                    case 'r': out.append('\r'); break;
                    case 't': out.append('\t'); break;
                    case 'u': {
                        if (pos + 4 > s.length()) throw new ParseException("Short \\u escape", pos);
                        int code = 0;
                        for (int i = 0; i < 4; i++) {
                            int digit = Character.digit(s.charAt(pos + i), 16);
                            if (digit < 0) throw new ParseException("Bad \\u escape", pos);
                            code = code * 16 + digit;
                        }
                        pos += 4;
                        out.append((char) code);
                        break;
                    }
                    default: throw new ParseException("Bad escape \\" + e, pos - 1);
                }
            }
        }

        private Object number() throws ParseException {
            int start = pos;
            if (s.charAt(pos) == '-') pos++;
            int digits = 0;
            while (pos < s.length() && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') {
                pos++;
                digits++;
            }
            if (digits == 0) throw new ParseException("Expected a digit", pos);
            boolean whole = true;
            if (pos < s.length() && s.charAt(pos) == '.') {
                whole = false;
                pos++;
                int fraction = 0;
                while (pos < s.length() && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') {
                    pos++;
                    fraction++;
                }
                if (fraction == 0) throw new ParseException("Expected a digit after '.'", pos);
            }
            if (pos < s.length() && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                whole = false;
                pos++;
                if (pos < s.length() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) pos++;
                int exponent = 0;
                while (pos < s.length() && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') {
                    pos++;
                    exponent++;
                }
                if (exponent == 0) throw new ParseException("Expected a digit in the exponent", pos);
            }
            String text = s.substring(start, pos);
            if (whole) {
                try {
                    return Long.valueOf(text);
                } catch (NumberFormatException tooBig) {
                    // Falls through to a double.
                }
            }
            try {
                return Double.valueOf(text);
            } catch (NumberFormatException e) {
                throw new ParseException("Bad number", start);
            }
        }
    }
}
