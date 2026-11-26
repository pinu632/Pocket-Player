package com.pinu.pocketplayer.ui.profiles;

import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.pinu.pocketplayer.R;
import com.pinu.pocketplayer.data.PlaybackHistoryRepository;
import com.pinu.pocketplayer.model.UserProfile;

public class ProfilesActivity extends AppCompatActivity {
    private PlaybackHistoryRepository repository;
    private android.widget.LinearLayout list;
    private String chosenAvatar = "superhero";
    private EditText name;
    private View form;
    private View add;
    private View save;
    private TextView status;
    private boolean busy;

    @Override
    protected void onCreate(@Nullable Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_profiles);
        repository = PlaybackHistoryRepository.getInstance(this);
        list = findViewById(R.id.profileList);
        name = findViewById(R.id.profileNameInput);
        form = findViewById(R.id.addProfileForm);
        add = findViewById(R.id.addProfileButton);
        save = findViewById(R.id.saveProfileButton);
        status = findViewById(R.id.profileStatus);
        findViewById(R.id.profilesBack).setOnClickListener(view -> finish());
        add.setOnClickListener(view -> showForm(true));
        findViewById(R.id.cancelProfileButton).setOnClickListener(view -> showForm(false));
        save.setOnClickListener(view -> createProfile());
        if (state != null && state.getBoolean("adding_profile")) showForm(true);
        if (state != null) chosenAvatar = state.getString("avatar", "superhero");
        renderAvatarChoices();
        ProfileAppearance.apply(this);
        loadProfiles();
    }

    private boolean available() { return !isFinishing() && !isDestroyed(); }

    private void showForm(boolean visible) {
        form.setVisibility(visible ? View.VISIBLE : View.GONE);
        add.setVisibility(View.GONE);
        if (visible) {
            name.requestFocus();
        } else {
            ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                    .hideSoftInputFromWindow(name.getWindowToken(), 0);
        }
    }

    private void setBusy(boolean value) {
        busy = value;
        save.setEnabled(!value);
        add.setEnabled(!value);
        findViewById(R.id.cancelProfileButton).setEnabled(!value);
        for (int i = 0; i < list.getChildCount(); i++) list.getChildAt(i).setEnabled(!value);
    }

    private void loadProfiles() {
        repository.getProfiles(profiles -> {
            if (!available()) return;
            list.removeAllViews();
            String active = repository.getActiveUserId();
            status.setText(profiles.isEmpty() ? getString(R.string.profile_error) : "");
            status.setVisibility(profiles.isEmpty() ? View.VISIBLE : View.GONE);
            for (UserProfile profile : profiles) {
                String avatar = ProfileAppearance.avatar(this, profile.id);
                View tile = profileTile(profile.name, avatar, profile.id.equals(active),
                        () -> select(profile));
                tile.setOnLongClickListener(view -> {
                    if (busy) return true;
                    new androidx.appcompat.app.AlertDialog.Builder(this)
                            .setTitle(R.string.choose_avatar)
                            .setItems(ProfileAppearance.AVATARS, (dialog, which) -> {
                                ProfileAppearance.save(this, profile.id, ProfileAppearance.AVATARS[which]);
                                ProfileAppearance.apply(this);
                                loadProfiles();
                            }).show();
                    return true;
                });
                list.addView(tile);
            }
            View addTile = profileTile(getString(R.string.add_profile), null, false, () -> showForm(true));
            list.addView(addTile);
            add.setVisibility(View.GONE);
        });
    }

    private void select(UserProfile profile) {
        if (busy) return;
        setBusy(true);
        repository.selectProfile(profile.id, success -> {
            if (!available()) return;
            setBusy(false);
            if (success) {
                Toast.makeText(this, getString(R.string.profile_selected, profile.name),
                        Toast.LENGTH_SHORT).show();
                finish();
            } else {
                error();
                loadProfiles();
            }
        });
    }

    private void createProfile() {
        if (busy) return;
        String value = name.getText().toString().trim();
        if (value.isEmpty()) {
            name.setError(getString(R.string.profile_name_error));
            return;
        }
        setBusy(true);
        repository.addProfile(value, profile -> {
            if (!available()) return;
            setBusy(false);
            if (profile == null) {
                error();
                return;
            }
            ProfileAppearance.save(this, profile.id, chosenAvatar);
            select(profile);
        });
    }


    private View profileTile(String label, String avatar, boolean selected, Runnable click) {
        int accent = ProfileAppearance.color(avatar);
        android.widget.LinearLayout tile = new android.widget.LinearLayout(this);
        tile.setOrientation(android.widget.LinearLayout.VERTICAL);
        tile.setGravity(android.view.Gravity.CENTER);
        tile.setPadding(10, 12, 10, 12);
        tile.setLayoutParams(new android.widget.LinearLayout.LayoutParams(
                ProfileAppearance.dp(this, 112), -2));
        android.widget.FrameLayout ring = new android.widget.FrameLayout(this);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        bg.setColor(0x332F303A);
        bg.setStroke(ProfileAppearance.dp(this, selected ? 3 : 1), selected ? accent : 0x557E8190);
        ring.setBackground(bg);
        int inset = ProfileAppearance.dp(this, 5);
        ring.setPadding(inset, inset, inset, inset);
        if (avatar == null) {
            TextView plus = new TextView(this);
            plus.setText("+"); plus.setTextSize(36); plus.setTextColor(Color.WHITE);
            plus.setGravity(android.view.Gravity.CENTER);
            ring.addView(plus, new android.widget.FrameLayout.LayoutParams(-1, -1));
        } else {
            android.widget.ImageView image = new android.widget.ImageView(this);
            ProfileAppearance.image(image, avatar);
            ring.addView(image, new android.widget.FrameLayout.LayoutParams(-1, -1));
        }
        tile.addView(ring, new android.widget.LinearLayout.LayoutParams(
                ProfileAppearance.dp(this, 88), ProfileAppearance.dp(this, 88)));
        TextView title = new TextView(this);
        title.setText(label); title.setTextSize(14);
        title.setTextColor(selected ? accent : Color.WHITE);
        title.setGravity(android.view.Gravity.CENTER);
        title.setMaxLines(1); title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setPadding(0, ProfileAppearance.dp(this, 12), 0, 0);
        tile.addView(title, new android.widget.LinearLayout.LayoutParams(-1, -2));
        tile.setSelected(selected);
        tile.setContentDescription(label + (selected ? ", selected" : ""));
        tile.setOnClickListener(view -> { if (!busy) click.run(); });
        return tile;
    }

    private void renderAvatarChoices() {
        android.widget.LinearLayout choices = findViewById(R.id.avatarChoices);
        choices.removeAllViews();
        for (String avatar : ProfileAppearance.AVATARS) {
            choices.addView(profileTile(
                    avatar.substring(0, 1).toUpperCase(java.util.Locale.ROOT) + avatar.substring(1),
                    avatar, avatar.equals(chosenAvatar), () -> {
                        chosenAvatar = avatar;
                        renderAvatarChoices();
                    }));
        }
    }

    private void error() {
        Toast.makeText(this, R.string.profile_error, Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        state.putString("avatar", chosenAvatar);
        state.putBoolean("adding_profile", form.getVisibility() == View.VISIBLE);
        super.onSaveInstanceState(state);
    }
}
