package com.pinu.pocketplayer.ui.player;

import com.pinu.pocketplayer.R;

import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.content.res.Configuration;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.SeekBar;
import java.util.Locale;
import android.util.Log;
import android.view.SurfaceHolder;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import androidx.core.graphics.Insets;
import android.view.SurfaceView;
import android.view.WindowManager;
import android.widget.Toast;
import android.widget.TextView;
import android.widget.ImageButton;
import android.app.Dialog;
import android.view.Window;
import android.widget.RadioGroup;
import android.widget.RadioButton;
import android.content.res.ColorStateList;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.view.ViewGroup;
import android.view.Gravity;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.pinu.pocketplayer.media.VideoPlaybackEngine;
import com.pinu.pocketplayer.model.AudioTrackInfo;
import com.pinu.pocketplayer.model.SubtitleTrackInfo;
import com.pinu.pocketplayer.model.PlaybackHistory;
import com.pinu.pocketplayer.data.PlaybackHistoryRepository;
import android.os.SystemClock;
import java.util.List;

public class PlayerActivity extends AppCompatActivity {

    public static final String EXTRA_VIDEO_TITLE = "video_title";
    private static final String TAG = "PocketPlayer";

    private Uri videoUri;
    private PlaybackHistoryRepository historyRepository;
    private String activeUserId;
    private String videoTitle = "";
    private long lastHistorySave;
    private long resumePositionMs;

    private void savePlaybackHistory() {
        if (historyRepository == null || playbackEngine == null || changingVideo) return;
        long duration = playbackEngine.getDurationMs();
        if (duration <= 0) return;
        long position = Math.max(0, Math.min(duration, playbackEngine.getCurrentPositionMs()));
        resumePositionMs = position;
        boolean completed = duration - position <= Math.min(2000L, duration / 50L);
        historyRepository.save(new PlaybackHistory(activeUserId,
                videoUri.toString(), videoTitle, position, duration,
                System.currentTimeMillis(), completed));
        lastHistorySave = SystemClock.elapsedRealtime();
    }

    @Override
    protected void onPause() {
        savePlaybackHistory();
        super.onPause();
    }
    private SurfaceView videoView;
    private VideoPlaybackEngine playbackEngine;
    private ImageButton playPauseButton;
    private boolean playbackPaused;
    private Dialog audioTrackSheet;
    private TextSubtitleController subtitleController;
    private TextView subtitleOverlay;
    private int selectedSubtitleIndex = -2; // -2 chooses a supported default; -1 means Off.
    private boolean subtitleInitialized;
    private TextView currentTime;
    private TextView totalTime;
    private SeekBar videoProgress;
    private boolean isUserSeeking = false;
    private boolean resumeAfterScrub;
    private long lastPreviewSeekMs;
    private com.pinu.pocketplayer.gestures.PlayerGestureController gestureController;
    private boolean isGestureSeeking;
    private boolean isDoubleTapGesture;
    private long gestureStartPositionMs;
    private long gestureTargetMs;
    private final Handler progressHandler = new Handler(Looper.getMainLooper());
    private final Runnable progressUpdate = new Runnable() {
        @Override
        public void run() {
            initializeSubtitles();
            long duration = playbackEngine == null ? 0 : playbackEngine.getDurationMs();
            long position = playbackEngine == null ? 0 : playbackEngine.getCurrentPositionMs();
            if (duration > 0) position = Math.min(position, duration);
            totalTime.setText(formatTime(duration));
            if (!isUserSeeking) {
                currentTime.setText(formatTime(position));
                videoProgress.setProgress(duration > 0 ? (int) (position * 1000L / duration) : 0);
            }
            if (SystemClock.elapsedRealtime() - lastHistorySave >= 5000L) {
                savePlaybackHistory();
            }
            progressHandler.postDelayed(this, 250);
        }
    };

    private void setupSeekBar() {
        videoProgress.setMax(1000);
        videoProgress.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser || playbackEngine == null) return;
                long duration = playbackEngine.getDurationMs();
                long targetMs = duration * progress / seekBar.getMax();
                currentTime.setText(formatTime(targetMs));
                if (isUserSeeking) {
                    long now = SystemClock.elapsedRealtime();
                    if (now - lastPreviewSeekMs >= 150L) {
                        playbackEngine.seekTo(targetMs, false);
                        lastPreviewSeekMs = now;
                    }
                } else {
                    playbackEngine.seekTo(targetMs, true);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                isUserSeeking = true;
                lastPreviewSeekMs = 0;
                resumeAfterScrub = playbackEngine != null && !playbackEngine.isPaused();
                if (playbackEngine != null) playbackEngine.pause();
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                if (playbackEngine != null) {
                    long duration = playbackEngine.getDurationMs();
                    long targetMs = duration * seekBar.getProgress() / seekBar.getMax();
                    playbackEngine.seekTo(targetMs, true);
                    if (resumeAfterScrub) playbackEngine.resume();
                    playbackPaused = playbackEngine.isPaused();
                    updatePlayPauseIcon();
                }
                resumeAfterScrub = false;
                isUserSeeking = false;
            }
        });
    }

    private static String formatTime(long milliseconds) {
        long seconds = Math.max(0, milliseconds) / 1000;
        return seconds >= 3600
                ? String.format(Locale.getDefault(), "%d:%02d:%02d",
                        seconds / 3600, seconds / 60 % 60, seconds % 60)
                : String.format(Locale.getDefault(), "%d:%02d", seconds / 60, seconds % 60);
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (videoUri != null) com.pinu.pocketplayer.ui.profiles.ProfileAppearance.apply(this);
        controlsTimerActive = true;
        scheduleControlsHide();
        if (videoProgress != null) progressHandler.post(progressUpdate);
        if (subtitleController != null) subtitleController.start();
    }

    @Override
    protected void onStop() {
        controlsTimerActive = false;
        controlsTouchActive = false;
        controlsHandler.removeCallbacks(hideControls);
        progressHandler.removeCallbacks(progressUpdate);
        if (subtitleController != null) subtitleController.stop();
        if (gestureController != null) gestureController.stop();
        if (audioTrackSheet != null) audioTrackSheet.dismiss();
        super.onStop();
    }

    private WindowInsetsControllerCompat bars;
    private int systemBars;
    private boolean controlsVisible = false;
    private boolean controlsTimerActive;
    private boolean controlsTouchActive;
    private final Handler controlsHandler = new Handler(Looper.getMainLooper());
    private final Runnable hideControls = () -> setControlsVisible(false);

    private void scheduleControlsHide() {
        controlsHandler.removeCallbacks(hideControls);
        if (controlsTimerActive && controlsVisible && !controlsTouchActive
                && !isUserSeeking
                && (audioTrackSheet == null || !audioTrackSheet.isShowing())) {
            controlsHandler.postDelayed(hideControls, 3000L);
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            controlsTouchActive = true;
            controlsHandler.removeCallbacks(hideControls);
        }
        boolean handled = super.dispatchTouchEvent(event);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            controlsTouchActive = false;
            scheduleControlsHide();
        }
        return handled;
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // Read the URI before registering the SurfaceView callback.
        videoUri = getIntent().getData();

        if (videoUri == null) {
            Toast.makeText(this, "No video was received", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowManager.LayoutParams params = getWindow().getAttributes();
            params.layoutInDisplayCutoutMode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                    ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(params);
        }

        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            getWindow().setNavigationBarDividerColor(Color.TRANSPARENT);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            getWindow().setStatusBarContrastEnforced(false);
            getWindow().setNavigationBarContrastEnforced(false);
        }
        setContentView(R.layout.activity_player);
        selectedSubtitleIndex = savedInstanceState == null ? -2
                : savedInstanceState.getInt("subtitle_stream", -2);
        subtitleOverlay = findViewById(R.id.subtitleOverlay);
        subtitleController = new TextSubtitleController(this, subtitleOverlay,
                () -> playbackEngine == null || changingVideo ? -1L : playbackEngine.getCurrentPositionMs(),
                new TextSubtitleController.Listener() {
                    @Override public void onLoaded(int cueCount) {
                        Log.d("SubtitleRender", "Ready: " + cueCount + " cues");
                    }
                    @Override public void onError() {
                        selectedSubtitleIndex = -1;
                        subtitleController.clear();
                        updateSubtitleIcon();
                        Toast.makeText(PlayerActivity.this, R.string.subtitles_error, Toast.LENGTH_SHORT).show();
                    }
                });
        findViewById(R.id.btnSubtitles).setOnClickListener(view -> showSubtitleTrackSheet());
        updateSubtitleIcon();
        historyRepository = PlaybackHistoryRepository.getInstance(this);
        activeUserId = savedInstanceState == null ? historyRepository.getActiveUserId()
                : savedInstanceState.getString("active_user_id", historyRepository.getActiveUserId());
        resumePositionMs = savedInstanceState == null ? 0L
                : savedInstanceState.getLong("resume_position_ms", 0L);
        java.util.ArrayList<String> playlist = getIntent().getStringArrayListExtra("playlist_paths");
        int playlistIndex = getIntent().getIntExtra("playlist_index", -1);
        View previous = findViewById(R.id.previousVideoButton);
        View next = findViewById(R.id.nextVideoButton);
        boolean validPlaylist = playlist != null && playlistIndex >= 0
                && playlistIndex < playlist.size();
        previous.setEnabled(validPlaylist && playlistIndex > 0);
        next.setEnabled(validPlaylist && playlistIndex < playlist.size() - 1);
        previous.setAlpha(previous.isEnabled() ? 1f : 0.35f);
        next.setAlpha(next.isEnabled() ? 1f : 0.35f);
        previous.setOnClickListener(view -> openPlaylistVideo(-1));
        next.setOnClickListener(view -> openPlaylistVideo(1));

        currentTime = findViewById(R.id.currentTime);
        totalTime = findViewById(R.id.totalTime);
        videoProgress = findViewById(R.id.videoProgress);
        setupSeekBar();

        playbackPaused = savedInstanceState != null
                && savedInstanceState.getBoolean("playback_paused", false);
        playPauseButton = findViewById(R.id.playPauseButton);
        updatePlayPauseIcon();
        playPauseButton.setOnClickListener(view -> {
            if (playbackEngine == null) return;
            playbackPaused = !playbackEngine.isPaused();
            if (playbackPaused) playbackEngine.pause();
            else playbackEngine.resume();
            updatePlayPauseIcon();
            savePlaybackHistory();
        });

        findViewById(R.id.btnAudioTracks).setOnClickListener(view -> {
            if (playbackEngine == null || !playbackEngine.areAudioTracksReady()) {
                Log.d("AudioTracks", "Audio track data is not ready yet");
                Toast.makeText(this, R.string.audio_tracks_loading, Toast.LENGTH_SHORT).show();
                return;
            }
            List<AudioTrackInfo> tracks = playbackEngine.getAudioTracks();
            Log.d("AudioTracks", "Audio tracks found: " + tracks.size());
            for (AudioTrackInfo track : tracks) {
                Log.d("AudioTracks", "index=" + track.trackIndex
                        + ", name=" + track.name
                        + ", language=" + track.language
                        + ", selected=" + track.selected);
            }
            showAudioTrackSheet(tracks);
        });

        TextView titleView = findViewById(R.id.playerTitle);
        String title = getIntent().getStringExtra(EXTRA_VIDEO_TITLE);
        if (title == null || title.trim().isEmpty()) {
            title = videoUri.getLastPathSegment();
        }
        videoTitle = title == null ? "" : title;
        titleView.setText(videoTitle);
        findViewById(R.id.backbutton).setOnClickListener(
                view -> getOnBackPressedDispatcher().onBackPressed());

        bars = WindowCompat.getInsetsController(
                getWindow(),
                getWindow().getDecorView()
        );

        bars.setAppearanceLightStatusBars(false);
        bars.setAppearanceLightNavigationBars(false);
        systemBars = WindowInsetsCompat.Type.systemBars();

        bars.setSystemBarsBehavior(
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        );
        videoView = findViewById(R.id.videoSurface);
        View player = findViewById(R.id.activityPlayer);
        View header = findViewById(R.id.playerHeader);
        View bottomControls = findViewById(R.id.playerBottomControls);
        int padding = header.getPaddingTop();
        ViewCompat.setOnApplyWindowInsetsListener(player, (view, insets) -> {
            Insets safe = insets.getInsetsIgnoringVisibility(
                    WindowInsetsCompat.Type.systemBars()
                            | WindowInsetsCompat.Type.displayCutout());
            int horizontalPadding = padding + Math.max(safe.left, safe.right);
            int headerSideInset = Math.max(safe.left, safe.right);
            header.setPadding(headerSideInset, padding + safe.top,
                    headerSideInset, padding);
            bottomControls.setPadding(horizontalPadding, 0,
                    horizontalPadding, padding + safe.bottom);
            positionSubtitleOverlay();
            return insets;
        });
        ViewCompat.requestApplyInsets(player);
        videoView.addOnLayoutChangeListener((view, left, top, right, bottom,
                oldLeft, oldTop, oldRight, oldBottom) -> positionSubtitleOverlay());
        bottomControls.addOnLayoutChangeListener((view, left, top, right, bottom,
                oldLeft, oldTop, oldRight, oldBottom) -> positionSubtitleOverlay());

        // Toggle requested visibility immediately instead of waiting for inset animations.
        View.OnClickListener toggleControls = view -> setControlsVisible(!controlsVisible);
        player.setOnClickListener(toggleControls);
        videoView.setOnClickListener(toggleControls);
        gestureController = new com.pinu.pocketplayer.gestures.PlayerGestureController(
                this, player, findViewById(R.id.gestureFeedback));
        GestureDetector gestures = new GestureDetector(this,
                new GestureDetector.SimpleOnGestureListener() {
                    @Override
                    public boolean onDown(MotionEvent event) {
                        isGestureSeeking = false;
                        isDoubleTapGesture = false;
                        gestureController.begin(event.getRawX());
                        gestureStartPositionMs = playbackEngine == null
                                ? 0 : playbackEngine.getCurrentPositionMs();
                        return true;
                    }

                    @Override
                    public boolean onScroll(MotionEvent start, MotionEvent current,
                                            float distanceX, float distanceY) {
                        if (start == null || isDoubleTapGesture) return false;
                        float dx = current.getRawX() - start.getRawX();
                        float dy = current.getRawY() - start.getRawY();
                        if (gestureController.scroll(dx, dy)) return true;
                        if (playbackEngine == null) return false;
                        long duration = playbackEngine.getDurationMs();
                        if (duration <= 0 || player.getWidth() <= 0) return false;
                        isGestureSeeking = true;
                        isUserSeeking = true;
                        // One screen width seeks through 10% of the video duration.
                        long deltaMs = (long) ((double) dx / player.getWidth() * duration * 0.1);
                        gestureTargetMs = Math.max(0L,
                                Math.min(duration, gestureStartPositionMs + deltaMs));
                        setControlsVisible(true);
                        currentTime.setText(formatTime(gestureTargetMs));
                        videoProgress.setProgress((int) (gestureTargetMs * 1000L / duration));
                        return true;
                    }

                    @Override
                    public boolean onSingleTapConfirmed(MotionEvent event) {
                        player.performClick();
                        return true;
                    }

                    @Override
                    public boolean onDoubleTap(MotionEvent event) {
                        isDoubleTapGesture = true;
                        if (playbackEngine == null || playbackEngine.getDurationMs() <= 0) {
                            return true;
                        }
                        int[] location = new int[2];
                        player.getLocationOnScreen(location);
                        float x = event.getRawX() - location[0];
                        playbackEngine.seekBy(x < player.getWidth() / 2f ? -10_000L : 10_000L);
                        return true;
                    }
                });
        View.OnTouchListener seekGestures = (view, event) -> {
            gestures.onTouchEvent(event);
            if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                gestureController.end();
                if (isGestureSeeking && playbackEngine != null) {
                    playbackEngine.seekTo(gestureTargetMs);
                }
                isGestureSeeking = false;
                isUserSeeking = false;
            } else if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                gestureController.stop();
                isGestureSeeking = false;
                isUserSeeking = false;
            }
            return true;
        };
        player.setOnTouchListener(seekGestures);
        videoView.setOnTouchListener(seekGestures);
        header.setOnClickListener(toggleControls);
        bottomControls.setOnClickListener(toggleControls);
        setControlsVisible(savedInstanceState != null
                && savedInstanceState.getBoolean("controls_visible", false));

        inspectVideoTracks();

        // Register exactly one SurfaceHolder callback.
        videoView.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(@NonNull SurfaceHolder holder) {
                subtitleInitialized = false;
                subtitleController.clear();
                playbackEngine = new VideoPlaybackEngine(
                        PlayerActivity.this,
                        videoUri,
                        holder.getSurface(),
                        videoView,
                        PlayerActivity.this::matchOrientationToVideo
                );

                VideoPlaybackEngine engine = playbackEngine;
                historyRepository.get(activeUserId,
                        videoUri.toString(), history -> {
                            if (isFinishing() || isDestroyed() || changingVideo
                                    || playbackEngine != engine) return;
                            long start = resumePositionMs > 0 ? resumePositionMs
                                    : history == null || history.completed ? 0L : history.positionMs;
                            if (playbackPaused) engine.pause();
                            engine.prepare(start);
                            playPauseButton.setEnabled(true);
                            updatePlayPauseIcon();
                        });
            }

            @Override
            public void surfaceChanged(
                    @NonNull SurfaceHolder holder,
                    int format,
                    int width,
                    int height
            ) {
                // The surface size can change when the device rotates.
            }

            @Override
            public void surfaceDestroyed(@NonNull SurfaceHolder holder) {
                subtitleController.clear();
                if (playbackEngine != null) {
                    savePlaybackHistory();
                    playbackEngine.stop();
                    playbackEngine = null;
                    playPauseButton.setEnabled(false);
                }
            }
        });
    }

    private void showAudioTrackSheet(List<AudioTrackInfo> tracks) {
        if (audioTrackSheet != null && audioTrackSheet.isShowing()) {
            audioTrackSheet.dismiss();
            return;
        }
        if (tracks.isEmpty()) {
            Toast.makeText(this, R.string.no_audio_tracks, Toast.LENGTH_SHORT).show();
            return;
        }
        float density = getResources().getDisplayMetrics().density;
        int spacing = Math.round(16 * density);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(spacing, spacing, spacing, spacing);
        content.setBackgroundResource(R.drawable.audio_selector_background);

        TextView heading = new TextView(this);
        heading.setText(R.string.audio_tracks_title);
        heading.setTextColor(Color.WHITE);
        heading.setTextSize(18);
        heading.setPadding(0, 0, 0, spacing / 2);
        content.addView(heading);

        ScrollView scroll = new ScrollView(this);
        RadioGroup rows = new RadioGroup(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(rows);
        content.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        for (AudioTrackInfo track : tracks) {
            RadioButton row = new RadioButton(this);
            row.setId(View.generateViewId());
            String language = track.language;
            if (language != null && !language.equalsIgnoreCase("Unknown")
                    && !language.equalsIgnoreCase("und")) {
                language = Locale.forLanguageTag(language.replace('_', '-'))
                        .getDisplayLanguage(Locale.getDefault());
            }
            row.setText(track.name + (language == null ? "" : " · " + language));
            row.setTextColor(track.selected ? Color.rgb(105, 184, 250) : Color.WHITE);
            row.setTextSize(15);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinHeight(Math.round(48 * density));
            row.setPadding(0, spacing / 2, spacing / 2, spacing / 2);
            row.setButtonTintList(new ColorStateList(
                    new int[][] { new int[] { android.R.attr.state_checked }, new int[] {} },
                    new int[] { Color.rgb(105, 184, 250), Color.LTGRAY }));
            rows.addView(row, new RadioGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            row.setChecked(track.selected);
            row.setOnClickListener(view -> {
                Log.d("AudioTracks", "Requested audio track: " + track.trackIndex);
                if (playbackEngine != null) {
                    boolean accepted = playbackEngine.selectAudioTrack(track.trackIndex);
                    Log.d("AudioTracks", "Track selection accepted: " + accepted);
                }
                audioTrackSheet.dismiss();

            });
        }
        showTrackPanel(content, spacing, density);
    }

    private void showTrackPanel(LinearLayout content, int spacing, float density) {
        audioTrackSheet = new Dialog(this, R.style.AudioTrackDialog);
        audioTrackSheet.setContentView(content);
        audioTrackSheet.setCanceledOnTouchOutside(true);
        boolean restoreControls = controlsVisible;
        setControlsVisible(false);
        audioTrackSheet.setOnDismissListener(dialog -> {
            if (bars != null && !isFinishing() && !isDestroyed()) {
                setControlsVisible(restoreControls);
            }
        });
        Window window = audioTrackSheet.getWindow();
        if (window != null) {
            window.setGravity(Gravity.RIGHT);
        }
        audioTrackSheet.show();
        if (window != null) {
            int availableWidth = findViewById(R.id.activityPlayer).getWidth();
            int width = Math.min(Math.round(320 * density), availableWidth);
            window.setLayout(width, ViewGroup.LayoutParams.MATCH_PARENT);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                window.setBackgroundBlurRadius(Math.round(12 * density));
            }
            WindowCompat.setDecorFitsSystemWindows(window, false);
            WindowInsetsControllerCompat dialogBars = WindowCompat.getInsetsController(
                    window, window.getDecorView());
            dialogBars.setAppearanceLightStatusBars(false);
            dialogBars.setAppearanceLightNavigationBars(false);
            dialogBars.setSystemBarsBehavior(
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            dialogBars.hide(WindowInsetsCompat.Type.systemBars());
            ViewCompat.setOnApplyWindowInsetsListener(content, (view, insets) -> {
                Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                        | WindowInsetsCompat.Type.displayCutout());
                view.setPadding(spacing + safe.left, spacing + safe.top,
                        spacing + safe.right, spacing + safe.bottom);
                return insets;
            });
            ViewCompat.requestApplyInsets(content);
        }
    }


    private void initializeSubtitles() {
        if (subtitleInitialized || playbackEngine == null
                || !playbackEngine.areSubtitleTracksReady() || playbackEngine.getDurationMs() <= 0) return;
        subtitleInitialized = true;
        SubtitleTrackInfo choice = null;
        for (SubtitleTrackInfo track : playbackEngine.getSubtitleTracks()) {
            if (!TextSubtitleController.supports(track)) continue;
            if (track.nativeStreamIndex == selectedSubtitleIndex
                    || (selectedSubtitleIndex == -2 && (track.isDefault || track.isForced))) {
                choice = track;
                break;
            }
        }
        selectSubtitle(choice);
    }

    private void selectSubtitle(SubtitleTrackInfo track) {
        selectedSubtitleIndex = track == null ? -1 : track.nativeStreamIndex;
        subtitleController.select(videoUri, track);
        updateSubtitleIcon();
    }

    private void updateSubtitleIcon() {
        ImageButton button = findViewById(R.id.btnSubtitles);
        button.setImageTintList(ColorStateList.valueOf(
                selectedSubtitleIndex >= 0 ? Color.rgb(105, 184, 250) : Color.rgb(184, 187, 196)));
    }

    private void showSubtitleTrackSheet() {
        if (playbackEngine == null || !playbackEngine.areSubtitleTracksReady()) {
            Toast.makeText(this, R.string.subtitles_loading, Toast.LENGTH_SHORT).show();
            return;
        }
        initializeSubtitles();
        List<SubtitleTrackInfo> tracks = playbackEngine.getSubtitleTracks();
        if (tracks.isEmpty()) {
            Toast.makeText(this, R.string.subtitles_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        if (audioTrackSheet != null && audioTrackSheet.isShowing()) return;
        float density = getResources().getDisplayMetrics().density;
        int spacing = Math.round(16 * density);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(spacing, spacing, spacing, spacing);
        content.setBackgroundResource(R.drawable.audio_selector_background);
        TextView title = new TextView(this);
        title.setText(R.string.subtitles_title);
        title.setTextSize(18);
        title.setTextColor(Color.WHITE);
        title.setPadding(0, 0, 0, spacing / 2);
        content.addView(title);
        ScrollView scroll = new ScrollView(this);
        RadioGroup rows = new RadioGroup(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(rows);
        content.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        addSubtitleChoice(rows, getString(R.string.subtitles_off),
                selectedSubtitleIndex < 0, true, () -> selectSubtitle(null));
        for (SubtitleTrackInfo track : tracks) {
            boolean supported = TextSubtitleController.supports(track);
            String language = Locale.forLanguageTag(track.language.replace('_', '-'))
                    .getDisplayLanguage(Locale.getDefault());
            String label = track.title + (language.isEmpty() ? "" : " · " + language)
                    + " (" + track.codec + ")";
            if (!supported) label += "\n" + getString(R.string.subtitles_unavailable);
            addSubtitleChoice(rows, label, selectedSubtitleIndex == track.nativeStreamIndex,
                    supported, () -> selectSubtitle(track));
        }
        showTrackPanel(content, spacing, density);
    }

    private void addSubtitleChoice(RadioGroup rows, String label, boolean selected,
                                   boolean enabled, Runnable action) {
        RadioButton row = new RadioButton(this);
        row.setId(View.generateViewId());
        row.setText(label);
        row.setTextColor(enabled ? Color.WHITE : Color.GRAY);
        row.setTextSize(15);
        int padding = Math.round(12 * getResources().getDisplayMetrics().density);
        row.setPadding(0, padding, padding, padding);
        row.setButtonTintList(ColorStateList.valueOf(Color.rgb(105, 184, 250)));
        rows.addView(row, new RadioGroup.LayoutParams(-1, -2));
        row.setChecked(selected);
        row.setEnabled(enabled);
        row.setOnClickListener(view -> {
            action.run();
            if (audioTrackSheet != null) audioTrackSheet.dismiss();
        });
    }

    private void positionSubtitleOverlay() {
        if (subtitleOverlay == null || videoView == null) return;
        View player = findViewById(R.id.activityPlayer);
        WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(player);
        Insets safe = insets == null ? Insets.NONE : insets.getInsetsIgnoringVisibility(
                WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
        float density = getResources().getDisplayMetrics().density;
        int gap = Math.round(20 * density);
        int videoGap = Math.max(0, player.getHeight() - videoView.getBottom());
        int bottom = Math.max(videoGap + gap, safe.bottom + gap);
        if (controlsVisible) {
            bottom = Math.max(bottom, findViewById(R.id.playerBottomControls).getHeight() + gap);
        }
        int side = Math.round(24 * density) + Math.max(safe.left, safe.right);
        android.widget.FrameLayout.LayoutParams params =
                (android.widget.FrameLayout.LayoutParams) subtitleOverlay.getLayoutParams();
        if (params.bottomMargin != bottom || params.leftMargin != side || params.rightMargin != side) {
            params.setMargins(side, 0, side, bottom);
            subtitleOverlay.setLayoutParams(params);
        }
    }

    private boolean changingVideo;

    private void openPlaylistVideo(int offset) {
        if (changingVideo) return;
        java.util.ArrayList<String> paths = getIntent().getStringArrayListExtra("playlist_paths");
        java.util.ArrayList<String> titles = getIntent().getStringArrayListExtra("playlist_titles");
        int index = getIntent().getIntExtra("playlist_index", -1) + offset;
        if (paths == null || index < 0 || index >= paths.size()) return;
        savePlaybackHistory();
        changingVideo = true;
        if (audioTrackSheet != null) audioTrackSheet.dismiss();
        if (playbackEngine != null) playbackEngine.stop();
        getIntent().setData(Uri.parse(paths.get(index)));
        getIntent().putExtra("playlist_index", index);
        getIntent().putExtra(EXTRA_VIDEO_TITLE,
                titles != null && index < titles.size() ? titles.get(index) : "");
        recreate();
    }

    private void updatePlayPauseIcon() {
        playPauseButton.setImageResource(playbackPaused ? R.drawable.ic_play : R.drawable.ic_pause);
        playPauseButton.setContentDescription(getString(
                playbackPaused ? R.string.play_video : R.string.pause_video));
    }

    private void setControlsVisible(boolean visible) {
        controlsVisible = visible;
        scheduleControlsHide();
        positionSubtitleOverlay();
        findViewById(R.id.playerHeader).setVisibility(visible ? View.VISIBLE : View.GONE);
        findViewById(R.id.playerBottomControls).setVisibility(visible ? View.VISIBLE : View.GONE);
        if (visible) {
            bars.show(systemBars);
        } else {
            bars.hide(systemBars);
        }
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        savePlaybackHistory();
        outState.putLong("resume_position_ms", changingVideo ? 0L : resumePositionMs);
        outState.putBoolean("controls_visible", controlsVisible);
        outState.putBoolean("playback_paused", playbackPaused);
        outState.putString("active_user_id", activeUserId);
        outState.putInt("subtitle_stream", changingVideo ? -2 : selectedSubtitleIndex);
        super.onSaveInstanceState(outState);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && bars != null) {
            setControlsVisible(controlsVisible);
        }
    }

    private void matchOrientationToVideo(int width, int height, int rotation) {
        // 90° and 270° rotation metadata swaps the displayed dimensions.
        if (rotation == 90 || rotation == 270) {
            int temp = width;
            width = height;
            height = temp;
        }

        int targetOrientation = height > width
                ? ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                : ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE;

        runOnUiThread(() -> {
            int currentOrientation =
                    getResources().getConfiguration().orientation;

            boolean alreadyPortrait =
                    targetOrientation == ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                            && currentOrientation == Configuration.ORIENTATION_PORTRAIT;

            boolean alreadyLandscape =
                    targetOrientation == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                            && currentOrientation == Configuration.ORIENTATION_LANDSCAPE;

            if (!alreadyPortrait && !alreadyLandscape) {
                setRequestedOrientation(targetOrientation);
            }
        });
    }

    @Override
    protected void onDestroy() {
        controlsHandler.removeCallbacksAndMessages(null);
        if (subtitleController != null) subtitleController.close();
        super.onDestroy();
    }

    private void inspectVideoTracks() {
        new Thread(() -> {
            MediaExtractor extractor = new MediaExtractor();

            try {
                extractor.setDataSource(
                        getApplicationContext(),
                        videoUri,
                        null
                );

                for (int i = 0; i < extractor.getTrackCount(); i++) {
                    MediaFormat format = extractor.getTrackFormat(i);
                    String mime = format.getString(MediaFormat.KEY_MIME);
                    Log.d(TAG, "Track " + i + ": " + mime);
                }
            } catch (Exception e) {
                Log.e(TAG, "Could not read video tracks", e);
            } finally {
                extractor.release();
            }
        }, "PocketPlayer-TrackInspection").start();
    }
}