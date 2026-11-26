package com.pinu.pocketplayer.media;

import android.content.Context;
import android.media.MediaFormat;
import android.net.Uri;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class FfmpegMediaExtractorTest {
    @Test
    public void readsAndSeeksLastPlayedVideoWhenAvailable() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        com.pinu.pocketplayer.data.PlaybackHistoryRepository repository =
                com.pinu.pocketplayer.data.PlaybackHistoryRepository.getInstance(context);
        java.util.concurrent.atomic.AtomicReference<com.pinu.pocketplayer.model.PlaybackHistory> saved =
                new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.CountDownLatch ready = new java.util.concurrent.CountDownLatch(1);
        repository.getLastPlayed(repository.getActiveUserId(), item -> {
            saved.set(item);
            ready.countDown();
        });
        assertTrue(ready.await(10, java.util.concurrent.TimeUnit.SECONDS));
        org.junit.Assume.assumeNotNull(saved.get());
        for (String type : new String[]{"video/", "audio/"}) {
            FfmpegMediaExtractor extractor = new FfmpegMediaExtractor();
            try {
                extractor.setDataSource(context, Uri.parse(saved.get().videoUri), null);
                int track = -1;
                for (int i = 0; i < extractor.getTrackCount(); i++) {
                    String mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
                    if (mime != null && mime.startsWith(type)) { track = i; break; }
                }
                if (track < 0) continue;
                extractor.selectTrack(track);
                long targetUs = saved.get().durationMs * 500L;
                long started = android.os.SystemClock.elapsedRealtime();
                extractor.seekTo(targetUs, FfmpegMediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                android.util.Log.d("SeekTiming", "FFMPEG_TEST_SEEK " + type + " tookMs="
                        + (android.os.SystemClock.elapsedRealtime() - started));
                ByteBuffer buffer = ByteBuffer.allocateDirect(16 * 1024 * 1024);
                for (int packet = 0; packet < 8; packet++) {
                    assertTrue("Expected a compressed " + type + " packet",
                            extractor.readSampleData(buffer, 0) > 0);
                    assertTrue(extractor.getSampleTime() >= 0);
                    if (!extractor.advance()) break;
                }
            } finally { extractor.release(); }
        }
    }

    @Test
    public void readsAndSeeksOwnedDescriptorAndCanReopen() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File file = File.createTempFile("native-demux-", ".wav", context.getCacheDir());
        int dataSize = 48000 * 2 * 2;
        ByteBuffer wav = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN);
        wav.put(new byte[]{'R','I','F','F'}).putInt(36 + dataSize);
        wav.put(new byte[]{'W','A','V','E','f','m','t',' '}).putInt(16);
        wav.putShort((short) 1).putShort((short) 1).putInt(48000).putInt(96000);
        wav.putShort((short) 2).putShort((short) 16);
        wav.put(new byte[]{'d','a','t','a'}).putInt(dataSize);
        try (FileOutputStream output = new FileOutputStream(file)) { output.write(wav.array()); }
        try {
            for (int pass = 0; pass < 2; pass++) {
                FfmpegMediaExtractor extractor = new FfmpegMediaExtractor();
                try {
                    extractor.setDataSource(context, Uri.fromFile(file), null);
                    assertEquals(1, extractor.getTrackCount());
                    assertEquals("audio/raw", extractor.getTrackFormat(0).getString(MediaFormat.KEY_MIME));
                    extractor.selectTrack(0);
                    ByteBuffer packet = ByteBuffer.allocateDirect(128 * 1024);
                    assertTrue(extractor.readSampleData(packet, 0) > 0);
                    assertTrue(extractor.getSampleTime() >= 0);
                    extractor.seekTo(1000000, FfmpegMediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                    assertTrue(extractor.readSampleData(packet, 0) > 0);
                    long time = extractor.getSampleTime();
                    assertTrue("Seek should land near 1 second: " + time,
                            time >= 900000 && time <= 1100000);
                    assertTrue(extractor.advance());
                    extractor.seekTo(0, FfmpegMediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                    assertTrue(extractor.readSampleData(packet, 0) > 0);
                    assertTrue(extractor.getSampleTime() < 100000);
                } finally { extractor.release(); extractor.release(); }
            }
        } finally { file.delete(); }
    }
}
