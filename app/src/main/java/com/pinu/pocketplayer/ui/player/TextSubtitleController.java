package com.pinu.pocketplayer.ui.player;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.widget.TextView;
import androidx.core.text.HtmlCompat;
import com.pinu.pocketplayer.media.FfmpegMediaExtractor;
import com.pinu.pocketplayer.media.subtitle.SubtitleTimeline;
import com.pinu.pocketplayer.model.SubtitleTrackInfo;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.LongSupplier;

/** Owns a dedicated subtitle extractor; audio/video decoding never waits for it. */
public final class TextSubtitleController {
    public interface Listener {
        void onLoaded(int cueCount);
        void onError();
    }

    private final Context context;
    private final TextView overlay;
    private final LongSupplier positionMs;
    private final Listener listener;
    private final ExecutorService reader = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile int generation;
    private boolean closed;
    private boolean started;
    private Future<?> pending;
    private SubtitleTimeline timeline;
    private String displayed = "";

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!started || closed) return;
            render();
            main.postDelayed(this, 50);
        }
    };

    public TextSubtitleController(Context context, TextView overlay,
            LongSupplier positionMs, Listener listener) {
        this.context = context.getApplicationContext();
        this.overlay = overlay;
        this.positionMs = positionMs;
        this.listener = listener;
    }

    public static boolean supports(SubtitleTrackInfo track) {
        return !track.isBitmap && ("subrip".equals(track.codec)
                || "text".equals(track.codec) || "webvtt".equals(track.codec));
    }

    /** Must be called on the main thread. null turns subtitles off. */
    public void select(Uri uri, SubtitleTrackInfo track) {
        clear();
        if (closed || track == null) return;
        if (!supports(track)) {
            listener.onError();
            return;
        }
        int token = generation;
        pending = reader.submit(() -> {
            FfmpegMediaExtractor extractor = new FfmpegMediaExtractor();
            try {
                extractor.setSubtitleDataSource(context, uri);
                extractor.selectSubtitleTrack(track.nativeStreamIndex);
                ByteBuffer buffer = ByteBuffer.allocateDirect(2 * 1024 * 1024);
                ArrayList<SubtitleTimeline.Cue> cues = new ArrayList<>();
                int totalBytes = 0;
                while (token == generation && !Thread.currentThread().isInterrupted()) {
                    buffer.clear();
                    int size = extractor.readSampleData(buffer, 0);
                    if (size < 0) break;
                    totalBytes += size;
                    if (totalBytes > 16 * 1024 * 1024 || cues.size() >= 100000) {
                        throw new IllegalStateException("Subtitle track exceeds text cue limits");
                    }
                    byte[] bytes = new byte[size];
                    buffer.position(0);
                    buffer.get(bytes);
                    long start = extractor.getSampleTime();
                    long duration = extractor.getSampleDurationUs();
                    if (start >= 0) {
                        cues.add(new SubtitleTimeline.Cue(start,
                                duration > 0 ? start + duration : start,
                                SubtitleTimeline.decodeUtf8(bytes)));
                    }
                    if (!extractor.advance()) break;
                }
                if (token != generation || Thread.currentThread().isInterrupted()) return;
                SubtitleTimeline loaded = new SubtitleTimeline(cues);
                main.post(() -> {
                    if (closed || token != generation) return;
                    timeline = loaded;
                    if (started) render();
                    Log.d("SubtitleRender", "Loaded " + cues.size() + " text cues");
                    listener.onLoaded(cues.size());
                });
            } catch (Exception e) {
                if (token != generation || Thread.currentThread().isInterrupted()) return;
                Log.e("SubtitleRender", "Cannot load subtitle track", e);
                main.post(() -> {
                    if (!closed && token == generation) listener.onError();
                });
            } finally {
                extractor.release();
            }
        });
    }

    private void render() {
        long position = positionMs.getAsLong();
        String text = timeline == null || position < 0 ? "" : timeline.textAt(position * 1000L);
        if (!text.equals(displayed)) {
            displayed = text;
            overlay.setText(HtmlCompat.fromHtml(text.replace("\n", "<br>"),
                    HtmlCompat.FROM_HTML_MODE_LEGACY));
        }
        overlay.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    public void clear() {
        generation++;
        if (pending != null) pending.cancel(true);
        timeline = null;
        displayed = "";
        overlay.setText("");
        overlay.setVisibility(View.GONE);
    }

    public void start() {
        if (closed || started) return;
        started = true;
        main.post(tick);
    }

    public void stop() {
        started = false;
        main.removeCallbacks(tick);
        overlay.setVisibility(View.GONE);
    }

    public void close() {
        closed = true;
        stop();
        clear();
        reader.shutdownNow();
        main.removeCallbacksAndMessages(null);
    }
}
