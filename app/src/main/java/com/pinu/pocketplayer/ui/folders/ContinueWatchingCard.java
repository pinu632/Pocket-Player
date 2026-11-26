package com.pinu.pocketplayer.ui.folders;

import android.content.Intent;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.view.View;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.pinu.pocketplayer.R;
import com.pinu.pocketplayer.data.PlaybackHistoryRepository;
import com.pinu.pocketplayer.ui.player.PlayerActivity;

import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

final class ContinueWatchingCard {
    private final AppCompatActivity activity;
    private final View card;
    private final PlaybackHistoryRepository history;
    private final ExecutorService images = Executors.newSingleThreadExecutor();
    private Future<?> request;
    private int generation;
    private boolean closed;
    private ImageView glassBackdrop;

    ContinueWatchingCard(AppCompatActivity activity) {
        this.activity = activity;
        card = activity.findViewById(R.id.continueWatchingCard);
        history = PlaybackHistoryRepository.getInstance(activity);
    }

    void refresh() {
        int token = ++generation;
        if (request != null) request.cancel(true);
        card.setVisibility(View.GONE);
        String user = history.getActiveUserId();
        int accent = com.pinu.pocketplayer.ui.profiles.ProfileAppearance.color(
                com.pinu.pocketplayer.ui.profiles.ProfileAppearance.avatar(activity, user));
        com.google.android.material.card.MaterialCardView surface =
                (com.google.android.material.card.MaterialCardView) card;
        surface.setCardBackgroundColor(0x88101014);
        surface.setStrokeColor(androidx.core.graphics.ColorUtils.setAlphaComponent(accent, 100));
        ProgressBar accentProgress = card.findViewById(R.id.continueProgress);
        // Build per-view layers explicitly: theme/resource tints must not retain the blue fill.
        android.graphics.drawable.GradientDrawable track = new android.graphics.drawable.GradientDrawable();
        track.setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(accent, 45));
        android.graphics.drawable.GradientDrawable fill = new android.graphics.drawable.GradientDrawable();
        fill.setColor(accent);
        android.graphics.drawable.ClipDrawable clippedFill = new android.graphics.drawable.ClipDrawable(
                fill, android.view.Gravity.LEFT, android.graphics.drawable.ClipDrawable.HORIZONTAL);
        android.graphics.drawable.LayerDrawable layers = new android.graphics.drawable.LayerDrawable(
                new android.graphics.drawable.Drawable[]{track, clippedFill});
        layers.setId(0, android.R.id.background);
        layers.setId(1, android.R.id.progress);
        accentProgress.setProgressTintList(null);
        accentProgress.setProgressBackgroundTintList(null);
        accentProgress.setProgressDrawable(layers);
        ((TextView) card.findViewById(R.id.continueLabel)).setTextColor(
                androidx.core.graphics.ColorUtils.blendARGB(accent, android.graphics.Color.WHITE, 0.25f));
        history.getLastPlayed(user, item -> {
            if (!valid(token, user) || item == null) return;
            TextView title = card.findViewById(R.id.continueTitle);
            TextView time = card.findViewById(R.id.continueTime);
            ProgressBar progress = card.findViewById(R.id.continueProgress);
            ImageView thumbnail = card.findViewById(R.id.continueThumbnail);
            long duration = Math.max(0, item.durationMs);
            long position = Math.max(0, Math.min(item.positionMs, duration));
            int fraction = duration > 0 ? (int) (position * 1000L / duration) : 0;
            title.setText(item.title);
            time.setText(activity.getString(R.string.continue_watching_time,
                    format(position), format(duration), fraction / 10));
            progress.setProgress(fraction);
            thumbnail.setImageDrawable(null);
            card.setOnClickListener(view -> {
                if (!user.equals(history.getActiveUserId())) return;
                Intent intent = new Intent(activity, PlayerActivity.class);
                intent.setData(Uri.parse(item.videoUri));
                intent.putExtra(PlayerActivity.EXTRA_VIDEO_TITLE, item.title);
                activity.startActivity(intent);
            });
            request = images.submit(() -> {
                Uri uri = Uri.parse(item.videoUri);
                // Hide stale entries when their video was deleted or permission was revoked.
                try (android.content.res.AssetFileDescriptor descriptor =
                             activity.getContentResolver().openAssetFileDescriptor(uri, "r")) {
                    if (descriptor == null) return;
                } catch (Exception e) {
                    return;
                }
                Bitmap image = thumbnail(uri, position, duration);
                activity.runOnUiThread(() -> {
                    if (!valid(token, user)) return;
                    thumbnail.setImageBitmap(image);
                    card.setVisibility(View.VISIBLE);
                    card.post(() -> { if (valid(token, user)) updateGlassBackdrop(); });
                });
            });
        });
    }

    /** Blur only the captured backdrop, keeping text, thumbnail and progress sharp. */
    private void updateGlassBackdrop() {
        if (Build.VERSION.SDK_INT < 31 || card.getWidth() == 0 || card.getHeight() == 0) return;
        View root = card.getRootView();
        int[] origin = new int[2];
        int[] position = new int[2];
        root.getLocationInWindow(origin);
        card.getLocationInWindow(position);
        Bitmap backdrop = Bitmap.createBitmap(card.getWidth(), card.getHeight(), Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas = new android.graphics.Canvas(backdrop);
        canvas.translate(origin[0] - position[0], origin[1] - position[1]);
        float alpha = card.getAlpha();
        card.setAlpha(0f);
        try {
            root.draw(canvas);
        } finally {
            card.setAlpha(alpha);
        }
        if (glassBackdrop == null) {
            glassBackdrop = new ImageView(activity);
            glassBackdrop.setScaleType(ImageView.ScaleType.FIT_XY);
            glassBackdrop.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            glassBackdrop.setAlpha(0.65f);
            ((android.view.ViewGroup) card).addView(glassBackdrop, 0,
                    new android.widget.FrameLayout.LayoutParams(-1, -1));
        }
        glassBackdrop.setImageBitmap(backdrop);
        float radius = 12 * activity.getResources().getDisplayMetrics().density;
        glassBackdrop.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(
                radius, radius, android.graphics.Shader.TileMode.CLAMP));
    }

    private boolean valid(int token, String user) {
        return !closed && token == generation && !activity.isFinishing()
                && !activity.isDestroyed() && user.equals(history.getActiveUserId());
    }

    private Bitmap thumbnail(Uri uri, long positionMs, long durationMs) {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(activity, uri);
            long targetMs = Math.max(0L, positionMs);
            if (durationMs > 0) targetMs = Math.min(targetMs, Math.max(0L, durationMs - 1L));
            // Frame timestamps are microseconds; saved playback positions are milliseconds.
            Bitmap frame = frameAt(retriever, targetMs * 1000L,
                    MediaMetadataRetriever.OPTION_CLOSEST);
            if (frame == null && !Thread.currentThread().isInterrupted()) {
                frame = frameAt(retriever, targetMs * 1000L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            }
            if (frame == null) return null;
            float scale = Math.min(1f, Math.min(208f / frame.getWidth(), 128f / frame.getHeight()));
            Bitmap result = Bitmap.createScaledBitmap(frame,
                    Math.max(1, Math.round(frame.getWidth() * scale)),
                    Math.max(1, Math.round(frame.getHeight() * scale)), true);
            if (result != frame) frame.recycle();
            return result;
        } catch (Exception e) {
            android.util.Log.w("ContinueWatching", "Could not extract thumbnail at " + positionMs + " ms", e);
            return null;
        } finally {
            try { retriever.release(); } catch (Exception ignored) {}
        }
    }

    private Bitmap frameAt(MediaMetadataRetriever retriever, long timeUs, int option) {
        try {
            if (Build.VERSION.SDK_INT >= 27) {
                return retriever.getScaledFrameAtTime(timeUs, option, 208, 128);
            }
            return retriever.getFrameAtTime(timeUs, option);
        } catch (RuntimeException e) {
            android.util.Log.w("ContinueWatching", "Frame extraction failed at " + timeUs + " us", e);
            return null;
        }
    }

    private static String format(long ms) {
        long seconds = ms / 1000;
        return seconds >= 3600
                ? String.format(Locale.getDefault(), "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
                : String.format(Locale.getDefault(), "%d:%02d", seconds / 60, seconds % 60);
    }

    void stop() {
        generation++;
        if (request != null) request.cancel(true);
    }

    void close() {
        closed = true;
        stop();
        images.shutdownNow();
    }
}
