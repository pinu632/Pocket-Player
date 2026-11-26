package com.pinu.pocketplayer.ui.profiles;

import android.content.Intent;
import android.view.View;
import androidx.appcompat.app.AppCompatActivity;
import com.pinu.pocketplayer.R;
import com.pinu.pocketplayer.data.PlaybackHistoryRepository;

/** Connects the library header to the dedicated profiles screen. */
public final class ProfileMenu {
    private final AppCompatActivity activity;
    private final View button;
    private final PlaybackHistoryRepository repository;
    private boolean closed;

    public ProfileMenu(AppCompatActivity activity, View button) {
        this.activity = activity;
        this.button = button;
        repository = PlaybackHistoryRepository.getInstance(activity);
        button.setVisibility(View.VISIBLE);
        button.setOnClickListener(view ->
                activity.startActivity(new Intent(activity, ProfilesActivity.class)));
    }

    public void refresh() {
        ProfileAppearance.apply(activity);
        repository.getProfiles(profiles -> {
            if (closed || activity.isFinishing() || activity.isDestroyed()) return;
            for (com.pinu.pocketplayer.model.UserProfile profile : profiles) {
                if (profile.id.equals(repository.getActiveUserId())) {
                    if (button instanceof android.widget.ImageView) {
                        ProfileAppearance.image((android.widget.ImageView) button, ProfileAppearance.avatar(activity, profile.id));
                        int inset = ProfileAppearance.dp(activity, 8);
                        button.setPadding(inset, inset, inset, inset);
                        button.setOutlineProvider(new android.view.ViewOutlineProvider() {
                            @Override
                            public void getOutline(View view, android.graphics.Outline outline) {
                                outline.setOval(inset, inset,
                                        view.getWidth() - inset, view.getHeight() - inset);
                            }
                        });
                        button.invalidateOutline();
                    }
                    button.setContentDescription(activity.getString(R.string.profile_selected, profile.name));
                    break;
                }
            }
        });
    }

    public void close() { closed = true; }
}
