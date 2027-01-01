package pt.ynotv.tv;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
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

    private final ExecutorService worker = Executors.newFixedThreadPool(6);
    private final Deque<Runnable> screens = new ArrayDeque<>();
    private final OkHttpClient images = new OkHttpClient();
    private final LruCache<String, Bitmap> posters = new LruCache<String, Bitmap>(12 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) { return value.getByteCount() / 1024; }
    };
    private StremioClient client;
    private LinearLayout page;
    private ScrollView scroll;
    private int generation;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        client = new StremioClient(this);
        scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.rgb(8, 15, 29));
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(16), dp(12), dp(16), dp(24));
        scroll.addView(page);
        scroll.setFitsSystemWindows(true);
        setContentView(scroll);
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

    @Override protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    private void open(Runnable screen) {
        screens.push(screen);
        screen.run();
    }

    private void clear(String title) {
        generation++;
        page.removeAllViews();
        scroll.scrollTo(0, 0);
        page.addView(label(title, 24));
    }

    /** Runs work off the main thread and drops the answer if the screen has changed. */
    private <T> void load(Work<T> work, Done<T> done, Done<String> failed) {
        int asked = generation;
        worker.execute(() -> {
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
        clear("On demand");
        LinearLayout bar = row(page);
        bar.addView(button("Search", v -> ask("Search movies and series", "Title", false, text -> open(() -> search(text)))));
        bar.addView(button("Add-on settings", v -> open(this::settings)));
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
            if (rows == 0) page.addView(label("No catalogs yet. Open Add-on settings to add some.", 16));
        }, this::toast);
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
        page.addView(label(title, 17));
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
                items.addView(card(entry.getAsJsonObject(), type));
                count++;
            }
            if (count == 0) items.addView(label("Nothing found", 14));
        }, error -> {
            items.removeAllViews();
            items.addView(label(error, 14));
        });
    }

    private View card(JsonObject meta, String rowType) {
        String id = StremioClient.text(meta, "id");
        String own = StremioClient.text(meta, "type");
        String type = own.isEmpty() ? rowType : own;
        String name = StremioClient.text(meta, "name");
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(6), dp(6), dp(6), dp(6));
        card.setBackground(highlight(Color.TRANSPARENT));
        card.setFocusable(true);
        card.setClickable(true);
        card.setContentDescription(name);
        ImageView art = new ImageView(this);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.setBackgroundColor(Color.rgb(25, 38, 62));
        card.addView(art, new LinearLayout.LayoutParams(dp(112), dp(166)));
        TextView caption = label(name, 13);
        caption.setMaxLines(2);
        card.addView(caption, new LinearLayout.LayoutParams(dp(112), ViewGroup.LayoutParams.WRAP_CONTENT));
        card.setOnClickListener(v -> open(() -> title(type, id, name)));
        poster(art, StremioClient.text(meta, "poster"));
        return card;
    }

    private void poster(ImageView view, String url) {
        if (!url.startsWith("http")) return;
        Bitmap cached = posters.get(url);
        if (cached != null) { view.setImageBitmap(cached); return; }
        load(() -> {
            try (Response response = images.newCall(new Request.Builder().url(url).build()).execute()) {
                if (!response.isSuccessful() || response.body() == null) throw new IOException("No poster");
                byte[] bytes = response.body().bytes();
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
                options.inSampleSize = Math.max(1, options.outWidth / 250);
                options.inJustDecodeBounds = false;
                Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
                if (bitmap == null) throw new IOException("No poster");
                return bitmap;
            }
        }, bitmap -> {
            posters.put(url, bitmap);
            view.setImageBitmap(bitmap);
        }, ignored -> { });
    }

    private void title(String type, String id, String name) {
        clear(name);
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
            String about = StremioClient.text(meta, "description");
            if (!about.isEmpty()) page.addView(label(about, 15));
            JsonArray videos = StremioClient.array(meta, "videos");
            if (videos.size() == 0) {
                page.addView(button("Find streams", v -> open(() -> streams(type, id, name))));
                return;
            }
            List<Integer> seasons = new ArrayList<>();
            for (JsonElement e : videos) {
                if (!e.isJsonObject()) continue;
                int season = number(e.getAsJsonObject(), "season");
                if (!seasons.contains(season)) seasons.add(season);
            }
            java.util.Collections.sort(seasons);
            for (int season : seasons)
                page.addView(button(season == 0 ? "Specials" : "Season " + season,
                        v -> open(() -> episodes(name, type, videos, season))));
        }, this::toast);
    }

    private static int number(JsonObject object, String name) {
        try { return Integer.parseInt(StremioClient.text(object, name)); }
        catch (NumberFormatException missing) { return 0; }
    }

    private void episodes(String name, String type, JsonArray videos, int season) {
        clear(name + " · " + (season == 0 ? "Specials" : "Season " + season));
        List<JsonObject> list = new ArrayList<>();
        for (JsonElement e : videos)
            if (e.isJsonObject() && number(e.getAsJsonObject(), "season") == season) list.add(e.getAsJsonObject());
        list.sort((a, b) -> Integer.compare(number(a, "episode"), number(b, "episode")));
        for (JsonObject video : list) {
            String title = StremioClient.text(video, "title");
            if (title.isEmpty()) title = StremioClient.text(video, "name");
            String heading = number(video, "episode") + ". " + title;
            page.addView(button(heading, v -> open(() -> streams(type, StremioClient.text(video, "id"), heading))));
        }
    }

    private void streams(String type, String id, String name) {
        clear(name);
        TextView status = label("Looking for streams…", 15);
        page.addView(status);
        load(client::addons, addons -> {
            int[] pending = {0};
            int[] playable = {0};
            int[] unsupported = {0};
            for (StremioClient.Addon addon : addons) {
                if (!addon.serves("stream", type, id)) continue;
                pending[0]++;
                load(() -> client.get(addon.resource("stream", type, id, null)), reply -> {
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
                        playable[0]++;
                        String heading = (label.isEmpty() ? addon.name() : label) + "\n" + detail;
                        page.addView(button(heading.trim(), v -> {
                            if (url.startsWith("http")) play(url, stream);
                            else playTorrent(id, stream);
                        }));
                    }
                    if (--pending[0] == 0) summary(status, playable[0], unsupported[0]);
                }, error -> {
                    if (--pending[0] == 0) summary(status, playable[0], unsupported[0]);
                });
            }
            if (pending[0] == 0) status.setText("None of your add-ons offer streams for this. Add one in Add-on settings.");
        }, this::toast);
    }

    private void summary(TextView status, int playable, int unsupported) {
        String message = playable == 0 ? "No playable streams found." : playable + " streams.";
        if (unsupported > 0) message += " " + unsupported + " unsupported links are hidden.";
        status.setText(message);
    }

    private void playTorrent(String videoId, JsonObject stream) {
        ArrayList<String> trackers = new ArrayList<>();
        for (JsonElement source : StremioClient.array(stream, "sources"))
            if (source.isJsonPrimitive() && source.getAsString().startsWith("tracker:"))
                trackers.add(source.getAsString().substring("tracker:".length()));
        startActivity(new Intent(this, StreamPlayerActivity.class)
                .putExtra("hash", StremioClient.text(stream, "infoHash"))
                .putStringArrayListExtra("trackers", trackers)
                .putExtra("file", StremioClient.text(StremioClient.object(stream, "behaviorHints"), "filename"))
                .putExtra("video", videoId));
    }

    private void play(String url, JsonObject stream) {
        JsonObject headers = StremioClient.object(StremioClient.object(
                StremioClient.object(stream, "behaviorHints"), "proxyHeaders"), "request");
        startActivity(new Intent(this, StreamPlayerActivity.class)
                .putExtra("url", url).putExtra("headers", headers.toString()));
    }

    private void settings() {
        clear("Add-on settings");
        page.addView(button("Add add-on link", v -> ask("Add add-on", "Manifest link", false, link -> {
            toast("Adding…");
            load(() -> client.add(link), addon -> {
                toast("Added " + addon.name());
                settings();
            }, this::toast);
        })));
        page.addView(button("Sign in to Stremio with a code (recommended)", v -> codeSignIn()));
        page.addView(button("Sign in with email and password", v -> signIn()));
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
        } else poster(view, source);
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
                    settings();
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
                        settings();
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
        states.addState(new int[] {android.R.attr.state_focused}, new ColorDrawable(Color.rgb(45, 112, 150)));
        states.addState(new int[] {android.R.attr.state_pressed}, new ColorDrawable(Color.rgb(45, 112, 150)));
        states.addState(new int[] {}, new ColorDrawable(normal));
        return states;
    }

    private Button button(String text, View.OnClickListener click) {
        Button button = new Button(this);
        button.setText(text);
        button.setAllCaps(false);
        button.setTextColor(Color.WHITE);
        button.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        button.setBackground(highlight(Color.rgb(25, 38, 62)));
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
