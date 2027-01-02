package pt.ynotv.tv;

import android.app.Activity;
import android.app.PictureInPictureParams;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.Build;
import android.util.Rational;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.media3.common.Player;

/** Controls confined to the video. Brightness and volume never change device settings. */
final class TouchPlayback {
    private final Activity host;
    private final Player player;
    private final LinearLayout bar;
    private final TextView meter;
    private final ImageButton previous, next;
    private final int slop;
    private final float originalBrightness;
    private final Runnable hideMeter;
    private final Runnable hideBar;
    private boolean candidate, sliding, brightness;
    private float downX, downY, start;

    TouchPlayback(Activity host, FrameLayout container, Player player, Playback.Events actions, Runnable aspect) {
        this.host = host;
        this.player = player;
        originalBrightness = host.getWindow().getAttributes().screenBrightness;
        slop = ViewConfiguration.get(host).getScaledTouchSlop();
        bar = new LinearLayout(host);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(6), dp(6), dp(6), dp(6));
        add(R.drawable.touch_back, R.string.touch_back, actions::exit);
        bar.addView(new View(host), new LinearLayout.LayoutParams(0, 1, 1));
        previous = add(R.drawable.touch_previous, R.string.touch_prev, () -> actions.skip(-1));
        next = add(R.drawable.touch_next, R.string.touch_next, () -> actions.skip(1));
        add(R.drawable.touch_aspect, R.string.touch_aspect, aspect);
        if (Build.VERSION.SDK_INT >= 26 && host.getPackageManager()
                .hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            add(R.drawable.touch_pip, R.string.touch_pip, this::enterMini);
        }
        container.addView(bar, FrameLayout.LayoutParams.MATCH_PARENT, dp(60));
        meter = new TextView(host);
        meter.setTextColor(Color.WHITE);
        meter.setGravity(Gravity.CENTER);
        meter.setTextSize(15);
        meter.setBackgroundResource(R.drawable.game_notice);
        meter.setPadding(dp(18), dp(12), dp(18), dp(12));
        meter.setVisibility(View.GONE);
        container.addView(meter, new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        hideMeter = () -> meter.setVisibility(View.GONE);
        hideBar = () -> bar.setVisibility(View.GONE);
    }

    private int dp(int n) { return DeviceUi.dp(host, n); }

    private ImageButton add(int image, int label, Runnable action) {
        ImageButton button = new ImageButton(host);
        button.setImageResource(image);
        button.setContentDescription(host.getString(label));
        button.setBackgroundResource(R.drawable.dialog_action);
        button.setOnClickListener(v -> action.run());
        bar.addView(button, dp(48), dp(48));
        return button;
    }

    private void enterMini() {
        if (Build.VERSION.SDK_INT < 26) return;
        try {
            PictureInPictureParams.Builder params = new PictureInPictureParams.Builder()
                    .setAspectRatio(new Rational(16, 9));
            Rect bounds = new Rect();
            if (host.findViewById(R.id.player).getGlobalVisibleRect(bounds)) {
                params.setSourceRectHint(bounds);
            }
            if (host.enterPictureInPictureMode(params.build())) return;
        } catch (IllegalStateException | IllegalArgumentException | SecurityException ignored) {
            // The system can disable PiP after installation.
        }
        Toast.makeText(host, R.string.touch_pip_denied, Toast.LENGTH_SHORT).show();
    }

    void show(boolean canSkip) {
        int visible = canSkip ? View.VISIBLE : View.GONE;
        previous.setVisibility(visible);
        next.setVisibility(visible);
        bar.removeCallbacks(hideBar);
        bar.setVisibility(View.VISIBLE);
        bar.postDelayed(hideBar, 3600);
    }

    void hide() {
        bar.removeCallbacks(hideBar);
        meter.removeCallbacks(hideMeter);
        hideBar.run();
        hideMeter.run();
        candidate = sliding = false;
    }

    // Only claim a clearly vertical swipe away from Media3's timeline and the OS back edges.
    boolean intercept(MotionEvent e, int width, int height) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                sliding = false;
                downX = e.getX();
                downY = e.getY();
                candidate = downX > dp(28) && downX < width-dp(28)
                        && downY > dp(60) && downY < height-dp(74);
                brightness = downX < width/2f;
                break;
            case MotionEvent.ACTION_MOVE:
                if (!candidate || e.getPointerCount() != 1) break;
                float dx = Math.abs(e.getX()-downX), dy = Math.abs(e.getY()-downY);
                if (dx > slop && dx > dy) candidate = false;
                if (candidate && dy > slop && dy > dx*1.35f) {
                    start = brightness ? host.getWindow().getAttributes().screenBrightness : player.getVolume();
                    if (start < 0) start = android.provider.Settings.System.getInt(host.getContentResolver(),
                            android.provider.Settings.System.SCREEN_BRIGHTNESS,128) / 255f;
                    sliding = true;
                    adjust(e.getY(),height);
                    return true;
                }
                break;
            default:
                candidate = false;
        }
        return false;
    }

    boolean swipe(MotionEvent e, int height) {
        if (!sliding) return false;
        if (e.getActionMasked() == MotionEvent.ACTION_MOVE) adjust(e.getY(),height);
        else if (e.getActionMasked() != MotionEvent.ACTION_DOWN) {
            sliding = candidate = false;
            meter.postDelayed(hideMeter, 750);
        }
        return true;
    }

    private void adjust(float y, int height) {
        float value = Math.max(brightness ? 0.02f : 0f, Math.min(1f, start + (downY-y)/(height*0.68f)));
        if (brightness) brightness(value);
        else player.setVolume(value);
        meter.removeCallbacks(hideMeter);
        meter.setText(host.getString(brightness ? R.string.touch_light : R.string.touch_volume, Math.round(100*value)));
        meter.setVisibility(View.VISIBLE);
    }

    private void brightness(float level) {
        WindowManager.LayoutParams params = host.getWindow().getAttributes();
        params.screenBrightness = level;
        host.getWindow().setAttributes(params);
    }

    void close() {
        hide();
        if (originalBrightness != host.getWindow().getAttributes().screenBrightness) brightness(originalBrightness);
    }
}
