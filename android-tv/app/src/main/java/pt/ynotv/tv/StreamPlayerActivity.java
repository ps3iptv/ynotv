package pt.ynotv.tv;

import android.os.Bundle;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.view.WindowManager;
import android.widget.Toast;

import androidx.activity.ComponentActivity;
import androidx.annotation.OptIn;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.PlayerView;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

/** Plays one direct stream link from an add-on. */
public final class StreamPlayerActivity extends ComponentActivity {
    private PlayerView view;
    private ExoPlayer player;
    private long position;
    private TextView status;
    private TorrentEngine engine;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        view = new PlayerView(this);
        view.setBackgroundColor(0xFF000000);
        status = new TextView(this);
        status.setTextColor(0xFFFFFFFF);
        status.setTextSize(18);
        status.setGravity(Gravity.CENTER);
        status.setShadowLayer(4, 0, 0, 0xFF000000);
        FrameLayout frame = new FrameLayout(this);
        frame.addView(view);
        frame.addView(status, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        setContentView(frame);
        if (saved != null) position = saved.getLong("position");
    }

    @OptIn(markerClass = UnstableApi.class)
    @Override protected void onStart() {
        super.onStart();
        String url = getIntent().getStringExtra("url");
        if (url != null) { play(url); return; }
        String hash = getIntent().getStringExtra("hash");
        if (hash == null) { finish(); return; }
        ArrayList<String> trackers = getIntent().getStringArrayListExtra("trackers");
        String file = getIntent().getStringExtra("file");
        String video = getIntent().getStringExtra("video");
        TorrentEngine current = engine = new TorrentEngine(this);
        status.setText("Connecting to the torrent. This can take a minute…");
        new Thread(() -> {
            try {
                String link = current.open(hash, trackers == null ? new ArrayList<>() : trackers, -1,
                        file == null ? "" : file, video == null ? "" : video);
                runOnUiThread(() -> { if (engine == current) play(link); });
            } catch (Exception failed) {
                runOnUiThread(() -> {
                    if (engine == current)
                        status.setText("This torrent would not start. Try one with more seeders.\n" + failed.getMessage());
                });
            }
        }).start();
    }

    @OptIn(markerClass = UnstableApi.class)
    private void play(String url) {
        Map<String, String> headers = new HashMap<>();
        try {
            String saved = getIntent().getStringExtra("headers");
            JsonObject extra = JsonParser.parseString(saved == null ? "{}" : saved).getAsJsonObject();
            for (Map.Entry<String, JsonElement> e : extra.entrySet()) headers.put(e.getKey(), e.getValue().getAsString());
        } catch (RuntimeException ignored) {
            // Play without extra headers.
        }
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true).setReadTimeoutMs(90000).setDefaultRequestProperties(headers);
        player = new ExoPlayer.Builder(this)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(this).setDataSourceFactory(http)).build();
        player.addListener(new Player.Listener() {
            @Override public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_READY) status.setText("");
                else if (state == Player.STATE_BUFFERING) status.setText("Buffering…");
            }

            @Override public void onPlayerError(PlaybackException error) {
                Toast.makeText(StreamPlayerActivity.this, "This stream would not play. Try another one.",
                        Toast.LENGTH_LONG).show();
            }
        });
        view.setPlayer(player);
        player.setMediaItem(MediaItem.fromUri(url));
        player.seekTo(position);
        player.prepare();
        player.play();
        view.requestFocus();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putLong("position", player == null ? position : player.getCurrentPosition());
    }

    @Override protected void onStop() {
        if (player != null) {
            position = player.getCurrentPosition();
            player.release();
            player = null;
        }
        if (engine != null) {
            engine.stop();
            engine = null;
        }
        super.onStop();
    }
}
