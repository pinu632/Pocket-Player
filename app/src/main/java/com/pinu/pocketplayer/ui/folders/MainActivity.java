package com.pinu.pocketplayer.ui.folders;

import com.pinu.pocketplayer.R;
import com.pinu.pocketplayer.data.FolderRepository;
import com.pinu.pocketplayer.util.PathUtils;
import com.pinu.pocketplayer.ui.profiles.ProfileMenu;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.EditText;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.pinu.pocketplayer.model.FolderItem;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {

    private static final String TAG = "PocketPlayer";

    private final ExecutorService ioExecutor =
            Executors.newSingleThreadExecutor();

    private ProfileMenu profileMenu;
    private ContinueWatchingCard continueWatching;
    private FolderRepository folderRepository;
    private FolderAdapter folderAdapter;
    private TextView emptyMessage;
    private EditText folderSearch;
    private final List<FolderItem> allFolders = new ArrayList<>();
    private boolean foldersLoaded;

    private ActivityResultLauncher<String[]> videoPermissionLauncher;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        profileMenu = new ProfileMenu(this, findViewById(R.id.profileButton));
        continueWatching = new ContinueWatchingCard(this);
        folderRepository = new FolderRepository(getContentResolver());

        RecyclerView folderList = findViewById(R.id.folderList);
        emptyMessage = findViewById(R.id.emptyMessage);

        folderAdapter = new FolderAdapter(folder -> {
            // The folder list is working. The next screen can show its videos.
            Intent intent = new Intent(
                    MainActivity.this,
                    FolderVideosActivity.class
            );
            intent.putExtra("path",folder.getPath());
            intent.putExtra("video_count",folder.getVideoCount());
            intent.putExtra("folder_name", PathUtils.getFolderName(folder.getPath()));
            MainActivity.this.startActivity(intent);
        });

        folderList.setLayoutManager(new LinearLayoutManager(this));
        folderList.setAdapter(folderAdapter);

        folderSearch = findViewById(R.id.folderSearch);
        View normalHeader = findViewById(R.id.normalHeader);
        View searchHeader = findViewById(R.id.searchHeader);
        findViewById(R.id.searchBtn).setOnClickListener(view ->
                startActivity(new Intent(this, com.pinu.pocketplayer.ui.search.SearchActivity.class)));
        findViewById(R.id.searchClear).setOnClickListener(view -> folderSearch.setText(""));
        findViewById(R.id.searchBack).setOnClickListener(view -> {
            folderSearch.setText("");
            folderSearch.clearFocus();
            InputMethodManager keyboard = (InputMethodManager)
                    getSystemService(INPUT_METHOD_SERVICE);
            keyboard.hideSoftInputFromWindow(folderSearch.getWindowToken(), 0);
            searchHeader.setVisibility(View.GONE);
            normalHeader.setVisibility(View.VISIBLE);
        });
        folderSearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (foldersLoaded) {
                    filterFolders();
                }
            }

            @Override
            public void afterTextChanged(Editable s) {}
        });

        videoPermissionLauncher = registerForActivityResult(
                new ActivityResultContracts.RequestMultiplePermissions(),
                result -> {
                    if (hasVideoPermission()) {
                        loadFoldersInBackground();
                    } else {
                        showEmptyMessage("Allow video access to scan your library");
                    }
                }
        );

        requestPermissionOrLoad();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (profileMenu != null) profileMenu.refresh();
        if (continueWatching != null) continueWatching.refresh();
    }

    @Override
    protected void onStop() {
        if (continueWatching != null) continueWatching.stop();
        super.onStop();
    }

    private void requestPermissionOrLoad() {
        if (hasVideoPermission()) {
            loadFoldersInBackground();
            return;
        }

        String[] permissions;

        if (Build.VERSION.SDK_INT >= 34) {
            permissions = new String[] {
                    Manifest.permission.READ_MEDIA_VIDEO,
                    Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
            };
        } else if (Build.VERSION.SDK_INT >= 33) {
            permissions = new String[] {
                    Manifest.permission.READ_MEDIA_VIDEO
            };
        } else {
            permissions = new String[] {
                    Manifest.permission.READ_EXTERNAL_STORAGE
            };
        }

        videoPermissionLauncher.launch(permissions);
    }

    private boolean hasVideoPermission() {
        if (Build.VERSION.SDK_INT >= 34) {
            return checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO)
                    == PackageManager.PERMISSION_GRANTED
                    || checkSelfPermission(
                    Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
            ) == PackageManager.PERMISSION_GRANTED;
        }

        if (Build.VERSION.SDK_INT >= 33) {
            return checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO)
                    == PackageManager.PERMISSION_GRANTED;
        }

        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void loadFoldersInBackground() {
        ioExecutor.execute(() -> {
            try {
                List<FolderItem> folders = folderRepository.queryVideoFolders();

                runOnUiThread(() -> {
                    allFolders.clear();
                    allFolders.addAll(folders);
                    foldersLoaded = true;
                    filterFolders();
                });
            } catch (Exception e) {
                Log.e(TAG, "Could not load video folders", e);

                runOnUiThread(() ->
                        showEmptyMessage("Could not read video folders")
                );
            }
        });
    }

    private void filterFolders() {
        String query = folderSearch.getText().toString().trim().toLowerCase(Locale.ROOT);
        List<FolderItem> matches = new ArrayList<>();
        for (FolderItem folder : allFolders) {
            String name = PathUtils.getFolderName(folder.getPath());
            if (name.toLowerCase(Locale.ROOT).contains(query)) {
                matches.add(folder);
            }
        }
        folderAdapter.setFolders(matches);
        if (allFolders.isEmpty()) {
            showEmptyMessage("No accessible videos found");
        } else if (matches.isEmpty()) {
            showEmptyMessage(getString(R.string.no_matching_folders));
        } else {
            emptyMessage.setVisibility(View.GONE);
        }
    }

    private void showEmptyMessage(String message) {
        emptyMessage.setText(message);
        emptyMessage.setVisibility(View.VISIBLE);
    }

    @Override
    protected void onDestroy() {
        ioExecutor.shutdownNow();
        if (profileMenu != null) profileMenu.close();
        if (continueWatching != null) continueWatching.close();
        super.onDestroy();
    }
}