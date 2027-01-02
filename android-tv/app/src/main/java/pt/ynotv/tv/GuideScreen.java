package pt.ynotv.tv;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.pm.ActivityInfo;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ProgressBar;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import androidx.annotation.OptIn;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.okhttp.OkHttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.PlayerView;

import java.io.IOException;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Landing screen: sidebar, channel groups, live preview and a TV guide. */
@OptIn(markerClass = UnstableApi.class)
final class GuideScreen {
    private static final long HALF_HOUR = 30 * 60_000L;
    private static final long SPAN = 4 * HALF_HOUR;

    private final MainActivity host;
    private final boolean tv;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService resolver = Executors.newSingleThreadExecutor();
    private final DateFormat clock;

    private final LinearLayout root;
    private final ListView groups, rows;
    private final PlayerView video;
    private final TextView playlist, channelName, programme, upNext, previewStatus;
    private final TextView[] times = new TextView[4];
    private final BaseAdapter groupAdapter, rowAdapter;
    private View firstSideButton;
    private final TextView description, today;
    private final ProgressBar airing;
    private final float scale;
    private final boolean logos;

    private List<Channel> visible = Collections.emptyList();
    private int group = Catalogue.ALL, selected;
    private long offset;
    private ExoPlayer preview;
    private Network.Operation resolving;

    GuideScreen(MainActivity host, FrameLayout shell, int startGroup) {
        this.host = host;
        group = startGroup;
        scale = Prefs.textScale(host);
        logos = Prefs.on(host, "logos", true);
        tv = DeviceUi.television(host);
        clock = android.text.format.DateFormat.getTimeFormat(host);

        root = new LinearLayout(host);
        root.setBackground(gloss(0xFF1C1C20, 0xFF08080A));
        root.setFitsSystemWindows(true);
        root.setVisibility(View.GONE);

        LinearLayout side = column();
        side.setBackground(gloss(0xFF2C2C31, 0xFF000000));
        side.setPadding(dp(4), dp(8), dp(4), dp(8));
        ImageView icon = new ImageView(host);
        icon.setImageResource(R.drawable.tv_icon);
        side.addView(icon, new LinearLayout.LayoutParams(-1, dp(tv ? 44 : 30)));
        firstSideButton = side(side, R.drawable.ic_search, "Search", v -> host.searchFromGuide());
        side(side, R.drawable.ic_tv, "TV guide", v -> focusGuide()).setColorFilter(0xFFFF4552);
        side(side, R.drawable.ic_film, "Films and series", v -> host.openOnDemand());
        side(side, R.drawable.ic_sports, "Sports", v -> host.sportsFromGuide());
        side(side, R.drawable.ic_settings, "Settings", v -> host.openSettings());
        root.addView(side, new LinearLayout.LayoutParams(dp(tv ? 66 : 52), -1));

        LinearLayout left = column();
        playlist = text(tv ? 14 : 11, 0xFFFF4552);
        playlist.setSingleLine(false);
        playlist.setMaxLines(3);
        playlist.setPadding(dp(10), dp(12), dp(6), dp(8));
        left.addView(playlist);
        groups = list();
        left.addView(groups, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(left, new LinearLayout.LayoutParams(dp(tv ? 196 : 132), -1));

        LinearLayout main = column();
        main.setPadding(dp(8), dp(8), dp(8), 0);
        LinearLayout top = new LinearLayout(host);
        FrameLayout screen = new FrameLayout(host);
        screen.setBackgroundColor(Color.BLACK);
        video = new PlayerView(host);
        video.setUseController(false);
        video.setFocusable(false);
        video.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        screen.addView(video, -1, -1);
        previewStatus = text(tv ? 13 : 11, Color.WHITE);
        previewStatus.setGravity(Gravity.CENTER);
        screen.addView(previewStatus, -1, -1);
        int width = tv ? 272 : 176;
        top.addView(screen, new LinearLayout.LayoutParams(dp(width), dp(width * 9 / 16)));
        LinearLayout about = column();
        about.setPadding(dp(16), 0, 0, 0);
        LinearLayout heading = new LinearLayout(host);
        channelName = text(tv ? 15 : 12, 0xFFFF4552);
        channelName.setTypeface(Typeface.DEFAULT_BOLD);
        today = text(tv ? 14 : 11, Color.WHITE);
        heading.addView(channelName, new LinearLayout.LayoutParams(0, -2, 1));
        heading.addView(today);
        programme = text(tv ? 21 : 14, Color.WHITE);
        programme.setTypeface(Typeface.DEFAULT_BOLD);
        upNext = text(tv ? 13 : 11, 0xFFD0D0D6);
        airing = new ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal);
        airing.setMax(1000);
        airing.setProgressTintList(ColorStateList.valueOf(0xFFE0212F));
        description = text(tv ? 13 : 11, 0xFFA9A9B2);
        description.setSingleLine(false);
        description.setMaxLines(tv ? 3 : 2);
        about.addView(heading);
        about.addView(programme);
        about.addView(upNext);
        about.addView(airing, new LinearLayout.LayoutParams(dp(tv ? 260 : 150), dp(8)));
        about.addView(description);
        top.addView(about, new LinearLayout.LayoutParams(0, -2, 1));
        main.addView(top);

        LinearLayout header = new LinearLayout(host);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, dp(6), 0, dp(4));
        LinearLayout lead = new LinearLayout(host);
        if (!tv) {
            lead.addView(small("‹ Earlier", v -> page(-HALF_HOUR)));
            lead.addView(small("Later ›", v -> page(HALF_HOUR)));
        }
        header.addView(lead, new LinearLayout.LayoutParams(dp(leadWidth()), -2));
        for (int i = 0; i < times.length; i++) {
            times[i] = text(tv ? 13 : 11, 0xFFD0D0D6);
            header.addView(times[i], new LinearLayout.LayoutParams(0, -2, 1));
        }
        main.addView(header);
        rows = list();
        main.addView(rows, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(main, new LinearLayout.LayoutParams(0, -1, 1));

        shell.addView(root, shell.indexOfChild(shell.findViewById(R.id.player)),
                new FrameLayout.LayoutParams(-1, -1));

        groupAdapter = new Groups();
        rowAdapter = new Rows();
        groups.setAdapter(groupAdapter);
        rows.setAdapter(rowAdapter);

        groups.setOnItemClickListener((p, v, index, id) -> {
            choose(index);
            rows.requestFocus();
        });
        groups.setOnKeyListener((v, key, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (key == KeyEvent.KEYCODE_DPAD_LEFT) return firstSideButton.requestFocus();
            if (key == KeyEvent.KEYCODE_DPAD_RIGHT) {
                int at = groups.getSelectedItemPosition();
                if (at >= 0 && at != group) choose(at);
                return rows.requestFocus();
            }
            return false;
        });
        rows.setOnItemClickListener((p, v, index, id) -> {
            // Touch: the first tap previews, the second tap watches.
            if (!tv && index != selected) select(index);
            else host.watchFromGuide(group, index);
        });
        rows.setOnItemLongClickListener((p, v, index, id) -> {
            host.channelMenu(visible.get(index), group);
            return true;
        });
        groups.setOnItemLongClickListener((p, v, index, id) -> {
            host.groupMenu(index);
            return true;
        });
        rows.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int index, long id) {
                if (index != selected) select(index);
            }
            @Override public void onNothingSelected(AdapterView<?> p) { }
        });
        rows.setOnKeyListener((v, key, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (key == KeyEvent.KEYCODE_MENU && current() != null) {
                host.channelMenu(current(), group);
                return true;
            }
            if (key == KeyEvent.KEYCODE_DPAD_RIGHT) {
                page(HALF_HOUR);
                return true;
            }
            if (key == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (offset > 0) page(-HALF_HOUR);
                else groups.requestFocus();
                return true;
            }
            return false;
        });
    }

    private void focusGuide() { rows.requestFocus(); }

    int group() { return group; }
    void setGroup(int index) { group = index; }

    /** Take the guide out of the window so it can be built again. */
    void remove() {
        destroy();
        ((ViewGroup) root.getParent()).removeView(root);
    }

    boolean showing() { return root.getVisibility() == View.VISIBLE; }

    /** Show the guide, keeping the given channel selected if it is in the current group. */
    void show(Channel keep) {
        Catalogue data = host.catalogue();
        if (data == null) return;
        root.setVisibility(View.VISIBLE);
        if (!tv) host.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        playlist.setText("Playlist\n" + host.playlistName());
        if (group >= data.categories.size()) group = Catalogue.ALL;
        visible = host.channelsIn(group);
        int at = keep == null ? selected : visible.indexOf(keep);
        selected = Math.max(0, Math.min(visible.size() - 1, at));
        offset = 0;
        groupAdapter.notifyDataSetChanged();
        rowAdapter.notifyDataSetChanged();
        rows.setSelection(selected);
        rows.requestFocus();
        groups.setSelection(group);
        today.setText(android.text.format.DateFormat.format("EEE d MMM", System.currentTimeMillis()) + "  "
                + clock.format(new Date()));
        refresh();
        resume();
    }

    void hide() {
        if (!showing()) return;
        pause();
        root.setVisibility(View.GONE);
        if (!tv) host.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
    }

    void resume() {
        if (!showing()) return;
        ui.removeCallbacks(tick);
        ui.postDelayed(tick, 30_000);
        schedulePreview();
    }

    /** Frees the decoder and the provider connection. */
    void pause() {
        ui.removeCallbacks(tick);
        ui.removeCallbacks(startPreview);
        stopPreview();
    }

    void destroy() {
        pause();
        resolver.shutdownNow();
    }

    void refresh() {
        long start = windowStart();
        for (int i = 0; i < times.length; i++) times[i].setText(clock.format(new Date(start + i * HALF_HOUR)));
        rowAdapter.notifyDataSetChanged();
        today.setText(android.text.format.DateFormat.format("EEE d MMM", System.currentTimeMillis()) + "  "
                + clock.format(new Date()));
        details();
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            refresh();
            ui.postDelayed(this, 30_000);
        }
    };

    private long windowStart() {
        long now = System.currentTimeMillis();
        return now - now % HALF_HOUR + offset;
    }

    private void page(long step) {
        offset = Math.max(0, Math.min(20 * HALF_HOUR, offset + step));
        refresh();
    }

    private void choose(int index) {
        group = index;
        visible = host.channelsIn(group);
        selected = 0;
        groupAdapter.notifyDataSetChanged();
        rowAdapter.notifyDataSetChanged();
        rows.setSelection(0);
        details();
        schedulePreview();
    }

    private void select(int index) {
        selected = index;
        rowAdapter.notifyDataSetChanged();
        details();
        schedulePreview();
    }

    Channel current() {
        return selected >= 0 && selected < visible.size() ? visible.get(selected) : null;
    }

    private void details() {
        Channel channel = current();
        airing.setVisibility(View.INVISIBLE);
        description.setText("");
        upNext.setText("");
        if (channel == null) {
            channelName.setText("");
            programme.setText("No channels in this group");
            return;
        }
        channelName.setText(host.catalogue().number(channel) + "   " + channel.name);
        Guide guide = host.tvGuide();
        long now = System.currentTimeMillis();
        Guide.Show on = guide.current(guide.key(channel), now);
        Guide.Show later = guide.next(guide.key(channel), now);
        if (on == null) {
            programme.setText("No information");
        } else {
            programme.setText(on.title);
            upNext.setText(clock.format(new Date(on.start)) + " - " + clock.format(new Date(on.end)) + "   "
                    + Math.max(0, (on.end - now) / 60_000) + " min left");
            airing.setVisibility(View.VISIBLE);
            airing.setProgress((int) ((now - on.start) * 1000L / Math.max(1, on.end - on.start)));
            description.setText(on.about);
        }
        if (later != null) {
            String next = "Next " + clock.format(new Date(later.start)) + "  " + later.title;
            if (on == null || on.about.isEmpty()) description.setText(next);
            else description.setText(on.about + "\n" + next);
        }
    }

    private void schedulePreview() {
        ui.removeCallbacks(startPreview);
        stopPreview();
        if (Prefs.on(host, "preview", true)) ui.postDelayed(startPreview, 900);
    }

    private final Runnable startPreview = this::startPreview;

    private void startPreview() {
        Channel channel = current();
        if (channel == null || !showing() || !host.foreground()) return;
        previewStatus.setText("Loading preview…");
        if (!channel.isPortal()) {
            DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                    .setUserAgent(Playback.agent(host, channel));
            if (!channel.referer.isEmpty())
                http.setDefaultRequestProperties(Collections.singletonMap("Referer", channel.referer));
            play(channel, channel.url, new DefaultMediaSourceFactory(http));
            return;
        }
        StalkerPortal portal = host.portalSession();
        if (portal == null) return;
        Network.Operation operation = new Network.Operation();
        resolving = operation;
        resolver.execute(() -> {
            try {
                StalkerPortal.Stream stream = portal.resolve(channel, operation);
                ui.post(() -> {
                    if (resolving != operation) return;
                    resolving = null;
                    play(channel, stream.url, new DefaultMediaSourceFactory(
                            new OkHttpDataSource.Factory(stream.http).setUserAgent(PortalProfile.AGENT)));
                });
            } catch (IOException | RuntimeException failed) {
                ui.post(() -> {
                    if (resolving != operation) return;
                    resolving = null;
                    previewStatus.setText("Preview unavailable");
                });
            }
        });
    }

    private void play(Channel channel, String url, DefaultMediaSourceFactory factory) {
        try {
            Uri uri = Uri.parse(url);
            String path = uri.getPath() == null ? "" : uri.getPath().toLowerCase(Locale.ROOT);
            MediaItem.Builder item = new MediaItem.Builder().setUri(uri);
            if (channel.directHls || path.endsWith(".m3u8")
                    || (uri.isHierarchical() && "m3u8".equalsIgnoreCase(uri.getQueryParameter("output"))))
                item.setMimeType(MimeTypes.APPLICATION_M3U8);
            else if (path.endsWith(".mpd")) item.setMimeType(MimeTypes.APPLICATION_MPD);
            else if (path.endsWith(".ts")) item.setMimeType(MimeTypes.VIDEO_MP2T);
            preview = new ExoPlayer.Builder(host, Prefs.renderers(host)).setLoadControl(Prefs.buffers(host))
                    .setUsePlatformDiagnostics(false).build();
            preview.addListener(new Player.Listener() {
                @Override public void onPlaybackStateChanged(int state) {
                    if (state == Player.STATE_READY) previewStatus.setText("");
                }
                @Override public void onPlayerError(PlaybackException error) {
                    previewStatus.setText("Preview unavailable");
                }
            });
            video.setPlayer(preview);
            preview.setMediaSource(factory.createMediaSource(item.build()));
            preview.prepare();
            preview.play();
        } catch (IllegalArgumentException | IllegalStateException unsupported) {
            previewStatus.setText("Preview unavailable");
        }
    }

    private void stopPreview() {
        if (resolving != null) resolving.cancel();
        resolving = null;
        previewStatus.setText("");
        if (preview == null) return;
        video.setPlayer(null);
        preview.release();
        preview = null;
    }

    private int leadWidth() { return tv ? 230 : 150; }

    private int dp(int value) { return Math.round(value * host.getResources().getDisplayMetrics().density); }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(host);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private TextView text(int size, int color) {
        TextView view = new TextView(host);
        view.setTextSize(size * scale);
        view.setTextColor(color);
        view.setSingleLine();
        view.setEllipsize(TextUtils.TruncateAt.END);
        return view;
    }

    private StateListDrawable highlight() {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[] {android.R.attr.state_focused}, new ColorDrawable(0xFFE0212F));
        states.addState(new int[] {android.R.attr.state_pressed}, new ColorDrawable(0xFFE0212F));
        states.addState(new int[] {}, new ColorDrawable(Color.TRANSPARENT));
        return states;
    }

    private Button small(String label, View.OnClickListener click) {
        Button button = new Button(host);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(tv ? 13 : 11);
        button.setTextColor(Color.WHITE);
        button.setBackground(highlight());
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(dp(8), 0, dp(8), 0);
        button.setOnClickListener(click);
        return button;
    }

    private ImageButton side(LinearLayout parent, int image, String label, View.OnClickListener click) {
        ImageButton button = new ImageButton(host);
        button.setImageResource(image);
        button.setContentDescription(label);
        button.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        button.setBackground(highlight());
        int pad = dp(tv ? 13 : 9);
        button.setPadding(pad, pad, pad, pad);
        button.setOnClickListener(click);
        button.setOnKeyListener((v, key, event) -> event.getAction() == KeyEvent.ACTION_DOWN
                && key == KeyEvent.KEYCODE_DPAD_RIGHT && groups.requestFocus());
        parent.addView(button, new LinearLayout.LayoutParams(-1, 0, 1));
        return button;
    }

    private GradientDrawable gloss(int top, int bottom) {
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[] {top, bottom, bottom});
    }

    private ListView list() {
        ListView list = new ListView(host);
        list.setDivider(null);
        list.setSelector(new ColorDrawable(0x70E0212F));
        list.setItemsCanFocus(false);
        return list;
    }

    private final class Groups extends BaseAdapter {
        @Override public int getCount() {
            return host.catalogue() == null ? 0 : host.catalogue().categories.size();
        }
        @Override public Object getItem(int i) { return i; }
        @Override public long getItemId(int i) { return i; }
        @Override public View getView(int i, View convert, ViewGroup parent) {
            TextView view = convert == null ? text(tv ? 15 : 12, Color.WHITE) : (TextView) convert;
            view.setPadding(dp(10), dp(tv ? 11 : 10), dp(6), dp(tv ? 11 : 10));
            view.setText(host.catalogue().categories.get(i));
            view.setTextColor(i == group ? 0xFFFF4552 : Color.WHITE);
            return view;
        }
    }

    private static final class Row {
        TextView number, name;
        ImageView logo;
        Timeline timeline;
    }

    private final class Rows extends BaseAdapter {
        @Override public int getCount() { return visible.size(); }
        @Override public Object getItem(int i) { return visible.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public View getView(int i, View convert, ViewGroup parent) {
            Row row;
            if (convert == null) {
                row = new Row();
                LinearLayout line = new LinearLayout(host);
                line.setGravity(Gravity.CENTER_VERTICAL);
                LinearLayout lead = new LinearLayout(host);
                lead.setGravity(Gravity.CENTER_VERTICAL);
                row.number = text(tv ? 13 : 11, 0xFFA9A9B2);
                row.logo = new ImageView(host);
                row.name = text(tv ? 14 : 12, Color.WHITE);
                lead.addView(row.number, new LinearLayout.LayoutParams(dp(tv ? 38 : 28), -2));
                lead.addView(row.logo, new LinearLayout.LayoutParams(dp(tv ? 44 : 32), dp(tv ? 32 : 26)));
                row.name.setPadding(dp(6), 0, dp(4), 0);
                lead.addView(row.name, new LinearLayout.LayoutParams(0, -2, 1));
                line.addView(lead, new LinearLayout.LayoutParams(dp(leadWidth()), -2));
                row.timeline = new Timeline(host);
                line.addView(row.timeline, new LinearLayout.LayoutParams(0, dp(tv ? 46 : 40), 1));
                line.setTag(row);
                convert = line;
            } else row = (Row) convert.getTag();
            Channel channel = visible.get(i);
            row.number.setText(String.valueOf(host.catalogue().number(channel)));
            row.name.setText((host.isFavorite(channel) ? "★ " : "") + channel.name);
            row.logo.setVisibility(logos ? View.VISIBLE : View.GONE);
            if (logos) Logos.show(row.logo, channel.logo);
            long from = windowStart();
            Guide guide = host.tvGuide();
            row.timeline.set(guide.between(guide.key(channel), from, from + SPAN), from);
            convert.setBackgroundColor(i == selected ? 0x66E0212F : Color.TRANSPARENT);
            return convert;
        }
    }

    /** One channel's programmes, drawn to scale. */
    private final class Timeline extends View {
        private final Paint block = new Paint();
        private final TextPaint words = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private List<Guide.Show> shows = new ArrayList<>();
        private long from;

        Timeline(Context context) {
            super(context);
            words.setTextSize((tv ? 13 : 11) * scale * getResources().getDisplayMetrics().scaledDensity);
        }

        void set(List<Guide.Show> latest, long start) {
            shows = latest;
            from = start;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            if (shows.isEmpty()) {
                draw(canvas, 0, getWidth(), "No information", false);
                marker(canvas);
                return;
            }
            long now = System.currentTimeMillis();
            for (Guide.Show show : shows) {
                float left = Math.max(0, (show.start - from) * getWidth() / (float) SPAN);
                float right = Math.min(getWidth(), (show.end - from) * getWidth() / (float) SPAN);
                draw(canvas, left, right, show.title, show.start <= now && show.end > now);
            }
            marker(canvas);
        }

        /** Where "now" falls in the window. */
        private void marker(Canvas canvas) {
            float x = (System.currentTimeMillis() - from) * getWidth() / (float) SPAN;
            if (x < 0 || x > getWidth()) return;
            block.setColor(0xFFFF4552);
            canvas.drawRect(x - dp(1), 0, x + dp(1), getHeight(), block);
        }

        private void draw(Canvas canvas, float left, float right, String title, boolean live) {
            if (right - left < 4) return;
            block.setColor(live ? 0xFF34343B : 0xFF1B1B1F);
            canvas.drawRect(left + 1, 2, right - 1, getHeight() - 2, block);
            words.setColor(live ? Color.WHITE : 0xFFBDBDC4);
            float room = right - left - dp(12);
            if (room <= 0) return;
            CharSequence fitted = TextUtils.ellipsize(title, words, room, TextUtils.TruncateAt.END);
            canvas.drawText(fitted, 0, fitted.length(), left + dp(6),
                    (getHeight() - words.ascent() - words.descent()) / 2, words);
        }
    }
}
