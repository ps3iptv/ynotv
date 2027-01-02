package pt.ynotv.tv;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.OptIn;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.Log;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.okhttp.OkHttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.PlayerView;

import java.util.Collections;
import java.util.Locale;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import okhttp3.ConnectionPool;
import okhttp3.OkHttpClient;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** Full-screen player owned by the activity. All entry points run on the main thread. */
@OptIn(markerClass = UnstableApi.class)
public final class Playback {
    public interface Events {
        void skip(int direction);
        default boolean canSkip() { return false; }
        void exit();
        void ready(Channel channel);
        String subtitle(Channel channel);
        /** The channel this many places away in the current list, or null. */
        default Channel neighbor(int offset) { return null; }
        default void tune(int offset) { }
        default Guide.Show[] shows(Channel channel) { return new Guide.Show[2]; }
        default int number(Channel channel) { return 0; }
        default void previousChannel() { }
        default void toggleFavorite(Channel channel) { }
    }

    private final Activity activity;
    private final FrameLayout container;
    private TouchPlayback touch;
    private boolean mini;
    private final Events events;
    private ExoPlayer player;
    private PlayerView view;
    private LinearLayout info;
    private TextView title, subtitle, upNext, error;
    private android.widget.ImageView logo;
    private android.widget.ProgressBar progress;
    private TextView times, left, groupName, badges, clock;
    private int browse;
    private Channel channel;
    private boolean reportedReady, retry, recoveredWindow;
    private OkHttpClient streams;
    private StalkerPortal portal;
    private Network.Operation resolving;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private ExecutorService resolver;
    private int previousLogLevel;
    private int consumedKey = KeyEvent.KEYCODE_UNKNOWN;

    public Playback(Activity activity, FrameLayout container, Events events) {
        this.activity = activity;
        this.container = container;
        this.events = events;
    }

    public boolean active() {
        return channel != null;
    }

    public void play(Channel channel, StalkerPortal portal) {
        if (player == null) open();
        cancelResolution();
        this.channel = channel;
        browse = 0;
        this.portal = portal;
        retry = false;
        recoveredWindow = false;
        reportedReady = false;
        error.setVisibility(View.GONE);
        container.setVisibility(View.VISIBLE);
        view.setKeepScreenOn(true);
        view.setUseController(true);
        view.hideController();
        view.requestFocus();
        showInfo();
        try {
            if (channel.isPortal()) {
                resolve(channel, portal);
                return;
            } else if ("demo".equals(channel.url)) {
                Uri signal = new Uri.Builder().scheme("android.resource")
                        .authority(activity.getPackageName())
                        .appendPath(String.valueOf(R.raw.sinal)).build();
                player.setRepeatMode(Player.REPEAT_MODE_ONE);
                player.setMediaItem(MediaItem.fromUri(signal));
            } else {
                player.setRepeatMode(Player.REPEAT_MODE_OFF);
                setStream(channel.url, null);
            }
            player.prepare();
            player.play();
        } catch (IllegalArgumentException | IllegalStateException unsupported) {
            player.stop();
            showRetry(activity.getString(R.string.playback_error));
        }
    }

    private void cancelResolution() {
        if (resolving != null) resolving.cancel();
        resolving = null;
    }

    private void resolve(Channel channel, StalkerPortal portal) {
        if (portal == null) throw new IllegalStateException("Missing portal");
        player.stop();
        player.clearMediaItems();
        player.setRepeatMode(Player.REPEAT_MODE_OFF);
        view.setUseController(false);
        error.setText(R.string.opening_channel);
        error.setVisibility(View.VISIBLE);
        Network.Operation operation = new Network.Operation();
        resolving = operation;
        if (resolver == null) resolver = Executors.newSingleThreadExecutor();
        resolver.execute(() -> {
            try {
                StalkerPortal.Stream stream = portal.resolve(channel, operation);
                ui.post(() -> {
                    if (resolving != operation) return;
                    resolving = null;
                    try {
                        error.setVisibility(View.GONE);
                        view.setUseController(true);
                        view.requestFocus();
                        setStream(stream.url, stream);
                        player.prepare();
                        player.play();
                        showInfo();
                    } catch (IllegalArgumentException | IllegalStateException ex) {
                        showRetry(activity.getString(R.string.playback_error));
                    }
                });
            } catch (IOException | RuntimeException e) {
                int message = e instanceof StalkerPortal.AccessDenied ? R.string.portal_denied : R.string.link_failed;
                ui.post(() -> {
                    if (resolving != operation) return;
                    resolving = null;
                    showRetry(activity.getString(message));
                });
            }
        });
    }

    private void setStream(String pathUrl, StalkerPortal.Stream stream) {
        Uri uri = Uri.parse(pathUrl);
        String path = uri.getPath() == null ? "" : uri.getPath().toLowerCase(Locale.ROOT);
        MediaItem.Builder item = new MediaItem.Builder().setUri(uri);
        if (channel.directHls || path.endsWith(".m3u8") || "m3u8".equalsIgnoreCase(uri.getQueryParameter("output"))) {
            item.setMimeType(MimeTypes.APPLICATION_M3U8);
        } else if (path.endsWith(".mpd")) {
            item.setMimeType(MimeTypes.APPLICATION_MPD);
        } else if (path.endsWith(".ts")) {
            item.setMimeType(MimeTypes.VIDEO_MP2T);
        }

        if (stream != null) {
            OkHttpDataSource.Factory http = new OkHttpDataSource.Factory(stream.http).setUserAgent(PortalProfile.AGENT);
            player.setMediaSource(new DefaultMediaSourceFactory(http).createMediaSource(item.build()));
            return;
        }
        // Keep headers local to this source, including its HLS/DASH child requests.
        if (streams == null) {
            streams = new OkHttpClient.Builder()
                    .connectionPool(new ConnectionPool(3, 45, TimeUnit.SECONDS))
                    .connectTimeout(8, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS)
                    .followSslRedirects(false).build();
        }
        OkHttpDataSource.Factory http = new OkHttpDataSource.Factory(streams)
                .setUserAgent(agent(activity, channel));
        if (!channel.referer.isEmpty()) {
            http.setDefaultRequestProperties(Collections.singletonMap("Referer", channel.referer));
        }
        player.setMediaSource(new DefaultMediaSourceFactory(http).createMediaSource(item.build()));
    }

    static String agent(android.content.Context context, Channel channel) {
        if (!channel.userAgent.isEmpty()) return channel.userAgent;
        String chosen = Prefs.text(context, "userAgent");
        return chosen.isEmpty() ? Network.AGENT : chosen;
    }

    private void open() {
        // Media3 exception traces may contain a provider's URL and credentials.
        previousLogLevel = Log.getLogLevel();
        Log.setLogLevel(Log.LOG_LEVEL_OFF);
        player = new ExoPlayer.Builder(activity, Prefs.renderers(activity))
                .setAudioAttributes(AudioAttributes.DEFAULT, true)
                .setHandleAudioBecomingNoisy(true)
                .setUsePlatformDiagnostics(false)
                .setLoadControl(Prefs.buffers(activity))
                .build();
        player.addListener(listener);
        container.setBackgroundColor(Color.BLACK);
        view = new PlayerView(activity);
        view.setFocusable(true);
        view.setFocusableInTouchMode(true);
        view.setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS);
        view.setShowPreviousButton(false);
        view.setShowNextButton(false);
        view.setShowSubtitleButton(true);
        view.setControllerAnimationEnabled(false);
        view.setControllerAutoShow(false);
        view.setControllerShowTimeoutMs(4_500);
        view.setPlayer(player);
        Prefs.applyAspect(view, Prefs.aspect(activity));
        container.addView(view, MATCH_PARENT, MATCH_PARENT);

        boolean mobile = !DeviceUi.television(activity) && container instanceof PlayerHost;
        info = new LinearLayout(activity);
        info.setGravity(Gravity.CENTER_VERTICAL);
        info.setBackgroundColor(Prefs.panel(activity));
        info.setPadding(dp(mobile ? 24 : 40), dp(mobile ? 8 : 14), dp(mobile ? 24 : 40), dp(mobile ? 10 : 18));
        LinearLayout badge = new LinearLayout(activity);
        badge.setOrientation(LinearLayout.VERTICAL);
        badge.setGravity(Gravity.CENTER_HORIZONTAL);
        logo = new android.widget.ImageView(activity);
        badge.addView(logo, new LinearLayout.LayoutParams(dp(mobile ? 56 : 96), dp(mobile ? 40 : 66)));
        groupName = label(mobile ? 10 : 13, 0xFFB9B9C0);
        groupName.setGravity(Gravity.CENTER);
        badge.addView(groupName, new LinearLayout.LayoutParams(dp(mobile ? 90 : 150), WRAP_CONTENT));
        LinearLayout.LayoutParams art = new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
        art.setMarginEnd(dp(18));
        info.addView(badge, art);
        LinearLayout text = new LinearLayout(activity);
        text.setOrientation(LinearLayout.VERTICAL);
        info.addView(text, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        title = label(mobile ? 13 : 17, 0xFFFF4552);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        subtitle = label(mobile ? 17 : 24, Color.WHITE);
        subtitle.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout timing = new LinearLayout(activity);
        timing.setGravity(Gravity.CENTER_VERTICAL);
        times = label(mobile ? 12 : 15, Color.WHITE);
        progress = new android.widget.ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        progress.setProgressTintList(android.content.res.ColorStateList.valueOf(0xFFE0212F));
        left = label(mobile ? 12 : 15, 0xFFB9B9C0);
        timing.addView(times);
        LinearLayout.LayoutParams bar = new LinearLayout.LayoutParams(dp(mobile ? 140 : 300), dp(8));
        bar.setMargins(dp(12), 0, dp(12), 0);
        timing.addView(progress, bar);
        timing.addView(left);
        badges = label(mobile ? 11 : 13, Color.WHITE);
        badges.setTypeface(Typeface.DEFAULT_BOLD);
        upNext = label(mobile ? 12 : 15, 0xFFB9B9C0);
        LinearLayout foot = new LinearLayout(activity);
        foot.setGravity(Gravity.CENTER_VERTICAL);
        foot.addView(upNext, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        foot.addView(badges);
        text.addView(title);
        text.addView(subtitle);
        text.addView(timing);
        text.addView(foot, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        container.addView(info, new FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM));
        clock = label(mobile ? 13 : 18, Color.WHITE);
        clock.setBackgroundColor(Prefs.panel(activity));
        clock.setPadding(dp(14), dp(7), dp(14), dp(7));
        FrameLayout.LayoutParams corner = new FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT,
                Gravity.TOP | Gravity.END);
        corner.setMargins(0, dp(mobile ? 66 : 24), dp(mobile ? 16 : 32), 0);
        container.addView(clock, corner);
        error = label(17, Color.WHITE);
        error.setSingleLine(false);
        error.setGravity(Gravity.CENTER);
        error.setBackgroundColor(0xD9000000);
        error.setPadding(dp(32), dp(18), dp(32), dp(18));
        container.addView(error, new FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER));
        if (mobile) {
            ((PlayerHost) container).touch = touch = new TouchPlayback(activity, container, player, events);
            error.setOnClickListener(v -> {
                if (retry && active() && resolving == null) play(channel, portal);
            });
        }
        view.setControllerVisibilityListener((PlayerView.ControllerVisibilityListener) visibility -> {
            if (visibility == View.VISIBLE && active()) showInfo();
        });
    }

    private TextView label(int size, int color) {
        TextView text = new TextView(activity);
        text.setTextSize(size);
        text.setTextColor(color);
        text.setSingleLine();
        text.setEllipsize(TextUtils.TruncateAt.END);
        return text;
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }

    void miniature(boolean enabled) {
        mini = enabled;
        if (enabled) {
            view.hideController();
            info.animate().cancel();
            info.setVisibility(View.INVISIBLE);
            clock.animate().cancel();
            clock.setVisibility(View.INVISIBLE);
            if (touch != null) touch.hide();
        } else showInfo();
    }

    private void showInfo() {
        if (mini) return;
        if (touch != null) touch.show(events.canSkip());
        Channel shown = browse == 0 ? channel : events.neighbor(browse);
        if (shown == null) {
            shown = channel;
            browse = 0;
        }
        int number = events.number(shown);
        title.setText(number > 0 ? number + "   " + shown.name : shown.name);
        Logos.show(logo, shown.logo);
        groupName.setText(Catalogue.category(shown));
        clock.setText(android.text.format.DateFormat.format("EEE d MMM", System.currentTimeMillis()) + "   "
                + android.text.format.DateFormat.getTimeFormat(activity).format(new java.util.Date()));
        Guide.Show[] shows = events.shows(shown);
        String detail = shows[0] == null ? events.subtitle(shown) : shows[0].title;
        subtitle.setText(detail);
        subtitle.setVisibility(TextUtils.isEmpty(detail) ? View.GONE : View.VISIBLE);
        int airing = shows[0] == null ? View.GONE : View.VISIBLE;
        times.setVisibility(airing);
        progress.setVisibility(airing);
        left.setVisibility(airing);
        if (shows[0] != null) {
            long now = System.currentTimeMillis();
            times.setText(span(shows[0]));
            progress.setProgress((int) ((now - shows[0].start) * 1000L / Math.max(1, shows[0].end - shows[0].start)));
            left.setText(Math.max(0, (shows[0].end - now) / 60_000) + " min left");
        }
        String later = shows[1] == null ? "" : "Next  " + span(shows[1]) + "  " + shows[1].title;
        if (browse != 0) later += (later.isEmpty() ? "" : "     ") + "Press OK to watch";
        upNext.setText(later);
        badges.setText(browse == 0 && reportedReady ? formats() : "");
        // Keep clear of the playback controls, which sit at the bottom.
        FrameLayout.LayoutParams place = (FrameLayout.LayoutParams) info.getLayoutParams();
        boolean controls = view.isControllerFullyVisible();
        int gravity = controls ? Gravity.TOP : Gravity.BOTTOM;
        int top = controls && touch != null ? dp(60) : 0;
        if (place.gravity != gravity || place.topMargin != top) {
            place.gravity = gravity;
            place.topMargin = top;
            info.setLayoutParams(place);
        }
        fade(info, true);
        if (controls) clock.setVisibility(View.INVISIBLE);
        else fade(clock, false);
    }

    private void fade(View overlay, boolean endsBrowsing) {
        overlay.animate().cancel();
        overlay.setVisibility(View.VISIBLE);
        overlay.setAlpha(1f);
        overlay.animate().alpha(0f).setStartDelay(4_700).setDuration(300)
                .withEndAction(() -> {
                    overlay.setVisibility(View.INVISIBLE);
                    if (endsBrowsing) browse = 0;
                }).start();
    }

    /** Resolution, frame rate and sound, as far as the stream declares them. */
    private String formats() {
        StringBuilder result = new StringBuilder();
        androidx.media3.common.Format video = player.getVideoFormat(), audio = player.getAudioFormat();
        if (video != null && video.height > 0) {
            result.append(video.height >= 2000 || video.width >= 3800 ? "4K"
                    : video.height >= 1000 || video.width >= 1900 ? "FHD"
                    : video.height >= 700 ? "HD" : "SD");
            if (video.frameRate > 0) result.append("    ").append(Math.round(video.frameRate)).append(" FPS");
        }
        if (audio != null && audio.channelCount > 0)
            result.append("    ").append(audio.channelCount == 1 ? "MONO"
                    : audio.channelCount == 2 ? "STEREO" : audio.channelCount == 6 ? "5.1" : audio.channelCount + " CH");
        return result.toString().trim();
    }

    private String span(Guide.Show show) {
        java.text.DateFormat clock = android.text.format.DateFormat.getTimeFormat(activity);
        return clock.format(new java.util.Date(show.start)) + " - " + clock.format(new java.util.Date(show.end));
    }

    private boolean barShown() { return info.getVisibility() == View.VISIBLE; }

    private void hideBar() {
        browse = 0;
        info.animate().cancel();
        info.setVisibility(View.INVISIBLE);
        clock.animate().cancel();
        clock.setVisibility(View.INVISIBLE);
    }

    private void showRetry(String reason) {
        retry = true;
        view.setKeepScreenOn(false);
        view.setUseController(false);
        showInfo();
        error.setText(activity.getString(touch == null ? R.string.retry : R.string.touch_retry, reason));
        error.setVisibility(View.VISIBLE);
    }

    private final Player.Listener listener = new Player.Listener() {
        @Override public void onPlayWhenReadyChanged(boolean playWhenReady, int reason) {
            if (active() && !retry) view.setKeepScreenOn(playWhenReady);
        }

        @Override public void onPlaybackStateChanged(int state) {
            if (!active() || retry || resolving != null) return;
            if (state == Player.STATE_READY && !reportedReady) {
                reportedReady = true;
                events.ready(channel);
                showInfo();
            } else if (state == Player.STATE_ENDED) {
                showRetry(activity.getString(R.string.stream_ended));
            }
        }

        @Override public void onVideoSizeChanged(androidx.media3.common.VideoSize size) {
            PlayerView shown = view;
            if (shown != null) shown.post(() -> Prefs.applyAspect(shown, Prefs.aspect(activity)));
        }

        @Override public void onPlayerError(PlaybackException failure) {
            if (!active() || resolving != null) return;
            if (portal != null && failure.getCause() instanceof HttpDataSource.InvalidResponseCodeException) {
                int status = ((HttpDataSource.InvalidResponseCodeException) failure.getCause()).responseCode;
                if (status == 401 || status == 403) portal.expire();
            }
            switch (failure.errorCode) {
                case PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW:
                    if (!recoveredWindow) {
                        recoveredWindow = true;
                        player.seekToDefaultPosition();
                        player.prepare();
                    } else showRetry(activity.getString(R.string.playback_error));
                    break;
                case PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED:
                case PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT:
                    showRetry(activity.getString(R.string.server_error));
                    break;
                case PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED:
                case PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED:
                case PlaybackException.ERROR_CODE_DECODER_INIT_FAILED:
                    showRetry(activity.getString(R.string.format_error));
                    break;
                default:
                    showRetry(activity.getString(R.string.playback_error));
            }
        }
    };

    /** Return false to let the activity route navigation to the focused Media3 controls. */
    public boolean handle(KeyEvent event) {
        if (!active()) return false;
        int key = event.getKeyCode();
        if (key == KeyEvent.KEYCODE_BACK || key == KeyEvent.KEYCODE_ESCAPE) {
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) back();
            return true;
        }
        if (event.getAction() == KeyEvent.ACTION_UP && consumedKey == key) {
            consumedKey = KeyEvent.KEYCODE_UNKNOWN;
            return true;
        }
        if (event.getAction() != KeyEvent.ACTION_DOWN || event.getRepeatCount() > 0) {
            return consumedKey == key;
        }
        boolean controls = view.isControllerFullyVisible();
        int assigned = Prefs.action(activity, key);
        if (assigned >= 0) {
            remote(assigned);
            consumedKey = key;
            return true;
        }
        switch (key) {
            case KeyEvent.KEYCODE_CHANNEL_UP:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
                events.skip(1);
                break;
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                events.skip(-1);
                break;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (controls) return false;
                events.skip(key == KeyEvent.KEYCODE_DPAD_UP ? 1 : -1);
                break;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (controls || !events.canSkip()) return false;
                if (barShown()) browse += key == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1;
                showInfo();
                break;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (controls) return false;
                if (barShown() && browse != 0) {
                    int offset = browse;
                    browse = 0;
                    events.tune(offset);
                    break;
                }
                if (resolving != null) break;
                if (retry) play(channel, portal);
                else view.showController();
                break;
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                if (resolving != null) break;
                if (retry) {
                    if (key != KeyEvent.KEYCODE_MEDIA_PAUSE) play(channel, portal);
                } else {
                    boolean togglePause = key == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE && player.getPlayWhenReady();
                    if (key == KeyEvent.KEYCODE_MEDIA_PAUSE || togglePause) player.pause();
                    else player.play();
                    view.showController();
                }
                break;
            case KeyEvent.KEYCODE_INFO:
                showInfo();
                break;
            default:
                return false;
        }
        consumedKey = key;
        return true;
    }

    /** Same order as Prefs.ACTIONS. */
    private void remote(int action) {
        if (action == 0) events.skip(1);
        else if (action == 1) events.skip(-1);
        else if (action == 2) showInfo();
        else if (action == 3) events.previousChannel();
        else if (action == 4) events.exit();
        else if (action == 5) events.toggleFavorite(channel);
        else {
            int next = (Prefs.aspect(activity) + 1) % Prefs.ASPECTS.length;
            Prefs.set(activity, "aspect", next);
            Prefs.applyAspect(view, next);
            android.widget.Toast.makeText(activity, Prefs.ASPECTS[next], android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    public void back() {
        if (!active()) return;
        if (browse != 0 && barShown()) {
            hideBar();
        } else if (view.isControllerFullyVisible()) {
            view.hideController();
            view.requestFocus();
        } else {
            events.exit();
        }
    }

    public void close() {
        if (player == null) return;
        cancelResolution();
        if (resolver != null) resolver.shutdownNow();
        resolver = null;
        portal = null;
        channel = null;
        mini = false;
        if (touch != null) {
            touch.close();
            ((PlayerHost) container).touch = touch = null;
        }
        consumedKey = KeyEvent.KEYCODE_UNKNOWN;
        info.animate().cancel();
        clock.animate().cancel();
        view.setKeepScreenOn(false);
        view.setPlayer(null);
        player.removeListener(listener);
        player.release();
        if (streams != null) streams.connectionPool().evictAll();
        streams = null;
        player = null;
        Log.setLogLevel(previousLogLevel);
        container.setVisibility(View.GONE);
        container.removeAllViews();
        view = null;
        info = null;
        title = subtitle = upNext = error = null;
        times = left = groupName = badges = clock = null;
        logo = null;
        progress = null;
        browse = 0;
    }
}
