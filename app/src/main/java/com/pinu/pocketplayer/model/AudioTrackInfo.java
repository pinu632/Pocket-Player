package com.pinu.pocketplayer.model;

public class AudioTrackInfo {
    public int trackIndex;
    public String name;
    public String language;
    public boolean selected;

    public AudioTrackInfo(int trackIndex, String name,
                          String language, boolean selected) {
        this.trackIndex = trackIndex;
        this.name = name;
        this.language = language;
        this.selected = selected;
    }
}
