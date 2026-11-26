package com.pinu.pocketplayer.model;


public class FolderItem {
    private final String path;
    private final int videoCount;

    public FolderItem(String path, int videoCount) {
        this.path = path;
        this.videoCount = videoCount;
    }

    public String getPath() {
        return path;
    }

    public int getVideoCount() {
        return videoCount;
    }
}