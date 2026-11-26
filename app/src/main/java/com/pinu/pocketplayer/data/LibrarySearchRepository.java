package com.pinu.pocketplayer.data;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.database.Cursor;
import android.os.Build;
import android.provider.MediaStore;
import com.pinu.pocketplayer.model.FolderItem;
import com.pinu.pocketplayer.model.VideoItem;
import java.util.*;
import java.io.File;

/** Builds one searchable snapshot of the videos this app has permission to access. */
public final class LibrarySearchRepository {
    public final List<VideoItem> videos = new ArrayList<>();
    public final List<FolderItem> folders = new ArrayList<>();

    public static LibrarySearchRepository load(ContentResolver resolver) {
        LibrarySearchRepository result = new LibrarySearchRepository();
        boolean modern = Build.VERSION.SDK_INT >= 29;
        String pathColumn = modern ? MediaStore.Video.Media.RELATIVE_PATH : MediaStore.Video.Media.DATA;
        Map<String,Integer> counts = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        try (Cursor cursor = resolver.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME,
                        MediaStore.Video.Media.SIZE, MediaStore.Video.Media.DURATION, pathColumn},
                null, null, MediaStore.Video.Media.DISPLAY_NAME + " ASC")) {
            if (cursor == null) throw new IllegalStateException("Video library unavailable");
            while (cursor.moveToNext() && !Thread.currentThread().isInterrupted()) {
                String title = cursor.getString(1);
                result.videos.add(new VideoItem(title == null ? "" : title,
                        ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                                cursor.getLong(0)).toString(), cursor.getLong(2), cursor.getLong(3)));
                String path = cursor.getString(4);
                if (!modern && path != null) path = new File(path).getParent();
                if (path != null && !path.trim().isEmpty()) {
                    path = path.replaceAll("/+$", "");
                    counts.put(path, counts.getOrDefault(path, 0) + 1);
                }
            }
        }
        for (Map.Entry<String,Integer> entry : counts.entrySet()) {
            result.folders.add(new FolderItem(entry.getKey(), entry.getValue()));
        }
        return result;
    }
}
