package com.pinu.pocketplayer.model;

/** Last playback position, rather than cumulative watch time. */
public final class PlaybackHistory {
    public final String userId;
    public final String videoUri;
    public final String title;
    public final long positionMs;
    public final long durationMs;
    public final long lastPlayedAt;
    public final boolean completed;

    public PlaybackHistory(String userId, String videoUri, String title,
            long positionMs, long durationMs, long lastPlayedAt, boolean completed) {
        this.userId = userId;
        this.videoUri = videoUri;
        this.title = title;
        this.positionMs = positionMs;
        this.durationMs = durationMs;
        this.lastPlayedAt = lastPlayedAt;
        this.completed = completed;
    }
}
