package com.pinu.pocketplayer.ui.profiles;
import android.app.Activity;
import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import com.pinu.pocketplayer.R;
import com.pinu.pocketplayer.data.PlaybackHistoryRepository;
import java.io.InputStream;
import java.util.HashMap;

public final class ProfileAppearance {
    public static final int SUPERHERO=0xFFFF1744, NATURE=0xFF10B981,
        ASTRONOMY=0xFF8B5CF6, TECH=0xFF00BFFF, BOOKWORM=0xFFF59E0B;
    public static final int BACKGROUND=0xFF101014;
    public static final String[] AVATARS={"superhero","nature","astronomy","tech","bookworm"};
    private static final int[] COLORS={SUPERHERO,NATURE,ASTRONOMY,TECH,BOOKWORM};
    private static final HashMap<String,Bitmap> images=new HashMap<>();
    public static String avatar(Context c,String id) {
        return c.getSharedPreferences("profile_appearance",0).getString(id,"superhero");
    }
    public static void save(Context c,String id,String avatar) {
        c.getSharedPreferences("profile_appearance",0).edit().putString(id,avatar).apply();
    }
    public static int color(String avatar) {
        for(int i=0;i<AVATARS.length;i++) if(AVATARS[i].equals(avatar)) return COLORS[i];
        return SUPERHERO;
    }
    public static int dp(Context c,int value) {
        return Math.round(value*c.getResources().getDisplayMetrics().density);
    }
    public static void image(ImageView view,String avatar) {
        Bitmap bitmap=images.get(avatar);
        if(bitmap==null) {
            try(InputStream in=view.getContext().getAssets().open(avatar+".webp")) {
                BitmapFactory.Options options=new BitmapFactory.Options();
                options.inSampleSize=2;
                bitmap=BitmapFactory.decodeStream(in,null,options);
                if(bitmap!=null) images.put(avatar,bitmap);
            } catch(Exception ignored) { }
        }
        view.setImageTintList(null);
        if(bitmap!=null) view.setImageBitmap(bitmap);
        else view.setImageResource(R.drawable.ic_profile);
        view.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable circle=new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(color(avatar));
        view.setBackground(circle);
        view.setClipToOutline(true);
    }
    public static void apply(Activity activity) {
        String id=PlaybackHistoryRepository.getInstance(activity).getActiveUserId();
        int accent=color(avatar(activity,id));
        View root=((android.view.ViewGroup)activity.findViewById(android.R.id.content)).getChildAt(0);
        GradientDrawable fade=new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{(accent & 0x00FFFFFF)|0x66000000,0x00101014});
        if(activity instanceof com.pinu.pocketplayer.ui.player.PlayerActivity) {
            activity.findViewById(R.id.playerHeader).setBackgroundResource(R.drawable.gradient_bg_black);
            activity.findViewById(R.id.playerBottomControls).setBackgroundResource(R.drawable.gradient_bg_black_bottom);
        } else {
            LayerDrawable background=new LayerDrawable(new Drawable[]{new ColorDrawable(BACKGROUND),fade});
            background.setLayerHeight(1,dp(activity,300));
            background.setLayerGravity(1,Gravity.TOP|Gravity.FILL_HORIZONTAL);
            root.setBackground(background);
            activity.getWindow().setStatusBarColor(androidx.core.graphics.ColorUtils.compositeColors(
                (accent & 0x00FFFFFF)|0x66000000,BACKGROUND));
            activity.getWindow().setNavigationBarColor(BACKGROUND);
        }
    }
}
