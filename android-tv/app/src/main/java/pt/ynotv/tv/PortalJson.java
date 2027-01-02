package pt.ynotv.tv;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.IOException;
import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static pt.ynotv.tv.Network.object;
import static pt.ynotv.tv.Network.text;
import static pt.ynotv.tv.Network.yes;

/** Stalker wraps responses in js, data or both. Stream large arrays one row at a time. */
final class PortalJson {
    private PortalJson() {}

    static JsonObject reply(JsonReader reader) throws IOException {
        JsonElement element = Network.read(reader);
        for (int i = 0; i < 4; i++) {
            JsonObject obj = object(element);
            if (obj == null) break;
            checkAccess(obj);
            if (obj.has("js")) element = obj.get("js");
            else if (obj.has("data") && obj.get("data").isJsonObject() && !obj.has("token")) element = obj.get("data");
            else return obj;
        }
        if (element != null && element.isJsonPrimitive()) {
            String val = element.getAsString();
            if (authMessage(val) || "false".equals(val)) throw new StalkerPortal.AccessDenied();
            JsonObject result = new JsonObject();
            result.addProperty("cmd", val);
            return result;
        }
        throw new IOException("Unrecognized portal response.");
    }

    static boolean authMessage(String value) {
        String s = value.toLowerCase(Locale.ROOT);
        return s.contains("authorization failed") || s.contains("not authorized")
                || s.contains("unauthorized") || s.contains("invalid token") || s.contains("token expired")
                || s.contains("access denied") || s.contains("authentication failed") || s.contains("subscription expired");
    }

    private static void checkAccess(JsonObject obj) throws IOException {
        if (yes(obj, "blocked") || yes(obj, "not_valid_token") || yes(obj, "auth_required")
                || "false".equalsIgnoreCase(text(obj, "authorized")) || "0".equals(text(obj, "authorized"))
                || authMessage(text(obj, "error")) || authMessage(text(obj, "message"))) {
            throw new StalkerPortal.AccessDenied();
        }
        if (hasError(text(obj, "error"))) throw new IOException("Portal rejected the request.");
    }

    private static boolean hasError(String s) {
        return !s.isEmpty() && !s.equals("0") && !s.equalsIgnoreCase("false") && !s.equalsIgnoreCase("none");
    }

    private interface Rows {
        void add(JsonObject item, String key) throws IOException;
    }

    private static final class Envelope {
        int total = -1;
        int pageSize;
        int pages;
        int rows;
        boolean found;
    }

    private static int number(JsonReader r) throws IOException {
        if (r.peek() != JsonToken.STRING && r.peek() != JsonToken.NUMBER) {
            r.skipValue();
            return -1;
        }
        try { return Integer.parseInt(r.nextString()); }
        catch (NumberFormatException ignored) { return -1; }
    }

    private static void walk(JsonReader in, Rows rows, Envelope result, Set<String> ids,
                             String channel, int depth) throws IOException {
        if (depth > 6) throw new IOException("Invalid portal envelope.");
        if (in.peek() == JsonToken.BEGIN_ARRAY) {
            in.beginArray();
            result.found = true;
            while (in.hasNext()) {
                JsonObject item = object(Network.read(in));
                if (item != null) {
                    result.rows++;
                    rows.add(item, channel);
                }
            }
            in.endArray();
        } else if (in.peek() == JsonToken.BEGIN_OBJECT) {
            in.beginObject();
            while (in.hasNext()) {
                String key = in.nextName();
                if ("js".equals(key) || "data".equals(key) || "channels".equals(key) || "programs".equals(key)) {
                    walk(in, rows, result, ids, channel, depth + 1);
                } else if (ids != null && ids.contains(key)) {
                    walk(in, rows, result, ids, key, depth + 1);
                } else if ("total_items".equals(key)) {
                    result.total = number(in);
                } else if ("max_page_items".equals(key)) {
                    result.pageSize = number(in);
                } else if ("pages".equals(key)) {
                    result.pages = number(in);
                } else if ("error".equals(key) || "message".equals(key) || "not_valid_token".equals(key)
                        || "blocked".equals(key) || "auth_required".equals(key) || "authorized".equals(key)) {
                    JsonElement value = Network.read(in);
                    JsonObject status = new JsonObject();
                    status.add(key, value);
                    checkAccess(status);
                } else {
                    in.skipValue();
                }
            }
            in.endObject();
        } else {
            JsonElement value = Network.read(in);
            if (value != null && value.isJsonPrimitive() && authMessage(value.getAsString())) {
                throw new StalkerPortal.AccessDenied();
            }
        }
    }

    static Map<String,String> groups(JsonReader in) throws IOException {
        Map<String,String> groups = new HashMap<>();
        walk(in, (item, ignored) -> {
            String id = text(item, "id");
            String title = text(item, "title", "name", "alias");
            if (groups.size() >= 10_000 || title.length() > 512 || id.length() > 128) {
                throw new IOException("Too many groups.");
            }
            if (!id.isEmpty() && !title.isEmpty()) groups.put(id, title);
        }, new Envelope(), null, "", 0);
        return groups;
    }

    static final class Page {
        final List<Channel> channels = new ArrayList<>();
        private final Envelope meta = new Envelope();
        boolean found() { return meta.found; }
        int total() { return meta.total; }
        int pages() { return meta.pages; }
        int size() { return meta.rows; }
        int pageSize() { return meta.pageSize; }
    }

    static Page channels(JsonReader in, Map<String,String> groups) throws IOException {
        Page page = new Page();
        Set<String> seen = new HashSet<>();
        walk(in, (c, ignored) -> {
            String id = text(c, "id", "ch_id");
            String cmd = text(c, "cmd", "url");
            if (id.isEmpty() || cmd.isEmpty() || "false".equals(cmd) || !seen.add(id)) return;
            if (seen.size() > 50_000 || cmd.length() > 16_384 || id.length() > 128) {
                throw new IOException("Portal channel limit reached.");
            }
            if (yes(c, "locked") || yes(c, "lock") || yes(c, "censored")) return;
            String group = groups.get(text(c, "tv_genre_id"));
            if (group == null) group = groups.get(text(c, "genre_id"));
            if (group == null) group = text(c, "genre_title", "group_title");
            String name = text(c, "name", "title");
            String logo = text(c, "logo"), guideId = text(c, "xmltv_id", "tvg_id");
            if (name.length() > 512 || group.length() > 512 || logo.length() > 8192 || guideId.length() > 512)
                throw new IOException("Invalid channel details.");
            page.channels.add(Channel.portal(id, name.isEmpty() ? "Channel " + id : name,
                    group, logo, guideId, cmd,
                    yes(c, "use_http_tmp_link") || yes(c, "use_load_balancing")));
        }, page.meta, null, "", 0);
        return page;
    }

    static Guide guide(JsonReader in, Set<String> ids, long now) throws IOException {
        Guide.Builder result = new Guide.Builder(true, now);
        ZoneId zone = ZoneId.systemDefault();
        walk(in, (p, key) -> {
            String channel = key.isEmpty() ? text(p, "ch_id", "channel_id") : key;
            if (!ids.contains(channel)) return;
            String title = text(p, "name", "title");
            long start = timestamp(p, "start_timestamp", "time", zone);
            long stop = timestamp(p, "stop_timestamp", "time_to", zone);
            if (stop <= 0 && start > 0) {
                try { stop = start + Long.parseLong(text(p, "duration")) * 1000L; }
                catch (NumberFormatException ignored) { return; }
            }
            result.add(channel, title, start, stop, text(p, "descr", "description"));
        }, new Envelope(), ids, "", 0);
        return result.build();
    }

    private static long timestamp(JsonObject row, String unix, String local, ZoneId zone) {
        try {
            long value = Long.parseLong(text(row, unix));
            if (value > 0) return value < 100_000_000_000L ? value * 1000L : value;
        } catch (NumberFormatException ignored) { }
        try {
            return LocalDateTime.parse(text(row, local).replace(' ', 'T')).atZone(zone).toInstant().toEpochMilli();
        } catch (DateTimeException ignored) { return 0; }
    }
}
