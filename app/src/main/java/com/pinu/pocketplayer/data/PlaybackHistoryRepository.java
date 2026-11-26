package com.pinu.pocketplayer.data;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.pinu.pocketplayer.model.PlaybackHistory;
import com.pinu.pocketplayer.model.UserProfile;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Serializes database reads/writes; callbacks run on the main thread. */
public final class PlaybackHistoryRepository {
    public static final String LOCAL_USER = "local";
    private static volatile PlaybackHistoryRepository instance;
    private final Database database;
    private final SharedPreferences preferences;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    public static PlaybackHistoryRepository getInstance(Context context) {
        if (instance == null) {
            synchronized (PlaybackHistoryRepository.class) {
                if (instance == null) instance = new PlaybackHistoryRepository(context);
            }
        }
        return instance;
    }

    private PlaybackHistoryRepository(Context context) {
        database = new Database(context.getApplicationContext());
        preferences = context.getApplicationContext().getSharedPreferences("profiles", Context.MODE_PRIVATE);
    }

    public String getActiveUserId() {
        return preferences.getString("active_user_id", LOCAL_USER);
    }

    public void getProfiles(Consumer<List<UserProfile>> callback) {
        io.execute(() -> {
            List<UserProfile> profiles = new ArrayList<>();
            try (Cursor cursor = database.getReadableDatabase().query("profiles",
                    new String[]{"id", "name"}, null, null, null, null, "created_at ASC, id ASC")) {
                while (cursor.moveToNext()) profiles.add(new UserProfile(cursor.getString(0), cursor.getString(1)));
            } catch (Exception e) {
                Log.e("PlaybackHistory", "Could not load profiles", e);
            }
            main.post(() -> callback.accept(profiles));
        });
    }

    public void addProfile(String name, Consumer<UserProfile> callback) {
        io.execute(() -> {
            UserProfile profile = null;
            String trimmed = name == null ? "" : name.trim();
            if (!trimmed.isEmpty() && trimmed.length() <= 30) {
                try {
                    String id = UUID.randomUUID().toString();
                    ContentValues values = new ContentValues();
                    values.put("id", id);
                    values.put("name", trimmed);
                    values.put("created_at", System.currentTimeMillis());
                    if (database.getWritableDatabase().insertOrThrow("profiles", null, values) != -1) {
                        profile = new UserProfile(id, trimmed);
                    }
                } catch (Exception e) {
                    Log.e("PlaybackHistory", "Could not create profile", e);
                }
            }
            UserProfile result = profile;
            main.post(() -> callback.accept(result));
        });
    }

    public void selectProfile(String id, Consumer<Boolean> callback) {
        io.execute(() -> {
            boolean selected = false;
            try (Cursor cursor = database.getReadableDatabase().query("profiles",
                    new String[]{"id"}, "id = ?", new String[]{id}, null, null, null)) {
                if (cursor.moveToFirst()) {
                    selected = preferences.edit().putString("active_user_id", id).commit();
                }
            } catch (Exception e) {
                Log.e("PlaybackHistory", "Could not select profile", e);
            }
            boolean result = selected;
            main.post(() -> callback.accept(result));
        });
    }

    public void save(PlaybackHistory history) {
        io.execute(() -> {
            try {
                ContentValues values = new ContentValues();
                values.put("user_id", history.userId);
                values.put("video_uri", history.videoUri);
                values.put("title", history.title);
                values.put("position_ms", history.positionMs);
                values.put("duration_ms", history.durationMs);
                values.put("last_played_at", history.lastPlayedAt);
                values.put("completed", history.completed ? 1 : 0);
                database.getWritableDatabase().insertWithOnConflict(
                        "playback_history", null, values, SQLiteDatabase.CONFLICT_REPLACE);
            } catch (Exception e) {
                Log.e("PlaybackHistory", "Could not save progress", e);
            }
        });
    }

    public void get(String userId, String uri, Consumer<PlaybackHistory> callback) {
        query("user_id = ? AND video_uri = ?", new String[]{userId, uri}, callback);
    }

    public void getLastPlayed(String userId, Consumer<PlaybackHistory> callback) {
        query("user_id = ?", new String[]{userId}, callback);
    }

    private void query(String selection, String[] args, Consumer<PlaybackHistory> callback) {
        io.execute(() -> {
            PlaybackHistory result = null;
            try (Cursor cursor = database.getReadableDatabase().query(
                    "playback_history", null, selection, args, null, null,
                    "last_played_at DESC", "1")) {
                if (cursor.moveToFirst()) {
                    result = new PlaybackHistory(
                            cursor.getString(cursor.getColumnIndexOrThrow("user_id")),
                            cursor.getString(cursor.getColumnIndexOrThrow("video_uri")),
                            cursor.getString(cursor.getColumnIndexOrThrow("title")),
                            cursor.getLong(cursor.getColumnIndexOrThrow("position_ms")),
                            cursor.getLong(cursor.getColumnIndexOrThrow("duration_ms")),
                            cursor.getLong(cursor.getColumnIndexOrThrow("last_played_at")),
                            cursor.getInt(cursor.getColumnIndexOrThrow("completed")) != 0);
                }
            } catch (Exception e) {
                Log.e("PlaybackHistory", "Could not read progress", e);
            }
            PlaybackHistory history = result;
            main.post(() -> callback.accept(history));
        });
    }

    private static final class Database extends SQLiteOpenHelper {
        Database(Context context) {
            super(context, "playback_history.db", null, 2);
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE playback_history ("
                    + "user_id TEXT NOT NULL, video_uri TEXT NOT NULL, title TEXT NOT NULL,"
                    + "position_ms INTEGER NOT NULL, duration_ms INTEGER NOT NULL,"
                    + "last_played_at INTEGER NOT NULL, completed INTEGER NOT NULL DEFAULT 0,"
                    + "PRIMARY KEY(user_id, video_uri))");
            db.execSQL("CREATE INDEX history_last_played ON playback_history(user_id, last_played_at DESC)");
            createProfiles(db);
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            if (oldVersion < 2) createProfiles(db);
        }

        private static void createProfiles(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS profiles (id TEXT PRIMARY KEY NOT NULL,"
                    + "name TEXT NOT NULL, created_at INTEGER NOT NULL)");
            ContentValues values = new ContentValues();
            values.put("id", LOCAL_USER);
            values.put("name", "Default User");
            values.put("created_at", 0L);
            db.insertWithOnConflict("profiles", null, values, SQLiteDatabase.CONFLICT_IGNORE);
        }
    }
}
