package org.openpnp.telemetry;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

/**
 * Writes plain values as JSON. Anything that is not a plain value is reduced to one first, so that
 * a careless caller cannot make an event that fails to serialise.
 */
public final class Json {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();

    private Json() {}

    public static String write(Object value) {
        return GSON.toJson(value);
    }

    /**
     * @return a copy of the value holding only strings, booleans, finite numbers, lists and
     *         string-keyed maps. NaN and infinities become null; anything else becomes its
     *         string form.
     */
    public static Object plain(Object value) {
        if (value == null || value instanceof String || value instanceof Boolean) {
            return value;
        }
        if (value instanceof Double || value instanceof Float) {
            double d = ((Number) value).doubleValue();
            return Double.isNaN(d) || Double.isInfinite(d) ? null : value;
        }
        if (value instanceof Number) {
            return value;
        }
        if (value instanceof Map) {
            return plainMap((Map<?, ?>) value);
        }
        if (value instanceof Collection) {
            List<Object> list = new ArrayList<>();
            for (Object item : (Collection<?>) value) {
                list.add(plain(item));
            }
            return list;
        }
        return String.valueOf(value);
    }

    public static Map<String, Object> plainMap(Map<?, ?> map) {
        Map<String, Object> copy = new LinkedHashMap<>();
        if (map != null) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                copy.put(String.valueOf(entry.getKey()), plain(entry.getValue()));
            }
        }
        return copy;
    }
}
