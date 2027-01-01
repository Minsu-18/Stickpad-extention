package com.stickpad;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;

public class StickPadAccessibilityService extends AccessibilityService {

    private static StickPadAccessibilityService instance;
    private WindowManager windowManager;
    private WindowManager.LayoutParams cursorParams;
    private View cursorView;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private float cursorX = 300f;
    private float cursorY = 300f;
    private int screenW = 1080;
    private int screenH = 1920;

    public static StickPadAccessibilityService getInstance() {
        return instance;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        DisplayMetrics dm = new DisplayMetrics();
        windowManager.getDefaultDisplay().getRealMetrics(dm);
        screenW = dm.widthPixels;
        screenH = dm.heightPixels;
        cursorX = screenW / 2f;
        cursorY = screenH / 2f;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        hideCursor();
        if (instance == this) instance = null;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {}

    @Override
    public void onInterrupt() {}

    public void showCursor() {
        handler.post(() -> {
            if (cursorView != null || windowManager == null) return;
            int size = Math.round(18 * getResources().getDisplayMetrics().density);

            cursorView = new View(this);
            GradientDrawable gd = new GradientDrawable();
            gd.setShape(GradientDrawable.OVAL);
            gd.setColor(Color.parseColor("#DD4A6CF7"));
            gd.setStroke(Math.round(2 * getResources().getDisplayMetrics().density), Color.WHITE);
            cursorView.setBackground(gd);

            int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;

            cursorParams = new WindowManager.LayoutParams(
                    size,
                    size,
                    type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT
            );
            cursorParams.gravity = Gravity.TOP | Gravity.START;
            cursorParams.x = Math.round(cursorX - size / 2f);
            cursorParams.y = Math.round(cursorY - size / 2f);

            try {
                windowManager.addView(cursorView, cursorParams);
            } catch (Exception ignored) {}
        });
    }

    public void hideCursor() {
        handler.post(() -> {
            if (cursorView != null && windowManager != null) {
                try {
                    windowManager.removeView(cursorView);
                } catch (Exception ignored) {}
                cursorView = null;
            }
        });
    }

    public void moveCursor(float dx, float dy) {
        handler.post(() -> {
            if (cursorView == null || cursorParams == null) return;
            DisplayMetrics dm = new DisplayMetrics();
            windowManager.getDefaultDisplay().getRealMetrics(dm);
            screenW = dm.widthPixels;
            screenH = dm.heightPixels;

            cursorX = Math.max(0, Math.min(screenW, cursorX + dx));
            cursorY = Math.max(0, Math.min(screenH, cursorY + dy));
            int half = cursorParams.width / 2;
            cursorParams.x = Math.round(cursorX - half);
            cursorParams.y = Math.round(cursorY - half);
            try {
                windowManager.updateViewLayout(cursorView, cursorParams);
            } catch (Exception ignored) {}
        });
    }

    public void performTap() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return;
        Path p = new Path();
        p.moveTo(cursorX, cursorY);
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(p, 0, 60);
        dispatchGesture(new GestureDescription.Builder().addStroke(stroke).build(), null, null);
    }

    public void performLongPress() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return;
        Path p = new Path();
        p.moveTo(cursorX, cursorY);
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(p, 0, 650);
        dispatchGesture(new GestureDescription.Builder().addStroke(stroke).build(), null, null);
    }

    public void performSwipeFromCursor(float endDx, float endDy, int durationMs) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return;
        float ex = Math.max(0, Math.min(screenW, cursorX + endDx));
        float ey = Math.max(0, Math.min(screenH, cursorY + endDy));
        Path p = new Path();
        p.moveTo(cursorX, cursorY);
        p.lineTo(ex, ey);
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(p, 0, durationMs);
        dispatchGesture(new GestureDescription.Builder().addStroke(stroke).build(), null, null);
    }
}
