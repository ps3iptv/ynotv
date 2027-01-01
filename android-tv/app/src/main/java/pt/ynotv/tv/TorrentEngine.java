package pt.ynotv.tv;

import android.content.Context;
import android.net.Uri;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/** Runs the bundled TorrServer on this device only and turns a torrent into a playable link. */
final class TorrentEngine {
    private static final String BASE = "http://127.0.0.1:8097";

    private final Context context;
    private final OkHttpClient http = new OkHttpClient.Builder()
            .readTimeout(90, TimeUnit.SECONDS).build();
    private Process process;
    private boolean stopped;

    TorrentEngine(Context context) { this.context = context.getApplicationContext(); }

    private String call(Request request) throws IOException {
        try (Response response = http.newCall(request).execute()) {
            if (!response.isSuccessful() || response.body() == null)
                throw new IOException("Torrent engine answered " + response.code());
            return response.body().string();
        }
    }

    private boolean ready() {
        try { call(new Request.Builder().url(BASE + "/echo").build()); return true; }
        catch (IOException notYet) { return false; }
    }

    private synchronized void launch() throws IOException {
        if (stopped) throw new IOException("Stopped");
        File binary = new File(context.getApplicationInfo().nativeLibraryDir, "libtorrserver.so");
        if (!binary.exists()) throw new IOException("This device type has no torrent engine");
        File data = new File(context.getFilesDir(), "torrents");
        if (!data.isDirectory() && !data.mkdirs()) throw new IOException("No storage for the torrent engine");
        ProcessBuilder builder = new ProcessBuilder(binary.getAbsolutePath(),
                "-i", "127.0.0.1", "-p", "8097", "-d", data.getAbsolutePath()).redirectErrorStream(true);
        builder.environment().put("HOME", data.getAbsolutePath());
        process = builder.start();
        InputStream output = process.getInputStream();
        Thread drain = new Thread(() -> {
            byte[] buffer = new byte[4096];
            try { while (output.read(buffer) != -1) { /* discard */ } }
            catch (IOException closed) { /* engine stopped */ }
        });
        drain.setDaemon(true);
        drain.start();
    }

    private void start() throws IOException, InterruptedException {
        if (ready()) return;
        launch();
        for (int i = 0; i < 60; i++) {
            Thread.sleep(500);
            if (ready()) { quiet(); return; }
        }
        throw new IOException("Torrent engine did not start");
    }

    /** Turns off announcing the engine on the local network. */
    private void quiet() {
        try {
            MediaType json = MediaType.get("application/json");
            JsonObject settings = JsonParser.parseString(call(new Request.Builder().url(BASE + "/settings")
                    .post(RequestBody.create("{\"action\":\"get\"}", json)).build())).getAsJsonObject();
            settings.addProperty("EnableBonjour", false);
            JsonObject set = new JsonObject();
            set.addProperty("action", "set");
            set.add("sets", settings);
            call(new Request.Builder().url(BASE + "/settings").post(RequestBody.create(set.toString(), json)).build());
        } catch (IOException | RuntimeException optional) {
            // Playback works either way.
        }
    }

    /** Blocks until the torrent's file list is known. Call off the main thread. */
    String open(String hash, List<String> trackers, int fileIndex, String filename, String videoId)
            throws IOException, InterruptedException {
        start();
        StringBuilder magnet = new StringBuilder("magnet:?xt=urn:btih:").append(hash);
        for (String tracker : trackers) magnet.append("&tr=").append(Uri.encode(tracker));
        String link = BASE + "/stream?link=" + Uri.encode(magnet.toString());
        JsonArray files;
        try {
            files = StremioClient.array(JsonParser.parseString(
                    call(new Request.Builder().url(link + "&stat").build())).getAsJsonObject(), "file_stats");
        } catch (RuntimeException invalid) {
            throw new IOException("Invalid reply from torrent engine");
        }
        if (files.size() == 0) throw new IOException("No files in this torrent");
        return link + "&play&index=" + choose(files, fileIndex, filename, videoId);
    }

    /** The engine numbers files in name order, so match by name before size. */
    static int choose(JsonArray files, int fileIndex, String filename, String videoId) {
        List<JsonObject> videos = new ArrayList<>();
        for (JsonElement e : files) {
            JsonObject file = e.getAsJsonObject();
            if (StremioClient.text(file, "path").toLowerCase(Locale.ROOT)
                    .matches(".*\\.(mkv|mp4|avi|m4v|ts|mov|webm|m2ts|wmv)")) videos.add(file);
        }
        if (videos.isEmpty()) for (JsonElement e : files) videos.add(e.getAsJsonObject());
        if (!filename.isEmpty())
            for (JsonObject file : videos) {
                String path = StremioClient.text(file, "path");
                if (path.equals(filename) || path.endsWith("/" + filename)) return id(file);
            }
        String[] parts = videoId.split(":");
        if (parts.length >= 3 && videos.size() > 1) {
            try {
                int season = Integer.parseInt(parts[parts.length - 2]);
                int episode = Integer.parseInt(parts[parts.length - 1]);
                Pattern wanted = Pattern.compile("(?i)(s0*" + season + "[ ._-]*e0*" + episode
                        + "(?!\\d))|((?<!\\d)" + season + "x0*" + episode + "(?!\\d))");
                for (JsonObject file : videos)
                    if (wanted.matcher(StremioClient.text(file, "path")).find()) return id(file);
            } catch (NumberFormatException notAnEpisode) {
                // Fall back to the largest file.
            }
        }
        JsonObject largest = videos.get(0);
        for (JsonObject file : videos) if (size(file) > size(largest)) largest = file;
        return id(largest);
    }

    private static int id(JsonObject file) { return file.get("id").getAsInt(); }

    private static long size(JsonObject file) {
        JsonElement length = file.get("length");
        return length == null ? 0 : length.getAsLong();
    }

    synchronized void stop() {
        stopped = true;
        if (process != null) process.destroy();
        process = null;
    }
}
