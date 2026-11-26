package com.pinu.pocketplayer.ui.folders;

import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.format.Formatter;
import android.util.LruCache;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.pinu.pocketplayer.R;
import com.pinu.pocketplayer.data.ThumbnailDiskCache;
import com.pinu.pocketplayer.model.VideoItem;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public class VideoAdapter extends RecyclerView.Adapter<VideoAdapter.VideoHolder> {
    public interface OnVideoClickListener {
        void onVideoClick(VideoItem video);
    }

    private final OnVideoClickListener clickListener;
    private final List<VideoItem> videos = new ArrayList<>();
    private final Context context;
    private final ThumbnailDiskCache diskCache;
    private final ExecutorService thumbnails = Executors.newFixedThreadPool(4);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(32 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };
    private volatile boolean closed;
    private String lastWatchedUri;
    private int lastWatchedAccent;

    public VideoAdapter(Context context, OnVideoClickListener clickListener) {
        this.clickListener = clickListener;
        this.context = context.getApplicationContext();
        diskCache = new ThumbnailDiskCache(this.context);
    }

    public void setLastWatched(String uri, int accent) {
        String previous = lastWatchedUri;
        lastWatchedUri = uri;
        lastWatchedAccent = accent;
        for (int i = 0; i < videos.size(); i++) {
            String path = videos.get(i).getPath();
            if (path.equals(previous) || path.equals(uri)) notifyItemChanged(i);
        }
    }

    public void setVideos(List<VideoItem> items) {
        videos.clear();
        videos.addAll(items);
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public VideoHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new VideoHolder(LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_video, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull VideoHolder holder, int position) {
        if (holder.request != null) holder.request.cancel(true);
        VideoItem video = videos.get(position);
        holder.itemView.setOnClickListener(view -> clickListener.onVideoClick(video));
        holder.title.setText(video.getTitle());
        holder.title.setTextColor(video.getPath().equals(lastWatchedUri)
                ? android.content.res.ColorStateList.valueOf(lastWatchedAccent) : holder.defaultTitleColors);
        holder.duration.setText(formatDuration(video.getDuration()));
        holder.size.setText(Formatter.formatFileSize(context, Math.max(0, video.getSize())));
        holder.thumbnail.setImageDrawable(null);
        Object token = new Object();
        holder.token = token;
        String path = video.getPath();
        String cacheKey = "v1-320x180-quarter|" + path
                + "|" + video.getSize() + "|" + video.getDuration();
        Bitmap cached = cache.get(cacheKey);
        if (cached != null) {
            holder.thumbnail.setImageBitmap(cached);
            return;
        }
        if (closed) return;
        holder.request = thumbnails.submit(() -> {
            Bitmap loaded = diskCache.get(cacheKey);
            if (closed || Thread.currentThread().isInterrupted()) return;
            if (loaded == null) {
                loaded = loadThumbnail(Uri.parse(path), video.getDuration());
                if (loaded != null && !closed && !Thread.currentThread().isInterrupted()) {
                    diskCache.put(cacheKey, loaded);
                }
            }
            final Bitmap bitmap = loaded;
            if (bitmap == null || closed || Thread.currentThread().isInterrupted()) return;
            main.post(() -> {
                if (closed) return;
                cache.put(cacheKey, bitmap);
                if (holder.token == token) {
                    holder.thumbnail.setImageBitmap(bitmap);
                }
            });
        });
    }

    private Bitmap loadThumbnail(Uri uri, long duration) {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(context, uri);
            // MediaStore duration is milliseconds; frame timestamps are microseconds.
            long frameTimeUs = duration > 0 ? (duration / 4) * 1000L : -1L;
            Bitmap frame = extractFrame(retriever, frameTimeUs);
            if (frame != null) {
                Log.d(
                        "THUMB",
                        "Size="
                                + frame.getWidth()
                                + "x"
                                + frame.getHeight()
                );
            }
            if (frame == null && frameTimeUs != -1L
                    && !Thread.currentThread().isInterrupted()) {
                // Some codecs cannot retrieve a frame at the requested timestamp.
                frame = extractFrame(retriever, -1L);
            }
            if (frame == null) return null;

            // Preserve the aspect ratio; the ImageView handles center cropping.
            float scale = Math.min(1f,
                    Math.min(320f / frame.getWidth(), 180f / frame.getHeight()));
            if (scale == 1f) return frame;
            Bitmap scaled = Bitmap.createScaledBitmap(frame,
                    Math.max(1, Math.round(frame.getWidth() * scale)),
                    Math.max(1, Math.round(frame.getHeight() * scale)), true);
            if (scaled != frame) frame.recycle();
            return scaled;
        } catch (Exception e) {
            Log.w("VideoAdapter", "Could not load thumbnail: " + uri, e);
            return null;
        } finally {
            try {
                retriever.release();
            } catch (Exception e) {
                Log.w("VideoAdapter", "Could not release thumbnail retriever", e);
            }
        }
    }

    private Bitmap extractFrame(MediaMetadataRetriever retriever, long timeUs) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            return retriever.getScaledFrameAtTime(timeUs,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 640, 360);
        }
        return retriever.getFrameAtTime(timeUs,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
    }

    private static String formatDuration(long milliseconds) {
        long seconds = Math.max(0, milliseconds) / 1000;
        if (seconds >= 3600) {
            return String.format(Locale.getDefault(), "%d:%02d:%02d",
                    seconds / 3600, seconds / 60 % 60, seconds % 60);
        }
        return String.format(Locale.getDefault(), "%d:%02d", seconds / 60, seconds % 60);
    }

    @Override
    public void onViewRecycled(@NonNull VideoHolder holder) {
        holder.token = null;
        if (holder.request != null) holder.request.cancel(true);
        holder.thumbnail.setImageDrawable(null);
        super.onViewRecycled(holder);
    }

    @Override
    public int getItemCount() {
        return videos.size();
    }

    public void close() {
        closed = true;
        thumbnails.shutdownNow();
        main.removeCallbacksAndMessages(null);
        cache.evictAll();
    }

    static class VideoHolder extends RecyclerView.ViewHolder {
        final ImageView thumbnail;
        final TextView title;
        final android.content.res.ColorStateList defaultTitleColors;
        final TextView duration;
        final TextView size;
        Object token;
        Future<?> request;

        VideoHolder(View view) {
            super(view);
            thumbnail = view.findViewById(R.id.videoThumbnail);
            title = view.findViewById(R.id.videoTitle);
            defaultTitleColors = title.getTextColors();
            duration = view.findViewById(R.id.videoDuration);
            size = view.findViewById(R.id.videoSize);
        }
    }
}
