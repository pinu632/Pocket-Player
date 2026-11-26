package com.pinu.pocketplayer.media;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.media.MediaFormat;
import android.net.Uri;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.List;
import java.util.Arrays;
import java.util.Collections;
import com.pinu.pocketplayer.model.SubtitleTrackInfo;

/**
 * MediaCodec-compatible packets from FFmpeg. Android's extractor is used only
 * once for codec configuration metadata; all sample reads and seeks are native.
 * An instance belongs to one decoder thread.
 */
@androidx.annotation.Keep
public final class FfmpegMediaExtractor {
    public static final int SEEK_TO_PREVIOUS_SYNC = 0;
    public static final int SEEK_TO_NEXT_SYNC = 1;
    public static final int SEEK_TO_CLOSEST_SYNC = 2;
    static { System.loadLibrary("pocket_demux"); }

    private MediaFormat[] formats;
    private int[] nativeTracks;
    private long handle;

    public synchronized void setDataSource(Context context, Uri uri, Map<String, String> headers)
            throws IOException {
        if (handle != 0) throw new IllegalStateException("Already open");
        android.media.MediaExtractor metadata = new android.media.MediaExtractor();
        try {
            metadata.setDataSource(context, uri, headers);
            formats = new MediaFormat[metadata.getTrackCount()];
            for (int i = 0; i < formats.length; i++) formats[i] = metadata.getTrackFormat(i);
        } finally {
            metadata.release();
        }
        openNative(context, uri);
        android.util.Log.i("PocketPlayer", "Demux backend: FFmpeg 8.0.3");
        try {
            nativeTracks = new int[formats.length];
            for (int i = 0; i < formats.length; i++) {
                String mime = formats[i].getString(MediaFormat.KEY_MIME);
                int ordinal = 0;
                for (int j = 0; j < i; j++) {
                    if (mime != null && mime.equals(formats[j].getString(MediaFormat.KEY_MIME))) ordinal++;
                }
                nativeTracks[i] = nativeFindTrack(handle, mime, ordinal);
            }
        } catch (RuntimeException e) {
            release();
            throw e;
        }
    }

    private void openNative(Context context, Uri uri) throws IOException {
        try (AssetFileDescriptor descriptor =
                     context.getContentResolver().openAssetFileDescriptor(uri, "r")) {
            if (descriptor == null) throw new IOException("Cannot open video URI");
            handle = nativeOpen(descriptor.getParcelFileDescriptor().getFd(),
                    descriptor.getStartOffset(), descriptor.getLength());
        }
        if (handle == 0) throw new IOException("Native extractor did not open");
    }

    /** Enumerates embedded subtitle streams without consulting Android's extractor. Run off the UI thread. */
    public static List<SubtitleTrackInfo> probeSubtitleTracks(Context context, Uri uri) throws IOException {
        FfmpegMediaExtractor extractor = new FfmpegMediaExtractor();
        try {
            extractor.setSubtitleDataSource(context, uri);
            return extractor.getSubtitleTracks();
        } finally {
            extractor.release();
        }
    }

    /** Opens a subtitle reader without Android metadata probing. Run off the UI thread. */
    public synchronized void setSubtitleDataSource(Context context, Uri uri) throws IOException {
        if (handle != 0) throw new IllegalStateException("Already open");
        formats = new MediaFormat[0];
        nativeTracks = new int[0];
        openNative(context, uri);
    }

    public synchronized List<SubtitleTrackInfo> getSubtitleTracks() {
        checkOpen();
        List<SubtitleTrackInfo> tracks =
                Collections.unmodifiableList(Arrays.asList(nativeGetSubtitleTracks(handle)));
        android.util.Log.d("SubtitleTracks", tracks.isEmpty()
                ? "Native discovery finished: no embedded subtitles found"
                : "Native discovery finished: " + tracks.size() + " subtitle tracks found");
        return tracks;
    }

    /** Use a separate extractor instance; selecting a subtitle replaces its current audio/video selection. */
    public synchronized void selectSubtitleTrack(int nativeStreamIndex) {
        checkOpen();
        nativeSelectSubtitle(handle, nativeStreamIndex);
    }

    public synchronized long getSampleDurationUs() {
        checkOpen();
        return nativeDuration(handle);
    }

    public synchronized int getTrackCount() { return formats.length; }
    public synchronized MediaFormat getTrackFormat(int index) { return formats[index]; }

    public synchronized void selectTrack(int index) {
        checkOpen();
        if (nativeTracks[index] < 0) {
            throw new IllegalArgumentException("Unsupported FFmpeg track: " + formats[index]);
        }
        nativeSelect(handle, nativeTracks[index]);
    }

    public synchronized void unselectTrack(int index) {
        checkOpen();
        nativeSelect(handle, -1);
    }

    public synchronized int readSampleData(ByteBuffer target, int offset) {
        checkOpen();
        if (!target.isDirect()) throw new IllegalArgumentException("Direct buffer required");
        return nativeRead(handle, target, offset);
    }

    public synchronized long getSampleTime() {
        checkOpen();
        return nativeTime(handle);
    }

    public synchronized boolean advance() {
        checkOpen();
        return nativeAdvance(handle);
    }

    public synchronized void seekTo(long timeUs, int mode) {
        checkOpen();
        nativeSeek(handle, Math.max(0, timeUs), mode);
    }

    public synchronized void release() {
        if (handle != 0) {
            nativeClose(handle);
            handle = 0;
        }
    }

    private void checkOpen() {
        if (handle == 0) throw new IllegalStateException("Extractor is closed");
    }

    private static native long nativeOpen(int fd, long offset, long length) throws IOException;
    private static native int nativeFindTrack(long handle, String mime, int ordinal);
    private static native void nativeSelect(long handle, int index);
    private static native SubtitleTrackInfo[] nativeGetSubtitleTracks(long handle);
    private static native void nativeSelectSubtitle(long handle, int nativeStreamIndex);
    private static native long nativeDuration(long handle);
    private static native int nativeRead(long handle, ByteBuffer target, int offset);
    private static native long nativeTime(long handle);
    private static native boolean nativeAdvance(long handle);
    private static native void nativeSeek(long handle, long timeUs, int mode);
    private static native void nativeClose(long handle);
}
