package pt.ynotv.tv;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The viewer's own names, order and hidden channels. The provider's list is never changed. */
final class Overrides {
    private final SharedPreferences prefs;

    Overrides(Context context, String slot) {
        prefs = context.getSharedPreferences("overrides" + slot, Context.MODE_PRIVATE);
    }

    private void put(String key, String value) {
        if (value == null || value.isEmpty()) prefs.edit().remove(key).apply();
        else prefs.edit().putString(key, value).apply();
    }

    String name(String id, String original) { return prefs.getString("n:" + id, original); }
    void rename(String id, String name) { put("n:" + id, name); }
    String groupName(String original) { return prefs.getString("g:" + original, original); }
    void renameGroup(String original, String name) { put("g:" + original, name); }
    String groupOf(String id, String original) { return prefs.getString("m:" + id, original); }
    void move(String id, String group) { put("m:" + id, group); }
    boolean hidden(String id) { return prefs.contains("h:" + id); }
    void hide(String id, String name) { put("h:" + id, name); }
    void unhide(String id) { put("h:" + id, null); }

    Map<String, String> hiddenChannels() {
        Map<String, String> result = new HashMap<>();
        for (Map.Entry<String, ?> entry : prefs.getAll().entrySet())
            if (entry.getKey().startsWith("h:"))
                result.put(entry.getKey().substring(2), String.valueOf(entry.getValue()));
        return result;
    }

    List<String> order(String group) {
        String saved = prefs.getString("o:" + group, "");
        return saved.isEmpty() ? new ArrayList<>() : new ArrayList<>(Arrays.asList(saved.split(",")));
    }

    void order(String group, List<String> ids) { put("o:" + group, String.join(",", ids)); }

    void reset(String id) { prefs.edit().remove("n:" + id).remove("m:" + id).apply(); }
}
