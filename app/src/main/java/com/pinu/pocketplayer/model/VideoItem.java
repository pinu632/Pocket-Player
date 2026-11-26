package com.pinu.pocketplayer.model;

public class VideoItem {

    private String title;
    private String path;
    private long size;
    private long duration;

    public VideoItem(
            String title,
            String path,
            long size,
            long duration) {

        this.title = title;
        this.path = path;
        this.size = size;
        this.duration = duration;
    }

    public String getTitle() {
        return title;
    }

    public String getPath() {
        return path;
    }

    public long getSize() {
        return size;
    }

    public long getDuration() {
        return duration;
    }
}
