package com.pinu.pocketplayer.util;

public final class PathUtils {
    private PathUtils() {}

    /** Returns the last folder segment, ignoring trailing slashes. */
    public static String getFolderName(String path) {
        if (path == null || path.isEmpty()) {
            return "";
        }
        String[] parts = path.split("/");
        return parts.length == 0 ? "" : parts[parts.length - 1];
    }
}
