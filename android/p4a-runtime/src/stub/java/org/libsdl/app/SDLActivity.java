package org.libsdl.app;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * Compile-time preview stub for SDL2's SDLActivity.
 * Automatically excluded once runtime/build_runtime.sh syncs the real python-for-android
 * SDL2 + CPython + Pygame + NumPy + Pillow runtime (pge.useRuntimeStubs=false).
 */
public class SDLActivity extends Activity {
    private static final String TAG = "PGE-SDLStub";
    protected static ViewGroup mLayout;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#10141D"));

        TextView notice = new TextView(this);
        notice.setText(
            "PGE SDL2/Python 執行核心尚未編譯 (Stub 預覽模式)\n\n" +
            "您可以在此測試虛擬手把覆蓋層、按鍵配置與介面操作。\n" +
            "若要執行真正的 Pygame 遊戲，請在 Linux/WSL2 執行：\n" +
            "  bash runtime/build_runtime.sh\n" +
            "或使用 GitHub Actions 自動建置完整 APK。"
        );
        notice.setTextColor(Color.parseColor("#CBD5E1"));
        notice.setTextSize(15f);
        notice.setGravity(Gravity.CENTER);
        notice.setPadding(64, 64, 64, 64);

        root.addView(notice, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ));
        mLayout = root;
        setContentView(root);
    }

    public static void onNativeKeyDown(int keycode) {
        Log.d(TAG, "Stub onNativeKeyDown(keycode=" + keycode + ")");
    }

    public static void onNativeKeyUp(int keycode) {
        Log.d(TAG, "Stub onNativeKeyUp(keycode=" + keycode + ")");
    }
}
