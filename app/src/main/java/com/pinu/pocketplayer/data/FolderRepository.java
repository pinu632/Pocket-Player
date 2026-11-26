package com.pinu.pocketplayer.data;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.util.Log;

import com.pinu.pocketplayer.model.FolderItem;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Reads video folder metadata. Call queryVideoFolders off the main thread. */
public class FolderRepository {
    private static final String TAG = "PocketPlayer";
    private final ContentResolver contentResolver;

    public FolderRepository(ContentResolver contentResolver) {
        this.contentResolver = contentResolver;
    }

    public List<FolderItem> queryVideoFolders() {
        Map<String, Integer> counts =
                new TreeMap<>(String.CASE_INSENSITIVE_ORDER);

        boolean hasRelativePath =
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q;

        Uri collection;
        String[] projection;

        if (hasRelativePath) {
            collection = MediaStore.Video.Media.getContentUri(
                    MediaStore.VOLUME_EXTERNAL
            );
            projection = new String[] {
                    MediaStore.Video.Media.RELATIVE_PATH
            };
        } else {
            collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
            projection = new String[] {
                    MediaStore.Video.Media.DATA
            };
        }

        try (Cursor cursor = contentResolver.query(
                collection,
                projection,
                null,
                null,
                MediaStore.Video.Media.DATE_ADDED + " DESC"
        )) {
            if (cursor == null) {
                return new ArrayList<>();
            }

            Log.d(TAG, "Video rows returned: " + cursor.getCount());

            String columnName = hasRelativePath
                    ? MediaStore.Video.Media.RELATIVE_PATH
                    : MediaStore.Video.Media.DATA;

            int pathColumn =
                    cursor.getColumnIndexOrThrow(columnName);

            while (cursor.moveToNext()) {
                String folderPath = cursor.getString(pathColumn);

                if (!hasRelativePath && folderPath != null) {
                    File parent = new File(folderPath).getParentFile();
                    folderPath = parent == null
                            ? "Unknown folder"
                            : parent.getAbsolutePath();
                }

                if (folderPath == null || folderPath.trim().isEmpty()) {
                    folderPath = "Unknown folder";
                } else {
                    folderPath = folderPath.replaceAll("/+$", "");
                }

                counts.put(
                        folderPath,
                        counts.getOrDefault(folderPath, 0) + 1
                );
            }
        }

        List<FolderItem> folders = new ArrayList<>();

        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            folders.add(new FolderItem(entry.getKey(), entry.getValue()));
        }

        return folders;
    }

}
