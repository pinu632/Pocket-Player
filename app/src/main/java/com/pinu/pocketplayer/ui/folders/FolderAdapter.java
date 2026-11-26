package com.pinu.pocketplayer.ui.folders;

import com.pinu.pocketplayer.R;
import com.pinu.pocketplayer.util.PathUtils;


import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.pinu.pocketplayer.model.FolderItem;

import java.util.ArrayList;
import java.util.List;

public class FolderAdapter
        extends RecyclerView.Adapter<FolderAdapter.FolderViewHolder> {

    public interface OnFolderClickListener {
        void onFolderClick(FolderItem folder);
    }

    private final List<FolderItem> folders = new ArrayList<>();
    private final OnFolderClickListener clickListener;

    public FolderAdapter(OnFolderClickListener clickListener) {
        this.clickListener = clickListener;
    }

    public void setFolders(List<FolderItem> newFolders) {
        folders.clear();
        folders.addAll(newFolders);
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public FolderViewHolder onCreateViewHolder(
            @NonNull ViewGroup parent,
            int viewType
    ) {
        View row = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_folder, parent, false);

        return new FolderViewHolder(row);
    }

    @Override
    public void onBindViewHolder(
            @NonNull FolderViewHolder holder,
            int position
    ) {
        FolderItem folder = folders.get(position);

        holder.folderPath.setText(PathUtils.getFolderName(folder.getPath()));

        holder.videoCount.setText(
                folder.getVideoCount() + " videos"
        );

        holder.itemView.setOnClickListener(view ->
                clickListener.onFolderClick(folder)
        );
    }

    @Override
    public int getItemCount() {
        return folders.size();
    }

    static class FolderViewHolder extends RecyclerView.ViewHolder {
        final TextView folderPath;
        final TextView videoCount;

        FolderViewHolder(@NonNull View itemView) {
            super(itemView);

            folderPath = itemView.findViewById(R.id.folderPath);
            videoCount = itemView.findViewById(R.id.videoCount);
        }
    }
}