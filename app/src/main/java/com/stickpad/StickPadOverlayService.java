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
        resizeHandle.setTextColor(isDark ? Color.WHITE : Color.BLACK);
        resizeHandle.setPadding(dp(10), dp(2), dp(6), dp(2));
        attachResizeListener(resizeHandle);
        topBar.addView(resizeHandle);

        attachDragListener(topBar);
        root.addView(topBar);

        // Main Body: Keys on left, scrollable Toolbar on right
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);

        keysContainer = new LinearLayout(this);
        keysContainer.setOrientation(LinearLayout.VERTICAL);
        body.addView(keysContainer, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));

        ScrollView toolScroll = new ScrollView(this);
        toolScroll.setVerticalScrollBarEnabled(false);
        rightToolbar = new LinearLayout(this);
        rightToolbar.setOrientation(LinearLayout.VERTICAL);
        rightToolbar.setPadding(dp(6), 0, 0, 0);
        toolScroll.addView(rightToolbar);
        body.addView(toolScroll, new LinearLayout.LayoutParams(
                dp(58), LinearLayout.LayoutParams.MATCH_PARENT));

        root.addView(body, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        renderKeys();
        renderToolbar();
    }

    private void renderKeys() {
        keysContainer.removeAllViews();
        if (isQwerty) {
            addKeyRow(new String[]{"1", "2", "3", "4", "5", "6", "7", "8", "9", "0"}, 1f);
            addKeyRow(new String[]{"q", "w", "e", "r", "t", "y", "u", "i", "o", "p"}, 1f);
            addKeyRow(new String[]{"a", "s", "d", "f", "g", "h", "j", "k", "l"}, 1f);

            // Row 4: SHIFT + z-m + BACKSPACE
            LinearLayout row4 = newRow();
            TextView rowShift = makeActionKey(shiftState == 2 ? "CAPS" : (shiftState == 1 ? "⇧*" : "⇧"), 1.5f, v -> {
                long now = System.currentTimeMillis();
                if (now - lastShiftTap < 350) {
                    shiftState = (shiftState == 2) ? 0 : 2;
                } else {
                    shiftState = (shiftState == 0) ? 1 : 0;
                }
                lastShiftTap = now;
                renderKeys();
            });
            if (shiftState > 0) rowShift.setBackground(roundBg(Color.parseColor("#FF4A6CF7"), 8, Color.WHITE, 1));
            row4.addView(rowShift);

            for (String k : new String[]{"z", "x", "c", "v", "b", "n", "m"}) {
                row4.addView(makeCharKey(k, 1f));
            }
            TextView bksp = makeActionKey("⌫", 1.5f, null);
            bksp.setOnTouchListener((v, e) -> {
                if (e.getAction() == MotionEvent.ACTION_DOWN) {
                    StickPadIME ime = StickPadIME.getInstance();
                    if (ime != null) ime.sendBackspace();
                    handler.postDelayed(repeatBackspace, 380);
                    return true;
                } else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                    handler.removeCallbacks(repeatBackspace);
                    return true;
                }
                return false;
            });
            row4.addView(bksp);
            keysContainer.addView(row4, rowParams());
        } else {
            // Punctuation-First Layout
            addKeyRow(new String[]{".", ",", "?", "!", ":", ";", "'", "\"", "-", "_"}, 1f);
            addKeyRow(new String[]{"(", ")", "[", "]", "{", "}", "/", "\\", "@", "#"}, 1f);
            addKeyRow(new String[]{"+", "=", "*", "%", "&", "$", "^", "~", "|", "`"}, 1f);
            LinearLayout row4 = newRow();
            for (String k : new String[]{"<", ">", "₹", "…", "•", "°", "©"}) {
                row4.addView(makeCharKey(k, 1f));
            }
            TextView bksp = makeActionKey("⌫", 1.6f, null);
            bksp.setOnTouchListener((v, e) -> {
                if (e.getAction() == MotionEvent.ACTION_DOWN) {
                    StickPadIME ime = StickPadIME.getInstance();
                    if (ime != null) ime.sendBackspace();
                    handler.postDelayed(repeatBackspace, 380);
                    return true;
                } else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                    handler.removeCallbacks(repeatBackspace);
                    return true;
                }
                return false;
            });
            row4.addView(bksp);
            keysContainer.addView(row4, rowParams());
        }

        // Bottom Modifier + Space + Enter Row
        LinearLayout bottom = newRow();
        TextView ctrlBtn = makeActionKey(ctrlActive ? "CTRL*" : "CTRL", 1.25f, v -> {
            ctrlActive = !ctrlActive;
            renderKeys();
        });
        if (ctrlActive) ctrlBtn.setBackground(roundBg(Color.parseColor("#FF4A6CF7"), 8, Color.WHITE, 1));
        bottom.addView(ctrlBtn);

        TextView shiftBtn = makeActionKey(
                shiftState == 2 ? "CAPS" : (shiftState == 1 ? "SHIFT*" : "SHIFT"),
                1.35f,
                v -> {
                    long now = System.currentTimeMillis();
                    if (now - lastShiftTap < 350) {
                        shiftState = (shiftState == 2) ? 0 : 2;
                    } else {
                        shiftState = (shiftState == 0) ? 1 : 0;
                    }
                    lastShiftTap = now;
                    renderKeys();
                });
        if (shiftState > 0) shiftBtn.setBackground(roundBg(Color.parseColor("#FF4A6CF7"), 8, Color.WHITE, 1));
        bottom.addView(shiftBtn);

        TextView altBtn = makeActionKey(altActive ? "ALT*" : "ALT", 1.15f, v -> {
            altActive = !altActive;
            renderKeys();
        });
        if (altActive) altBtn.setBackground(roundBg(Color.parseColor("#FF4A6CF7"), 8, Color.WHITE, 1));
        bottom.addView(altBtn);

        bottom.addView(makeActionKey("SPACE", 3.0f, v -> {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.commitText(" ");
        }));
        bottom.addView(makeActionKey("DEL", 1.1f, v -> {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.sendDelete();
        }));
        bottom.addView(makeActionKey("↵", 1.3f, v -> {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.sendEnter();
        }));
        keysContainer.addView(bottom, rowParams());
    }

    private void renderToolbar() {
        rightToolbar.removeAllViews();
        rightToolbar.addView(makeToolBtn(isQwerty ? "SYM" : "ABC", v -> {
            isQwerty = !isQwerty;
            renderKeys();
            renderToolbar();
        }));
        rightToolbar.addView(makeToolBtn("UNDO", v -> {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.sendCtrlKey(KeyEvent.KEYCODE_Z);
        }));
        rightToolbar.addView(makeToolBtn("REDO", v -> {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.sendCtrlKey(KeyEvent.KEYCODE_Y);
        }));
        rightToolbar.addView(makeToolBtn(isDark ? "LIGHT" : "DARK", v -> {
            isDark = !isDark;
            buildUI();
        }));
        rightToolbar.addView(makeToolBtn(isLocked ? "LOCKD" : "LOCK", v -> {
            isLocked = !isLocked;
            renderToolbar();
        }));
        rightToolbar.addView(makeToolBtn("KB", v -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showInputMethodPicker();
        }));
        rightToolbar.addView(makeToolBtn("HIDE", v -> {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.requestHideSelf(0);
            stopSelf();
        }));
    }

    private LinearLayout newRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        return row;
    }

    private LinearLayout.LayoutParams rowParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        lp.setMargins(0, dp(2), 0, dp(2));
        return lp;
    }

    private void addKeyRow(String[] keys, float weight) {
        LinearLayout row = newRow();
        for (String k : keys) {
            row.addView(makeCharKey(k, weight));
        }
        keysContainer.addView(row, rowParams());
    }

    private TextView makeCharKey(String raw, float weight) {
        final String label = (shiftState > 0 && raw.length() == 1) ? raw.toUpperCase() : raw;
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        tv.setTextColor(isDark ? Color.WHITE : Color.parseColor("#111111"));
        tv.setBackground(roundBg(
                isDark ? Color.parseColor("#FF24242B") : Color.WHITE, 8,
                isDark ? Color.parseColor("#33FFFFFF") : Color.parseColor("#22000000"), 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, weight);
        lp.setMargins(dp(2), 0, dp(2), 0);
        tv.setLayoutParams(lp);
        tv.setOnClickListener(v -> {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime == null) return;

            if (ctrlActive || altActive) {
                int meta = 0;
                if (ctrlActive) meta |= KeyEvent.META_CTRL_ON;
                if (altActive) meta |= KeyEvent.META_ALT_ON;
                if (shiftState > 0) meta |= KeyEvent.META_SHIFT_ON;

                int kc = toKeyCode(raw);
                if (kc != KeyEvent.KEYCODE_UNKNOWN) {
                    ime.sendKeyWithMeta(kc, meta);
                } else {
                    ime.commitText(label);
                }
                ctrlActive = false;
                altActive = false;
                if (shiftState == 1) shiftState = 0;
                renderKeys();
                return;
            }

            ime.commitText(label);
            if (shiftState == 1) {
                shiftState = 0;
                renderKeys();
            }
        });
        return tv;
    }

    private TextView makeActionKey(String label, float weight, View.OnClickListener listener) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(isDark ? Color.parseColor("#E0E0FF") : Color.parseColor("#1E1E2E"));
        tv.setBackground(roundBg(
                isDark ? Color.parseColor("#FF333340") : Color.parseColor("#FFDDE1EE"), 8,
                isDark ? Color.parseColor("#44FFFFFF") : Color.parseColor("#22000000"), 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, weight);
        lp.setMargins(dp(2), 0, dp(2), 0);
        tv.setLayoutParams(lp);
        if (listener != null) tv.setOnClickListener(listener);
        return tv;
    }

    private TextView makeToolBtn(String label, View.OnClickListener listener) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(isDark ? Color.WHITE : Color.BLACK);
        tv.setBackground(roundBg(
                isDark ? Color.parseColor("#FF2D2D38") : Color.parseColor("#FFE1E4F0"), 7,
                isDark ? Color.parseColor("#33FFFFFF") : Color.parseColor("#22000000"), 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(36));
        lp.setMargins(0, dp(2), 0, dp(2));
        tv.setLayoutParams(lp);
        tv.setOnClickListener(listener);
        return tv;
    }

    private void attachDragListener(View view) {
        view.setOnTouchListener(new View.OnTouchListener() {
            int initX, initY;
            float touchX, touchY;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                if (isLocked) return false;
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        initX = params.x;
                        initY = params.y;
                        touchX = e.getRawX();
                        touchY = e.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        params.x = initX + Math.round(e.getRawX() - touchX);
                        params.y = initY + Math.round(e.getRawY() - touchY);
                        try {
                            windowManager.updateViewLayout(root, params);
                        } catch (Exception ignored) {}
                        return true;
                }
                return false;
            }
        });
    }

    private void attachResizeListener(View view) {
        view.setOnTouchListener(new View.OnTouchListener() {
            int initW, initH;
            float touchX, touchY;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                if (isLocked) return false;
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        initW = params.width;
                        initH = params.height;
                        touchX = e.getRawX();
                        touchY = e.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        params.width = Math.max(dp(300), initW + Math.round(e.getRawX() - touchX));
                        params.height = Math.max(dp(220), initH + Math.round(e.getRawY() - touchY));
                        try {
                            windowManager.updateViewLayout(root, params);
                        } catch (Exception ignored) {}
                        return true;
                }
                return false;
            }
        });
    }
}
