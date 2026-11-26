package com.pinu.pocketplayer.media.subtitle;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Immutable text cues, indexed to support backward seeks and overlapping dialogue. */
public final class SubtitleTimeline {
    public static final class Cue {
        public final long startUs;
        public final long endUs;
        public final String text;

        public Cue(long startUs, long endUs, String text) {
            this.startUs = startUs;
            this.endUs = endUs;
            this.text = text;
        }
    }

    private final List<Cue> cues;
    private final long[] maximumEndUs;

    public SubtitleTimeline(List<Cue> source) {
        List<Cue> sorted = new ArrayList<>(source);
        sorted.sort(Comparator.comparingLong(cue -> cue.startUs));
        cues = new ArrayList<>();
        for (int i = 0; i < sorted.size(); i++) {
            Cue cue = sorted.get(i);
            long end = cue.endUs;
            if (end <= cue.startUs) {
                end = i + 1 < sorted.size() && sorted.get(i + 1).startUs > cue.startUs
                        ? sorted.get(i + 1).startUs : cue.startUs + 5_000_000L;
            }
            if (!cue.text.trim().isEmpty()) cues.add(new Cue(cue.startUs, end, cue.text));
        }
        maximumEndUs = new long[cues.size()];
        long maximum = Long.MIN_VALUE;
        for (int i = 0; i < cues.size(); i++) {
            maximum = Math.max(maximum, cues.get(i).endUs);
            maximumEndUs[i] = maximum;
        }
    }

    public String textAt(long positionUs) {
        int low = 0, high = cues.size();
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (cues.get(middle).startUs <= positionUs) low = middle + 1;
            else high = middle;
        }
        List<String> active = new ArrayList<>();
        for (int i = low - 1; i >= 0 && maximumEndUs[i] > positionUs; i--) {
            Cue cue = cues.get(i);
            if (positionUs < cue.endUs) active.add(cue.text);
        }
        StringBuilder text = new StringBuilder();
        for (int i = active.size() - 1; i >= 0; i--) {
            if (text.length() > 0) text.append('\n');
            text.append(active.get(i));
            if (text.length() >= 16000) break;
        }
        return text.toString();
    }

    public static String decodeUtf8(byte[] packet) {
        return new String(packet, StandardCharsets.UTF_8)
                .replace("\uFEFF", "").replace("\r\n", "\n")
                .replaceAll("\\{\\\\[^}]*\\}", "").trim();
    }
}
