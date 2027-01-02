package pt.ynotv.tv;

import android.app.ActivityManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.view.KeyEvent;

import androidx.annotation.OptIn;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.PlayerView;

import java.util.ArrayList;
import java.util.List;

/** App settings and how they are applied to players. */
@OptIn(markerClass = UnstableApi.class)
final class Prefs {
    static final String[] BUFFERS = {"Small", "Normal", "Large", "Extra large"};
    static final String[] ASPECTS = {"Fit to screen", "Stretch", "Zoom (crop)", "16:9", "4:3"};
    static final String[] DECODERS = {"Hardware", "Software"};
    static final String[] SIZES = {"Small", "Normal", "Large"};
    static final int[] TRANSPARENCY = {0, 10, 20, 30, 40, 50, 60, 70};

    /** Remote actions that can be given their own button. */
    static final String[] ACTIONS = {"Channel up", "Channel down", "Channel info", "Previous channel",
            "Back to TV guide", "Add or remove favourite", "Change aspect ratio"};

    private Prefs() { }

    static SharedPreferences of(Context context) {
        return context.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    static int number(Context context, String name, int fallback) { return of(context).getInt(name, fallback); }
    static boolean on(Context context, String name, boolean fallback) { return of(context).getBoolean(name, fallback); }
    static String text(Context context, String name) { return of(context).getString(name, ""); }
    static void set(Context context, String name, int value) { of(context).edit().putInt(name, value).apply(); }
    static void set(Context context, String name, boolean value) { of(context).edit().putBoolean(name, value).apply(); }
    static void set(Context context, String name, String value) { of(context).edit().putString(name, value).apply(); }

    static float textScale(Context context) {
        return new float[] {0.86f, 1f, 1.16f}[number(context, "textSize", 1)];
    }

    /** Background colour for menus and the channel bar, following the transparency setting. */
    static int panel(Context context) {
        int alpha = 255 * (100 - number(context, "transparency", 20)) / 100;
        return (alpha << 24) | 0x0C0C0E;
    }

    /** Live TV fills the screen unless the viewer chooses otherwise. */
    static int aspect(Context context) { return number(context, "aspect", 1); }

    static void applyAspect(PlayerView view, int mode) {
        view.setResizeMode(mode == 1 ? AspectRatioFrameLayout.RESIZE_MODE_FILL
                : mode == 2 ? AspectRatioFrameLayout.RESIZE_MODE_ZOOM : AspectRatioFrameLayout.RESIZE_MODE_FIT);
        if (mode < 3) return;
        AspectRatioFrameLayout frame = view.findViewById(androidx.media3.ui.R.id.exo_content_frame);
        if (frame != null) frame.setAspectRatio(mode == 3 ? 16f / 9 : 4f / 3);
    }

    static DefaultLoadControl buffers(Context context) {
        ActivityManager manager = context.getSystemService(ActivityManager.class);
        boolean lowRam = manager != null && manager.isLowRamDevice();
        int size = number(context, "buffer", 1);
        int min = new int[] {3_000, 9_000, 20_000, 30_000}[size];
        int max = new int[] {10_000, 24_000, 60_000, 120_000}[size];
        int megabytes = new int[] {16, 32, 64, 96}[size];
        if (lowRam) megabytes = Math.min(megabytes, 32);
        return new DefaultLoadControl.Builder()
                .setBufferDurationsMsForStreaming(min, max, 700, 2_400)
                .setTargetBufferBytes(megabytes * 1024 * 1024)
                .setPrioritizeTimeOverSizeThresholdsForStreaming(false)
                .build();
    }

    static DefaultRenderersFactory renderers(Context context) {
        DefaultRenderersFactory factory = new DefaultRenderersFactory(context).setEnableDecoderFallback(true);
        if (number(context, "decoder", 0) == 1) {
            factory.setMediaCodecSelector((mime, secure, tunneling) -> {
                List<MediaCodecInfo> found = new ArrayList<>(
                        MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling));
                found.sort((a, b) -> Boolean.compare(a.hardwareAccelerated, b.hardwareAccelerated));
                return found;
            });
        }
        return factory;
    }

    static int key(Context context, int action) { return number(context, "key" + action, KeyEvent.KEYCODE_UNKNOWN); }

    /** The action assigned to a button, or -1. */
    static int action(Context context, int keyCode) {
        for (int i = 0; i < ACTIONS.length; i++) if (key(context, i) == keyCode) return i;
        return -1;
    }
}
