package com.pinu.pocketplayer.media;

import android.content.Context;
import android.net.Uri;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.pinu.pocketplayer.model.SubtitleTrackInfo;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class NativeSubtitleDiscoveryTest {
    @Test
    public void rendersClearsAndRestoresTextAfterBackwardSeek() throws Exception {
        android.app.Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Context context = instrumentation.getTargetContext();
        File file = File.createTempFile("render-subtitle-", ".mkv", context.getCacheDir());
        try (FileOutputStream out = new FileOutputStream(file)) { out.write(mkv("[Script Info]")); }
        java.util.concurrent.atomic.AtomicReference<android.widget.TextView> overlay =
                new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicReference<com.pinu.pocketplayer.ui.player.TextSubtitleController> control =
                new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicLong position = new java.util.concurrent.atomic.AtomicLong(750);
        java.util.concurrent.CountDownLatch loaded = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicBoolean failed = new java.util.concurrent.atomic.AtomicBoolean();
        try {
            SubtitleTrackInfo track = FfmpegMediaExtractor.probeSubtitleTracks(context, Uri.fromFile(file)).get(0);
            instrumentation.runOnMainSync(() -> {
                overlay.set(new android.widget.TextView(context));
                control.set(new com.pinu.pocketplayer.ui.player.TextSubtitleController(context, overlay.get(),
                        position::get, new com.pinu.pocketplayer.ui.player.TextSubtitleController.Listener() {
                            @Override public void onLoaded(int count) { loaded.countDown(); }
                            @Override public void onError() { failed.set(true); loaded.countDown(); }
                        }));
                control.get().start();
                control.get().select(Uri.fromFile(file), track);
            });
            assertTrue(loaded.await(10, java.util.concurrent.TimeUnit.SECONDS));
            assertFalse(failed.get());
            awaitText(instrumentation, overlay.get(), "Hello");
            position.set(1500);
            awaitText(instrumentation, overlay.get(), "");
            position.set(750);
            awaitText(instrumentation, overlay.get(), "Hello");
            instrumentation.runOnMainSync(() -> {
                control.get().stop();
                assertEquals(android.view.View.GONE, overlay.get().getVisibility());
                control.get().start();
            });
            awaitText(instrumentation, overlay.get(), "Hello");
            instrumentation.runOnMainSync(() -> control.get().select(Uri.fromFile(file), null));
            awaitText(instrumentation, overlay.get(), "");
        } finally {
            instrumentation.runOnMainSync(() -> { if (control.get() != null) control.get().close(); });
            file.delete();
        }
    }

    private static void awaitText(android.app.Instrumentation instrumentation,
            android.widget.TextView view, String expected) {
        long deadline = android.os.SystemClock.uptimeMillis() + 3000;
        java.util.concurrent.atomic.AtomicReference<String> actual = new java.util.concurrent.atomic.AtomicReference<>();
        while (android.os.SystemClock.uptimeMillis() < deadline) {
            instrumentation.runOnMainSync(() -> actual.set(view.getText().toString()));
            if (expected.equals(actual.get())) return;
            android.os.SystemClock.sleep(25);
        }
        assertEquals(expected, actual.get());
    }

    @Test
    public void discoversTextAndBitmapTracksWithoutAndroidMetadata() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File file = File.createTempFile("subtitle-tracks-", ".mkv", context.getCacheDir());
        String assHeader = "[Script Info]\nScriptType: v4.00+\n[V4+ Styles]\n"
                + "Format: Name, Fontname, Fontsize\nStyle: Default,Arial,20\n";
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(mkv(assHeader));
        }
        FfmpegMediaExtractor extractor = new FfmpegMediaExtractor();
        try {
            extractor.setSubtitleDataSource(context, Uri.fromFile(file));
            assertEquals("Native-only reader must not depend on Android tracks", 0, extractor.getTrackCount());
            List<SubtitleTrackInfo> tracks = extractor.getSubtitleTracks();
            assertEquals(3, tracks.size());
            SubtitleTrackInfo srt = tracks.get(0);
            assertEquals(1, srt.nativeStreamIndex);
            assertEquals("subrip", srt.codec);
            assertEquals("English 🎬", srt.title);
            assertEquals("eng", srt.language);
            assertEquals("application/x-subrip", srt.mimeType);
            assertTrue(srt.isDefault);
            assertFalse(srt.isForced);
            assertFalse(srt.isBitmap);

            SubtitleTrackInfo ass = tracks.get(1);
            assertEquals("ass", ass.codec);
            assertEquals("jpn", ass.language);
            assertTrue(ass.isForced);
            assertEquals(assHeader, new String(ass.getInitializationData(), StandardCharsets.UTF_8));
            byte[] headerCopy = ass.getInitializationData();
            headerCopy[0] = 0;
            assertEquals('[', ass.getInitializationData()[0]);

            SubtitleTrackInfo pgs = tracks.get(2);
            assertEquals("hdmv_pgs_subtitle", pgs.codec);
            assertEquals("application/pgs", pgs.mimeType);
            assertTrue(pgs.isBitmap);

            // Metadata enumeration must not move the packet reader.
            extractor.selectSubtitleTrack(srt.nativeStreamIndex);
            assertEquals(3, extractor.getSubtitleTracks().size());
            ByteBuffer packet = ByteBuffer.allocateDirect(4096);
            int size = extractor.readSampleData(packet, 0);
            byte[] text = new byte[size];
            packet.position(0);
            packet.get(text);
            assertEquals("Hello", new String(text, StandardCharsets.UTF_8));
            assertEquals(500000L, extractor.getSampleTime());
            assertEquals(1000000L, extractor.getSampleDurationUs());
            try {
                extractor.selectSubtitleTrack(0);
                fail("An audio index cannot be selected as a subtitle");
            } catch (Exception expected) {
                assertTrue(expected.getMessage().contains("Not a native subtitle"));
            }
            assertEquals(3, FfmpegMediaExtractor.probeSubtitleTracks(context, Uri.fromFile(file)).size());
        } finally {
            extractor.release();
            file.delete();
        }
    }

    private static byte[] mkv(String assHeader) throws Exception {
        byte[] header = element(0x1A45DFA3, join(
                uint(0x4286, 1), uint(0x42F7, 1), uint(0x42F2, 4),
                uint(0x42F3, 8), string(0x4282, "matroska"),
                uint(0x4287, 4), uint(0x4285, 2)));
        byte[] info = element(0x1549A966, join(uint(0x2AD7B1, 1000000),
                element(0x4489, floating(2000))));
        byte[] audio = element(0xAE, join(uint(0xD7, 1), uint(0x73C5, 1),
                uint(0x83, 2), string(0x86, "A_PCM/INT/LIT"),
                element(0xE1, join(element(0xB5, floating(8000)), uint(0x9F, 1), uint(0x6264, 16)))));
        byte[] tracks = element(0x1654AE6B, join(audio,
                subtitle(2, "S_TEXT/UTF8", "English 🎬", "eng", true, false, new byte[0]),
                subtitle(3, "S_TEXT/ASS", "Signs", "jpn", false, true,
                        assHeader.getBytes(StandardCharsets.UTF_8)),
                subtitle(4, "S_HDMV/PGS", "French", "fra", false, false, new byte[0])));
        byte[] pcm = join(new byte[]{(byte) 0x81, 0, 0, (byte) 0x80}, new byte[32000]);
        byte[] subtitlePacket = join(new byte[]{(byte) 0x82, 1, (byte) 0xF4, 0},
                "Hello".getBytes(StandardCharsets.UTF_8));
        byte[] cluster = element(0x1F43B675, join(uint(0xE7, 0), element(0xA3, pcm),
                element(0xA0, join(element(0xA1, subtitlePacket), uint(0x9B, 1000)))));
        return join(header, element(0x18538067, join(info, tracks, cluster)));
    }

    private static byte[] subtitle(int number, String codec, String name, String language,
            boolean defaultTrack, boolean forced, byte[] headers) throws Exception {
        return element(0xAE, join(uint(0xD7, number), uint(0x73C5, number), uint(0x83, 17),
                uint(0x88, defaultTrack ? 1 : 0), uint(0x55AA, forced ? 1 : 0),
                string(0x86, codec), string(0x536E, name), string(0x22B59C, language),
                element(0x63A2, headers)));
    }

    private static byte[] floating(double value) {
        return ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putDouble(value).array();
    }

    private static byte[] string(int id, String value) throws Exception {
        return element(id, value.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] uint(int id, long value) throws Exception {
        return element(id, ByteBuffer.allocate(8).putLong(value).array());
    }

    private static byte[] element(int id, byte[] contents) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int bytes = (32 - Integer.numberOfLeadingZeros(id) + 7) / 8;
        for (int i = bytes - 1; i >= 0; i--) out.write(id >>> (i * 8));
        out.write(1); // Eight-byte EBML size.
        for (int i = 6; i >= 0; i--) out.write((int) ((long) contents.length >>> (i * 8)));
        out.write(contents);
        return out.toByteArray();
    }

    private static byte[] join(byte[]... parts) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) out.write(part);
        return out.toByteArray();
    }
}
