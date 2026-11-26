package com.pinu.pocketplayer.ui.folders;

import android.content.ContentResolver;
import android.content.Intent;
import android.content.ContentUris;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.view.View;
import android.util.Log;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.pinu.pocketplayer.R;
import com.pinu.pocketplayer.model.VideoItem;
import com.pinu.pocketplayer.ui.player.PlayerActivity;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class FolderVideosActivity extends AppCompatActivity {

    private static final String TAG = "FolderVideosActivity";
    private com.pinu.pocketplayer.ui.profiles.ProfileMenu profileMenu;
    private VideoAdapter videoAdapter;
    private int historyRequest;
    private final ExecutorService scanExecutor = Executors.newSingleThreadExecutor();
    private List<VideoItem> videoItemList = new ArrayList<>();
    private void ScanForVideo(ContentResolver resolver, String folderPath){

        List<VideoItem> videos = new ArrayList<>();
        boolean modern =
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q;
        String folderColumn =
                modern
                ? MediaStore.Video.Media.RELATIVE_PATH
                : MediaStore.Video.Media.DATA;
        String selection;
        String[] args;
        if(modern){
            selection = folderColumn+"=?";
            args = new String[]{
                    folderPath.replaceAll("/+$","")+"/"
            };
        }else{
            selection = null;
            args = null;
        }

        String[] projection = {
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                folderColumn,
                MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media.DURATION

        };

        Uri collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI;

        try(Cursor cursor = resolver.query(
                collection,
                projection,
                selection,
                args,
                MediaStore.Video.Media.DISPLAY_NAME+" ASC"
        )) {

            if (cursor == null) {
                Log.w(TAG, "Video query returned no cursor");
                return;
            }
            while (cursor.moveToNext()){
                if(!modern){
                    File parent =
                            new File(cursor.getString(2))
                                    .getParentFile();
                    if(parent == null || !parent.getAbsolutePath().equals(folderPath)){
                        continue;
                    }
                }

                Uri videoUri =
                        ContentUris.withAppendedId(
                                collection,
                                cursor.getLong(0)
                        );
                videos.add(
                        new VideoItem(
                                cursor.getString(1),
                                videoUri.toString(),
                                cursor.getLong(3),
                                cursor.getLong(4)
                        )
                );

            }
            Log.d(TAG, "Found " + videos.size() + " videos in " + folderPath);
            for (VideoItem video : videos) {
                Log.d(TAG, "Video: " + video.getTitle()
                        + ", uri=" + video.getPath()
                        + ", size=" + video.getSize() + " bytes"
                        + ", duration=" + video.getDuration() + " ms");
            }
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) {
                    videoItemList = videos;
                    videoAdapter.setVideos(videos);
                    TextView count = findViewById(R.id.headerVideoCount);
                    count.setText(getResources().getQuantityString(
                            R.plurals.video_count, videos.size(), videos.size()));
                }
            });
        }




    }
    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_folder_videos);
        findViewById(R.id.searchBtn).setOnClickListener(view -> startActivity(
                new Intent(this, com.pinu.pocketplayer.ui.search.SearchActivity.class)));
        profileMenu = new com.pinu.pocketplayer.ui.profiles.ProfileMenu(this, findViewById(R.id.profileButton));
        RecyclerView videoList = findViewById(R.id.videoList);
        videoAdapter = new VideoAdapter(this, video -> {
            Intent intent = new Intent(this, PlayerActivity.class);
            intent.setData(Uri.parse(video.getPath()));
            intent.putExtra(PlayerActivity.EXTRA_VIDEO_TITLE, video.getTitle());
            ArrayList<String> paths = new ArrayList<>();
            ArrayList<String> titles = new ArrayList<>();
            for (VideoItem item : videoItemList) {
                paths.add(item.getPath());
                titles.add(item.getTitle());
            }
            intent.putStringArrayListExtra("playlist_paths", paths);
            intent.putStringArrayListExtra("playlist_titles", titles);
            intent.putExtra("playlist_index", paths.indexOf(video.getPath()));
            startActivity(intent);
        });
        videoList.setLayoutManager(new LinearLayoutManager(this));
        videoList.setAdapter(videoAdapter);

        String folderName = getIntent().getStringExtra("folder_name");
        if (folderName != null) {
            TextView title = findViewById(R.id.folderName);
            title.setText(folderName);
        }

        int videoCount = getIntent().getIntExtra("video_count", 0);
        TextView count = findViewById(R.id.headerVideoCount);
        count.setText(getResources().getQuantityString(
                R.plurals.video_count, videoCount, videoCount));
        count.setVisibility(View.VISIBLE);

        String folderPath = getIntent().getStringExtra("path");
        if (folderPath == null || folderPath.trim().isEmpty()) {
            Log.w(TAG, "Cannot scan: missing folder path");
            return;
        }
        scanExecutor.execute(() -> {
            try {
                Log.d(TAG, "Scanning folder: " + folderPath);
                ScanForVideo(getContentResolver(), folderPath);
            } catch (Exception e) {
                Log.e(TAG, "Failed to scan folder: " + folderPath, e);
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (profileMenu != null) profileMenu.refresh();
        com.pinu.pocketplayer.data.PlaybackHistoryRepository history =
                com.pinu.pocketplayer.data.PlaybackHistoryRepository.getInstance(this);
        String user = history.getActiveUserId();
        int token = ++historyRequest;
        int accent = com.pinu.pocketplayer.ui.profiles.ProfileAppearance.color(
                com.pinu.pocketplayer.ui.profiles.ProfileAppearance.avatar(this, user));
        videoAdapter.setLastWatched(null, accent);
        history.getLastPlayed(user, last -> {
            if (isFinishing() || isDestroyed() || token != historyRequest
                    || !user.equals(history.getActiveUserId())) return;
            videoAdapter.setLastWatched(last == null ? null : last.videoUri, accent);
        });
    }

    @Override
    protected void onStop() {
        historyRequest++;
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (profileMenu != null) profileMenu.close();
        scanExecutor.shutdownNow();
        videoAdapter.close();
        super.onDestroy();
    }
}
