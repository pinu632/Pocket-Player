package com.pinu.pocketplayer.media;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.net.Uri;
import android.util.Log;
import android.view.Gravity;
import android.view.Surface;
import android.view.SurfaceView;
import android.view.View;
import android.widget.FrameLayout;

import com.pinu.pocketplayer.model.AudioTrackInfo;
import com.pinu.pocketplayer.model.SubtitleTrackInfo;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

public class VideoPlaybackEngine {
    private static final String TAG = "PocketPlayer";

    private final Context context;
    private final Uri videoUri;
    private final Surface outputSurface;
    private final SurfaceView videoView;
    private final VideoInfoListener videoInfoListener;

    private final Object pauseLock = new Object();
    private volatile boolean paused;
    private long pausedAtNs;
    private long pausedDurationNs;
    private volatile boolean stopRequested;
    private volatile long durationMs;
    private volatile long currentPositionMs;
    // Protected by pauseLock: timestamp of the first PCM frame after a flush.
    private long audioBaseUs = -1;
    private long audioBytesWritten;
    private int audioSampleRate;
    private int audioFrameBytes;
    private boolean audioUnavailable;
    private boolean audioEnded;
    private long audioEndClockNs;
    private long audioEndPositionUs;

    private long audioPositionUs() {
        AudioTrack track = audioOutput;
        if (track == null || audioBaseUs < 0 || audioSampleRate <= 0) return -1;
        long playedFrames = Integer.toUnsignedLong(track.getPlaybackHeadPosition());
        SeekRequest applied = audioAppliedSeek;
        if (playedFrames > 0 && applied != null && seekRequest == applied && !applied.loggedAudioHead) {
            applied.loggedAudioHead = true;
            logSeek(applied, "AUDIO_HEAD_ADVANCED frames=" + playedFrames
                    + " positionMs=" + (audioBaseUs / 1000L + playedFrames * 1000L / audioSampleRate));
        }
        long positionUs = audioBaseUs + playedFrames * 1_000_000L / audioSampleRate;
        if (audioEnded && audioFrameBytes > 0
                && playedFrames >= audioBytesWritten / audioFrameBytes) {
            if (audioEndClockNs == 0) {
                audioEndClockNs = playbackClockNs();
                audioEndPositionUs = positionUs;
            }
            return audioEndPositionUs + (playbackClockNs() - audioEndClockNs) / 1000L;
        }
        return positionUs;
    }

    public long getDurationMs() { return durationMs; }
    public long getCurrentPositionMs() { return currentPositionMs; }

    public boolean isPaused() {
        return paused;
    }

    //seeking methods
    private static final class SeekRequest {

        final long positionMs;
        final boolean exact;
        private static final java.util.concurrent.atomic.AtomicLong NEXT_ID =
                new java.util.concurrent.atomic.AtomicLong();
        final long id = NEXT_ID.incrementAndGet();
        final long requestedAtMs = android.os.SystemClock.elapsedRealtime();
        boolean loggedFirstPcm;
        boolean loggedAudioHead;
        long lastGapLogMs;

        SeekRequest(long positionMs) {
            this(positionMs, true);
        }

        SeekRequest(long positionMs, boolean exact) {
            this.positionMs = positionMs;
            this.exact = exact;
        }
    }

    private static void logSeek(SeekRequest request, String event) {
        if (request == null) return;
        Log.d("SeekTiming", "seek=" + request.id
                + " +" + (android.os.SystemClock.elapsedRealtime() - request.requestedAtMs) + "ms"
                + " targetMs=" + request.positionMs + " exact=" + request.exact
                + " " + event);
    }

    private volatile SeekRequest seekRequest;

    private volatile SeekRequest videoReadySeek;
    private volatile boolean videoGone;
    private volatile SeekRequest videoAppliedSeek;
    private volatile SeekRequest audioAppliedSeek;

    public void seekTo(long positionMs) {
        seekTo(positionMs, true);
    }

    public void seekTo(long positionMs, boolean exact) {
        synchronized (pauseLock) {

            if (stopRequested || durationMs <= 0) return;

            long targetMs = Math.max(
                    0,
                    Math.min(positionMs, durationMs)
            );

            seekRequest = new SeekRequest(targetMs, exact);
            logSeek(seekRequest, "REQUEST paused=" + paused);
            if (audioOutput != null) audioOutput.pause();
            audioBaseUs = -1;
            audioEnded = false;
            audioEndClockNs = 0;

            currentPositionMs = targetMs;

            pauseLock.notifyAll();
        }
    }

    public void seekBy(long offsetMs) {

        synchronized (pauseLock) {
            seekTo(currentPositionMs + offsetMs);
        }
    }

    public void pause() {
        synchronized (pauseLock) {
            if (paused || stopRequested) return;
            paused = true;
            pausedAtNs = System.nanoTime();
            if (audioOutput != null) {
                try { audioOutput.pause(); } catch (IllegalStateException ignored) {}
            }
        }
    }

    public void resume() {
        synchronized (pauseLock) {
            if (!paused || stopRequested) return;
            pausedDurationNs += System.nanoTime() - pausedAtNs;
            paused = false;
            if (audioOutput != null) {
                try { audioOutput.play(); } catch (IllegalStateException ignored) {}
            }
            pauseLock.notifyAll();
        }
    }

    private long playbackClockNs() {
        synchronized (pauseLock) {
            return (paused ? pausedAtNs : System.nanoTime()) - pausedDurationNs;
        }
    }
    private volatile AudioTrack audioOutput;

    private final Object audioTracksLock = new Object();
    private final List<AudioTrackInfo> audioTracks = new ArrayList<>();
    private volatile boolean audioTracksReady;
    private volatile List<SubtitleTrackInfo> subtitleTracks = java.util.Collections.emptyList();
    private volatile boolean subtitleTracksReady;

    public List<SubtitleTrackInfo> getSubtitleTracks() { return subtitleTracks; }
    public boolean areSubtitleTracksReady() { return subtitleTracksReady; }
    private volatile int requestedAudioTrack = -1;

    public boolean selectAudioTrack(int trackIndex) {
        synchronized (audioTracksLock) {
            boolean valid = false;
            for (AudioTrackInfo track : audioTracks) {
                if (track.trackIndex == trackIndex) valid = true;
            }
            if (!valid || stopRequested) return false;
            requestedAudioTrack = trackIndex;
        }
        synchronized (pauseLock) { pauseLock.notifyAll(); }
        return true;
    }

    private void awaitAudioResume() throws InterruptedException {
        synchronized (pauseLock) {
            while ((paused || (!videoGone && videoReadySeek != audioAppliedSeek))
                    && !stopRequested && requestedAudioTrack == -1
                    && seekRequest == audioAppliedSeek) {
                pauseLock.wait();
            }
        }
    }

    public boolean areAudioTracksReady() { return audioTracksReady; }

    private Thread videoThread;
    private Thread audioThread;

    public interface VideoInfoListener {
        void onVideoInfo(int width, int height, int rotation);
    }

    public VideoPlaybackEngine(
            Context context,
            Uri videoUri,
            Surface outputSurface,
            SurfaceView videoView,
            VideoInfoListener videoInfoListener
    ) {
        this.context = context.getApplicationContext();
        this.videoUri = videoUri;
        this.outputSurface = outputSurface;
        this.videoView = videoView;
        this.videoInfoListener = videoInfoListener;
    }

    public synchronized void prepare() {
        prepare(0L);
    }

    public synchronized void prepare(long startPositionMs) {
        if (videoThread != null || audioThread != null) {
            return; // This engine instance has already started.
        }

        stopRequested = false;
        if (startPositionMs > 0) {
            seekRequest = new SeekRequest(startPositionMs);
            logSeek(seekRequest, "RESUME_REQUEST");
            currentPositionMs = startPositionMs;
        }

        audioThread = new Thread(this::decodeAudio, "PocketPlayer-Audio");
        videoThread = new Thread(this::decodeVideo, "PocketPlayer-Video");

        audioThread.start();
        videoThread.start();
    }

    public void stop() {
        stopRequested = true;
        synchronized (pauseLock) { pauseLock.notifyAll(); }

        Thread currentAudioThread = audioThread;
        Thread currentVideoThread = videoThread;

        if (currentAudioThread != null) {
            currentAudioThread.interrupt();
        }
        if (currentVideoThread != null) {
            currentVideoThread.interrupt();
        }

        // Stop a blocking AudioTrack write, if one is in progress.
        AudioTrack track = audioOutput;
        if (track != null) {
            try {
                track.stop();
            } catch (IllegalStateException ignored) {
            }
        }
    }

    private void decodeVideo() {
        FfmpegMediaExtractor extractor = new FfmpegMediaExtractor();
        MediaCodec decoder = null;

        try {
            extractor.setDataSource(context, videoUri, null);

            int videoTrack = findTrack(extractor, "video/");
            if (videoTrack == -1) {
                throw new IllegalStateException("No video track found");
            }

            MediaFormat format = extractor.getTrackFormat(videoTrack);
            durationMs = format.containsKey(MediaFormat.KEY_DURATION)
                    ? Math.max(0L, format.getLong(MediaFormat.KEY_DURATION) / 1000L) : 0L;

            int width = format.getInteger(MediaFormat.KEY_WIDTH);
            int height = format.getInteger(MediaFormat.KEY_HEIGHT);
            int rotation = format.containsKey(MediaFormat.KEY_ROTATION)
                    ? format.getInteger(MediaFormat.KEY_ROTATION)
                    : 0;

            if (videoInfoListener != null) {
                videoInfoListener.onVideoInfo(width, height, rotation);
            }

            fitVideoSurface(videoView, width, height, rotation);

            String mime = format.getString(MediaFormat.KEY_MIME);
            if (mime == null) {
                throw new IllegalStateException("Video MIME type is missing");
            }

            extractor.selectTrack(videoTrack);

            decoder = MediaCodec.createDecoderByType(mime);
            decoder.configure(format, outputSurface, null, 0);
            decoder.start();

            Log.d(TAG, "Video decoder started: " + mime);

            feedVideoSamples(extractor, decoder);

        } catch (Exception e) {
            if (!stopRequested) {
                Log.e(TAG, "Video playback failed", e);
            }
        } finally {
            synchronized (pauseLock) {
                videoGone = true;
                pauseLock.notifyAll();
            }
            releaseDecoder(decoder);
            extractor.release();
        }
    }

    private void feedVideoSamples(
            FfmpegMediaExtractor extractor,
            MediaCodec decoder
    ) throws InterruptedException {
        MediaCodec.BufferInfo outputInfo = new MediaCodec.BufferInfo();

        boolean inputEnded = false;
        boolean outputEnded = false;

        boolean awaitingFirstFrame = false;
        long firstPresentationTimeUs = -1;
        long playbackStartNs = 0;

        long discardUntilUs = -1;

        while (!stopRequested) {
            SeekRequest request = seekRequest;
            if(request != videoAppliedSeek){

                decoder.flush();

                extractor.seekTo(
                        request.positionMs*1000L,
                        request.exact ? FfmpegMediaExtractor.SEEK_TO_PREVIOUS_SYNC
                                : FfmpegMediaExtractor.SEEK_TO_CLOSEST_SYNC
                );
                inputEnded = false;
                outputEnded = false;

                awaitingFirstFrame = true;
                firstPresentationTimeUs = -1;
                playbackStartNs = 0;

                discardUntilUs = request.exact ? request.positionMs * 1000L : -1L;

                videoAppliedSeek = request;
            }
            synchronized (pauseLock) {

                while (!stopRequested
                        && (outputEnded || (paused && !awaitingFirstFrame))
                        && seekRequest == videoAppliedSeek) {

                    pauseLock.wait();
                }
            }

            if (stopRequested) break;

            if (seekRequest != videoAppliedSeek) {
                continue;
            }
            // Feed every available input buffer without waiting for a free slot.
            while (!inputEnded && !stopRequested && seekRequest == videoAppliedSeek) {
                int inputIndex = decoder.dequeueInputBuffer(0);
                if (inputIndex < 0) break;
                ByteBuffer inputBuffer = decoder.getInputBuffer(inputIndex);
                if (inputBuffer == null) {
                    decoder.queueInputBuffer(inputIndex, 0, 0, 0, 0);
                    break;
                }
                inputBuffer.clear();
                int sampleSize = extractor.readSampleData(inputBuffer, 0);
                if (sampleSize < 0) {
                    decoder.queueInputBuffer(inputIndex, 0, 0, 0,
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    inputEnded = true;
                } else {
                    decoder.queueInputBuffer(inputIndex, 0, sampleSize,
                            extractor.getSampleTime(), 0);
                    extractor.advance();
                }
            }

            int outputIndex = decoder.dequeueOutputBuffer(
                    outputInfo, awaitingFirstFrame ? 2_000 : 10_000);

            if (outputIndex >= 0) {
                if (seekRequest != videoAppliedSeek) {
                    decoder.releaseOutputBuffer(outputIndex, false);
                    continue;
                }

                boolean endOfStream =
                        (outputInfo.flags
                                & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;

                if (outputInfo.presentationTimeUs < discardUntilUs
                        && !endOfStream) {

                    decoder.releaseOutputBuffer(outputIndex, false);

                    continue;
                }
                if (outputInfo.size > 0) {
                    if (firstPresentationTimeUs < 0) {
                        firstPresentationTimeUs = outputInfo.presentationTimeUs;
                        playbackStartNs = playbackClockNs();
                    }

                    long renderTimeNs = playbackStartNs
                            + (outputInfo.presentationTimeUs - firstPresentationTimeUs)
                            * 1_000L;

                    synchronized (pauseLock) {
                        while (!awaitingFirstFrame && !stopRequested
                                && seekRequest == videoAppliedSeek) {
                            if (paused) {
                                pauseLock.wait();
                                continue;
                            }
                            long remainingNs;
                            if (!audioUnavailable) {
                                long audioUs = audioPositionUs();
                            SeekRequest timing = videoAppliedSeek;
                            long nowMs = android.os.SystemClock.elapsedRealtime();
                            if (timing != null && nowMs - timing.lastGapLogMs >= 500L) {
                                timing.lastGapLogMs = nowMs;
                                logSeek(timing, audioUs < 0 ? "WAIT_AUDIO_CLOCK"
                                        : "AV_GAP videoMs=" + outputInfo.presentationTimeUs / 1000L
                                        + " audioMs=" + audioUs / 1000L
                                        + " gapMs=" + (outputInfo.presentationTimeUs - audioUs) / 1000L);
                            }
                                if (audioUs < 0) {
                                    pauseLock.wait(10);
                                    continue;
                                }
                                remainingNs = (outputInfo.presentationTimeUs - audioUs) * 1000L;
                            } else {
                                remainingNs = renderTimeNs - playbackClockNs();
                            }
                            if (remainingNs <= 0) break;
                            pauseLock.wait(Math.max(1L, Math.min(10L, remainingNs / 1_000_000L)));
                        }
                        boolean shouldRender =
                                !stopRequested && seekRequest == videoAppliedSeek;
                        if (shouldRender) {
                            currentPositionMs = Math.max(0L, outputInfo.presentationTimeUs / 1000L);
                        }
                        decoder.releaseOutputBuffer(outputIndex, shouldRender);
                        if (shouldRender && awaitingFirstFrame) {
                            logSeek(videoAppliedSeek, "FIRST_VIDEO_FRAME_SUBMITTED ptsMs="
                                    + outputInfo.presentationTimeUs / 1000L);
                            awaitingFirstFrame = false;
                            videoReadySeek = videoAppliedSeek;
                            pauseLock.notifyAll();
                        }
                    }
                } else {
                    decoder.releaseOutputBuffer(outputIndex, false);
                }

                if ((outputInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    outputEnded = true;
                    synchronized (pauseLock) {
                        awaitingFirstFrame = false;
                        if (seekRequest == videoAppliedSeek) videoReadySeek = videoAppliedSeek;
                        pauseLock.notifyAll();
                    }
                }
            }
        }
    }

    public List<AudioTrackInfo> getAudioTracks() {
        synchronized (audioTracksLock) {
            List<AudioTrackInfo> copy = new ArrayList<>();
            for (AudioTrackInfo track : audioTracks) {
                copy.add(new AudioTrackInfo(track.trackIndex, track.name,
                        track.language, track.selected));
            }
            return copy;
        }
    }

    private void cacheAudioTracks(FfmpegMediaExtractor extractor, int currentTrackIndex) {
        List<AudioTrackInfo> tracks = new ArrayList<>();
        for(int i = 0;i<extractor.getTrackCount();i++){
            MediaFormat format = extractor.getTrackFormat(i);
            String mime =
                    format.getString(MediaFormat.KEY_MIME);
            if(mime != null && mime.startsWith("audio/")){
                String language = "Unknown";
                if(format.containsKey(MediaFormat.KEY_LANGUAGE)){
                    language =
                            format.getString(MediaFormat.KEY_LANGUAGE);
                }
                tracks.add(
                        new AudioTrackInfo(
                                i,
                                "Audio " + (tracks.size() + 1),
                                language,
                                i == currentTrackIndex
                        )
                );
            }
        }
        synchronized (audioTracksLock) {
            audioTracks.clear();
            audioTracks.addAll(tracks);
            audioTracksReady = true;
        }
    }

    private void decodeAudio() {
        FfmpegMediaExtractor extractor = new FfmpegMediaExtractor();
        MediaCodec decoder = null;

        try {
            extractor.setDataSource(context, videoUri, null);

            int audioTrack = findTrack(extractor, "audio/");
            cacheAudioTracks(extractor, audioTrack);
            subtitleTracks = extractor.getSubtitleTracks();
            subtitleTracksReady = true;
            Log.d("SubtitleTracks", "Native subtitle tracks: " + subtitleTracks.size());
            for (SubtitleTrackInfo subtitle : subtitleTracks) {
                Log.d("SubtitleTracks", "stream=" + subtitle.nativeStreamIndex
                        + " codec=" + subtitle.codec + " title=" + subtitle.title
                        + " language=" + subtitle.language + " default=" + subtitle.isDefault
                        + " forced=" + subtitle.isForced + " bitmap=" + subtitle.isBitmap);
            }
            if (audioTrack == -1) {
                synchronized (pauseLock) {
                    audioUnavailable = true;
                    pauseLock.notifyAll();
                }
                Log.i(TAG, "No audio track found; playing video without audio");
                return;
            }

            extractor.selectTrack(audioTrack);
            boolean switching = false;
            while (!stopRequested) {
                int requested;
                synchronized (audioTracksLock) {
                    requested = requestedAudioTrack;
                    requestedAudioTrack = -1;
                }
                if (requested >= 0 && requested != audioTrack) {
                    extractor.unselectTrack(audioTrack);
                    audioTrack = requested;
                    extractor.selectTrack(audioTrack);
                    switching = true;
                }

                MediaFormat inputFormat = extractor.getTrackFormat(audioTrack);
                String mime = inputFormat.getString(MediaFormat.KEY_MIME);
                if (mime == null) throw new IllegalStateException("Audio MIME type is missing");
                decoder = MediaCodec.createDecoderByType(mime);
                decoder.configure(inputFormat, null, null, 0);
                decoder.start();
                if (switching) {
                    extractor.seekTo(currentPositionMs * 1000L, FfmpegMediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                }
                synchronized (audioTracksLock) {
                    for (AudioTrackInfo track : audioTracks) {
                        track.selected = track.trackIndex == audioTrack;
                    }
                }
                Log.d("AudioTracks", "Selected audio track: " + audioTrack);
                feedAudioSamples(extractor, decoder);
                releaseDecoder(decoder);
                decoder = null;
                releaseAudioOutput();
                switching = true;
                // Keep the worker alive at EOS so another track can still be selected.
                synchronized (pauseLock) {
                    while (!stopRequested && requestedAudioTrack == -1) pauseLock.wait();
                }
            }

        } catch (Exception e) {
            if (!stopRequested) {
                Log.e(TAG, "Audio playback failed", e);
            }
        } finally {
            releaseDecoder(decoder);
            extractor.release();
            releaseAudioOutput();
            synchronized (pauseLock) {
                audioUnavailable = true;
                pauseLock.notifyAll();
            }
        }
    }

    private void feedAudioSamples(
            FfmpegMediaExtractor extractor,
            MediaCodec decoder
    ) throws InterruptedException {
        MediaCodec.BufferInfo outputInfo = new MediaCodec.BufferInfo();

        boolean inputEnded = false;
        boolean outputEnded = false;

        long discardUntilUs = currentPositionMs * 1000L;
        while (!stopRequested && requestedAudioTrack == -1) {
            SeekRequest request = seekRequest;
            if (request != audioAppliedSeek) {
                decoder.flush();
                long audioSeekStartedMs = android.os.SystemClock.elapsedRealtime();
                extractor.seekTo(request.positionMs * 1000L,
                        FfmpegMediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                logSeek(request, "AUDIO_EXTRACTOR_SEEK_DONE tookMs="
                        + (android.os.SystemClock.elapsedRealtime() - audioSeekStartedMs));
                synchronized (pauseLock) {
                    AudioTrack track = audioOutput;
                    if (track != null) {
                        track.pause();
                        track.flush();
                        audioBaseUs = -1;
                        audioBytesWritten = 0;
                        audioEnded = false;
                        audioEndClockNs = 0;
                    }
                }
                inputEnded = false;
                outputEnded = false;
                discardUntilUs = request.positionMs * 1000L;
                audioAppliedSeek = request;
                logSeek(request, "AUDIO_FLUSH_AND_SEEK_APPLIED");
            }
            synchronized (pauseLock) {
                while (!stopRequested && requestedAudioTrack == -1
                        && (paused || outputEnded) && seekRequest == audioAppliedSeek) {
                    pauseLock.wait();
                }
            }
            if (stopRequested || requestedAudioTrack != -1) break;
            if (seekRequest != audioAppliedSeek) continue;
            if (!inputEnded) {
                int inputIndex = decoder.dequeueInputBuffer(10_000);

                if (inputIndex >= 0) {
                    ByteBuffer inputBuffer = decoder.getInputBuffer(inputIndex);

                    if (inputBuffer == null) {
                        decoder.queueInputBuffer(inputIndex, 0, 0, 0, 0);
                    } else {
                        inputBuffer.clear();

                        int sampleSize = extractor.readSampleData(inputBuffer, 0);

                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(
                                    inputIndex,
                                    0,
                                    0,
                                    0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            );
                            inputEnded = true;
                        } else {
                            long sampleTimeUs = extractor.getSampleTime();

                            decoder.queueInputBuffer(
                                    inputIndex,
                                    0,
                                    sampleSize,
                                    sampleTimeUs,
                                    0
                            );
                            extractor.advance();
                        }
                    }
                }
            }

            int outputIndex = decoder.dequeueOutputBuffer(outputInfo, 10_000);

            if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                createAudioOutput(decoder.getOutputFormat());
            } else if (outputIndex >= 0) {
                if (seekRequest != audioAppliedSeek || requestedAudioTrack != -1) {
                    decoder.releaseOutputBuffer(outputIndex, false);
                    continue;
                }
                if (audioOutput == null && outputInfo.size > 0) {
                    // Fallback for a decoder that doesn't report a format change.
                    createAudioOutput(decoder.getOutputFormat());
                }

                AudioTrack track = audioOutput;
                ByteBuffer outputBuffer = decoder.getOutputBuffer(outputIndex);

                if (track != null && outputBuffer != null && outputInfo.size > 0
                        && outputInfo.presentationTimeUs >= discardUntilUs) {
                    outputBuffer.position(outputInfo.offset);
                    outputBuffer.limit(outputInfo.offset + outputInfo.size);

                    while (outputBuffer.hasRemaining() && !stopRequested
                            && requestedAudioTrack == -1 && seekRequest == audioAppliedSeek) {
                        awaitAudioResume();
                        if (stopRequested || requestedAudioTrack != -1
                                || seekRequest != audioAppliedSeek) break;
                        int written;
                        synchronized (pauseLock) {
                            if (seekRequest != audioAppliedSeek || requestedAudioTrack != -1) break;
                            if (paused) continue;
                            int beforeWrite = outputBuffer.position() - outputInfo.offset;
                            written = track.write(outputBuffer, outputBuffer.remaining(),
                                    AudioTrack.WRITE_NON_BLOCKING);
                            if (written > 0) {
                                SeekRequest timing = audioAppliedSeek;
                                if (timing != null && !timing.loggedFirstPcm) {
                                    timing.loggedFirstPcm = true;
                                    logSeek(timing, "FIRST_PCM_WRITTEN ptsMs="
                                            + outputInfo.presentationTimeUs / 1000L + " bytes=" + written);
                                }
                                if (audioBaseUs < 0) {
                                    audioBaseUs = outputInfo.presentationTimeUs
                                            + (beforeWrite / audioFrameBytes) * 1_000_000L / audioSampleRate;
                                }
                                audioBytesWritten += written;
                                if (track.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) track.play();
                                pauseLock.notifyAll();
                            }
                        }

                        if (written < 0) {
                            throw new IllegalStateException(
                                    "AudioTrack write failed: " + written
                            );
                        }

                        if (written == 0) {
                            Thread.sleep(5);
                        }
                    }
                }

                decoder.releaseOutputBuffer(outputIndex, false);

                if ((outputInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    outputEnded = true;
                    synchronized (pauseLock) {
                        audioEnded = true;
                        if (audioBaseUs < 0) audioUnavailable = true;
                        pauseLock.notifyAll();
                    }
                }
            }
        }
    }

    private void createAudioOutput(MediaFormat outputFormat) {
        if (audioOutput != null) {
            return;
        }

        int sampleRate = outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE);
        int channelCount = outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT);

        int channelMask;
        if (channelCount == 1) {
            channelMask = AudioFormat.CHANNEL_OUT_MONO;
        } else if (channelCount == 2) {
            channelMask = AudioFormat.CHANNEL_OUT_STEREO;
        } else {
            throw new IllegalArgumentException(
                    "This first version supports mono or stereo audio; found "
                            + channelCount + " channels"
            );
        }

        int pcmEncoding = outputFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)
                ? outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                : AudioFormat.ENCODING_PCM_16BIT;

        int minBufferBytes = AudioTrack.getMinBufferSize(
                sampleRate,
                channelMask,
                pcmEncoding
        );

        if (minBufferBytes <= 0) {
            throw new IllegalStateException(
                    "Unsupported AudioTrack format: sampleRate=" + sampleRate
                            + ", channels=" + channelCount
                            + ", encoding=" + pcmEncoding
            );
        }

        AudioTrack track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build())
                .setAudioFormat(new AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setChannelMask(channelMask)
                        .setEncoding(pcmEncoding)
                        .build())
                .setBufferSizeInBytes(minBufferBytes * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();

        synchronized (pauseLock) {
            audioOutput = track;
            audioSampleRate = sampleRate;
            audioFrameBytes = channelCount * (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT ? 4
                    : pcmEncoding == AudioFormat.ENCODING_PCM_8BIT ? 1 : 2);
            audioBaseUs = -1;
            audioBytesWritten = 0;
            audioEnded = false;
            audioEndClockNs = 0;
            audioUnavailable = false;
            // Start only after the first PCM data has been queued.
        }

        Log.d(TAG, "Audio output started: " + sampleRate
                + " Hz, " + channelCount + " channel(s)");
    }

    private void fitVideoSurface(
            SurfaceView surfaceView,
            int encodedWidth,
            int encodedHeight,
            int rotation
    ) {
        int displayWidth = encodedWidth;
        int displayHeight = encodedHeight;

        if (rotation == 90 || rotation == 270) {
            displayWidth = encodedHeight;
            displayHeight = encodedWidth;
        }

        final int videoWidth = displayWidth;
        final int videoHeight = displayHeight;

        surfaceView.post(() -> {
            View parent = (View) surfaceView.getParent();

            if (parent == null || videoWidth <= 0 || videoHeight <= 0) {
                return;
            }

            int containerWidth = parent.getWidth();
            int containerHeight = parent.getHeight();

            if (containerWidth <= 0 || containerHeight <= 0) {
                return;
            }

            float scale = Math.min(
                    (float) containerWidth / videoWidth,
                    (float) containerHeight / videoHeight
            );

            int fittedWidth = Math.round(videoWidth * scale);
            int fittedHeight = Math.round(videoHeight * scale);

            surfaceView.setLayoutParams(new FrameLayout.LayoutParams(
                    fittedWidth,
                    fittedHeight,
                    Gravity.CENTER
            ));
        });
    }

    private int findTrack(FfmpegMediaExtractor extractor, String mimePrefix) {
        for (int i = 0; i < extractor.getTrackCount(); i++) {
            MediaFormat format = extractor.getTrackFormat(i);
            String mime = format.getString(MediaFormat.KEY_MIME);

            if (mime != null && mime.startsWith(mimePrefix)) {
                return i;
            }
        }

        return -1;
    }

    private void releaseDecoder(MediaCodec decoder) {
        if (decoder == null) {
            return;
        }

        try {
            decoder.stop();
        } catch (Exception ignored) {
        }

        try {
            decoder.release();
        } catch (Exception ignored) {
        }
    }

    private void releaseAudioOutput() {
        AudioTrack track;
        synchronized (pauseLock) {
            track = audioOutput;
            audioOutput = null;
            audioBaseUs = -1;
            pauseLock.notifyAll();
        }

        if (track == null) {
            return;
        }

        try {
            track.stop();
        } catch (Exception ignored) {
        }

        try {
            track.release();
        } catch (Exception ignored) {
        }
    }
}