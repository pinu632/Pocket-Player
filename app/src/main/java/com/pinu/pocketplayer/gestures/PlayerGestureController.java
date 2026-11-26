package com.pinu.pocketplayer.gestures;

import android.app.Activity;
import android.content.Context;
import android.media.AudioManager;
import android.provider.Settings;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;
import java.util.Locale;

/** Locks each swipe to one axis; brightness only affects this player's window. */
public final class PlayerGestureController {
    private final Activity activity;
    private final View player;
    private final TextView feedback;
    private final View panel;
    private final android.widget.ImageView icon;
    private final android.widget.SeekBar levelBar;
    private final AudioManager audio;
    private int axis; // 0 undecided, 1 horizontal, 2 vertical
    private boolean brightness;
    private float startBrightness;
    private int startVolume;
    private final Runnable hideFeedback;

    public PlayerGestureController(Activity activity, View player, TextView feedback) {
        this.activity = activity;
        this.player = player;
        this.feedback = feedback;
        audio = (AudioManager) activity.getSystemService(Context.AUDIO_SERVICE);
        panel = player.findViewById(com.pinu.pocketplayer.R.id.gestureFeedbackPanel);
        icon = player.findViewById(com.pinu.pocketplayer.R.id.gestureFeedbackIcon);
        levelBar = player.findViewById(com.pinu.pocketplayer.R.id.gestureLevel);
        // Feedback follows the screen swipe without intercepting it.
        levelBar.setEnabled(false);
        levelBar.setAlpha(1f);
        hideFeedback = () -> panel.setVisibility(View.GONE);
    }

    public void begin(float rawX) {
        axis = 0;
        int[] location = new int[2];
        player.getLocationOnScreen(location);
        brightness = rawX - location[0] < player.getWidth() / 2f;
        startBrightness = activity.getWindow().getAttributes().screenBrightness;
        if (startBrightness < 0) {
            startBrightness = Settings.System.getInt(activity.getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS, 128) / 255f;
        }
        startVolume = audio == null ? 0 : audio.getStreamVolume(AudioManager.STREAM_MUSIC);
    }

    /** Returns true when this swipe belongs to brightness/volume, not seeking. */
    public boolean scroll(float dx, float dy) {
        if (axis == 0) axis = Math.abs(dy) > Math.abs(dx) ? 2 : 1;
        if (axis != 2) return false;
        // Moving upward increases the level; 70% of screen height covers the range.
        float change = -dy / Math.max(1f, player.getHeight() * 0.7f);
        if (brightness) {
            float level = Math.max(0.01f, Math.min(1f, startBrightness + change));
            WindowManager.LayoutParams params = activity.getWindow().getAttributes();
            params.screenBrightness = level;
            activity.getWindow().setAttributes(params);
            show("Brightness", Math.round(level * 100));
        } else if (audio != null) {
            int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int min = android.os.Build.VERSION.SDK_INT >= 28
                    ? audio.getStreamMinVolume(AudioManager.STREAM_MUSIC) : 0;
            int level = Math.max(min, Math.min(max, Math.round(startVolume + change * (max - min))));
            try {
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0);
                int actual = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
                show("Volume", max > 0 ? Math.round(actual * 100f / max) : 0);
            } catch (SecurityException ignored) {
                show("Volume", max > 0 ? Math.round(startVolume * 100f / max) : 0);
                feedback.setText("Volume restricted");
            }
        }
        return true;
    }

    private void show(String label, int percent) {
        feedback.removeCallbacks(hideFeedback);
        feedback.setText(String.format(Locale.getDefault(), "%d%%", percent));
        feedback.setContentDescription(label + " " + percent + "%");
        android.widget.FrameLayout.LayoutParams params =
                (android.widget.FrameLayout.LayoutParams) panel.getLayoutParams();
        params.gravity = android.view.Gravity.CENTER_VERTICAL
                | (brightness ? android.view.Gravity.LEFT : android.view.Gravity.RIGHT);
        androidx.core.view.WindowInsetsCompat insets =
                androidx.core.view.ViewCompat.getRootWindowInsets(player);
        androidx.core.graphics.Insets safe = insets == null ? androidx.core.graphics.Insets.NONE
                : insets.getInsetsIgnoringVisibility(
                        androidx.core.view.WindowInsetsCompat.Type.displayCutout()
                                | androidx.core.view.WindowInsetsCompat.Type.systemBars());
        int margin = Math.round(24 * activity.getResources().getDisplayMetrics().density);
        params.leftMargin = margin + safe.left;
        params.rightMargin = margin + safe.right;
        panel.setLayoutParams(params);
        int drawable = brightness ? com.pinu.pocketplayer.R.drawable.ic_brightness
                : percent == 0 ? com.pinu.pocketplayer.R.drawable.ic_volume_mute
                : percent <= 50 ? com.pinu.pocketplayer.R.drawable.ic_volume_low
                : com.pinu.pocketplayer.R.drawable.ic_volume_high;
        icon.setImageResource(drawable);
        icon.setImageTintList(android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE));
        levelBar.setProgress(percent);
        panel.setVisibility(View.VISIBLE);
    }

    public void end() {
        axis = 0;
        feedback.removeCallbacks(hideFeedback);
        feedback.postDelayed(hideFeedback, 700);
    }

    public void stop() {
        axis = 0;
        feedback.removeCallbacks(hideFeedback);
        panel.setVisibility(View.GONE);
    }
}
