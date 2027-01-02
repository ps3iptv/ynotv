package pt.ynotv.tv;

import android.content.Context;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Continue Watching. Items use Stremio's own library format, so they can be shared with the account.
 * Items from the account are kept whole and only the progress fields are changed.
 */
final class StremioLibrary {
    private static StremioLibrary shared;
    /** One writer, so progress reaches the account in the order it happened. */
    static final ExecutorService WRITER = Executors.newSingleThreadExecutor();

    private final File file;
    private final StremioClient client;
    private final Map<String, JsonObject> items = new LinkedHashMap<>();
    /** Ids changed here that the account has not accepted yet. */
    private final java.util.Set<String> unsent = new java.util.LinkedHashSet<>();

    static synchronized StremioLibrary get(Context context) {
        if (shared == null) shared = new StremioLibrary(context.getApplicationContext());
        return shared;
    }

    private StremioLibrary(Context context) {
        file = new File(context.getFilesDir(), "library.json");
        client = new StremioClient(context);
        if (!file.exists()) return;
        try (Reader in = new InputStreamReader(new java.io.FileInputStream(file), StandardCharsets.UTF_8)) {
            JsonObject saved = JsonParser.parseReader(in).getAsJsonObject();
            for (JsonElement e : StremioClient.array(saved, "items"))
                items.put(StremioClient.text(e.getAsJsonObject(), "_id"), e.getAsJsonObject());
            for (JsonElement e : StremioClient.array(saved, "unsent")) unsent.add(e.getAsString());
        } catch (IOException | RuntimeException damaged) {
            // Start again; the account still has its copy.
        }
    }

    private synchronized void write() {
        JsonArray list = new JsonArray();
        for (JsonObject item : items.values()) list.add(item);
        JsonArray waiting = new JsonArray();
        for (String id : unsent) waiting.add(id);
        JsonObject saved = new JsonObject();
        saved.add("items", list);
        saved.add("unsent", waiting);
        try (Writer out = new OutputStreamWriter(new java.io.FileOutputStream(file), StandardCharsets.UTF_8)) {
            out.write(saved.toString());
        } catch (IOException full) {
            // Progress stays in memory until the next save.
        }
    }

    synchronized void forget() {
        items.clear();
        unsent.clear();
        file.delete();
    }

    private static String now() {
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        return format.format(new Date());
    }

    static long number(JsonObject object, String name) {
        try { return (long) Double.parseDouble(StremioClient.text(object, name)); }
        catch (NumberFormatException missing) { return 0; }
    }

    private static boolean flag(JsonObject object, String name) {
        return "true".equals(StremioClient.text(object, name));
    }

    /** Unfinished items, most recent first. */
    synchronized List<JsonObject> continueWatching() {
        List<JsonObject> result = new ArrayList<>();
        for (JsonObject item : items.values()) {
            if ("other".equals(StremioClient.text(item, "type"))) continue;
            if (flag(item, "removed") && !flag(item, "temp")) continue;
            if (number(StremioClient.object(item, "state"), "timeOffset") <= 0) continue;
            result.add(item);
        }
        result.sort((a, b) -> StremioClient.text(b, "_mtime").compareTo(StremioClient.text(a, "_mtime")));
        return result;
    }

    /** Where to carry on from, or 0. */
    synchronized long resumePosition(String id, String videoId) {
        JsonObject state = StremioClient.object(items.get(id), "state");
        long offset = number(state, "timeOffset");
        return videoId.equals(StremioClient.text(state, "video_id")) && offset > 1_000 ? offset : 0;
    }

    /** Fetch the account's library. Does nothing when not signed in. */
    void pull() throws IOException {
        if (client.authKey().isEmpty()) return;
        JsonArray remote = client.library(null);
        synchronized (this) {
            for (JsonElement e : remote) {
                if (!e.isJsonObject()) continue;
                JsonObject item = e.getAsJsonObject();
                String id = StremioClient.text(item, "_id");
                JsonObject mine = items.get(id);
                if (mine != null && unsent.contains(id)
                        && StremioClient.text(mine, "_mtime").compareTo(StremioClient.text(item, "_mtime")) > 0) continue;
                unsent.remove(id);
                items.put(id, item);
            }
            write();
        }
        push();
    }

    private void push() throws IOException {
        if (client.authKey().isEmpty()) return;
        JsonArray changes = new JsonArray();
        List<String> sending = new ArrayList<>();
        synchronized (this) {
            for (String id : unsent) {
                JsonObject item = items.get(id);
                if (item == null) continue;
                changes.add(item.deepCopy());
                sending.add(id);
            }
        }
        if (changes.size() == 0) return;
        client.saveLibrary(changes);
        synchronized (this) {
            unsent.removeAll(sending);
            write();
        }
    }

    /** The account's newest copy of one item, so another device's changes are not overwritten. */
    private void refresh(String id) {
        if (client.authKey().isEmpty()) return;
        synchronized (this) {
            if (unsent.contains(id)) return;
        }
        try {
            for (JsonElement e : client.library(id)) {
                if (!e.isJsonObject() || !id.equals(StremioClient.text(e.getAsJsonObject(), "_id"))) continue;
                synchronized (this) {
                    items.put(id, e.getAsJsonObject());
                }
            }
        } catch (IOException offline) {
            // Use the copy already here.
        }
    }

    private static JsonObject create(String id, String type, String name, String poster) {
        JsonObject item = new JsonObject();
        item.addProperty("_id", id);
        item.addProperty("name", name);
        item.addProperty("type", type);
        item.addProperty("poster", poster.isEmpty() ? null : poster);
        item.addProperty("posterShape", "poster");
        // Not added to the library, only remembered for Continue Watching.
        item.addProperty("removed", true);
        item.addProperty("temp", true);
        item.addProperty("_ctime", now());
        JsonObject state = new JsonObject();
        for (String field : new String[] {"timeWatched", "timeOffset", "overallTimeWatched", "timesWatched",
                "flaggedWatched", "duration"}) state.addProperty(field, 0);
        state.addProperty("video_id", "");
        state.add("watched", JsonNull.INSTANCE);
        state.addProperty("noNotif", false);
        item.add("state", state);
        JsonObject hints = new JsonObject();
        hints.add("defaultVideoId", JsonNull.INSTANCE);
        hints.add("featuredVideoId", JsonNull.INSTANCE);
        hints.addProperty("hasScheduledVideos", false);
        item.add("behaviorHints", hints);
        return item;
    }

    /**
     * Record playback. Call on {@link #WRITER}.
     *
     * @param watched milliseconds actually played since the last call
     * @param next the following episode when this one is finished, otherwise empty
     */
    void progress(String id, String type, String name, String poster, String videoId,
            long position, long duration, long watched, String next) {
        refresh(id);
        synchronized (this) {
            JsonObject item = items.containsKey(id) ? items.get(id).deepCopy() : create(id, type, name, poster);
            JsonObject state = StremioClient.object(item, "state").deepCopy();
            long played = number(state, "timeWatched"), overall = number(state, "overallTimeWatched");
            if (!videoId.equals(StremioClient.text(state, "video_id"))) {
                state.addProperty("video_id", videoId);
                played = 0;
                state.addProperty("flaggedWatched", 0);
            }
            played += watched;
            overall += watched;
            state.addProperty("duration", duration);
            state.addProperty("timeOffset", position);
            if (number(state, "flaggedWatched") == 0 && played > duration * 0.7) {
                state.addProperty("flaggedWatched", 1);
                state.addProperty("timesWatched", number(state, "timesWatched") + 1);
            }
            if (position > duration * 0.9) {
                if (next.isEmpty()) state.addProperty("timeOffset", 0);
                else {
                    state.addProperty("video_id", next);
                    state.addProperty("timeOffset", 1);
                    played = 0;
                    state.addProperty("flaggedWatched", 0);
                }
            }
            state.addProperty("timeWatched", played);
            state.addProperty("overallTimeWatched", overall);
            state.addProperty("lastWatched", now());
            item.add("state", state);
            item.addProperty("_mtime", now());
            items.put(id, item);
            unsent.add(id);
            write();
        }
        try { push(); }
        catch (IOException later) {
            // Sent with the next change or refresh.
        }
    }

    /** Take an item out of Continue Watching. Call on {@link #WRITER}. */
    void dismiss(String id) {
        refresh(id);
        synchronized (this) {
            if (!items.containsKey(id)) return;
            JsonObject item = items.get(id).deepCopy();
            JsonObject state = StremioClient.object(item, "state").deepCopy();
            state.addProperty("timeOffset", 0);
            item.add("state", state);
            item.addProperty("_mtime", now());
            items.put(id, item);
            unsent.add(id);
            write();
        }
        try { push(); }
        catch (IOException later) {
            // Sent with the next change or refresh.
        }
    }
}
