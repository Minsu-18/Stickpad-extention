package com.stickpad;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

public class StickPadOverlayService extends Service {

    private WindowManager windowManager;
    private WindowManager.LayoutParams params;
    private LinearLayout root;
    private LinearLayout keysContainer;
    private LinearLayout rightToolbar;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private boolean isDark = true;
    private boolean isQwerty = true;
    private boolean isLocked = false;
    private int shiftState = 0; // 0 = off, 1 = shift, 2 = caps lock
    private boolean ctrlActive = false;
    private boolean altActive = false;
    private long lastShiftTap = 0;

    private final Runnable repeatBackspace = new Runnable() {
        @Override
        public void run() {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.sendBackspace();
            handler.postDelayed(this, 65);
        }
    };

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable roundBg(int color, int radiusDp, int strokeColor, int strokeDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(dp(radiusDp));
        if (strokeDp > 0) gd.setStroke(dp(strokeDp), strokeColor);
        return gd;
    }

    private int toKeyCode(String s) {
        if (s == null || s.length() != 1) return KeyEvent.KEYCODE_UNKNOWN;
        char c = Character.toUpperCase(s.charAt(0));
        if (c >= 'A' && c <= 'Z') return KeyEvent.KEYCODE_A + (c - 'A');
        if (c >= '0' && c <= '9') return KeyEvent.KEYCODE_0 + (c - '0');
        return KeyEvent.KEYCODE_UNKNOWN;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        Toast.makeText(this, "StickPad Overlay Starting...", Toast.LENGTH_SHORT).show();
        try {
            windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);

            int overlayType = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;

            int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;

            DisplayMetrics realMetrics = new DisplayMetrics();
            windowManager.getDefaultDisplay().getRealMetrics(realMetrics);

            int initW = Math.min(dp(580), realMetrics.widthPixels - dp(24));
            int initH = dp(330);

            params = new WindowManager.LayoutParams(
                    initW, initH, overlayType, flags, PixelFormat.TRANSLUCENT);
            params.gravity = Gravity.TOP | Gravity.START;
            params.x = Math.max(0, (realMetrics.widthPixels - initW) / 2);
            params.y = Math.max(0, realMetrics.heightPixels - initH - dp(24));

            buildUI();
            windowManager.addView(root, params);
            Toast.makeText(this, "StickPad Overlay OK", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "Error: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        handler.removeCallbacks(repeatBackspace);
        if (root != null && windowManager != null) {
            try {
                windowManager.removeView(root);
            } catch (Exception ignored) {}
            root = null;
        }
    }

    private void buildUI() {
        int bgColor = isDark ? Color.parseColor("#E6141418") : Color.parseColor("#E6F2F3F7");
        int borderColor = isDark ? Color.parseColor("#44FFFFFF") : Color.parseColor("#33000000");

        if (root == null) {
            root = new LinearLayout(this);
            root.setOrientation(LinearLayout.VERTICAL);
        } else {
            root.removeAllViews();
        }
        root.setBackground(roundBg(bgColor, 14, borderColor, 1));
        root.setPadding(dp(6), dp(4), dp(6), dp(6));

        // Top Drag Handle Bar
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(8), dp(4), dp(8), dp(4));

        TextView title = new TextView(this);
        title.setText("StickPad  •  Drag to move");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        title.setTextColor(isDark ? Color.parseColor("#99FFFFFF") : Color.parseColor("#99000000"));
        topBar.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        // Corner Resize Handle
        TextView resizeHandle = new TextView(this);
        resizeHandle.setText("⤢");
        resizeHandle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        resizeHandle.
