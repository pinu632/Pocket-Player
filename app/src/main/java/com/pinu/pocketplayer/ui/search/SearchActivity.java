package com.pinu.pocketplayer.ui.search;

import android.content.Intent;
import android.net.Uri;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.*;
import com.pinu.pocketplayer.R;
import com.pinu.pocketplayer.data.LibrarySearchRepository;
import com.pinu.pocketplayer.model.*;
import com.pinu.pocketplayer.ui.folders.*;
import com.pinu.pocketplayer.ui.player.PlayerActivity;
import com.pinu.pocketplayer.ui.profiles.ProfileAppearance;
import com.pinu.pocketplayer.util.PathUtils;
import java.util.*;
import java.util.concurrent.*;

public final class SearchActivity extends AppCompatActivity {
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private LibrarySearchRepository library;
    private EditText search;
    private TextView status;
    private FolderAdapter folders;
    private VideoAdapter videos;
    private int mode;
    private int generation;
    private final Runnable filter = this::filterResults;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int padding = ProfileAppearance.dp(this, 16);
        root.setPadding(padding, padding, padding, padding);
        setContentView(root);
        View header = getLayoutInflater().inflate(R.layout.folder_search_bar, root, false);
        header.setVisibility(View.VISIBLE);
        root.addView(header);
        search = header.findViewById(R.id.folderSearch);
        search.setHint(R.string.search_library);
        header.findViewById(R.id.searchBack).setOnClickListener(v -> finish());
        header.findViewById(R.id.searchClear).setOnClickListener(v -> search.setText(""));
        com.google.android.material.tabs.TabLayout filters =
                new com.google.android.material.tabs.TabLayout(this);
        filters.setTabMode(com.google.android.material.tabs.TabLayout.MODE_FIXED);
        filters.setTabGravity(com.google.android.material.tabs.TabLayout.GRAVITY_FILL);
        filters.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        filters.setTabTextColors(0xFFB8BBC4, 0xFFFFFFFF);
        int accent = ProfileAppearance.color(ProfileAppearance.avatar(this,
                com.pinu.pocketplayer.data.PlaybackHistoryRepository.getInstance(this).getActiveUserId()));
        filters.setSelectedTabIndicatorColor(accent);
        filters.setSelectedTabIndicatorHeight(ProfileAppearance.dp(this, 3));
        filters.setTabIndicatorFullWidth(true);
        filters.setTabRippleColor(android.content.res.ColorStateList.valueOf(0x22FFFFFF));
        String[] labels = {getString(R.string.search_all), getString(R.string.search_videos),
                getString(R.string.search_folder_filter)};
        mode = state == null ? 0 : Math.max(0, Math.min(2, state.getInt("mode")));
        for (int i = 0; i < labels.length; i++) {
            filters.addTab(filters.newTab().setText(labels[i]), i == mode);
        }
        LinearLayout.LayoutParams tabsParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ProfileAppearance.dp(this, 48));
        tabsParams.topMargin = ProfileAppearance.dp(this, 8);
        tabsParams.bottomMargin = ProfileAppearance.dp(this, 4);
        root.addView(filters, tabsParams);
        filters.addOnTabSelectedListener(new com.google.android.material.tabs.TabLayout.OnTabSelectedListener() {
            @Override public void onTabSelected(com.google.android.material.tabs.TabLayout.Tab tab) {
                mode = tab.getPosition();
                filterResults();
            }
            @Override public void onTabUnselected(com.google.android.material.tabs.TabLayout.Tab tab) { }
            @Override public void onTabReselected(com.google.android.material.tabs.TabLayout.Tab tab) { }
        });
        status = new TextView(this);
        status.setTextColor(0xFFB8BBC4);
        status.setPadding(0, padding, 0, padding);
        root.addView(status);
        folders = new FolderAdapter(folder -> {
            Intent intent = new Intent(this, FolderVideosActivity.class);
            intent.putExtra("path", folder.getPath());
            intent.putExtra("folder_name", PathUtils.getFolderName(folder.getPath()));
            intent.putExtra("video_count", folder.getVideoCount());
            startActivity(intent);
        });
        videos = new VideoAdapter(this, video -> {
            Intent intent = new Intent(this, PlayerActivity.class);
            intent.setData(Uri.parse(video.getPath()));
            intent.putExtra(PlayerActivity.EXTRA_VIDEO_TITLE, video.getTitle());
            startActivity(intent);
        });
        RecyclerView results = new RecyclerView(this);
        results.setLayoutManager(new LinearLayoutManager(this));
        results.setAdapter(new ConcatAdapter(folders, videos));
        root.addView(results, new LinearLayout.LayoutParams(-1, 0, 1));
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s,int start,int count,int after) { }
            public void onTextChanged(CharSequence s,int start,int before,int count) {
                main.removeCallbacks(filter);
                main.postDelayed(filter, 180);
            }
            public void afterTextChanged(Editable s) { }
        });
        if (state != null) search.setText(state.getString("query", ""));
        search.requestFocus();
    }

    @Override protected void onResume() {
        super.onResume();
        ProfileAppearance.apply(this);
        int token = ++generation;
        status.setText(R.string.search_loading);
        io.execute(() -> {
            try {
                LibrarySearchRepository snapshot = LibrarySearchRepository.load(getContentResolver());
                main.post(() -> {
                    if (isDestroyed() || token != generation) return;
                    library = snapshot;
                    filterResults();
                });
            } catch (Exception e) {
                main.post(() -> {
                    if (isDestroyed() || token != generation) return;
                    library = null;
                    folders.setFolders(Collections.emptyList());
                    videos.setVideos(Collections.emptyList());
                    status.setText(R.string.search_error);
                });
            }
        });
    }

    private void filterResults() {
        if (library == null) return;
        String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        List<FolderItem> folderMatches = new ArrayList<>();
        List<VideoItem> videoMatches = new ArrayList<>();
        // With no query, All and Videos show the video library immediately.
        // The Folders tab still lets the user browse all video-containing folders.
        if (mode == 2 || (mode == 0 && !query.isEmpty())) {
            for (FolderItem folder : library.folders) {
                if (PathUtils.getFolderName(folder.getPath()).toLowerCase(Locale.ROOT).contains(query)) {
                    folderMatches.add(folder);
                }
            }
        }
        if (mode != 2) for (VideoItem video : library.videos) {
            if (video.getTitle().toLowerCase(Locale.ROOT).contains(query)) videoMatches.add(video);
        }
        folders.setFolders(folderMatches);
        videos.setVideos(videoMatches);
        status.setText(folderMatches.isEmpty() && videoMatches.isEmpty()
                ? getString(R.string.search_no_results)
                : getString(R.string.search_count, folderMatches.size(), videoMatches.size()));
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("query", search.getText().toString());
        state.putInt("mode", mode);
        super.onSaveInstanceState(state);
    }
    @Override protected void onDestroy() {
        generation++;
        main.removeCallbacksAndMessages(null);
        io.shutdownNow();
        if (videos != null) videos.close();
        super.onDestroy();
    }
}
