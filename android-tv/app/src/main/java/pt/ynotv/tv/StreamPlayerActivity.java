package pt.ynotv.tv;

import android.os.Bundle;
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

import java.util.HashMap;
import java.util.Map;

/** Plays one direct stream link from an add-on. */
public final class StreamPlayerActivity extends ComponentActivity {
    private PlayerView view;
    private ExoPlayer player;
    private long position;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        view = new PlayerView(this);
        view.setBackgroundColor(0xFF000000);
        setContentView(view);
        if (saved != null) position = saved.getLong("position");
    }

    @OptIn(markerClass = UnstableApi.class)
    @Override protected void onStart() {
        super.onStart();
        String url = getIntent().getStringExtra("url");
        if (url == null) { finish(); return; }
        Map<String, String> headers = new HashMap<>();
        try {
            JsonObject extra = JsonParser.parseString(getIntent().getStringExtra("headers")).getAsJsonObject();
            for (Map.Entry<String, JsonElement> e : extra.entrySet()) headers.put(e.getKey(), e.getValue().getAsString());
        } catch (RuntimeException ignored) {
            // Play without extra headers.
        }
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true).setDefaultRequestProperties(headers);
        player = new ExoPlayer.Builder(this)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(this).setDataSourceFactory(http)).build();
        player.addListener(new Player.Listener() {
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
        super.onStop();
    }
}
