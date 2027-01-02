package pt.ynotv.tv;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.ComponentActivity;
import androidx.activity.OnBackPressedCallback;
import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.PlayerView;
import androidx.media3.ui.SubtitleView;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** Plays films and episodes from add-on links. */
@OptIn(markerClass = UnstableApi.class)
public final class StreamPlayerActivity extends ComponentActivity {
    static final class Source {
        final String addon, label;
        final JsonObject stream;

        Source(String addon, String label, JsonObject stream) {
            this.addon = addon;
            this.label = label;
            this.stream = stream;
        }
    }

    /** What to play. Held in memory because the list of links can be long. */
    static final class Session {
        String type = "", metaId = "", videoId = "", name = "", heading = "", poster = "";
        final List<Source> sources = new ArrayList<>();
        int index;
        long resume;
    }

    static Session session;

    private static final String[] SIZES = {"Small", "Normal", "Large", "Very large"};

    private final Handler ui = new Handler(Looper.getMainLooper());
    private Session now;
    private PlayerView view;
    private ExoPlayer player;
    private TorrentEngine engine;
    private TextView status, heading;
    private LinearLayout top;
    private Button first;
    private SidePanel panel;
    private StremioClient client;
    private long position, watched, total, lastTick;
    private int generation, ticks;
    private String link;
    private String next = "";
    private final List<JsonObject> found = new ArrayList<>();
    private JsonObject chosen;
    private android.net.Uri chosenFile;
    private int delay;
    private boolean ready;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        now = session;
        if (now == null || now.sources.isEmpty()) {
            finish();
            return;
        }
        position = now.resume;
        client = new StremioClient(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        view = new PlayerView(this);
        view.setBackgroundColor(0xFF000000);
        view.setShowSubtitleButton(false);
        view.setShowPreviousButton(false);
        view.setShowNextButton(false);
        view.setControllerShowTimeoutMs(5_000);
        view.setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING);
        view.setFocusable(true);
        view.setFocusableInTouchMode(true);
        status = new TextView(this);
        status.setTextColor(0xFFFFFFFF);
        status.setTextSize(18);
        status.setGravity(Gravity.CENTER);
        status.setShadowLayer(4, 0, 0, 0xFF000000);
        top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setVisibility(View.GONE);
        top.setBackgroundColor(Prefs.panel(this));
        top.setPadding(dp(16), dp(8), dp(16), dp(8));
        heading = new TextView(this);
        heading.setTextColor(0xFFFFFFFF);
        heading.setTextSize(16);
        heading.setSingleLine();
        heading.setText(now.heading);
        top.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        first = tool("Sources", v -> sources());
        tool("Subtitles", v -> subtitles());
        tool("Audio", v -> audio());
        tool("Aspect", v -> aspect());
        FrameLayout frame = new FrameLayout(this);
        frame.addView(view, -1, -1);
        frame.addView(status, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        frame.addView(top, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        setContentView(frame);
        view.setControllerVisibilityListener((PlayerView.ControllerVisibilityListener) visibility -> {
            top.setVisibility(visibility);
            if (visibility != View.VISIBLE && top.hasFocus()) view.requestFocus();
        });
        panel = new SidePanel(this);
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (view.isControllerFullyVisible() && player != null && player.isPlaying()) view.hideController();
                else finish();
            }
        });
        findSubtitles();
        findNextEpisode();
    }

    private Button tool(String label, View.OnClickListener click) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextColor(0xFFFFFFFF);
        button.setBackgroundResource(R.drawable.row_selector);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(dp(14), 0, dp(14), 0);
        button.setOnClickListener(click);
        top.addView(button);
        return button;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_LONG).show(); }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (top == null) return super.dispatchKeyEvent(event);
        int key = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        if (key == KeyEvent.KEYCODE_MENU) {
            if (down && event.getRepeatCount() == 0) sources();
            return true;
        }
        if (top.hasFocus()) {
            if (down) view.showController();
            if (key == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (down) view.requestFocus();
                return true;
            }
        } else if (key == KeyEvent.KEYCODE_DPAD_UP) {
            if (down) {
                view.showController();
                top.setVisibility(View.VISIBLE);
                first.requestFocus();
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override protected void onStart() {
        super.onStart();
        if (now == null) return;
        play();
        lastTick = android.os.SystemClock.elapsedRealtime();
        ui.postDelayed(tick, 1_000);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            long time = android.os.SystemClock.elapsedRealtime();
            if (player != null && player.isPlaying()) {
                long step = Math.min(5_000, time - lastTick);
                watched += step;
                total += step;
            }
            lastTick = time;
            if (++ticks % 90 == 0) save();
            ui.postDelayed(this, 1_000);
        }
    };

    /** Start the current source from the saved position. */
    private void play() {
        int asked = ++generation;
        release();
        ready = false;
        JsonObject stream = now.sources.get(now.index).stream;
        String url = StremioClient.text(stream, "url");
        if (url.startsWith("http")) {
            status.setText("");
            start(url, stream);
            return;
        }
        String hash = StremioClient.text(stream, "infoHash");
        ArrayList<String> trackers = new ArrayList<>();
        for (JsonElement source : StremioClient.array(stream, "sources"))
            if (source.isJsonPrimitive() && source.getAsString().startsWith("tracker:"))
                trackers.add(source.getAsString().substring("tracker:".length()));
        String file = StremioClient.text(StremioClient.object(stream, "behaviorHints"), "filename");
        JsonElement listed = stream.get("fileIdx");
        int fileIndex = listed == null ? -1 : (int) StremioLibrary.number(stream, "fileIdx");
        if (engine == null) engine = new TorrentEngine(this);
        TorrentEngine current = engine;
        status.setText("Connecting to the torrent. This can take a minute…");
        new Thread(() -> {
            try {
                String address = current.open(hash, trackers, fileIndex, file, now.videoId);
                runOnUiThread(() -> {
                    if (engine != current || asked != generation) return;
                    status.setText("");
                    start(address, stream);
                });
            } catch (Exception failed) {
                runOnUiThread(() -> {
                    if (engine != current || asked != generation) return;
                    status.setText("This torrent would not start. Press Up and choose another source.\n"
                            + failed.getMessage());
                });
            }
        }).start();
    }

    private void start(String url, JsonObject stream) {
        link = url;
        Map<String, String> headers = new HashMap<>();
        JsonObject extra = StremioClient.object(StremioClient.object(
                StremioClient.object(stream, "behaviorHints"), "proxyHeaders"), "request");
        for (Map.Entry<String, JsonElement> e : extra.entrySet())
            if (e.getValue().isJsonPrimitive()) headers.put(e.getKey(), e.getValue().getAsString());
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true).setReadTimeoutMs(90_000).setDefaultRequestProperties(headers);
        player = new ExoPlayer.Builder(this).setMediaSourceFactory(new DefaultMediaSourceFactory(this)
                .setDataSourceFactory(new DefaultDataSource.Factory(this, http))).build();
        player.addListener(new Player.Listener() {
            @Override public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_READY) {
                    ready = true;
                    status.setText("");
                } else if (state == Player.STATE_ENDED) {
                    save();
                    finish();
                }
            }

            @Override public void onPlayerError(PlaybackException error) {
                status.setText("This source would not play. Press Up and choose another.");
            }

            @Override public void onVideoSizeChanged(androidx.media3.common.VideoSize size) {
                view.post(() -> Prefs.applyAspect(view, Prefs.number(StreamPlayerActivity.this, "vodAspect", 0)));
            }
        });
        view.setPlayer(player);
        Prefs.applyAspect(view, Prefs.number(this, "vodAspect", 0));
        subtitleSize();
        String language = Prefs.text(this, "subtitleLanguage");
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .setPreferredTextLanguage(language.isEmpty() ? null : language)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, language.isEmpty() && chosen == null)
                .build());
        load();
        player.play();
        view.requestFocus();
    }

    /** (Re)load the video with the chosen subtitle file, keeping the place. */
    private void load() {
        MediaItem.Builder item = new MediaItem.Builder().setUri(link);
        if (chosen != null && chosenFile != null) {
            String path = StremioClient.text(chosen, "url").toLowerCase(Locale.ROOT);
            item.setSubtitleConfigurations(Collections.singletonList(
                    new MediaItem.SubtitleConfiguration.Builder(chosenFile)
                            .setMimeType(path.endsWith(".vtt") ? MimeTypes.TEXT_VTT
                                    : path.endsWith(".ass") || path.endsWith(".ssa") ? MimeTypes.TEXT_SSA
                                    : MimeTypes.APPLICATION_SUBRIP)
                            .setLanguage(StremioClient.text(chosen, "lang"))
                            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                            .setId("addon").build()));
        }
        player.setMediaItem(item.build());
        if (position > 1_000) player.seekTo(position);
        player.prepare();
    }

    private void remember() {
        if (player != null && ready) position = player.getCurrentPosition();
    }

    private void save() {
        if (player == null || !ready || total < 10_000) return;
        long at = player.getCurrentPosition(), length = player.getDuration();
        if (length == C.TIME_UNSET || length <= 0) return;
        long played = watched;
        watched = 0;
        StremioLibrary library = StremioLibrary.get(this);
        Session s = now;
        String following = next;
        StremioLibrary.WRITER.execute(() -> library.progress(s.metaId, s.type, s.name, s.poster, s.videoId,
                at, length, played, following));
    }

    private void release() {
        if (player == null) return;
        remember();
        player.release();
        player = null;
    }

    @Override protected void onPause() {
        // Before the films screen comes back, so that it shows the new progress.
        if (now != null) save();
        super.onPause();
    }

    @Override protected void onStop() {
        if (now != null) {
            ui.removeCallbacks(tick);
            generation++;
            save();
            release();
            if (engine != null) engine.stop();
            engine = null;
        }
        super.onStop();
    }

    private void sources() {
        view.showController();
        panel.open("Sources", rows -> {
            for (int i = 0; i < now.sources.size(); i++) {
                Source source = now.sources.get(i);
                int index = i;
                SidePanel.item(rows, source.addon, source.label, () -> {
                    panel.close();
                    save();
                    remember();
                    now.index = index;
                    play();
                }).checked = i == now.index;
            }
        });
    }

    private void aspect() {
        panel.choose("Aspect ratio", Prefs.ASPECTS, Prefs.number(this, "vodAspect", 0), value -> {
            Prefs.set(this, "vodAspect", (int) value);
            Prefs.applyAspect(view, value);
        });
    }

    private static String language(String code) {
        if (code == null || code.isEmpty() || "und".equals(code)) return "Unknown";
        String name = new Locale(code).getDisplayLanguage(Locale.ENGLISH);
        return name.isEmpty() ? code : name;
    }

    private void audio() {
        if (player == null) return;
        panel.open("Audio", rows -> {
            int number = 0;
            for (Tracks.Group group : player.getCurrentTracks().getGroups()) {
                if (group.getType() != C.TRACK_TYPE_AUDIO) continue;
                for (int i = 0; i < group.length; i++) {
                    if (!group.isTrackSupported(i)) continue;
                    Format format = group.getTrackFormat(i);
                    int track = i;
                    String detail = format.label == null ? "" : format.label;
                    if (format.channelCount > 0) detail += (detail.isEmpty() ? "" : " · ") + format.channelCount + " channels";
                    SidePanel.item(rows, ++number + ". " + language(format.language), detail, () -> {
                        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                                .setOverrideForType(new TrackSelectionOverride(group.getMediaTrackGroup(), track))
                                .build());
                        panel.close();
                    }).checked = group.isTrackSelected(i);
                }
            }
            if (number == 0) SidePanel.item(rows, "No audio choices yet", "", null);
        });
    }

    private void subtitleSize() {
        SubtitleView subtitles = view.getSubtitleView();
        if (subtitles == null) return;
        float factor = new float[] {0.75f, 1f, 1.3f, 1.65f}[Prefs.number(this, "subtitleSize", 1)];
        subtitles.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * factor);
    }

    private void subtitles() {
        if (player == null) return;
        panel.open("Subtitles", rows -> {
            boolean off = player.getTrackSelectionParameters().disabledTrackTypes.contains(C.TRACK_TYPE_TEXT);
            SidePanel.item(rows, "Off", "", () -> {
                Prefs.set(this, "subtitleLanguage", "");
                player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build());
                panel.close();
            }).checked = off;
            int size = Prefs.number(this, "subtitleSize", 1);
            SidePanel.item(rows, "Size", SIZES[size], () -> panel.choose("Subtitle size", SIZES, size, value -> {
                Prefs.set(this, "subtitleSize", (int) value);
                subtitleSize();
            }));
            SidePanel.item(rows, "Timing", delay == 0 ? "Not adjusted (downloaded subtitles only)"
                    : String.format(Locale.ROOT, "%+.1f seconds", delay / 1000f), this::timing);
            for (Tracks.Group group : player.getCurrentTracks().getGroups()) {
                if (group.getType() != C.TRACK_TYPE_TEXT) continue;
                for (int i = 0; i < group.length; i++) {
                    Format format = group.getTrackFormat(i);
                    if (!group.isTrackSupported(i) || (format.id != null && format.id.endsWith("addon"))) continue;
                    int track = i;
                    SidePanel.item(rows, language(format.language), format.label == null ? "In the video"
                            : "In the video · " + format.label, () -> {
                        chosen = null;
                        if (format.language != null) Prefs.set(this, "subtitleLanguage", format.language);
                        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                .setOverrideForType(new TrackSelectionOverride(group.getMediaTrackGroup(), track))
                                .build());
                        panel.close();
                    }).checked = !off && group.isTrackSelected(i);
                }
            }
            Map<String, Integer> count = new LinkedHashMap<>();
            for (JsonObject subtitle : found) {
                String code = StremioClient.text(subtitle, "lang");
                int n = count.containsKey(code) ? count.get(code) + 1 : 1;
                count.put(code, n);
                SidePanel.item(rows, language(code) + " " + n, "Download", () -> {
                    panel.close();
                    delay = 0;
                    useSubtitle(subtitle);
                }).checked = !off && subtitle == chosen;
            }
        });
    }

    private void timing() {
        int[] steps = {-5000, -2000, -1000, -500, 500, 1000, 2000, 5000};
        panel.open("Subtitle timing", rows -> {
            for (int step : steps)
                SidePanel.item(rows, String.format(Locale.ROOT, "%+.1f seconds", step / 1000f),
                        step < 0 ? "Show earlier" : "Show later", () -> {
                    if (chosen == null) toast("Choose a downloaded subtitle first");
                    else {
                        delay += step;
                        panel.close();
                        useSubtitle(chosen);
                    }
                });
        });
    }

    /** Download the subtitle, shift it if asked, and show it. */
    private void useSubtitle(JsonObject subtitle) {
        int shift = delay;
        File target = new File(getCacheDir(), "subtitle" + shift);
        new Thread(() -> {
            try (Response response = new OkHttpClient().newCall(new Request.Builder()
                    .url(StremioClient.text(subtitle, "url")).build()).execute()) {
                if (!response.isSuccessful() || response.body() == null) throw new IOException("Download failed");
                byte[] bytes = response.body().bytes();
                if (shift != 0) bytes = shift(new String(bytes, StandardCharsets.ISO_8859_1), shift)
                        .getBytes(StandardCharsets.ISO_8859_1);
                try (OutputStream out = new FileOutputStream(target)) {
                    out.write(bytes);
                }
                runOnUiThread(() -> {
                    if (player == null) return;
                    chosen = subtitle;
                    chosenFile = android.net.Uri.fromFile(target);
                    String code = StremioClient.text(subtitle, "lang");
                    Prefs.set(this, "subtitleLanguage", code);
                    remember();
                    player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                            .setPreferredTextLanguage(code)
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build());
                    load();
                });
            } catch (IOException | RuntimeException failed) {
                runOnUiThread(() -> toast("That subtitle could not be downloaded"));
            }
        }).start();
    }

    private static final Pattern STAMP = Pattern.compile("(?:(\\d{1,2}):)?(\\d{2}):(\\d{2})([,.])(\\d{3})");

    /** Move the times of an SRT or WebVTT file. */
    static String shift(String text, int milliseconds) {
        StringBuilder result = new StringBuilder(text.length());
        for (String line : text.split("\n", -1)) {
            if (line.contains("-->")) {
                Matcher match = STAMP.matcher(line);
                StringBuffer moved = new StringBuffer();
                while (match.find()) {
                    long time = (match.group(1) == null ? 0 : Long.parseLong(match.group(1))) * 3_600_000
                            + Long.parseLong(match.group(2)) * 60_000 + Long.parseLong(match.group(3)) * 1_000
                            + Long.parseLong(match.group(5));
                    time = Math.max(0, time + milliseconds);
                    match.appendReplacement(moved, String.format(Locale.ROOT, "%02d:%02d:%02d%s%03d",
                            time / 3_600_000, time / 60_000 % 60, time / 1_000 % 60, match.group(4), time % 1_000));
                }
                match.appendTail(moved);
                line = moved.toString();
            }
            result.append(line).append('\n');
        }
        return result.toString();
    }

    private void findSubtitles() {
        for (JsonElement e : StremioClient.array(now.sources.get(now.index).stream, "subtitles"))
            if (e.isJsonObject() && StremioClient.text(e.getAsJsonObject(), "url").startsWith("http"))
                found.add(e.getAsJsonObject());
        Session s = now;
        new Thread(() -> {
            List<JsonObject> more = new ArrayList<>();
            for (StremioClient.Addon addon : client.addons()) {
                if (!addon.serves("subtitles", s.type, s.videoId)) continue;
                try {
                    for (JsonElement e : StremioClient.array(
                            client.get(addon.resource("subtitles", s.type, s.videoId, null)), "subtitles"))
                        if (e.isJsonObject() && StremioClient.text(e.getAsJsonObject(), "url").startsWith("http"))
                            more.add(e.getAsJsonObject());
                } catch (IOException unavailable) {
                    // Other add-ons may have some.
                }
            }
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                // The preferred language first.
                String language = Prefs.text(this, "subtitleLanguage");
                more.sort((a, b) -> Boolean.compare(!language.equals(StremioClient.text(a, "lang")),
                        !language.equals(StremioClient.text(b, "lang"))));
                found.addAll(more);
            });
        }).start();
    }

    /** So that finishing an episode leaves the next one in Continue Watching. */
    private void findNextEpisode() {
        if (now.metaId.equals(now.videoId)) return;
        Session s = now;
        new Thread(() -> {
            for (StremioClient.Addon addon : client.addons()) {
                if (!addon.serves("meta", s.type, s.metaId)) continue;
                try {
                    JsonObject meta = StremioClient.object(
                            client.get(addon.resource("meta", s.type, s.metaId, null)), "meta");
                    List<JsonObject> videos = new ArrayList<>();
                    for (JsonElement e : StremioClient.array(meta, "videos"))
                        if (e.isJsonObject() && StremioLibrary.number(e.getAsJsonObject(), "season") > 0)
                            videos.add(e.getAsJsonObject());
                    videos.sort((a, b) -> Long.compare(order(a), order(b)));
                    for (int i = 0; i + 1 < videos.size(); i++)
                        if (s.videoId.equals(StremioClient.text(videos.get(i), "id"))) {
                            String following = StremioClient.text(videos.get(i + 1), "id");
                            runOnUiThread(() -> next = following);
                            return;
                        }
                    if (!videos.isEmpty()) return;
                } catch (IOException tryNext) {
                    // Another add-on may have the details.
                }
            }
        }).start();
    }

    private static long order(JsonObject video) {
        return StremioLibrary.number(video, "season") * 10_000 + StremioLibrary.number(video, "episode");
    }
}
