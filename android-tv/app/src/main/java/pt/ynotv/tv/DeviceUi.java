package pt.ynotv.tv;

import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

/** Window width determines pane count. TV interaction depends on the device, never on orientation. */
final class DeviceUi {
    static boolean television(Context context) {
        return (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_TYPE_MASK)
                == Configuration.UI_MODE_TYPE_TELEVISION
                || context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_LEANBACK);
    }

    static int dp(Context context, int n) {
        return Math.round(context.getResources().getDisplayMetrics().density * n);
    }

    static void insets(Activity host) {
        View shell = host.findViewById(R.id.shell);
        WindowCompat.setDecorFitsSystemWindows(host.getWindow(), false);
        ViewCompat.setOnApplyWindowInsetsListener(shell, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            // Full-screen video also uses the strip beside the camera.
            if (Boolean.TRUE.equals(v.getTag())) v.setPadding(0, 0, 0, 0);
            else v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        ViewCompat.requestApplyInsets(shell);
    }

    static void video(Activity host, boolean fullscreen) {
        WindowInsetsControllerCompat ctrl = WindowCompat.getInsetsController(host.getWindow(), host.findViewById(R.id.shell));
        if (fullscreen) {
            ctrl.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            ctrl.hide(WindowInsetsCompat.Type.systemBars());
        } else ctrl.show(WindowInsetsCompat.Type.systemBars());
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            android.view.WindowManager.LayoutParams window = host.getWindow().getAttributes();
            window.layoutInDisplayCutoutMode = fullscreen
                    ? android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    : android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT;
            host.getWindow().setAttributes(window);
        }
        View shell = host.findViewById(R.id.shell);
        shell.setTag(fullscreen);
        ViewCompat.requestApplyInsets(shell);
    }

    static void library(Activity host, LibraryView library) {
        AdaptiveColumn body = host.findViewById(R.id.homeContent);
        body.onResize((width, height) -> {
            boolean columns = width >= dp(host,600);
            boolean full = width >= dp(host,920) && height >= dp(host,460);
            int pad = dp(host, columns ? 24 : width < dp(host,350) ? 10 : 16);
            body.setPadding(pad,dp(host,8),pad,dp(host,8));
            View welcome = host.findViewById(R.id.welcome);
            int inset = Math.max(0, (width - 2*pad - dp(host,370))/2);
            welcome.setPadding(inset,0,inset,0);
            View art = host.findViewById(R.id.signal);
            ViewGroup.LayoutParams artSize = art.getLayoutParams();
            artSize.height = Math.min(dp(host,244), Math.max(0, (height - dp(host,390))*2/3));
            art.setLayoutParams(artSize);
            host.findViewById(R.id.clock).setVisibility(columns ? View.VISIBLE : View.GONE);
            host.findViewById(R.id.group_pane).setVisibility(columns ? View.VISIBLE : View.GONE);
            View pane = host.findViewById(R.id.station_pane);
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) pane.getLayoutParams();
            lp.setMarginStart(columns ? dp(host,14) : 0);
            lp.setMarginEnd(full ? dp(host,16) : 0);
            lp.weight = full ? 42 : 52;
            pane.setLayoutParams(lp);
            View root = host.findViewById(R.id.library);
            LinearLayout.LayoutParams space = (LinearLayout.LayoutParams) root.getLayoutParams();
            space.topMargin = dp(host,8);
            root.setLayoutParams(space);
            library.panes(columns, full);
        });
    }

    static void picker(TextView title, boolean enabled) {
        title.setHeight(dp(title.getContext(), enabled ? 48 : 34));
        title.setGravity(android.view.Gravity.CENTER_VERTICAL);
        title.setClickable(enabled);
        title.setFocusable(enabled);
        title.setBackgroundResource(enabled ? R.drawable.action : 0);
        int pad = enabled ? dp(title.getContext(),12) : 0;
        title.setPadding(pad,0,pad,0);
        title.setCompoundDrawablePadding(enabled ? dp(title.getContext(), 6) : 0);
        title.setCompoundDrawablesRelativeWithIntrinsicBounds(0,0,enabled ? R.drawable.touch_expand : 0,0);
    }
}
