package pt.ynotv.tv;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.View;
import android.widget.ImageView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** Channel icons supplied by the playlist or portal. */
final class Logos {
    private static final int MAX_BYTES = 1024 * 1024;
    private static final ExecutorService WORKERS = Executors.newFixedThreadPool(3);
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .callTimeout(15, TimeUnit.SECONDS).build();
    private static final LruCache<String, Bitmap> CACHE = new LruCache<String, Bitmap>(8 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) { return value.getByteCount() / 1024; }
    };
    private static final LruCache<String, Boolean> MISSING = new LruCache<>(2000);
    private static volatile String portal = "";

    static void portal(String address) { portal = address == null ? "" : address; }

    /** Portals often send only a file name, which lives under the portal's logo folder. */
    static List<String> candidates(String logo, String address) {
        List<String> urls = new ArrayList<>();
        if (logo.startsWith("http://") || logo.startsWith("https://")) urls.add(logo);
        else if (!logo.isEmpty() && !address.isEmpty()) {
            HttpUrl base = HttpUrl.parse(address.contains("://") ? address : "https://" + address);
            if (base == null) return urls;
            String path = base.encodedPath()
                    .replaceAll("/(portal\\.php|server/load\\.php|c/index\\.html)$", "")
                    .replaceAll("/c/?$", "").replaceAll("/+$", "");
            String origin = base.scheme() + "://" + base.host() + ":" + base.port();
            if (logo.startsWith("/")) urls.add(origin + logo);
            else {
                if (!path.endsWith("/stalker_portal"))
                    urls.add(origin + path + "/stalker_portal/misc/logos/320/" + logo);
                urls.add(origin + path + "/misc/logos/320/" + logo);
            }
        }
        return urls;
    }

    static void show(ImageView view, String logo) {
        List<String> urls = candidates(logo == null ? "" : logo, portal);
        String key = urls.isEmpty() ? "" : urls.get(0);
        view.setTag(key);
        view.setImageDrawable(null);
        view.setVisibility(urls.isEmpty() ? View.INVISIBLE : View.VISIBLE);
        if (urls.isEmpty()) return;
        Bitmap cached = CACHE.get(key);
        if (cached != null) { view.setImageBitmap(cached); return; }
        if (MISSING.get(key) != null) return;
        WORKERS.execute(() -> {
            // Skip rows that scrolled away before their turn.
            if (!key.equals(view.getTag())) return;
            Bitmap found = null;
            for (String url : urls) {
                found = fetch(url);
                if (found != null) break;
            }
            Bitmap result = found;
            UI.post(() -> {
                if (result == null) MISSING.put(key, true);
                else {
                    CACHE.put(key, result);
                    if (key.equals(view.getTag())) view.setImageBitmap(result);
                }
            });
        });
    }

    private static Bitmap fetch(String url) {
        try (Response response = HTTP.newCall(new Request.Builder().url(url)
                .header("User-Agent", Network.AGENT).build()).execute()) {
            if (!response.isSuccessful() || response.body() == null
                    || response.body().source().request(MAX_BYTES + 1)) return null;
            byte[] bytes = response.body().bytes();
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
            options.inSampleSize = Math.max(1, options.outWidth / 120);
            options.inJustDecodeBounds = false;
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        } catch (IOException | IllegalArgumentException unavailable) {
            return null;
        }
    }
}
