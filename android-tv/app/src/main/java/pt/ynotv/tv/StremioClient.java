package pt.ynotv.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/** Small client for the Stremio add-on protocol and the account add-on list. */
final class StremioClient {
    static final String CINEMETA = "https://v3-cinemeta.strem.io/manifest.json";
    private static final String API = "https://api.strem.io/api/";

    static final class Addon {
        final String url;
        final JsonObject manifest;

        Addon(String url, JsonObject manifest) {
            this.url = url;
            this.manifest = manifest;
        }

        String name() {
            String name = text(manifest, "name");
            return name.isEmpty() ? "Add-on" : name;
        }

        /** True if the add-on serves this resource for this type and id. */
        boolean serves(String resource, String type, String id) {
            for (JsonElement entry : array(manifest, "resources")) {
                JsonArray types = array(manifest, "types");
                JsonArray prefixes = array(manifest, "idPrefixes");
                if (entry.isJsonPrimitive()) {
                    if (!resource.equals(entry.getAsString())) continue;
                } else if (entry.isJsonObject()) {
                    JsonObject r = entry.getAsJsonObject();
                    if (!resource.equals(text(r, "name"))) continue;
                    if (r.has("types")) types = array(r, "types");
                    if (r.has("idPrefixes")) prefixes = array(r, "idPrefixes");
                } else continue;
                boolean typeOk = false;
                for (JsonElement t : types) typeOk |= t.isJsonPrimitive() && type.equals(t.getAsString());
                boolean idOk = prefixes.size() == 0;
                for (JsonElement p : prefixes) idOk |= p.isJsonPrimitive() && id.startsWith(p.getAsString());
                if (typeOk && idOk) return true;
            }
            return false;
        }

        String resource(String resource, String type, String id, String extra) {
            String base = url.substring(0, url.length() - "/manifest.json".length());
            return base + "/" + resource + "/" + Uri.encode(type) + "/" + Uri.encode(id, ":")
                    + (extra == null ? "" : "/" + extra) + ".json";
        }
    }

    private final OkHttpClient http = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(45, TimeUnit.SECONDS).build();
    private final SharedPreferences prefs;
    private final Map<String, Addon> loaded = new ConcurrentHashMap<>();

    StremioClient(Context context) {
        prefs = context.getSharedPreferences("stremio", Context.MODE_PRIVATE);
    }

    static String text(JsonObject object, String name) {
        JsonElement value = object == null ? null : object.get(name);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : "";
    }

    static JsonArray array(JsonObject object, String name) {
        JsonElement value = object == null ? null : object.get(name);
        return value != null && value.isJsonArray() ? value.getAsJsonArray() : new JsonArray();
    }

    static JsonObject object(JsonObject object, String name) {
        JsonElement value = object == null ? null : object.get(name);
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : new JsonObject();
    }

    static String normalize(String input) throws IOException {
        String url = input.trim();
        if (url.startsWith("stremio://")) url = "https://" + url.substring("stremio://".length());
        if (!url.startsWith("http://") && !url.startsWith("https://")) url = "https://" + url;
        if (url.endsWith("/configure")) url = url.substring(0, url.length() - "/configure".length());
        if (url.endsWith("/")) url = url.substring(0, url.length() - 1);
        if (!url.endsWith("/manifest.json")) url += "/manifest.json";
        return url;
    }

    private JsonObject send(Request request) throws IOException {
        try (Response response = http.newCall(request).execute()) {
            if (!response.isSuccessful() || response.body() == null)
                throw new IOException("Server answered " + response.code());
            return JsonParser.parseReader(response.body().charStream()).getAsJsonObject();
        } catch (RuntimeException invalid) {
            throw new IOException("Invalid reply from server");
        }
    }

    JsonObject get(String url) throws IOException {
        try {
            return send(new Request.Builder().url(url).build());
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid address");
        }
    }

    private JsonElement call(String method, JsonObject body) throws IOException {
        JsonObject reply = send(new Request.Builder().url(API + method)
                .post(RequestBody.create(body.toString(), MediaType.get("application/json"))).build());
        String error = text(object(reply, "error"), "message");
        if (!error.isEmpty()) throw new IOException(error);
        return reply.get("result");
    }

    private JsonObject post(String method, JsonObject body) throws IOException {
        JsonElement result = call(method, body);
        return result != null && result.isJsonObject() ? result.getAsJsonObject() : new JsonObject();
    }

    /** Kept on this device only, so Continue Watching can be shared with the account. */
    String authKey() { return prefs.getString("authKey", ""); }

    void signOut() { prefs.edit().remove("authKey").apply(); }

    private JsonObject datastore() {
        JsonObject request = new JsonObject();
        request.addProperty("authKey", authKey());
        request.addProperty("collection", "libraryItem");
        return request;
    }

    /** The account's library, or just one item of it. */
    JsonArray library(String id) throws IOException {
        JsonObject request = datastore();
        JsonArray ids = new JsonArray();
        if (id != null) ids.add(id);
        request.add("ids", ids);
        request.addProperty("all", id == null);
        JsonElement result = call("datastoreGet", request);
        if (result == null || !result.isJsonArray()) throw new IOException("Invalid reply from Stremio");
        return result.getAsJsonArray();
    }

    void saveLibrary(JsonArray changes) throws IOException {
        JsonObject request = datastore();
        request.add("changes", changes);
        call("datastorePut", request);
    }

    synchronized Set<String> urls() {
        String saved = prefs.getString("urls", null);
        Set<String> urls = new LinkedHashSet<>();
        if (saved == null) urls.add(CINEMETA);
        else for (String url : saved.split("\n")) if (!url.isEmpty()) urls.add(url);
        return urls;
    }

    private void save(Set<String> urls) {
        prefs.edit().putString("urls", String.join("\n", urls)).apply();
    }

    Addon add(String input) throws IOException {
        String url = normalize(input);
        JsonObject manifest = get(url);
        if (text(manifest, "id").isEmpty()) throw new IOException("That link is not a Stremio add-on");
        Addon addon = new Addon(url, manifest);
        synchronized (this) {
            Set<String> urls = urls();
            urls.add(url);
            save(urls);
        }
        loaded.put(url, addon);
        return addon;
    }

    synchronized void remove(String url) {
        Set<String> urls = urls();
        urls.remove(url);
        save(urls);
        loaded.remove(url);
    }

    /** Signs in once and copies the account's add-on links. The password is not stored. */
    int importAccount(String email, String password) throws IOException {
        JsonObject login = new JsonObject();
        login.addProperty("type", "Login");
        login.addProperty("email", email);
        login.addProperty("password", password);
        login.addProperty("facebook", false);
        String key = text(post("login", login), "authKey");
        if (key.isEmpty()) throw new IOException("Sign in failed");
        return importWithKey(key);
    }

    private static final String LINK = "https://link.stremio.com/api/v2/";

    /** A one-time code the user approves on Stremio's own website. */
    JsonObject createCode() throws IOException {
        JsonObject result = object(get(LINK + "create?type=Create"), "result");
        if (text(result, "code").isEmpty() || !text(result, "link").startsWith("https://"))
            throw new IOException("Stremio did not send a code");
        return result;
    }

    /** Empty until the code has been approved. */
    String readCode(String code) throws IOException {
        return text(object(get(LINK + "read?type=Read&code=" + Uri.encode(code)), "result"), "authKey");
    }

    int importWithKey(String key) throws IOException {
        JsonObject request = new JsonObject();
        request.addProperty("type", "AddonCollectionGet");
        request.addProperty("authKey", key);
        request.addProperty("update", true);
        int count = 0;
        JsonArray addons = array(post("addonCollectionGet", request), "addons");
        synchronized (this) {
            Set<String> urls = urls();
            for (JsonElement entry : addons) {
                if (!entry.isJsonObject()) continue;
                JsonObject item = entry.getAsJsonObject();
                String url = text(item, "transportUrl");
                if (!url.startsWith("http") || !url.endsWith("/manifest.json")) continue;
                urls.add(url);
                loaded.put(url, new Addon(url, object(item, "manifest")));
                count++;
            }
            save(urls);
        }
        prefs.edit().putString("authKey", key).apply();
        return count;
    }

    /** Add-ons in saved order. An add-on that cannot be reached is skipped. */
    List<Addon> addons() {
        List<Addon> result = new ArrayList<>();
        for (String url : urls()) {
            Addon addon = loaded.get(url);
            if (addon == null) {
                try {
                    addon = new Addon(url, get(url));
                    loaded.put(url, addon);
                } catch (IOException unavailable) {
                    continue;
                }
            }
            result.add(addon);
        }
        return result;
    }
}
