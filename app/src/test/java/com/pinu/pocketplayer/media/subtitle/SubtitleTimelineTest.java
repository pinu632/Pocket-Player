package com.pinu.pocketplayer.media.subtitle;

import org.junit.Test;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import static org.junit.Assert.*;

public class SubtitleTimelineTest {
    @Test public void handlesOverlapsBoundariesAndBackwardSeeks() {
        SubtitleTimeline timeline = new SubtitleTimeline(Arrays.asList(
                new SubtitleTimeline.Cue(1000000, 3000000, "First"),
                new SubtitleTimeline.Cue(2000000, 4000000, "Second")));
        assertEquals("", timeline.textAt(999999));
        assertEquals("First", timeline.textAt(1000000));
        assertEquals("First\nSecond", timeline.textAt(2500000));
        assertEquals("Second", timeline.textAt(3000000));
        assertEquals("", timeline.textAt(4000000));
        assertEquals("First", timeline.textAt(1500000));
    }

    @Test public void missingDurationUsesNextCueOrFiveSecondFallback() {
        SubtitleTimeline timeline = new SubtitleTimeline(Arrays.asList(
                new SubtitleTimeline.Cue(0, 0, "First"),
                new SubtitleTimeline.Cue(2000000, 2000000, "Second")));
        assertEquals("First", timeline.textAt(1999999));
        assertEquals("Second", timeline.textAt(2000000));
        assertEquals("", timeline.textAt(7000000));
    }

    @Test public void decodesUtf8AndRemovesInlinePositionOverrides() {
        String input = "\uFEFF{\\an8}<i>Héllo</i>\r\nWorld";
        assertEquals("<i>Héllo</i>\nWorld",
                SubtitleTimeline.decodeUtf8(input.getBytes(StandardCharsets.UTF_8)));
    }
}
