/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.download;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.ExoPlayer;
import com.google.android.exoplayer2.MediaItem;
import com.google.android.exoplayer2.PlaybackException;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.ui.PlayerView;

import org.schabi.newpipe.R;
import org.schabi.newpipe.learning.AiLearningDialog;
import org.schabi.newpipe.learning.SubtitleRepository;
import org.schabi.newpipe.util.ThemeHelper;

import java.util.List;

public final class OfflinePlayerActivity extends AppCompatActivity {
    private static final String PLAYBACK_POSITION_PREFERENCES = "offline_playback_positions";
    private static final String EXTRA_URI = "offline_uri";
    private static final String EXTRA_TITLE = "offline_title";
    private static final String EXTRA_SOURCE = "offline_source";
    private static final String STATE_POSITION = "offline_position";

    private ExoPlayer player;
    private long playbackPosition;
    private String source;
    private String title;
    private Uri mediaUri;
    private SubtitleRepository.CachedSubtitle subtitle;
    private PlayerView playerView;
    private View videoTapLayer;
    private View aiButton;
    private TextView seekFeedback;
    private final Handler feedbackHandler = new Handler(Looper.getMainLooper());
    private boolean learningMode;
    private boolean learningOpenedAutomatically;

    public static Intent getIntent(@NonNull final Context context,
                                   @NonNull final Uri uri,
                                   @NonNull final String title,
                                   @NonNull final String source) {
        return new Intent(context, OfflinePlayerActivity.class)
                .putExtra(EXTRA_URI, uri.toString())
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_SOURCE, source);
    }

    @Override
    protected void onCreate(final Bundle savedInstanceState) {
        ThemeHelper.setTheme(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_offline_player);
        title = getIntent().getStringExtra(EXTRA_TITLE);
        source = getIntent().getStringExtra(EXTRA_SOURCE);
        setTitle(title);
        aiButton = findViewById(R.id.offline_ai_learning);
        videoTapLayer = findViewById(R.id.offline_video_tap_layer);
        seekFeedback = findViewById(R.id.offline_seek_feedback);
        videoTapLayer.setOnClickListener(v -> togglePlaybackFromVideoTap());
        aiButton.setVisibility(View.VISIBLE);
        aiButton.setOnClickListener(v -> openLearning());
        if (savedInstanceState != null) {
            playbackPosition = savedInstanceState.getLong(STATE_POSITION);
        } else {
            playbackPosition = getSharedPreferences(
                    PLAYBACK_POSITION_PREFERENCES, MODE_PRIVATE)
                    .getLong(playbackPositionKey(), 0);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        final String uriText = getIntent().getStringExtra(EXTRA_URI);
        if (uriText == null) {
            finish();
            return;
        }
        mediaUri = Uri.parse(uriText);

        playerView = findViewById(R.id.offline_player_view);
        playerView.setControllerAutoShow(true);
        player = new ExoPlayer.Builder(this)
                .setSeekBackIncrementMs(2000)
                .setSeekForwardIncrementMs(2000)
                .build();
        player.addListener(new Player.Listener() {
            @Override
            public void onPlayerError(@NonNull final PlaybackException error) {
                Toast.makeText(OfflinePlayerActivity.this,
                        R.string.offline_playback_failed, Toast.LENGTH_LONG).show();
            }
        });
        playerView.setPlayer(player);
        subtitle = source == null
                ? null : SubtitleRepository.find(this, source);
        player.setMediaItem(buildMediaItem());
        player.prepare();
        player.seekTo(playbackPosition);
        player.play();
        if (!learningOpenedAutomatically) {
            learningOpenedAutomatically = true;
            playerView.post(this::openLearning);
        }
    }

    private MediaItem buildMediaItem() {
        final MediaItem.Builder media = new MediaItem.Builder().setUri(mediaUri);
        if (subtitle != null) {
            media.setSubtitleConfigurations(List.of(
                    new MediaItem.SubtitleConfiguration.Builder(subtitle.uri)
                            .setMimeType(subtitle.mimeType)
                            .setLanguage(subtitle.language)
                            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                            .build()));
        }
        return media.build();
    }

    private void openLearning() {
        if (subtitle != null) {
            showLearning();
            return;
        }
        if (source == null || source.isEmpty()) {
            Toast.makeText(this, R.string.no_subtitles_available, Toast.LENGTH_LONG).show();
            return;
        }
        Toast.makeText(this, R.string.loading_subtitles, Toast.LENGTH_SHORT).show();
        SubtitleRepository.cacheFromSource(this, source, (loaded, error) -> {
            if (loaded == null || isFinishing()) {
                Toast.makeText(this, R.string.no_subtitles_available,
                        Toast.LENGTH_LONG).show();
                return;
            }
            subtitle = loaded;
            if (player != null) {
                final long position = player.getCurrentPosition();
                final boolean playWhenReady = player.getPlayWhenReady();
                player.setMediaItem(buildMediaItem(), position);
                player.prepare();
                player.setPlayWhenReady(playWhenReady);
            }
            showLearning();
        });
    }

    private void showLearning() {
        AiLearningDialog.show(this, title == null ? "" : title, subtitle,
                new AiLearningDialog.PlaybackController() {
                    @Override
                    public long getPositionMs() {
                        return player == null ? playbackPosition : player.getCurrentPosition();
                    }

                    @Override
                    public void seekTo(final long positionMs) {
                        if (player != null) {
                            player.seekTo(positionMs);
                        }
                    }

                    @Override
                    public void pause() {
                        if (player != null) {
                            player.pause();
                        }
                    }

                    @Override
                    public void showSeekFeedback(final long deltaMs) {
                        OfflinePlayerActivity.this.showSeekFeedback(deltaMs);
                    }

                    @Override
                    public void setLearningMode(final boolean enabled) {
                        updateLearningMode(enabled);
                    }
                });
    }

    private void updateLearningMode(final boolean enabled) {
        if (playerView == null) {
            return;
        }
        learningMode = enabled;
        final int height = enabled
                ? Math.round(getResources().getDisplayMetrics().widthPixels * 9f / 16f)
                : ViewGroup.LayoutParams.MATCH_PARENT;
        final FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, height, Gravity.TOP);
        playerView.setLayoutParams(params);
        videoTapLayer.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                enabled ? height : 0,
                Gravity.TOP));
        videoTapLayer.setVisibility(enabled ? View.VISIBLE : View.GONE);
        final FrameLayout.LayoutParams feedbackParams =
                (FrameLayout.LayoutParams) seekFeedback.getLayoutParams();
        feedbackParams.topMargin = Math.max(0, height / 2 - seekFeedback.getHeight() / 2);
        seekFeedback.setLayoutParams(feedbackParams);
        playerView.setUseController(!enabled);
        playerView.setControllerShowTimeoutMs(5000);
        playerView.setControllerHideOnTouch(true);
        if (enabled) {
            playerView.hideController();
        } else {
            playerView.hideController();
        }
        aiButton.setVisibility(enabled ? View.GONE : View.VISIBLE);
    }

    private void showSeekFeedback(final long deltaMs) {
        final long seconds = Math.round(deltaMs / 1000d);
        seekFeedback.setText(String.format(java.util.Locale.ROOT, "%+d S", seconds));
        seekFeedback.setVisibility(View.VISIBLE);
        feedbackHandler.removeCallbacksAndMessages(null);
        feedbackHandler.postDelayed(() -> seekFeedback.setVisibility(View.GONE), 1200);
    }

    private void togglePlaybackFromVideoTap() {
        if (!learningMode || player == null) {
            return;
        }
        if (player.isPlaying()) {
            player.pause();
        } else {
            player.play();
        }
        playerView.showController();
    }

    private String playbackPositionKey() {
        if (source != null && !source.isEmpty()) {
            return source;
        }
        final String uri = getIntent().getStringExtra(EXTRA_URI);
        return uri == null ? "" : uri;
    }

    private void savePlaybackPosition() {
        final long duration = player == null ? 0 : player.getDuration();
        final long position = player == null ? playbackPosition : player.getCurrentPosition();
        final android.content.SharedPreferences.Editor editor = getSharedPreferences(
                PLAYBACK_POSITION_PREFERENCES, MODE_PRIVATE).edit();
        if (duration > 0 && position >= duration - 5000) {
            editor.remove(playbackPositionKey());
        } else {
            editor.putLong(playbackPositionKey(), Math.max(0, position));
        }
        editor.apply();
    }

    @Override
    protected void onStop() {
        feedbackHandler.removeCallbacksAndMessages(null);
        if (player != null) {
            playbackPosition = player.getCurrentPosition();
            savePlaybackPosition();
            player.release();
            player = null;
        }
        super.onStop();
    }

    @Override
    protected void onSaveInstanceState(@NonNull final Bundle outState) {
        outState.putLong(STATE_POSITION, playbackPosition);
        super.onSaveInstanceState(outState);
    }
}
