package pt.ynotv.tv;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.ComponentActivity;
import androidx.activity.OnBackPressedCallback;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** On demand tab: catalogs, titles and streams from Stremio add-ons. */
public final class StremioActivity extends ComponentActivity {
    private interface Work<T> { T run() throws IOException; }
    private interface Done<T> { void accept(T value); }

    static boolean wantsSports;

    private final ExecutorService worker = Executors.newFixedThreadPool(6);
    private final ExecutorService artists = Executors.newFixedThreadPool(4);
    private final Deque<Runnable> screens = new ArrayDeque<>();
    private final OkHttpClient images = new OkHttpClient();
    private final LruCache<String, Bitmap> posters = new LruCache<String, Bitmap>(24 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) { return value.getByteCount() / 1024; }
    };
    private StremioClient client;
    private StremioLibrary library;
    private LinearLayout page, resumeRow;
    private ScrollView scroll;
    private View homeButton;
    private boolean tv;
    private int generation;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        client = new StremioClient(this);
        library = StremioLibrary.get(this);
        tv = DeviceUi.television(this);
        LinearLayout root = new LinearLayout(this);
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {0xFF1C1C20, 0xFF08080A, 0xFF08080A}));
        root.setFitsSystemWindows(true);
        root.addView(sidebar(), new LinearLayout.LayoutParams(dp(tv ? 66 : 52), -1));
        scroll = new ScrollView(this);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(16), dp(12), dp(16), dp(24));
        scroll.addView(page);
        root.addView(scroll, new LinearLayout.LayoutParams(0, -1, 1));
        setContentView(root);
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (screens.size() > 1) {
                    screens.pop();
                    screens.peek().run();
                } else finish();
            }
        });
        open(this::home);
    }

    @Override protected void onResume() {
        super.onResume();
        // The player may have moved things on.
        if (resumeRow != null) StremioLibrary.WRITER.execute(() -> runOnUiThread(this::fillResume));
    }

    @Override protected void onDestroy() {
        worker.shutdownNow();
        artists.shutdownNow();
        super.onDestroy();
    }

    private View sidebar() {
        LinearLayout side = new LinearLayout(this);
        side.setOrientation(LinearLayout.VERTICAL);
        side.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {0xFF2C2C31, 0xFF000000, 0xFF000000}));
        side.setPadding(dp(4), dp(8), dp(4), dp(8));
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.tv_icon);
        side.addView(icon, new LinearLayout.LayoutParams(-1, dp(tv ? 44 : 30)));
        tab(side, R.drawable.ic_search, "Search", v ->
                ask("Search movies and series", "Title", false, text -> open(() -> search(text))));
        tab(side, R.drawable.ic_tv, "TV guide", v -> leave());
        homeButton = tab(side, R.drawable.ic_film, "Films and series", v -> {
            screens.clear();
            open(this::home);
        });
        ((ImageButton) homeButton).setColorFilter(0xFFFF4552);
        tab(side, R.drawable.ic_sports, "Sports", v -> {
            wantsSports = true;
            leave();
        });
        tab(side, R.drawable.ic_settings, "Add-ons and account", v -> open(this::settings));
        return side;
    }

    private void leave() {
        finish();
        overridePendingTransition(0, 0);
    }

    private ImageButton tab(LinearLayout parent, int image, String label, View.OnClickListener click) {
        ImageButton button = new ImageButton(this);
        button.setImageResource(image);
        button.setContentDescription(label);
        button.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        button.setBackground(highlight(Color.TRANSPARENT));
        int pad = dp(tv ? 13 : 9);
        button.setPadding(pad, pad, pad, pad);
        button.setOnClickListener(click);
        parent.addView(button, new LinearLayout.LayoutParams(-1, 0, 1));
        return button;
    }

    private void open(Runnable screen) {
        screens.push(screen);
        screen.run();
    }

    private void clear(String title) {
        generation++;
        resumeRow = null;
        page.removeAllViews();
        scroll.scrollTo(0, 0);
        if (!title.isEmpty()) {
            TextView heading = label(title, 24);
            heading.setTypeface(Typeface.DEFAULT_BOLD);
            page.addView(heading);
        }
    }

    /** Runs work off the main thread and drops the answer if the screen has changed. */
    private <T> void load(Work<T> work, Done<T> done, Done<String> failed) {
        load(worker, work, done, failed);
    }

    private <T> void load(ExecutorService on, Work<T> work, Done<T> done, Done<String> failed) {
        int asked = generation;
        on.execute(() -> {
            T value = null;
            String error = null;
            try { value = work.run(); }
            catch (IOException | RuntimeException e) { error = e.getMessage() == null ? "Could not load" : e.getMessage(); }
            T result = value;
            String problem = error;
            runOnUiThread(() -> {
                if (asked != generation || isDestroyed()) return;
                if (problem == null) done.accept(result);
                else failed.accept(problem);
            });
        });
    }

    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_LONG).show(); }

    private void home() {
        clear("");
        resumeRow = new LinearLayout(this);
        resumeRow.setOrientation(LinearLayout.VERTICAL);
        page.addView(resumeRow);
        fillResume();
        if (client.authKey().isEmpty())
            page.addView(button("Sign in to sync Continue Watching with Stremio", v -> codeSignIn()));
        else load(() -> {
            library.pull();
            return true;
        }, done -> fillResume(), error -> toast("Continue Watching could not sync: " + error));
        TextView status = label("Loading add-ons…", 15);
        page.addView(status);
        load(client::addons, addons -> {
            page.removeView(status);
            int rows = 0;
            for (StremioClient.Addon addon : addons) {
                for (JsonElement entry : StremioClient.array(addon.manifest, "catalogs")) {
                    if (!entry.isJsonObject() || rows >= 30) continue;
                    JsonObject catalog = entry.getAsJsonObject();
                    if (needsExtra(catalog)) continue;
                    String type = StremioClient.text(catalog, "type");
                    String name = StremioClient.text(catalog, "name");
                    catalogRow((name.isEmpty() ? addon.name() : name) + " · " + type,
                            addon.resource("catalog", type, StremioClient.text(catalog, "id"), null), type);
                    rows++;
                }
            }
            if (rows == 0) page.addView(label("No catalogs yet. Open the cog to add some.", 16));
        }, this::toast);
        homeButton.requestFocus();
    }

    private void fillResume() {
        if (resumeRow == null) return;
        View focused = resumeRow.findFocus();
        resumeRow.removeAllViews();
        List<JsonObject> items = library.continueWatching();
        if (items.isEmpty()) return;
        resumeRow.addView(section("Continue Watching"));
        HorizontalScrollView sideways = new HorizontalScrollView(this);
        LinearLayout cards = new LinearLayout(this);
        sideways.addView(cards);
        resumeRow.addView(sideways);
        for (int i = 0; i < items.size() && i < 30; i++) cards.addView(wideCard(items.get(i)));
        if (focused != null) cards.getChildAt(0).requestFocus();
    }

    private View wideCard(JsonObject item) {
        String id = StremioClient.text(item, "_id");
        String type = StremioClient.text(item, "type");
        String name = StremioClient.text(item, "name");
        String art = StremioClient.text(item, "poster");
        JsonObject state = StremioClient.object(item, "state");
        String video = StremioClient.text(state, "video_id");
        long offset = StremioLibrary.number(state, "timeOffset");
        long duration = StremioLibrary.number(state, "duration");
        String[] parts = video.split(":");
        String episode = !video.equals(id) && parts.length >= 3
                ? "S" + parts[parts.length - 2] + " E" + parts[parts.length - 1] : "";
        int width = tv ? 250 : 210, height = width * 9 / 16;

        FrameLayout card = card(name);
        ImageView picture = new ImageView(this);
        picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
        card.addView(picture, dp(width), dp(height));
        if (id.startsWith("tt")) {
            poster(picture, art, 500);
            poster(picture, "https://images.metahub.space/background/medium/" + id + "/img", 500);
        } else poster(picture, art, 500);
        TextView caption = label(episode.isEmpty() ? name : name + "\n" + episode, 13);
        caption.setMaxLines(2);
        caption.setEllipsize(TextUtils.TruncateAt.END);
        caption.setPadding(dp(8), dp(18), dp(8), dp(8));
        caption.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[] {0xF0000000, 0x00000000}));
        card.addView(caption, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        if (duration > offset && offset > 1_000) {
            long minutes = Math.max(1, (duration - offset) / 60_000);
            TextView left = label((minutes >= 60 ? minutes / 60 + "h " : "") + minutes % 60 + "m left", 11);
            left.setBackground(rounded(0xD0000000));
            left.setPadding(dp(7), dp(2), dp(7), dp(2));
            FrameLayout.LayoutParams badge = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
            badge.setMargins(0, dp(6), dp(6), 0);
            card.addView(left, badge);
            ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            bar.setMax(1000);
            bar.setProgress((int) (offset * 1000 / duration));
            bar.setProgressTintList(ColorStateList.valueOf(0xFFE0212F));
            card.addView(bar, new FrameLayout.LayoutParams(-1, dp(5), Gravity.BOTTOM));
        }
        String heading = episode.isEmpty() ? name : name + " " + episode;
        card.setOnClickListener(v -> open(() -> streams(type, id, video.isEmpty() ? id : video, name, heading, art)));
        card.setOnLongClickListener(v -> {
            new AlertDialog.Builder(this).setTitle(name)
                    .setItems(new String[] {"Details and episodes", "Remove from Continue Watching"}, (d, which) -> {
                        if (which == 0) open(() -> title(type, id, name));
                        else {
                            StremioLibrary.WRITER.execute(() -> {
                                library.dismiss(id);
                                runOnUiThread(() -> {
                                    fillResume();
                                    homeButton.requestFocus();
                                });
                            });
                        }
                    }).show();
            return true;
        });
        return card;
    }

    /** A rounded, focusable picture card. */
    private FrameLayout card(String name) {
        FrameLayout card = new FrameLayout(this);
        card.setBackground(rounded(0xFF1B1B20));
        card.setClipToOutline(true);
        card.setFocusable(true);
        card.setClickable(true);
        card.setContentDescription(name);
        GradientDrawable ring = rounded(Color.TRANSPARENT);
        ring.setStroke(dp(3), 0xFFFF4552);
        StateListDrawable edge = new StateListDrawable();
        edge.addState(new int[] {android.R.attr.state_focused}, ring);
        edge.addState(new int[] {android.R.attr.state_pressed}, ring);
        edge.addState(new int[] {}, new ColorDrawable(Color.TRANSPARENT));
        card.setForeground(edge);
        card.setOnFocusChangeListener((v, focused) ->
                v.animate().scaleX(focused ? 1.05f : 1f).scaleY(focused ? 1.05f : 1f).setDuration(120).start());
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(-2, -2);
        place.setMargins(dp(7), dp(8), dp(7), dp(8));
        card.setLayoutParams(place);
        return card;
    }

    private GradientDrawable rounded(int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(12));
        return shape;
    }

    private TextView section(String title) {
        TextView view = label(title, 18);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setPadding(dp(7), dp(10), 0, 0);
        return view;
    }

    private static boolean needsExtra(JsonObject catalog) {
        for (JsonElement e : StremioClient.array(catalog, "extra"))
            if (e.isJsonObject() && "true".equals(StremioClient.text(e.getAsJsonObject(), "isRequired"))) return true;
        return StremioClient.array(catalog, "extraRequired").size() > 0;
    }

    private static boolean searchable(JsonObject catalog) {
        for (JsonElement e : StremioClient.array(catalog, "extra"))
            if (e.isJsonObject() && "search".equals(StremioClient.text(e.getAsJsonObject(), "name"))) return true;
        for (JsonElement e : StremioClient.array(catalog, "extraSupported"))
            if (e.isJsonPrimitive() && "search".equals(e.getAsString())) return true;
        return false;
    }

    private void search(String text) {
        clear("Results for " + text);
        TextView status = label("Searching…", 15);
        page.addView(status);
        load(client::addons, addons -> {
            page.removeView(status);
            int rows = 0;
            for (StremioClient.Addon addon : addons) {
                for (JsonElement entry : StremioClient.array(addon.manifest, "catalogs")) {
                    if (!entry.isJsonObject() || !searchable(entry.getAsJsonObject())) continue;
                    JsonObject catalog = entry.getAsJsonObject();
                    String type = StremioClient.text(catalog, "type");
                    catalogRow(addon.name() + " · " + type, addon.resource("catalog", type,
                            StremioClient.text(catalog, "id"), "search=" + android.net.Uri.encode(text)), type);
                    rows++;
                }
            }
            if (rows == 0) page.addView(label("None of your add-ons can search.", 16));
        }, this::toast);
    }

    private void catalogRow(String title, String url, String type) {
        page.addView(section(title));
        HorizontalScrollView sideways = new HorizontalScrollView(this);
        LinearLayout items = new LinearLayout(this);
        items.addView(label("Loading…", 14));
        sideways.addView(items);
        page.addView(sideways);
        load(() -> client.get(url), reply -> {
            items.removeAllViews();
            int count = 0;
            for (JsonElement entry : StremioClient.array(reply, "metas")) {
                if (!entry.isJsonObject() || count >= 25) continue;
                items.addView(posterCard(entry.getAsJsonObject(), type));
                count++;
            }
            if (count == 0) items.addView(label("Nothing found", 14));
        }, error -> {
            items.removeAllViews();
            items.addView(label(error, 14));
        });
    }

    private View posterCard(JsonObject meta, String rowType) {
        String id = StremioClient.text(meta, "id");
        String own = StremioClient.text(meta, "type");
        String type = own.isEmpty() ? rowType : own;
        String name = StremioClient.text(meta, "name");
        int width = tv ? 128 : 112;
        FrameLayout card = card(name);
        TextView fallback = label(name, 13);
        fallback.setGravity(Gravity.CENTER);
        fallback.setPadding(dp(8), dp(8), dp(8), dp(8));
        card.addView(fallback, dp(width), dp(width * 3 / 2));
        ImageView picture = new ImageView(this);
        picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
        card.addView(picture, dp(width), dp(width * 3 / 2));
        poster(picture, StremioClient.text(meta, "poster"), 250);
        card.setOnClickListener(v -> open(() -> title(type, id, name)));
        return card;
    }

    private void poster(ImageView view, String url, int width) {
        if (!url.startsWith("http")) return;
        // A later request for the same view wins, unless it fails.
        view.setTag(url);
        Bitmap cached = posters.get(url);
        if (cached != null) { view.setImageBitmap(cached); return; }
        load(artists, () -> {
            try (Response response = images.newCall(new Request.Builder().url(url).build()).execute()) {
                if (!response.isSuccessful() || response.body() == null) throw new IOException("No poster");
                byte[] bytes = response.body().bytes();
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
                options.inSampleSize = Math.max(1, options.outWidth / width);
                options.inJustDecodeBounds = false;
                Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
                if (bitmap == null) throw new IOException("No poster");
                return bitmap;
            }
        }, bitmap -> {
            posters.put(url, bitmap);
            if (url.equals(view.getTag()) || view.getDrawable() == null) view.setImageBitmap(bitmap);
        }, ignored -> { });
    }

    private void title(String type, String id, String name) {
        clear("");
        TextView status = label("Loading…", 15);
        page.addView(status);
        load(() -> {
            for (StremioClient.Addon addon : client.addons()) {
                if (!addon.serves("meta", type, id)) continue;
                try {
                    JsonObject meta = StremioClient.object(client.get(addon.resource("meta", type, id, null)), "meta");
                    if (meta.size() > 0) return meta;
                } catch (IOException tryNext) {
                    // Another add-on may have the details.
                }
            }
            return new JsonObject();
        }, meta -> {
            page.removeView(status);
            String art = StremioClient.text(meta, "poster");
            String background = StremioClient.text(meta, "background");
            if (!background.isEmpty()) {
                ImageView banner = new ImageView(this);
                banner.setScaleType(ImageView.ScaleType.CENTER_CROP);
                banner.setBackground(rounded(0xFF1B1B20));
                banner.setClipToOutline(true);
                page.addView(banner, -1, dp(tv ? 200 : 150));
                poster(banner, background, 1000);
            }
            TextView heading = label(name, 24);
            heading.setTypeface(Typeface.DEFAULT_BOLD);
            page.addView(heading);
            String facts = StremioClient.text(meta, "releaseInfo");
            String runtime = StremioClient.text(meta, "runtime");
            String rating = StremioClient.text(meta, "imdbRating");
            if (!runtime.isEmpty()) facts += (facts.isEmpty() ? "" : "   ") + runtime;
            if (!rating.isEmpty()) facts += (facts.isEmpty() ? "" : "   ") + "IMDb " + rating;
            if (!facts.isEmpty()) page.addView(label(facts, 13));
            String about = StremioClient.text(meta, "description");
            if (!about.isEmpty()) page.addView(label(about, 14));
            JsonArray videos = StremioClient.array(meta, "videos");
            if (videos.size() == 0) {
                String video = StremioClient.text(StremioClient.object(meta, "behaviorHints"), "defaultVideoId");
                String play = video.isEmpty() ? id : video;
                Button links = button(library.resumePosition(id, play) > 0 ? "Resume" : "Play",
                        v -> open(() -> streams(type, id, play, name, name, art)));
                page.addView(links);
                links.requestFocus();
                return;
            }
            episodes(type, id, name, art, videos);
        }, this::toast);
        homeButton.requestFocus();
    }

    private static int number(JsonObject object, String name) {
        return (int) StremioLibrary.number(object, name);
    }

    /** Season buttons with the chosen season's episodes underneath. */
    private void episodes(String type, String id, String name, String art, JsonArray videos) {
        List<Integer> seasons = new ArrayList<>();
        for (JsonElement e : videos) {
            if (!e.isJsonObject()) continue;
            int season = number(e.getAsJsonObject(), "season");
            if (!seasons.contains(season)) seasons.add(season);
        }
        java.util.Collections.sort(seasons);
        // Specials go last.
        if (seasons.remove(Integer.valueOf(0))) seasons.add(0);
        if (seasons.isEmpty()) return;
        HorizontalScrollView sideways = new HorizontalScrollView(this);
        LinearLayout chips = new LinearLayout(this);
        sideways.addView(chips);
        page.addView(sideways);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        page.addView(list);
        java.util.function.IntConsumer show = season -> {
            list.removeAllViews();
            List<JsonObject> found = new ArrayList<>();
            for (JsonElement e : videos)
                if (e.isJsonObject() && number(e.getAsJsonObject(), "season") == season) found.add(e.getAsJsonObject());
            found.sort((a, b) -> Integer.compare(number(a, "episode"), number(b, "episode")));
            for (JsonObject video : found) {
                String title = StremioClient.text(video, "title");
                if (title.isEmpty()) title = StremioClient.text(video, "name");
                String videoId = StremioClient.text(video, "id");
                String heading = name + " S" + season + " E" + number(video, "episode");
                String line = number(video, "episode") + ". " + title
                        + (library.resumePosition(id, videoId) > 0 ? "   ▶ continue" : "");
                Button row = button(line, v -> open(() -> streams(type, id, videoId, name, heading, art)));
                row.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
                list.addView(row);
            }
        };
        String at = "";
        for (JsonObject item : library.continueWatching())
            if (id.equals(StremioClient.text(item, "_id")))
                at = StremioClient.text(StremioClient.object(item, "state"), "video_id");
        int open = seasons.get(0);
        for (JsonElement e : videos)
            if (e.isJsonObject() && at.equals(StremioClient.text(e.getAsJsonObject(), "id")))
                open = number(e.getAsJsonObject(), "season");
        for (int season : seasons) {
            Button chip = button(season == 0 ? "Specials" : "Season " + season, v -> show.accept(season));
            chips.addView(chip);
            if (season == open) chip.requestFocus();
        }
        show.accept(open);
    }

    /** Links from every add-on, with a button per add-on to narrow them down. */
    private void streams(String type, String metaId, String videoId, String name, String heading, String art) {
        clear(heading);
        TextView status = label("Looking for streams…", 15);
        page.addView(status);
        HorizontalScrollView sideways = new HorizontalScrollView(this);
        LinearLayout chips = new LinearLayout(this);
        sideways.addView(chips);
        page.addView(sideways);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        page.addView(list);
        List<StreamPlayerActivity.Source> sources = new ArrayList<>();
        String[] only = {null};
        Runnable filter = () -> {
            for (int i = 0; i < list.getChildCount(); i++)
                list.getChildAt(i).setVisibility(only[0] == null || only[0].equals(list.getChildAt(i).getTag())
                        ? View.VISIBLE : View.GONE);
        };
        Button all = button("All add-ons", v -> {
            only[0] = null;
            filter.run();
        });
        chips.addView(all);
        load(client::addons, addons -> {
            int[] pending = {0};
            int[] unsupported = {0};
            for (StremioClient.Addon addon : addons) {
                if (!addon.serves("stream", type, videoId)) continue;
                pending[0]++;
                load(() -> client.get(addon.resource("stream", type, videoId, null)), reply -> {
                    int count = 0;
                    for (JsonElement e : StremioClient.array(reply, "streams")) {
                        if (!e.isJsonObject()) continue;
                        JsonObject stream = e.getAsJsonObject();
                        String url = StremioClient.text(stream, "url");
                        boolean torrent = StremioClient.text(stream, "infoHash").length() >= 32;
                        if (!url.startsWith("http") && !torrent) {
                            unsupported[0]++;
                            continue;
                        }
                        String label = StremioClient.text(stream, "name");
                        String detail = StremioClient.text(stream, "title");
                        if (detail.isEmpty()) detail = StremioClient.text(stream, "description");
                        String text = ((label.isEmpty() ? addon.name() : label) + "\n" + detail).trim();
                        StreamPlayerActivity.Source source =
                                new StreamPlayerActivity.Source(addon.name(), text, stream);
                        sources.add(source);
                        Button row = button(text, v -> play(type, metaId, videoId, name, heading, art,
                                sources, source));
                        row.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
                        row.setTag(addon.url);
                        list.addView(row);
                        count++;
                    }
                    if (count > 0) {
                        chips.addView(button(addon.name() + " (" + count + ")", v -> {
                            only[0] = addon.url;
                            filter.run();
                        }));
                        filter.run();
                        if (page.findFocus() == null) all.requestFocus();
                    }
                    if (--pending[0] == 0) summary(status, sources.size(), unsupported[0]);
                }, error -> {
                    if (--pending[0] == 0) summary(status, sources.size(), unsupported[0]);
                });
            }
            if (pending[0] == 0) status.setText("None of your add-ons offer streams for this. Add one with the cog.");
        }, this::toast);
        all.requestFocus();
    }

    private void summary(TextView status, int playable, int unsupported) {
        String message = playable == 0 ? "No playable streams found." : playable + " streams.";
        if (unsupported > 0) message += " " + unsupported + " unsupported links are hidden.";
        status.setText(message);
    }

    private void play(String type, String metaId, String videoId, String name, String heading, String art,
            List<StreamPlayerActivity.Source> sources, StreamPlayerActivity.Source chosen) {
        StreamPlayerActivity.Session session = new StreamPlayerActivity.Session();
        session.type = type;
        session.metaId = metaId;
        session.videoId = videoId;
        session.name = name;
        session.heading = heading;
        session.poster = art;
        session.sources.addAll(sources);
        session.index = sources.indexOf(chosen);
        session.resume = library.resumePosition(metaId, videoId);
        StreamPlayerActivity.session = session;
        startActivity(new Intent(this, StreamPlayerActivity.class));
    }

    private void settings() {
        clear("Add-ons and account");
        page.addView(button("Add add-on link", v -> ask("Add add-on", "Manifest link", false, link -> {
            toast("Adding…");
            load(() -> client.add(link), addon -> {
                toast("Added " + addon.name());
                settings();
            }, this::toast);
        })));
        boolean signedIn = !client.authKey().isEmpty();
        page.addView(label(signedIn ? "Continue Watching is syncing with your Stremio account."
                : "Sign in to sync Continue Watching with your Stremio account.", 14));
        page.addView(button("Sign in to Stremio with a code (recommended)", v -> codeSignIn()));
        page.addView(button("Sign in with email and password", v -> signIn()));
        if (signedIn) page.addView(button("Sign out of Stremio", v -> {
            client.signOut();
            StremioLibrary.WRITER.execute(library::forget);
            toast("Signed out. Your add-ons are still here.");
            settings();
        }));
        page.addView(label("Installed add-ons (select one to remove it)", 16));
        load(client::addons, addons -> {
            for (StremioClient.Addon addon : addons)
                page.addView(button(addon.name(), v -> new AlertDialog.Builder(this)
                        .setMessage("Remove " + addon.name() + "?")
                        .setNegativeButton("Keep", null)
                        .setPositiveButton("Remove", (d, w) -> {
                            client.remove(addon.url);
                            settings();
                        }).show()));
        }, this::toast);
        homeButton.requestFocus();
    }

    private void codeSignIn() {
        toast("Getting a code…");
        load(client::createCode, result -> {
            String code = StremioClient.text(result, "code");
            String link = StremioClient.text(result, "link");
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setGravity(Gravity.CENTER_HORIZONTAL);
            box.setPadding(dp(20), dp(12), dp(20), 0);
            ImageView qr = new ImageView(this);
            box.addView(qr, new LinearLayout.LayoutParams(dp(180), dp(180)));
            box.addView(label("Scan the square with your phone, or open:\n" + link
                    + "\n\nCode: " + code + "\n\nSign in and approve. This screen then carries on by itself.", 16));
            ScrollView holder = new ScrollView(this);
            holder.addView(box);
            AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Sign in to Stremio").setView(holder)
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Open link here", null).create();
            dialog.show();
            // Keep the dialog open while the browser is used.
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(link)));
                } catch (android.content.ActivityNotFoundException none) {
                    toast("No browser here. Use your phone.");
                }
            });
            showQr(qr, StremioClient.text(result, "qrcode"));
            waitForApproval(dialog, code, 100);
        }, this::toast);
    }

    private void showQr(ImageView view, String source) {
        if (source.startsWith("data:image")) {
            try {
                byte[] bytes = android.util.Base64.decode(source.substring(source.indexOf(',') + 1),
                        android.util.Base64.DEFAULT);
                view.setImageBitmap(BitmapFactory.decodeByteArray(bytes, 0, bytes.length));
            } catch (IllegalArgumentException unreadable) {
                view.setVisibility(View.GONE);
            }
        } else poster(view, source, 250);
    }

    private void waitForApproval(AlertDialog dialog, String code, int triesLeft) {
        page.postDelayed(() -> {
            if (!dialog.isShowing() || isDestroyed()) return;
            if (triesLeft == 0) {
                dialog.dismiss();
                toast("The code timed out. Try again.");
                return;
            }
            load(() -> {
                String key = client.readCode(code);
                return key.isEmpty() ? -1 : client.importWithKey(key);
            }, count -> {
                if (count < 0) waitForApproval(dialog, code, triesLeft - 1);
                else {
                    dialog.dismiss();
                    toast("Imported " + count + " add-ons");
                    screens.peek().run();
                }
            }, error -> waitForApproval(dialog, code, triesLeft - 1));
        }, 3000);
    }

    private void signIn() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(8), dp(20), 0);
        EditText email = field("Stremio email", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        EditText password = field("Password", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        form.addView(email);
        form.addView(password);
        new AlertDialog.Builder(this).setTitle("Import add-ons").setView(form)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Sign in", (d, w) -> {
                    String user = email.getText().toString().trim();
                    String secret = password.getText().toString();
                    toast("Signing in…");
                    load(() -> client.importAccount(user, secret), count -> {
                        toast("Imported " + count + " add-ons");
                        screens.peek().run();
                    }, this::toast);
                }).show();
    }

    private EditText field(String hint, int type) {
        EditText field = new EditText(this);
        field.setHint(hint);
        field.setInputType(type);
        return field;
    }

    private void ask(String title, String hint, boolean secret, Done<String> done) {
        EditText input = field(hint, InputType.TYPE_CLASS_TEXT | (secret ? InputType.TYPE_TEXT_VARIATION_PASSWORD : 0));
        new AlertDialog.Builder(this).setTitle(title).setView(input)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("OK", (d, w) -> {
                    String value = input.getText().toString().trim();
                    if (!value.isEmpty()) done.accept(value);
                }).show();
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private TextView label(String text, int size) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(Color.WHITE);
        view.setPadding(0, dp(6), 0, dp(6));
        return view;
    }

    private StateListDrawable highlight(int normal) {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[] {android.R.attr.state_focused}, new ColorDrawable(Color.rgb(224, 33, 47)));
        states.addState(new int[] {android.R.attr.state_pressed}, new ColorDrawable(Color.rgb(224, 33, 47)));
        states.addState(new int[] {}, new ColorDrawable(normal));
        return states;
    }

    private Button button(String text, View.OnClickListener click) {
        Button button = new Button(this);
        button.setText(text);
        button.setAllCaps(false);
        button.setTextColor(Color.WHITE);
        button.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        button.setBackground(highlight(Color.rgb(34, 34, 39)));
        button.setPadding(dp(14), dp(8), dp(14), dp(8));
        button.setOnClickListener(click);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(0, dp(4), dp(8), dp(4));
        button.setLayoutParams(params);
        return button;
    }

    private LinearLayout row(LinearLayout parent) {
        LinearLayout row = new LinearLayout(this);
        parent.addView(row);
        return row;
    }
}
