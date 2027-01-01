package com.kiraieee.gifsave;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Tiny dependency-free JSON parser. Produces LinkedHashMap / ArrayList /
 * String / Double / Boolean / null. Big enough for the Twitter APIs we use,
 * nothing more.
 */
public final class Json {

    private final String s;
    private int i;

    private Json(String s) {
        this.s = s;
    }

    public static Object parse(String text) {
        if (text == null) {
            return null;
        }
        Json p = new Json(text.trim());
        try {
            Object v = p.value();
            return v;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Convenience: navigate "tweet.media.videos.0.url". Missing step -> null. */
    public static Object at(Object o, String path) {
        if (o == null || path == null || path.isEmpty()) {
            return o;
        }
        for (String key : path.split("\\.")) {
            if (o instanceof Map) {
                o = ((Map<?, ?>) o).get(key);
            } else if (o instanceof List) {
                int idx;
                try {
                    idx = Integer.parseInt(key);
                } catch (NumberFormatException e) {
                    return null;
                }
                List<?> l = (List<?>) o;
                if (idx < 0 || idx >= l.size()) {
                    return null;
                }
                o = l.get(idx);
            } else {
                return null;
            }
            if (o == null) {
                return null;
            }
        }
        return o;
    }

    public static String str(Object o) {
        return o instanceof String ? (String) o : null;
    }

    public static double num(Object o, double def) {
        return o instanceof Double ? (Double) o : def;
    }

    public static int intNum(Object o, int def) {
        return o instanceof Double ? (int) Math.round((Double) o) : def;
    }

    private Object value() {
        skipWs();
        char c = s.charAt(i);
        if (c == '{') return object();
        if (c == '[') return array();
        if (c == '"') return string();
        if (c == 't') { expect("true"); return Boolean.TRUE; }
        if (c == 'f') { expect("false"); return Boolean.FALSE; }
        if (c == 'n') { expect("null"); return null; }
        return number();
    }

    private Map<String, Object> object() {
        Map<String, Object> m = new LinkedHashMap<>();
        i++; // {
        skipWs();
        if (s.charAt(i) == '}') { i++; return m; }
        while (true) {
            skipWs();
            String k = string();
            skipWs();
            expect(':');
            Object v = value();
            m.put(k, v);
            skipWs();
            char c = s.charAt(i++);
            if (c == '}') return m;
            if (c != ',') throw new RuntimeException("bad object @" + (i - 1));
        }
    }

    private List<Object> array() {
        List<Object> l = new ArrayList<>();
        i++; // [
        skipWs();
        if (s.charAt(i) == ']') { i++; return l; }
        while (true) {
            l.add(value());
            skipWs();
            char c = s.charAt(i++);
            if (c == ']') return l;
            if (c != ',') throw new RuntimeException("bad array @" + (i - 1));
        }
    }

    private String string() {
        expect('"');
        StringBuilder b = new StringBuilder();
        while (true) {
            char c = s.charAt(i++);
            if (c == '"') return b.toString();
            if (c == '\\') {
                char e = s.charAt(i++);
                switch (e) {
                    case '"': b.append('"'); break;
                    case '\\': b.append('\\'); break;
                    case '/': b.append('/'); break;
                    case 'b': b.append('\b'); break;
                    case 'f': b.append('\f'); break;
                    case 'n': b.append('\n'); break;
                    case 'r': b.append('\r'); break;
                    case 't': b.append('\t'); break;
                    case 'u':
                        b.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                        i += 4;
                        break;
                    default: throw new RuntimeException("bad escape");
                }
            } else {
                b.append(c);
            }
        }
    }

    private Object number() {
        int start = i;
        if (i < s.length() && (s.charAt(i) == '-' || s.charAt(i) == '+')) i++;
        while (i < s.length()) {
            char c = s.charAt(i);
            if ((c >= '0' && c <= '9') || c == '.' || c == 'e' || c == 'E' || c == '-' || c == '+') i++;
            else break;
        }
        return Double.parseDouble(s.substring(start, i));
    }

    private void expect(char c) {
        if (s.charAt(i) != c) throw new RuntimeException("expected " + c + " @" + i);
        i++;
    }

    private void expect(String lit) {
        if (!s.startsWith(lit, i)) throw new RuntimeException("expected " + lit);
        i += lit.length();
    }

    private void skipWs() {
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') i++;
            else break;
        }
    }
}
