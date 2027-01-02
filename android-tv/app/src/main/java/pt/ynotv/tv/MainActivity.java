package pt.ynotv.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewStub;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.ComponentActivity;
import androidx.activity.OnBackPressedCallback;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public class MainActivity extends ComponentActivity implements SourceDialogs.Actions,
        Playback.Events, LibraryView.Actions, SportsCalendar.Actions {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService imports = Executors.newSingleThreadExecutor();
    private final ExecutorService guides = Executors.newSingleThreadExecutor();
    private final ExecutorService searches = Executors.newSingleThreadExecutor();
    private Future<?> guideJob, searchJob;
    private Network.Operation guideOperation, importOperation;
    private SharedPreferences prefs;
    private LibraryStore store, localStore;
    private DesktopLink link;
    private String slot;
    private LibraryView library;
    private SourceDialogs dialogs;
    private Playback playback;
    private SportsCalendar calendar;
    private GameAlerts alerts;
    private TvUpdates updates;
    private final Set<String> favorites = new HashSet<>();
    private final List<String> recent = new ArrayList<>();
    private String query = "";
    private SourceSpec source;
    private StalkerPortal portal;
    private Catalogue data;
    private Guide guide = Guide.empty();
    private GuideScreen guideScreen;
    private boolean fromGuide, started;
    private Overrides changes;
    private Menus menus;
    private SourceDialogs adder;
    private final Set<String> adding = new HashSet<>();
    private String watchedKey = "", previousKey = "";
    private long backPressed;
    private boolean restyle;
    private List<Channel> visible = Collections.emptyList();
    private int group, playing = -1, searchVersion;
    private boolean importing, fromCalendar, television;
    private int previousOrientation;
    private long guideUpdated;

    @Override protected void attachBaseContext(Context base) {
        // Use the same language for our screens, system dialogs and Media3 controls.
        Configuration config = new Configuration(base.getResources().getConfiguration());
        config.setLocale(Locale.ENGLISH);
        super.attachBaseContext(base.createConfigurationContext(config));
    }

    SportsClient createSportsClient() { return new SportsClient(); }

    LibraryStore createStore() { return new LibraryStore(this); }

    @Override protected void onCreate(Bundle saved) {
        television = DeviceUi.television(this);
        if (!television) setTheme(R.style.Theme_YnoTV_Touch);
        super.onCreate(saved);
        setContentView(television ? R.layout.home : R.layout.touch_home);
        if (!television) DeviceUi.insets(this);
        alerts = new GameAlerts(this, createSportsClient());
        updates = new TvUpdates(this);
        // Keep the launch color on the window only until content is attached. Some TV
        // renderers preserve the old frame when switching between transparent panels.
        findViewById(android.R.id.content).setBackgroundColor(getColor(R.color.screen_background));
        getWindow().setBackgroundDrawable(null);
        localStore = createStore();
        link = new DesktopLink(this, localStore);
        openSlot(getSharedPreferences("active", MODE_PRIVATE).getString("slot", ""));

        dialogs = new SourceDialogs(this, this);
        library = new LibraryView(this, this);
        if (!television) DeviceUi.library(this, library);
        PlayerHost playerHost = findViewById(R.id.player);
        playerHost.playback = playback = new Playback(this, playerHost, this);
        View.OnClickListener options = v -> {
            if (!importing) dialogs.options(source);
            else toast(R.string.import_active);
        };
        findViewById(R.id.add).setOnClickListener(options);
        findViewById(R.id.manage).setOnClickListener(options);
        findViewById(R.id.search).setOnClickListener(v -> dialogs.search(query));
        findViewById(R.id.demo).setOnClickListener(v -> demo());
        View.OnKeyListener welcomeButtons = (v, key, ev) -> {
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (key == KeyEvent.KEYCODE_DPAD_UP) return findViewById(R.id.sports).requestFocus();
            if (key == KeyEvent.KEYCODE_DPAD_RIGHT && v.getId() == R.id.add)
                return findViewById(R.id.demo).requestFocus();
            if (key == KeyEvent.KEYCODE_DPAD_LEFT && v.getId() == R.id.demo)
                return findViewById(R.id.add).requestFocus();
            return false;
        };
        findViewById(R.id.add).setOnKeyListener(welcomeButtons);
        findViewById(R.id.demo).setOnKeyListener(welcomeButtons);
        findViewById(R.id.vod).setOnClickListener(v -> openOnDemand());
        findViewById(R.id.sports).setOnClickListener(v -> openCalendar());
        findViewById(R.id.sports).setOnKeyListener((v, key, ev) -> {
            if (ev.getAction() != KeyEvent.ACTION_DOWN || key != KeyEvent.KEYCODE_DPAD_DOWN) return false;
            if (data == null) return findViewById(R.id.add).requestFocus();
            return findViewById(R.id.groups).requestFocus();
        });
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (playback.active()) playback.back();
                else if (inCalendar()) closeCalendar();
                else if (guideShowing()) leave();
                else if (fromCalendar) {
                    chooseGroup(Catalogue.ALL);
                    openCalendar();
                } else if (data != null) {
                    chooseGroup(Catalogue.ALL);
                    openGuide(null);
                } else finish();
            }
        });
        restore();
    }

    private void post(Runnable action) {
        ui.post(() -> {
            if (!isFinishing() && !isDestroyed()) action.run();
        });
    }

    private void restore() {
        imports.execute(() -> {
            try {
                LibraryStore.Snapshot saved = store.load();
                if (saved == null) post(this::welcome);
                else {
                    Catalogue loaded = Catalogue.of(saved.channels, changes);
                    StalkerPortal session = saved.connection.isPortal() ? new StalkerPortal(saved.connection) : null;
                    post(() -> {
                        display(loaded, saved.connection, session);
                        if (Prefs.on(this, "lastChannel", false)) resumeChannel(prefs.getString("last", ""));
                    });
                }
            } catch (IOException | RuntimeException e) {
                post(() -> {
                    welcome();
                    status(R.string.restore_error, false);
                });
            }
        });
    }

    private void status(int message, boolean busy) {
        TextView status = findViewById(R.id.status);
        status.setTag(message);
        status.setText(!television && message == R.string.hint ? library.touchHint() : message);
        findViewById(R.id.busy).setVisibility(busy ? View.VISIBLE : View.GONE);
    }

    private void toast(int message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }

    private void screen(boolean hasList) {
        findViewById(R.id.library).setVisibility(hasList ? View.VISIBLE : View.GONE);
        findViewById(R.id.tools).setVisibility(hasList ? View.VISIBLE : View.GONE);
        findViewById(R.id.welcome).setVisibility(hasList ? View.GONE : View.VISIBLE);
        findViewById(R.id.signal).setVisibility(hasList || inCalendar() ? View.GONE : View.VISIBLE);
    }

    private void welcome() {
        screen(false);
        findViewById(R.id.add).requestFocus();
        status(R.string.welcome_note, false);
    }

    @Override public void desktopAccounts() { link.show(); }
    String activeSlot() { return slot; }
    boolean watching() { return playback.active(); }

    private void openSlot(String next) {
        slot = next;
        changes = new Overrides(this, next);
        watchedKey = previousKey = "";
        store = next.isEmpty() ? localStore : localStore.forSlot(this, next);
        prefs = getSharedPreferences("navigation" + next, MODE_PRIVATE);
        favorites.clear();
        recent.clear();
        favorites.addAll(prefs.getStringSet("favorites", Collections.emptySet()));
        String history = prefs.getString("recent", "");
        if (!history.isEmpty()) recent.addAll(Arrays.asList(history.split(",")));
    }

    void returnToLocal() {
        if (importing || slot.isEmpty()) return;
        getSharedPreferences("active", MODE_PRIVATE).edit().remove("slot").apply();
        recreate();
    }

    void removeAccount(String id) {
        if (id.isEmpty()) return;
        LibraryStore target = localStore.forSlot(this, id);
        imports.execute(target::clear);
        getSharedPreferences("navigation" + id, MODE_PRIVATE).edit().clear().apply();
        if (slot.equals(id)) returnToLocal();
        else link.show();
    }

    @Override public void importSource(SourceSpec requested) {
        importAccount(requested, slot);
    }

    void importAccount(SourceSpec requested, String targetSlot) {
        if (importing) return;
        stopGuide();
        importing = true;
        Catalogue current = data;
        boolean switching = !targetSlot.equals(slot);
        LibraryStore target = switching ? localStore.forSlot(this, targetSlot) : store;
        boolean same = !switching && requested.sameConnection(source);
        boolean onlyGuide = current != null && same && !requested.epg.equals(source.epg);
        StalkerPortal previousSession = portal;
        Network.Operation operation = new Network.Operation();
        importOperation = operation;
        status(onlyGuide ? R.string.saving_guide : requested.isPortal() ? R.string.import_portal : R.string.import_channels, true);
        imports.execute(() -> {
            boolean saving = false;
            try {
                StalkerPortal session = onlyGuide ? previousSession : requested.isPortal() ? new StalkerPortal(requested) : null;
                List<Channel> rows = onlyGuide ? current.raw
                        : session != null ? session.channels(operation) : Feeds.playlist(requested.url);
                Catalogue next = onlyGuide ? current : Catalogue.of(rows, new Overrides(this, targetSlot));
                operation.check();
                saving = true;
                target.save(requested, rows);
                post(() -> {
                    importing = false;
                    importOperation = null;
                    if (switching) {
                        cancelSearch();
                        query = "";
                        fromCalendar = false;
                        openSlot(targetSlot);
                        getSharedPreferences("active", MODE_PRIVATE).edit().putString("slot", slot).apply();
                    } else if (!same && slot.isEmpty()) clearHistory();
                    if (adding.remove(targetSlot)) register(targetSlot);
                    display(next, requested, session);
                });
            } catch (IOException | RuntimeException e) {
                int message = saving ? R.string.save_fail : e instanceof StalkerPortal.AccessDenied ? R.string.portal_denied
                        : e instanceof StalkerPortal.EmptyPortal ? R.string.portal_empty
                        : requested.isPortal() ? R.string.portal_error : R.string.import_fail;
                post(() -> {
                    importing = false;
                    importOperation = null;
                    status(message, false);
                    if (!inCalendar() && !playback.active() && !isFinishing()) {
                        if (adding.contains(targetSlot)) adder.failure(null, requested, message);
                        else if (targetSlot.isEmpty()) dialogs.failure(source, requested, message);
                        else toast(message);
                    }
                });
            }
        });
    }

    void display(Catalogue next, SourceSpec connection, StalkerPortal session) {
        if (playback.active()) exit();
        data = next;
        source = connection;
        portal = session;
        guide = Guide.empty();
        guideUpdated = 0;
        Logos.portal(source != null && source.isPortal() ? source.url : "");
        library.bind(data, favorites, guide);
        screen(true);
        chooseGroup(Catalogue.ALL);
        status(R.string.hint, false);
        fetchGuide();
        if (!inCalendar()) openGuide(null);
    }

    private void stopGuide() {
        if (guideOperation != null) guideOperation.cancel();
        if (guideJob != null) guideJob.cancel(true);
        guideOperation = null;
        guideJob = null;
    }

    private void fetchGuide() {
        if (source == null || data == null || importing) return;
        String link = source.epg;
        StalkerPortal nativeGuide = link.isEmpty() ? portal : null;
        if (nativeGuide == null && link.isEmpty()) return;
        if (nativeGuide == null && data.tvgIds.isEmpty()) {
            status(R.string.missing_ids, false);
            return;
        }
        stopGuide();
        Network.Operation operation = new Network.Operation();
        guideOperation = operation;
        Catalogue current = data;
        guideUpdated = System.currentTimeMillis();
        status(R.string.guide_progress, true);
        guideJob = guides.submit(() -> {
            try {
                long now = System.currentTimeMillis();
                Guide updated = nativeGuide == null ? Feeds.guide(link, current.tvgIds, now)
                        : nativeGuide.guide(operation, current.portalIds, now);
                post(() -> {
                    if (operation != guideOperation) return;
                    guide = updated;
                    if (playback.active()) library.setGuide(guide);
                    else library.refresh(guide);
                    status(guide.isEmpty() ? R.string.guide_no_match : R.string.hint, false);
                    if (guideShowing()) guideScreen.refresh();
                });
            } catch (IOException | RuntimeException e) {
                post(() -> {
                    if (operation == guideOperation) status(R.string.guide_error, false);
                });
            }
        });
    }

    private void clearHistory() {
        recent.clear();
        favorites.clear();
        prefs.edit().clear().apply();
    }

    @Override public void removeList() {
        stopGuide();
        cancelSearch();
        imports.execute(store::clear);
        clearHistory();
        if (!slot.isEmpty()) {
            unregister(slot);
            returnToLocal();
            return;
        }
        if (playback.active()) exit();
        data = null;
        portal = null;
        source = null;
        guide = Guide.empty();
        query = "";
        fromCalendar = false;
        visible = Collections.emptyList();
        library.bind(null, favorites, guide);
        library.clear();
        hideGuide();
        welcome();
    }

    private void cancelSearch() {
        searchVersion++;
        if (searchJob != null) searchJob.cancel(true);
    }

    @Override public void searchFor(String text) {
        if (data == null) return;
        if (text.isEmpty()) {
            chooseGroup(Catalogue.ALL);
            return;
        }
        Catalogue current = data;
        submitSearch(text, () -> current.search(text), false);
    }

    private interface Search { List<Channel> run(); }

    private void submitSearch(String text, Search search, boolean sports) {
        cancelSearch();
        final int version = searchVersion;
        searchJob = searches.submit(() -> {
            List<Channel> results = search.run();
            post(() -> {
                if (version != searchVersion || playback.active() || inCalendar()) return;
                query = text;
                group = -1;
                fromCalendar = sports;
                visible = results;
                library.show(results, group, query, 0);
                if (sports && results.isEmpty()) dialogs.search("");
            });
        });
    }

    @Override public void chooseGroup(int index) {
        if (data == null || index < 0 || index >= data.categories.size()) return;
        cancelSearch();
        fromCalendar = false;
        group = index;
        query = "";
        visible = data.select(group, favorites, recent);
        library.show(visible, group, query, 0);
    }

    private boolean inCalendar() { return calendar != null && calendar.visible(); }

    private void openCalendar() {
        cancelSearch();
        if (calendar == null) {
            ViewStub stub = findViewById(R.id.calendar_stub);
            calendar = new SportsCalendar(this, stub.inflate(), this, createSportsClient(), alerts);
        }
        findViewById(R.id.homeContent).setVisibility(View.GONE);
        findViewById(R.id.signal).setVisibility(View.GONE);
        calendar.open();
    }

    @Override public void closeCalendar() {
        calendar.hide();
        findViewById(R.id.homeContent).setVisibility(View.VISIBLE);
        screen(data != null);
        findViewById(R.id.sports).requestFocus();
        if (data != null) openGuide(null);
    }

    @Override public boolean hasChannels() { return data != null; }

    @Override public void findChannels(SportsEvent event) {
        closeCalendar();
        hideGuide();
        if (data == null) {
            if (!importing) dialogs.options(null);
            return;
        }
        Catalogue current = data;
        Guide currentGuide = guide;
        submitSearch(event.name, () -> current.matches(event, currentGuide), true);
    }

    @Override public void favorite(int index) {
        if (index < 0 || index >= visible.size()) return;
        String id = data.key(visible.get(index));
        if (favorites.remove(id)) toast(R.string.favorite_removed);
        else {
            favorites.add(id);
            toast(R.string.favorite_added);
        }
        prefs.edit().putStringSet("favorites", new HashSet<>(favorites)).apply();
        if (group == Catalogue.FAVORITES) {
            visible = data.select(group, favorites, recent);
            library.show(visible, group, query, index);
        } else library.refresh(guide);
    }

    @Override public void demo() {
        playing = -1;
        startVideo(new Channel(getString(R.string.demo_name), "demo", getString(R.string.demo_group), "", "", "", ""));
    }

    private void startVideo(Channel channel) {
        findViewById(R.id.homeContent).setVisibility(View.INVISIBLE);
        if (!television && !playback.active()) {
            previousOrientation = getRequestedOrientation();
            DeviceUi.video(this, true);
            if (getResources().getConfiguration().smallestScreenWidthDp < 600
                    && (android.os.Build.VERSION.SDK_INT < 24 || !isInMultiWindowMode())) {
                setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
            }
        }
        playback.play(channel, channel.isPortal() ? portal : null);
        ui.removeCallbacks(tick);
        ui.post(tick);
    }

    @Override public void watch(int index) {
        if (index < 0 || index >= visible.size()) return;
        playing = index;
        startVideo(visible.get(index));
    }

    @Override public boolean canSkip() { return playing >= 0 && visible.size() > 1; }

    @Override public void skip(int direction) {
        if (playing < 0 || visible.size() < 2) return;
        watch((playing + direction + visible.size()) % visible.size());
    }

    @Override public void ready(Channel channel) {
        if (playing < 0 || data == null) return;
        String key = data.key(channel);
        if (key == null) return;
        recent.remove(key);
        if (!key.equals(watchedKey)) {
            previousKey = watchedKey;
            watchedKey = key;
            prefs.edit().putString("last", key).apply();
        }
        recent.add(0, key);
        if (recent.size() > 30) recent.remove(recent.size() - 1);
        prefs.edit().putString("recent", android.text.TextUtils.join(",", recent)).apply();
    }

    @Override public String subtitle(Channel channel) { return library.subtitle(channel); }

    @Override public Channel neighbor(int offset) {
        if (playing < 0 || visible.isEmpty()) return null;
        return visible.get(Math.floorMod(playing + offset, visible.size()));
    }

    @Override public void tune(int offset) {
        if (playing >= 0 && !visible.isEmpty()) watch(Math.floorMod(playing + offset, visible.size()));
    }

    @Override public Guide.Show[] shows(Channel channel) {
        long now = System.currentTimeMillis();
        return new Guide.Show[] {guide.current(guide.key(channel), now), guide.next(guide.key(channel), now)};
    }

    @Override public int number(Channel channel) {
        return data == null || playing < 0 ? 0 : data.number(channel);
    }

    @Override public void exit() {
        Channel last = playing >= 0 && playing < visible.size() ? visible.get(playing) : null;
        playback.close();
        if (!television) {
            DeviceUi.video(this, false);
            if (getRequestedOrientation() != previousOrientation) setRequestedOrientation(previousOrientation);
        }
        findViewById(R.id.homeContent).setVisibility(View.VISIBLE);
        ui.removeCallbacks(tick);
        ui.post(tick);
        if (data == null) findViewById(R.id.demo).requestFocus();
        else if (playing < 0) findViewById(R.id.manage).requestFocus();
        else if (group == Catalogue.HISTORY) {
            Channel shown = visible.get(playing);
            visible = data.select(group, favorites, recent);
            library.show(visible, group, query, visible.indexOf(shown));
        } else library.focus(playing);
        playing = -1;
        if (fromGuide) {
            fromGuide = false;
            openGuide(last);
        }
    }

    Catalogue catalogue() { return data; }
    Guide tvGuide() { return guide; }
    StalkerPortal portalSession() { return portal; }
    boolean foreground() { return started && !playback.active(); }
    List<Channel> channelsIn(int index) { return data.select(index, favorites, recent); }
    boolean isFavorite(Channel channel) { return favorites.contains(data.key(channel)); }
    private boolean guideShowing() { return guideScreen != null && guideScreen.showing(); }

    String playlistName() {
        String chosen = registry().getString("name:" + slot, "");
        if (!chosen.isEmpty()) return chosen;
        if (source == null) return "";
        okhttp3.HttpUrl url = okhttp3.HttpUrl.parse(
                source.url.contains("://") ? source.url : "https://" + source.url);
        return url == null ? "My list" : url.host();
    }

    private void openGuide(Channel keep) {
        if (data == null || playback.active()) return;
        if (guideScreen == null) guideScreen = new GuideScreen(this, findViewById(R.id.shell), Catalogue.ALL);
        findViewById(R.id.homeContent).setVisibility(View.GONE);
        findViewById(R.id.signal).setVisibility(View.GONE);
        guideScreen.show(keep);
    }

    private void hideGuide() {
        if (!guideShowing()) return;
        guideScreen.hide();
        findViewById(R.id.homeContent).setVisibility(View.VISIBLE);
        screen(data != null);
    }

    void watchFromGuide(int index, int position) {
        hideGuide();
        fromGuide = true;
        chooseGroup(index);
        watch(position);
    }

    @Override public void toggleFavorite(Channel channel) {
        String id = data.key(channel);
        if (favorites.remove(id)) toast(R.string.favorite_removed);
        else {
            favorites.add(id);
            toast(R.string.favorite_added);
        }
        prefs.edit().putStringSet("favorites", new HashSet<>(favorites)).apply();
        if (guideShowing()) guideScreen.show(channel);
    }

    void searchFromGuide() {
        hideGuide();
        chooseGroup(Catalogue.ALL);
        dialogs.search("");
    }

    void sportsFromGuide() {
        hideGuide();
        openCalendar();
    }

    void sourceOptions() {
        if (!importing) dialogs.options(source);
        else toast(R.string.import_active);
    }

    void openOnDemand() {
        startActivity(new android.content.Intent(this, StremioActivity.class));
        overridePendingTransition(0, 0);
    }

    private Menus menus() {
        if (menus == null) menus = new Menus(this);
        return menus;
    }

    void openSettings() { menus().settings(); }
    void channelMenu(Channel channel, int index) { menus().channel(channel, index); }
    void groupMenu(int index) { menus().group(index); }
    Overrides changes() { return changes; }

    void appearanceChanged() { restyle = true; }

    /** Redraw the guide after a menu changed how it looks. */
    void menuClosed() {
        if (!restyle) return;
        restyle = false;
        if (guideScreen == null) return;
        boolean showing = guideShowing();
        Channel keep = guideScreen.current();
        int at = guideScreen.group();
        guideScreen.remove();
        guideScreen = new GuideScreen(this, findViewById(R.id.shell), at);
        if (showing) openGuide(keep);
    }

    /** Apply the viewer's renames, moves and hidden channels. */
    void rebuild() {
        if (data == null || importing) {
            if (importing) toast(R.string.import_active);
            return;
        }
        Channel keep = guideScreen == null ? null : guideScreen.current();
        String keepKey = keep == null ? null : data.key(keep);
        int at = guideScreen == null ? Catalogue.ALL : guideScreen.group();
        String original = at > Catalogue.HISTORY && at < data.categories.size()
                ? data.originalGroup(data.categories.get(at)) : null;
        data = Catalogue.of(data.raw, changes);
        library.bind(data, favorites, guide);
        chooseGroup(Catalogue.ALL);
        if (!guideShowing()) return;
        if (original != null) {
            at = Catalogue.ALL;
            for (int i = Catalogue.HISTORY + 1; i < data.categories.size(); i++)
                if (data.originalGroup(data.categories.get(i)).equals(original)) at = i;
        }
        guideScreen.setGroup(at);
        guideScreen.show(keepKey == null ? null : data.find(keepKey));
    }

    private void resumeChannel(String key) {
        Channel channel = data == null || key.isEmpty() ? null : data.find(key);
        if (channel == null || !started) return;
        for (int i = Catalogue.HISTORY + 1; i < data.groups.size(); i++) {
            int position = data.groups.get(i).indexOf(channel);
            if (position >= 0) {
                watchFromGuide(i, position);
                return;
            }
        }
    }

    @Override public void previousChannel() {
        Channel channel = data == null || previousKey.isEmpty() ? null : data.find(previousKey);
        if (channel == null) return;
        int position = visible.indexOf(channel);
        if (position < 0) {
            chooseGroup(Catalogue.ALL);
            position = visible.indexOf(channel);
        }
        watch(position);
    }



    private void leave() {
        long now = android.os.SystemClock.elapsedRealtime();
        if (!Prefs.on(this, "backTwice", false) || now - backPressed < 2_500) finish();
        else {
            backPressed = now;
            Toast.makeText(this, "Press Back again to exit", Toast.LENGTH_SHORT).show();
        }
    }

    private SharedPreferences registry() { return getSharedPreferences("playlists", MODE_PRIVATE); }

    private List<String> added() {
        String saved = registry().getString("ids", "");
        return saved.isEmpty() ? new ArrayList<>() : new ArrayList<>(Arrays.asList(saved.split(",")));
    }

    private void register(String id) {
        List<String> ids = added();
        if (!ids.contains(id)) ids.add(id);
        registry().edit().putString("ids", String.join(",", ids)).apply();
    }

    private void unregister(String id) {
        List<String> ids = added();
        ids.remove(id);
        registry().edit().putString("ids", String.join(",", ids)).remove("name:" + id).apply();
    }

    /** Each entry is a storage slot and the name to show for it. */
    List<String[]> playlists() {
        List<String> ids = added();
        ids.add(0, "");
        if (!ids.contains(slot)) ids.add(slot);
        List<String[]> result = new ArrayList<>();
        for (int i = 0; i < ids.size(); i++) {
            String id = ids.get(i);
            String name = id.equals(slot) ? playlistName() : registry().getString("name:" + id, "");
            result.add(new String[] {id, name.isEmpty() ? "Playlist " + (i + 1) : name});
        }
        return result;
    }

    void renamePlaylist(String name) {
        registry().edit().putString("name:" + slot, name).apply();
        appearanceChanged();
    }

    void switchPlaylist(String id) {
        if (importing) {
            toast(R.string.import_active);
            return;
        }
        getSharedPreferences("active", MODE_PRIVATE).edit().putString("slot", id).apply();
        recreate();
    }

    void addPlaylist() {
        if (importing) {
            toast(R.string.import_active);
            return;
        }
        String id = java.util.UUID.randomUUID().toString();
        adding.clear();
        adding.add(id);
        adder = new SourceDialogs(this, new SourceDialogs.Actions() {
            @Override public void importSource(SourceSpec requested) { importAccount(requested, id); }
            @Override public void removeList() { }
            @Override public void demo() { }
            @Override public void searchFor(String text) { }
            @Override public void desktopAccounts() { link.show(); }
        });
        adder.options(null);
    }

    void refreshPlaylist() {
        if (source != null) importSource(source);
    }

    void updateGuide() {
        fetchGuide();
        Toast.makeText(this, "Updating the guide", Toast.LENGTH_SHORT).show();
    }

    private long guideInterval() {
        return new int[] {2, 4, 8, 12, 24}[Prefs.number(this, "guideInterval", 2)] * 60 * 60 * 1000L;
    }

    @Override protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (android.os.Build.VERSION.SDK_INT < 26 || !Prefs.on(this, "pipOnHome", false)
                || playback == null || !playback.active()) return;
        try {
            enterPictureInPictureMode(new android.app.PictureInPictureParams.Builder()
                    .setAspectRatio(new android.util.Rational(16, 9)).build());
        } catch (IllegalStateException | IllegalArgumentException | SecurityException ignored) {
            // Not offered by every television.
        }
    }

    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (data != null && !inCalendar() && !playback.active() && keyCode == KeyEvent.KEYCODE_SEARCH) {
            if (event.getRepeatCount() == 0) dialogs.search(query);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!playback.active()) {
                ((TextView) findViewById(R.id.clock)).setText(android.text.format.DateFormat.format("HH:mm", System.currentTimeMillis()));
            }
            if (data != null) {
                if (!playback.active() && !inCalendar()) library.refresh(guide);
                if (System.currentTimeMillis() - guideUpdated > guideInterval()) fetchGuide();
            }
            // While watching, wake only to refresh the guide, not every minute
            // to redraw the hidden home clock. Exit schedules an immediate tick.
            if (playback.active()) {
                if (data != null && guideUpdated > 0) {
                    ui.postDelayed(this, Math.max(60_000L, guideUpdated + guideInterval() - System.currentTimeMillis()));
                }
            } else ui.postDelayed(this, 60_000L - System.currentTimeMillis() % 60_000L);
        }
    };

    @Override public void onPictureInPictureModeChanged(boolean mini, Configuration config) {
        super.onPictureInPictureModeChanged(mini, config);
        if (playback != null && playback.active()) {
            playback.miniature(mini);
            if (mini) alerts.stop();
            else alerts.start();
            if (!mini && !television) DeviceUi.video(this, true);
        }
    }

    @Override protected void onStart() {
        super.onStart();
        alerts.start();
        // Upstream updater is off: its releases are signed for a different app.
        started = true;
        if (guideShowing()) guideScreen.resume();
        link.start();
        ui.post(tick);
        if (inCalendar()) calendar.open();
        if (StremioActivity.wantsSports) {
            StremioActivity.wantsSports = false;
            ui.post(this::sportsFromGuide);
        }
    }

    @Override protected void onStop() {
        started = false;
        if (guideScreen != null) guideScreen.pause();
        alerts.stop();
        updates.stop();
        link.stop();
        if (inCalendar()) calendar.pause();
        if (playback.active()) exit();
        ui.removeCallbacks(tick);
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (guideScreen != null) guideScreen.destroy();
        alerts.destroy();
        updates.destroy();
        link.destroy();
        stopGuide();
        cancelSearch();
        if (calendar != null) calendar.destroy();
        if (importOperation != null) importOperation.cancel();
        ui.removeCallbacksAndMessages(null);
        imports.shutdownNow();
        guides.shutdownNow();
        searches.shutdownNow();
        super.onDestroy();
    }
}
