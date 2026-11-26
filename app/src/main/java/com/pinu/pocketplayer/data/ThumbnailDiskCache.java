package com.pinu.pocketplayer.data;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Comparator;

/** Best-effort disk cache. Call only from a background thread. */
public final class ThumbnailDiskCache {
    private static final Object LOCK = new Object();
    private static final long MAX_BYTES = 100L * 1024 * 1024;
    private final File directory;

    public ThumbnailDiskCache(Context context) {
        directory = new File(context.getCacheDir(), "video_thumbnails");
    }

    public Bitmap get(String key) {
        synchronized (LOCK) {
            File file = new File(directory, hash(key) + ".jpg");
            if (!file.isFile()) return null;
            Bitmap bitmap = BitmapFactory.decodeFile(file.getAbsolutePath());
            if (bitmap == null) {
                file.delete();
            } else {
                file.setLastModified(System.currentTimeMillis());
            }
            return bitmap;
        }
    }

    public void put(String key, Bitmap bitmap) {
        synchronized (LOCK) {
            if (!directory.isDirectory() && !directory.mkdirs()) return;
            File temporary = null;
            try {
                File destination = new File(directory, hash(key) + ".jpg");
                temporary = File.createTempFile("thumb-", ".tmp", directory);
                try (FileOutputStream output = new FileOutputStream(temporary)) {
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 90, output)) return;
                }
                // Publish only fully written images.
                if (!temporary.renameTo(destination)) return;
                destination.setLastModified(System.currentTimeMillis());
                trim();
            } catch (IOException | SecurityException e) {
                Log.w("ThumbnailDiskCache", "Could not cache thumbnail", e);
            } finally {
                if (temporary != null) temporary.delete();
            }
        }
    }

    private void trim() {
        File[] files = directory.listFiles((dir, name) -> name.endsWith(".jpg"));
        if (files == null) return;
        long total = 0;
        for (File file : files) total += file.length();
        Arrays.sort(files, Comparator.comparingLong(File::lastModified));
        for (File file : files) {
            if (total <= MAX_BYTES) break;
            long size = file.length();
            if (file.delete()) total -= size;
        }
    }

    private static String hash(String key) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(key.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder();
            for (byte value : digest) {
                result.append(Character.forDigit((value & 0xff) >>> 4, 16));
                result.append(Character.forDigit(value & 0xf, 16));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
