package pt.ynotv.tv;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import com.google.gson.JsonObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import okhttp3.Request;
import okhttp3.Response;

/** Only the fork's public release feed is used. No provider data or player requests. */
final class TvUpdates {
    static final String RELEASES = "https://github.com/ps3iptv/ynotv/releases/";
    static final String FEED = RELEASES + "latest/download/latest.json";
    private static final long INTERVAL = TimeUnit.HOURS.toMillis(6);
    private static final int MAX_BYTES = 64 * 1024 * 1024;

    private final Activity host;
    private final Button button;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Runnable check = this::check;
    private Network.Operation current;
    private Release available;
    private long checkedAt;
    private int prompted;
    private boolean asked;

    static final class Release {
        final String version, url, hash;
        final int code;

        Release(String version, int code, String url, String hash) {
            this.version = version;
            this.code = code;
            this.url = url;
            this.hash = hash;
        }
    }

    static Release parse(JsonObject root, int installed) throws IOException {
        String version = Network.text(root, "version");
        JsonObject tv = root == null ? null : Network.object(root.get("android"));
        if (tv == null) return null;
        int code;
        try {
            code = Integer.parseInt(Network.text(tv, "versionCode"));
        } catch (NumberFormatException e) {
            throw new IOException("Missing Android version", e);
        }
        if (code <= installed) return null;
        String hash = Network.text(tv, "sha256");
        String url = Network.text(tv, "url");
        if (!version.matches("[0-9]+[.][0-9]+[.][0-9]+") || !hash.matches("[0-9a-f]{64}")
                || !url.equals(RELEASES + "download/android-build-" + (code - 100) + "/app.apk"))
            throw new IOException("Invalid Android release");
        return new Release(version, code, url, hash);
    }

    TvUpdates(Activity host) {
        this.host = host;
        button = host.findViewById(R.id.update_app);
        button.setOnClickListener(v -> {
            Release candidate = available;
            if (candidate == null || current != null) return;
            new AlertDialog.Builder(host)
                    .setMessage(host.getString(R.string.update_prompt, candidate.version))
                    .setNegativeButton(R.string.update_later, null)
                    .setPositiveButton(R.string.update_app, (d, which) -> download(candidate)).show();
        });
    }

    void start() {
        ui.removeCallbacks(check);
        long age = System.currentTimeMillis() - checkedAt;
        ui.postDelayed(check, age >= 0 && age < INTERVAL ? INTERVAL - age : 5000L);
    }

    /** The user asked, so always answer. */
    void checkNow() {
        if (available != null) {
            button.performClick();
            return;
        }
        asked = true;
        Toast.makeText(host, "Checking for updates…", Toast.LENGTH_SHORT).show();
        ui.removeCallbacks(check);
        check();
    }

    private void check() {
        if (current != null) return;
        Network.Operation op = new Network.Operation();
        current = op;
        worker.execute(() -> {
            Release found = null;
            boolean ok = false;
            Request request = new Request.Builder().url(FEED).header("User-Agent", Network.AGENT).build();
            try (Response response = op.call(Network.HTTP, request).execute()) {
                if (response.isSuccessful()) {
                    JsonObject root = Network.json(response.body(), 128 * 1024, r -> Network.object(Network.read(r)));
                    found = parse(root, BuildConfig.VERSION_CODE);
                    ok = true;
                }
            } catch (IOException | RuntimeException ignored) {
                // A failed check must never interfere with playback or the channel list.
            }
            Release result = found;
            boolean success = ok;
            ui.post(() -> {
                if (current != op) return;
                current = null;
                if (success) {
                    checkedAt = System.currentTimeMillis();
                    available = result;
                    button.setVisibility(result == null ? View.GONE : View.VISIBLE);
                    // Offer each new build once, but never over a playing channel.
                    boolean watching = host instanceof MainActivity && ((MainActivity) host).watching();
                    if (result != null && !watching && (asked || prompted != result.code)) {
                        prompted = result.code;
                        button.performClick();
                    } else if (asked && result == null) {
                        Toast.makeText(host, "You have the latest version", Toast.LENGTH_LONG).show();
                    }
                } else if (asked) {
                    Toast.makeText(host, "Could not check for updates", Toast.LENGTH_LONG).show();
                }
                asked = false;
                ui.postDelayed(check, success ? INTERVAL : TimeUnit.MINUTES.toMillis(30));
            });
        });
    }

    private void download(Release release) {
        if (current != null) return;
        if (Build.VERSION.SDK_INT >= 26 && !host.getPackageManager().canRequestPackageInstalls()) {
            try {
                Toast.makeText(host, R.string.update_permission, Toast.LENGTH_LONG).show();
                host.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + host.getPackageName())));
            } catch (RuntimeException unavailable) { failed(); }
            return;
        }
        Network.Operation op = new Network.Operation();
        current = op;
        button.setText(R.string.update_downloading);
        worker.execute(() -> {
            File dir = new File(host.getCacheDir(), "updates");
            File apk = new File(dir, "ynoTV.apk");
            try {
                if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot create update cache");
                Request request = new Request.Builder().url(release.url).header("User-Agent", Network.AGENT).build();
                try (Response response = op.call(Network.HTTP, request).execute()) {
                    if (!response.isSuccessful() || response.body() == null || response.body().contentLength() > MAX_BYTES)
                        throw new IOException("APK unavailable");
                    copyVerified(response.body().byteStream(), apk, release.hash);
                }
                op.check();
                verifyPackage(apk, release);
                ui.post(() -> finish(op, apk));
            } catch (IOException | RuntimeException | PackageManager.NameNotFoundException e) {
                if (apk.exists() && !apk.delete()) apk.deleteOnExit();
                ui.post(() -> finish(op, null));
            }
        });
    }

    static void copyVerified(InputStream in, File destination, String expected) throws IOException {
        MessageDigest sha;
        try { sha = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IOException(e); }
        int total = 0;
        try (FileOutputStream out = new FileOutputStream(destination)) {
            byte[] buffer = new byte[32 * 1024];
            for (int n; (n = in.read(buffer)) != -1;) {
                total += n;
                if (total > MAX_BYTES) throw new IOException("Oversized package");
                sha.update(buffer, 0, n);
                out.write(buffer, 0, n);
            }
        }
        StringBuilder actual = new StringBuilder(64);
        for (byte b : sha.digest()) {
            actual.append(Character.forDigit((b & 255) >> 4, 16));
            actual.append(Character.forDigit(b & 15, 16));
        }
        if (total == 0 || !actual.toString().equals(expected)) throw new IOException("Package hash mismatch");
    }

    @SuppressWarnings("deprecation") // Signature and version fields shared with Android 6.
    private void verifyPackage(File apk, Release release) throws IOException, PackageManager.NameNotFoundException {
        PackageManager pm = host.getPackageManager();
        PackageInfo installed = pm.getPackageInfo(host.getPackageName(), PackageManager.GET_SIGNATURES);
        PackageInfo next = pm.getPackageArchiveInfo(apk.getAbsolutePath(), PackageManager.GET_SIGNATURES);
        if (next == null || !installed.packageName.equals(next.packageName)
                || next.versionCode != release.code || next.versionCode <= installed.versionCode
                || !release.version.equals(next.versionName)
                || installed.signatures == null || installed.signatures.length == 0
                || !Arrays.equals(installed.signatures, next.signatures))
            throw new IOException("Untrusted package");
    }

    private void finish(Network.Operation op, File apk) {
        if (op != current) return;
        current = null;
        button.setText(R.string.update_app);
        if (apk == null) { failed(); return; }
        try {
            Uri content = FileProvider.getUriForFile(host, host.getPackageName() + ".updates", apk);
            host.startActivity(new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(content, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        } catch (RuntimeException unavailable) { failed(); }
    }

    private void failed() { Toast.makeText(host, R.string.update_failed, Toast.LENGTH_LONG).show(); }

    void stop() {
        ui.removeCallbacks(check);
        if (current != null) current.cancel();
        current = null;
        button.setText(R.string.update_app);
    }

    void destroy() { stop(); worker.shutdownNow(); }
}
