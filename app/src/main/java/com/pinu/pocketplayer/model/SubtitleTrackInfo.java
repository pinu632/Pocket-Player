package com.pinu.pocketplayer.model;

import androidx.annotation.Keep;

/** FFmpeg stream indices are separate from Android MediaExtractor track indices. */
@Keep
public final class SubtitleTrackInfo {
    public final int nativeStreamIndex;
    public final String codec;
    public final String mimeType;
    public final String title;
    public final String language;
    public final boolean isDefault;
    public final boolean isForced;
    public final boolean isBitmap;
    private final byte[] initializationData;

    public SubtitleTrackInfo(int nativeStreamIndex, String codec, String mimeType,
            String title, String language, boolean isDefault, boolean isForced,
            boolean isBitmap, byte[] initializationData) {
        this.nativeStreamIndex = nativeStreamIndex;
        this.codec = codec;
        this.mimeType = mimeType;
        this.title = title;
        this.language = language;
        this.isDefault = isDefault;
        this.isForced = isForced;
        this.isBitmap = isBitmap;
        this.initializationData = initializationData == null ? new byte[0] : initializationData.clone();
    }

    /** Codec headers, such as ASS styles; obtaining these does not decode subtitles. */
    public byte[] getInitializationData() { return initializationData.clone(); }
}
