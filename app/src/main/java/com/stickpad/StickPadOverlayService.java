package com.stickpad;

import android.Manifest;
import android.app.Service;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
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
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;

public class StickPadOverlayService extends Service {

    private static final String PREFS_POS = "stickpad_window_state";
    private static final String KEY_X = "win_x";
    private static final String KEY_Y = "win_y";
    private static final String KEY_W = "win_w";
    private static final String KEY_H = "win_h";
    private static final String KEY_DOCK = "dock_mode";
    private static final String KEY_SENS = "pad_sens";

    private WindowManager windowManager;
    private WindowManager.LayoutParams params;
    private LinearLayout root;
    private LinearLayout keysContainer;
    private LinearLayout rightToolbar;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private boolean isDark = true;
    private boolean isQwerty = true;
    private boolean isLocked = false;
    private boolean isTransparent = false;
    private boolean showShortcuts = false;
    private boolean showTrackpad = false;
    private boolean isListening = false;
    private int dockMode = 0;
    private float padSensitivity = 2.0f;

    private int shiftState = 0;
    private boolean ctrlActive = false;
    private boolean altActive = false;
    private long lastShiftTap = 0;

    // Phase 4: Predictor & Glide state
    private String currentWord = "";
    private LinearLayout suggestionBar;
    private final StringBuilder glideBuffer = new StringBuilder();

    // Shortcut Maker draft state
    private String draftLabel = "";
    private String draftValue = "";
    private int activeDraftField = 1; // 0 = label, 1 = value
    private boolean draftShift = false;
    private boolean draftSym = false;

    private SpeechRecognizer speechRecognizer;

    private final Runnable repeatBackspace = new Runnable() {
        @Override
        public void run() {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.sendBackspace();
            if (!currentWord.isEmpty()) {
                currentWord = currentWord.substring(0, currentWord.length() - 1);
                refreshSuggestions();
            }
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

    private void saveWindowState() {
        if (params == null) return;
        getSharedPreferences(PREFS_POS, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_X, params.x)
                .putInt(KEY_Y, params.y)
                .putInt(KEY_W, params.width)
                .putInt(KEY_H, params.height)
                .putInt(KEY_DOCK, dockMode)
                .putFloat(KEY_SENS, padSensitivity)
                .apply();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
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
            int sw = realMetrics.widthPixels;
            int sh = realMetrics.heightPixels;

            SharedPreferences sp = getSharedPreferences(PREFS_POS, Context.MODE_PRIVATE);
            int defaultW = Math.min(dp(580), sw - dp(24));
            int defaultH = dp(330);
            int savedW = sp.getInt(KEY_W, defaultW);
            int savedH = sp.getInt(KEY_H, defaultH);
            int savedX = sp.getInt(KEY_X, Math.max(0, (sw - savedW) / 2));
            int savedY = sp.getInt(KEY_Y, Math.max(0, sh - savedH - dp(24)));
            dockMode = sp.getInt(KEY_DOCK, 0);
            padSensitivity = sp.getFloat(KEY_SENS, 2.0f);

            params = new WindowManager.LayoutParams(
                    savedW, savedH, overlayType, flags, PixelFormat.TRANSLUCENT);
            params.gravity = Gravity.TOP | Gravity.START;
            params.x = savedX;
            params.y = savedY;

            buildUI();
            windowManager.addView(root, params);
        } catch (Exception e) {
            Toast.makeText(this, "Error: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        saveWindowState();
        stopVoiceListening();
        StickPadAccessibilityService acc = StickPadAccessibilityService.getInstance();
        if (acc != null) acc.hideCursor();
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
        root.setAlpha(isTransparent ? 0.55f : 1.0f);

        // Top Drag Handle Bar
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(8), dp(4), dp(8), dp(4));

        TextView title = new TextView(this);
        title.setText(isListening ? "● Listening..." : (showTrackpad ? "StickPad Trackpad" : "StickPad  •  Drag to move"));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        title.setTextColor(isListening
                ? Color.parseColor("#FFFF5555")
                : (isDark ? Color.parseColor("#99FFFFFF") : Color.parseColor("#99000000")));
        topBar.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView resizeHandle = new TextView(this);
        resizeHandle.setText("⤢");
        resizeHandle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        resizeHandle.setTextColor(isDark ? Color.WHITE : Color.BLACK);
        resizeHandle.setPadding(dp(10), dp(2), dp(6), dp(2));
        attachResizeListener(resizeHandle);
        topBar.addView(resizeHandle);

        attachDragListener(topBar);
        root.addView(topBar);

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

        if (showTrackpad) {
            renderTrackpadView();
        } else if (showShortcuts) {
            renderShortcutsView();
        } else {
            renderKeys();
        }
        renderToolbar();
    }

    // PHASE 4: Refresh Suggestion Strip
    private void refreshSuggestions() {
        if (suggestionBar == null) return;
        suggestionBar.removeAllViews();
        List<String> list = WordPredictor.getSuggestions(this, currentWord, 4);
        for (String s : list) {
            TextView chip = new TextView(this);
            chip.setText(s.length() > 18 ? s.substring(0, 18) + "…" : s);
            chip.setGravity(Gravity.CENTER);
            chip.setSingleLine(true);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            chip.setTextColor(isDark ? Color.WHITE : Color.BLACK);
            chip.setBackground(roundBg(
                    isDark ? Color.parseColor("#FF2A2A35") : Color.parseColor("#FFE4E7F2"), 6,
                    isDark ? Color.parseColor("#33FFFFFF") : Color.parseColor("#22000000"), 1));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
            lp.setMargins(dp(2), 0, dp(2), 0);
            chip.setLayoutParams(lp);
            chip.setOnClickListener(v -> {
                StickPadIME ime = StickPadIME.getInstance();
                if (ime != null) {
                    for (int i = 0; i < currentWord.length(); i++) ime.sendBackspace();
                    ime.commitText(s + " ");
                    WordPredictor.recordWord(this, s);
                    currentWord = "";
                    refreshSuggestions();
                }
            });
            suggestionBar.addView(chip);
        }
    }

    // PHASE 3: System-Wide Trackpad (75% Trackpad + 25% Swipe Area + Sensitivity Slider)
    private void renderTrackpadView() {
        keysContainer.removeAllViews();

        StickPadAccessibilityService acc = StickPadAccessibilityService.getInstance();
        if (acc == null) {
            TextView prompt = new TextView(this);
            prompt.setText("Enable StickPad Accessibility Service to move & click across all apps.");
            prompt.setGravity(Gravity.CENTER);
            prompt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            prompt.setTextColor(isDark ? Color.WHITE : Color.BLACK);
            prompt.setPadding(dp(12), dp(16), dp(12), dp(12));
            keysContainer.addView(prompt);

            TextView openAcc = makeActionKey("OPEN ACCESSIBILITY SETTINGS", 0f, v -> {
                Intent intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
            });
            openAcc.setBackground(roundBg(Color.parseColor("#FF4A6CF7"), 8, Color.WHITE, 1));
            openAcc.setTextColor(Color.WHITE);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(42));
            lp.setMargins(dp(16), dp(4), dp(16), dp(8));
            openAcc.setLayoutParams(lp);
            keysContainer.addView(openAcc);
            return;
        }

        acc.showCursor();

        // Sensitivity bar
        LinearLayout sensRow = new LinearLayout(this);
        sensRow.setOrientation(LinearLayout.HORIZONTAL);
        sensRow.setGravity(Gravity.CENTER_VERTICAL);
        sensRow.setPadding(dp(4), dp(2), dp(4), dp(4));

        TextView sensLabel = new TextView(this);
        sensLabel.setText(String.format("Sens %.1fx", padSensitivity));
        sensLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        sensLabel.setTextColor(isDark ? Color.WHITE : Color.BLACK);
        sensRow.addView(sensLabel);

        SeekBar slider = new SeekBar(this);
        slider.setMax(40); // 1.0x to 5.0x
        slider.setProgress(Math.round((padSensitivity - 1.0f) * 10f));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                padSensitivity = 1.0f + (progress / 10f);
                sensLabel.setText(String.format("Sens %.1fx", padSensitivity));
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) { saveWindowState(); }
        });
        sensRow.addView(slider, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        keysContainer.addView(sensRow);

        // Main area: Left buttons + Right 75% Trackpad / 25% Swipe Area
        LinearLayout mainPad = new LinearLayout(this);
        mainPad.setOrientation(LinearLayout.HORIZONTAL);
        mainPad.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // Left Click / Right Click / Exit column
        LinearLayout btnCol = new LinearLayout(this);
        btnCol.setOrientation(LinearLayout.VERTICAL);
        btnCol.setLayoutParams(new LinearLayout.LayoutParams(dp(74), LinearLayout.LayoutParams.MATCH_PARENT));
        btnCol.setPadding(0, 0, dp(4), 0);

        TextView exitBtn = makeActionKey("EXIT", 0.7f, v -> {
            showTrackpad = false;
            acc.hideCursor();
            buildUI();
        });
        TextView rightBtn = makeActionKey("RIGHT", 1.2f, v -> acc.performLongPress());
        TextView leftBtn = makeActionKey("LEFT", 1.2f, v -> acc.performTap());

        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 0.7f);
        b1.setMargins(0, dp(2), 0, dp(2));
        exitBtn.setLayoutParams(b1);
        LinearLayout.LayoutParams b2 = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1.3f);
        b2.setMargins(0, dp(2), 0, dp(2));
        rightBtn.setLayoutParams(b2);
        LinearLayout.LayoutParams b3 = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1.2f);
        b3.setMargins(0, dp(2), 0, dp(2));
        leftBtn.setLayoutParams(b3);

        btnCol.addView(exitBtn);
        btnCol.addView(rightBtn);
        btnCol.addView(leftBtn);

        // Right 75% Trackpad + 25% Swipe Area
        LinearLayout padCol = new LinearLayout(this);
        padCol.setOrientation(LinearLayout.VERTICAL);
        padCol.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));

        TextView trackArea = new TextView(this);
        trackArea.setText("TRACKPAD\n(Drag to move cursor • Tap to click)");
        trackArea.setGravity(Gravity.CENTER);
        trackArea.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        trackArea.setTextColor(isDark ? Color.parseColor("#88FFFFFF") : Color.parseColor("#88000000"));
        trackArea.setBackground(roundBg(
                isDark ? Color.parseColor("#FF202028") : Color.parseColor("#FFE8EAF4"), 10,
                isDark ? Color.parseColor("#44FFFFFF") : Color.parseColor("#33000000"), 1));
        LinearLayout.LayoutParams tpLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 3f); // 75%
        tpLp.setMargins(0, dp(2), 0, dp(3));
        trackArea.setLayoutParams(tpLp);
        trackArea.setOnTouchListener(new View.OnTouchListener() {
            float lastX, lastY;
            float totalMove;
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        lastX = e.getRawX();
                        lastY = e.getRawY();
                        totalMove = 0f;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = e.getRawX() - lastX;
                        float dy = e.getRawY() - lastY;
                        totalMove += Math.abs(dx) + Math.abs(dy);
                        acc.moveCursor(dx * padSensitivity, dy * padSensitivity);
                        lastX = e.getRawX();
                        lastY = e.getRawY();
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (totalMove < dp(8)) acc.performTap();
                        return true;
                }
                return false;
            }
        });

        TextView swipeArea = new TextView(this);
        swipeArea.setText("SWIPE / SCROLL AREA  (Swipe from cursor in any direction)");
        swipeArea.setGravity(Gravity.CENTER);
        swipeArea.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        swipeArea.setTextColor(isDark ? Color.parseColor("#BBFFFFFF") : Color.parseColor("#BB000000"));
        swipeArea.setBackground(roundBg(
                isDark ? Color.parseColor("#FF2B2B3A") : Color.parseColor("#FFD9DCEE"), 8,
                isDark ? Color.parseColor("#554A6CF7") : Color.parseColor("#554A6CF7"), 1));
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f); // 25%
        swLp.setMargins(0, dp(2), 0, dp(2));
        swipeArea.setLayoutParams(swLp);
        swipeArea.setOnTouchListener(new View.OnTouchListener() {
            float startX, startY;
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = e.getRawX();
                        startY = e.getRawY();
                        return true;
                    case MotionEvent.ACTION_UP:
                        float dx = (e.getRawX() - startX) * 2.2f;
                        float dy = (e.getRawY() - startY) * 2.2f;
                        if (Math.abs(dx) > dp(12) || Math.abs(dy) > dp(12)) {
                            acc.performSwipeFromCursor(dx, dy, 260);
                        }
                        return true;
                }
                return false;
            }
        });

        padCol.addView(trackArea);
        padCol.addView(swipeArea);
        mainPad.addView(btnCol);
        mainPad.addView(padCol);
        keysContainer.addView(mainPad);
    }

    // FIXED 2-Column Shortcut Maker with guaranteed visible mini keyboard + SYM/SHIFT
    private void renderShortcutsView() {
        keysContainer.removeAllViews();

        LinearLayout twoCol = new LinearLayout(this);
        twoCol.setOrientation(LinearLayout.HORIZONTAL);
        twoCol.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // LEFT COLUMN: Draft fields + Mini Keyboard
        LinearLayout leftCol = new LinearLayout(this);
        leftCol.setOrientation(LinearLayout.VERTICAL);
        leftCol.setPadding(dp(2), dp(2), dp(4), dp(2));
        leftCol.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1.45f));

        LinearLayout fieldRow = new LinearLayout(this);
        fieldRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams frLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(32));
        frLp.setMargins(0, 0, 0, dp(3));
        fieldRow.setLayoutParams(frLp);

        TextView labelBox = new TextView(this);
        labelBox.setText(draftLabel.isEmpty() ? "Label..." : draftLabel);
        labelBox.setSingleLine(true);
        labelBox.setGravity(Gravity.CENTER_VERTICAL);
        labelBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        labelBox.setPadding(dp(6), 0, dp(6), 0);
        labelBox.setTextColor(isDark ? Color.WHITE : Color.BLACK);
        labelBox.setBackground(roundBg(
                isDark ? Color.parseColor("#FF24242B") : Color.WHITE, 6,
                activeDraftField == 0 ? Color.parseColor("#FF4A6CF7") : Color.parseColor("#44FFFFFF"),
                activeDraftField == 0 ? 2 : 1));
        LinearLayout.LayoutParams lbLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        lbLp.setMargins(0, 0, dp(3), 0);
        labelBox.setLayoutParams(lbLp);
        labelBox.setOnClickListener(v -> { activeDraftField = 0; renderShortcutsView(); });
        fieldRow.addView(labelBox);

        TextView valueBox = new TextView(this);
        valueBox.setText(draftValue.isEmpty() ? "Value..." : draftValue);
        valueBox.setSingleLine(true);
        valueBox.setGravity(Gravity.CENTER_VERTICAL);
        valueBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        valueBox.setPadding(dp(6), 0, dp(6), 0);
        valueBox.setTextColor(isDark ? Color.WHITE : Color.BLACK);
        valueBox.setBackground(roundBg(
                isDark ? Color.parseColor("#FF24242B") : Color.WHITE, 6,
                activeDraftField == 1 ? Color.parseColor("#FF4A6CF7") : Color.parseColor("#44FFFFFF"),
                activeDraftField == 1 ? 2 : 1));
        valueBox.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1.3f));
        valueBox.setOnClickListener(v -> { activeDraftField = 1; renderShortcutsView(); });
        fieldRow.addView(valueBox);
        leftCol.addView(fieldRow);

        String[][] miniRows = draftSym ? new String[][]{
                {"1","2","3","4","5","6","7","8","9","0"},
                {"@","#","$","%","&","*","-","+","(",")"},
                {".",",","?","!",":",";","/","_","'","\""}
        } : new String[][]{
                {"q","w","e","r","t","y","u","i","o","p"},
                {"a","s","d","f","g","h","j","k","l"},
                {"z","x","c","v","b","n","m"}
        };

        LinearLayout miniKeysWrap = new LinearLayout(this);
        miniKeysWrap.setOrientation(LinearLayout.VERTICAL);
        miniKeysWrap.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        for (String[] rKeys : miniRows) {
            LinearLayout mr = new LinearLayout(this);
            mr.setOrientation(LinearLayout.HORIZONTAL);
            mr.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
            for (String raw : rKeys) {
                final String ch = (draftShift && !draftSym) ? raw.toUpperCase() : raw;
                TextView mk = new TextView(this);
                mk.setText(ch);
                mk.setGravity(Gravity.CENTER);
                mk.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                mk.setTextColor(isDark ? Color.WHITE : Color.BLACK);
                mk.setBackground(roundBg(
                        isDark ? Color.parseColor("#FF24242B") : Color.WHITE, 5,
                        isDark ? Color.parseColor("#33FFFFFF") : Color.parseColor("#22000000"), 1));
                LinearLayout.LayoutParams mkLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
                mkLp.setMargins(dp(1), dp(1), dp(1), dp(1));
                mk.setLayoutParams(mkLp);
                mk.setOnClickListener(v -> {
                    if (activeDraftField == 0) draftLabel += ch;
                    else draftValue += ch;
                    if (draftShift) draftShift = false;
                    renderShortcutsView();
                });
                mr.addView(mk);
            }
            miniKeysWrap.addView(mr);
        }
        leftCol.addView(miniKeysWrap);

        LinearLayout miniActions = new LinearLayout(this);
        miniActions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams maLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(32));
        maLp.setMargins(0, dp(3), 0, 0);
        miniActions.setLayoutParams(maLp);

        miniActions.addView(makeActionKey(draftSym ? "ABC" : "123", 0.7f, v -> {
            draftSym = !draftSym;
            renderShortcutsView();
        }));
        TextView shBtn = makeActionKey(draftShift ? "⇧*" : "⇧", 0.6f, v -> {
            draftShift = !draftShift;
            renderShortcutsView();
        });
        if (draftShift) shBtn.setBackground(roundBg(Color.parseColor("#FF4A6CF7"), 6, Color.WHITE, 1));
        miniActions.addView(shBtn);
        miniActions.addView(makeActionKey("SPC", 0.8f, v -> {
            if (activeDraftField == 0) draftLabel += " ";
            else draftValue += " ";
            renderShortcutsView();
        }));
        miniActions.addView(makeActionKey("⌫", 0.6f, v -> {
            if (activeDraftField == 0 && draftLabel.length() > 0)
                draftLabel = draftLabel.substring(0, draftLabel.length() - 1);
            else if (activeDraftField == 1 && draftValue.length() > 0)
                draftValue = draftValue.substring(0, draftValue.length() - 1);
            renderShortcutsView();
        }));
        miniActions.addView(makeActionKey("CLIP", 0.7f, v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence cs = cm.getPrimaryClip().getItemAt(0).getText();
                if (cs != null && cs.length() > 0) {
                    if (activeDraftField == 0) draftLabel += cs.toString();
                    else draftValue += cs.toString();
                    renderShortcutsView();
                }
            }
        }));
        TextView saveBtn = makeActionKey("SAVE", 0.8f, v -> {
            String val = draftValue.trim();
            if (val.isEmpty()) {
                Toast.makeText(this, "Enter or paste a value", Toast.LENGTH_SHORT).show();
                return;
            }
            String lbl = draftLabel.trim().isEmpty()
                    ? (val.length() > 14 ? val.substring(0, 14) + "…" : val)
                    : draftLabel.trim();
            ShortcutManager.add(this, lbl, val);
            draftLabel = "";
            draftValue = "";
            renderShortcutsView();
        });
        saveBtn.setBackground(roundBg(Color.parseColor("#FF4A6CF7"), 6, Color.WHITE, 1));
        saveBtn.setTextColor(Color.WHITE);
        miniActions.addView(saveBtn);
        leftCol.addView(miniActions);

        // Divider
        View div = new View(this);
        div.setBackgroundColor(isDark ? Color.parseColor("#33FFFFFF") : Color.parseColor("#33000000"));
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                dp(1), LinearLayout.LayoutParams.MATCH_PARENT);
        dLp.setMargins(dp(4), dp(2), dp(4), dp(2));

        // RIGHT COLUMN: Saved Shortcuts
        LinearLayout rightCol = new LinearLayout(this);
        rightCol.setOrientation(LinearLayout.VERTICAL);
        rightCol.setPadding(dp(2), dp(2), dp(2), dp(2));
        rightCol.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));

        TextView savedTitle = new TextView(this);
        savedTitle.setText("Saved (Hold del)");
        savedTitle.setTypeface(Typeface.DEFAULT_BOLD);
        savedTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        savedTitle.setTextColor(isDark ? Color.WHITE : Color.BLACK);
        rightCol.addView(savedTitle);

        ScrollView scroll = new ScrollView(this);
        LinearLayout listLayout = new LinearLayout(this);
        listLayout.setOrientation(LinearLayout.VERTICAL);

        List<ShortcutManager.Shortcut> list = ShortcutManager.loadAll(this);
        if (list.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No saved shortcuts.");
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            empty.setPadding(dp(4), dp(12), dp(4), dp(12));
            empty.setTextColor(isDark ? Color.parseColor("#88FFFFFF") : Color.parseColor("#88000000"));
            listLayout.addView(empty);
        } else {
            for (int i = 0; i < list.size(); i++) {
                final int idx = i;
                final ShortcutManager.Shortcut s = list.get(i);
                TextView chip = new TextView(this);
                chip.setText(s.label);
                chip.setGravity(Gravity.CENTER);
                chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
                chip.setTextColor(isDark ? Color.WHITE : Color.parseColor("#111111"));
                chip.setBackground(roundBg(
                        isDark ? Color.parseColor("#FF24242B") : Color.WHITE, 7,
                        isDark ? Color.parseColor("#44FFFFFF") : Color.parseColor("#22000000"), 1));
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, dp(34));
                clp.setMargins(0, dp(2), 0, dp(2));
                chip.setLayoutParams(clp);
                chip.setOnClickListener(v -> {
                    StickPadIME ime = StickPadIME.getInstance();
                    if (ime != null) ime.commitText(s.value);
                });
                chip.setOnLongClickListener(v -> {
                    ShortcutManager.remove(this, idx);
                    Toast.makeText(this, "Deleted shortcut", Toast.LENGTH_SHORT).show();
                    renderShortcutsView();
                    return true;
                });
                listLayout.addView(chip);
            }
        }
        scroll.addView(listLayout);
        rightCol.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        twoCol.addView(leftCol);
        twoCol.addView(div, dLp);
        twoCol.addView(rightCol);
        keysContainer.addView(twoCol);
    }

    private void renderKeys() {
        keysContainer.removeAllViews();

        // Phase 4: Suggestion Bar
        suggestionBar = new LinearLayout(this);
        suggestionBar.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams sugLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(30));
        sugLp.setMargins(0, 0, 0, dp(3));
        keysContainer.addView(suggestionBar, sugLp);
        refreshSuggestions();

        if (isQwerty) {
            addKeyRow(new String[]{"1", "2", "3", "4", "5", "6", "7", "8", "9", "0"}, 1f);
            addKeyRow(new String[]{"q", "w", "e", "r", "t", "y", "u", "i", "o", "p"}, 1f);
            addKeyRow(new String[]{"a", "s", "d", "f", "g", "h", "j", "k", "l"}, 1f);

            LinearLayout row4 = newRow();
            TextView rowShift = makeActionKey(shiftState == 2 ? "CAPS" : (shiftState == 1 ? "⇧*" : "⇧"), 1.5f, v -> {
                long now = System.currentTimeMillis();
                if (now - lastShiftTap < 350) shiftState = (shiftState == 2) ? 0 : 2;
                else shiftState = (shiftState == 0) ? 1 : 0;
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
                    if (!currentWord.isEmpty()) {
                        currentWord = currentWord.substring(0, currentWord.length() - 1);
                        refreshSuggestions();
                    }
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
                    if (!currentWord.isEmpty()) {
                        currentWord = currentWord.substring(0, currentWord.length() - 1);
                        refreshSuggestions();
                    }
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
                    if (now - lastShiftTap < 350) shiftState = (shiftState == 2) ? 0 : 2;
                    else shiftState = (shiftState == 0) ? 1 : 0;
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

        // Phase 4: Spacebar with Swipe Cursor Navigation
        TextView spaceBtn = makeActionKey("SPACE", 3.0f, null);
        spaceBtn.setOnTouchListener(new View.OnTouchListener() {
            float lastX;
            boolean swiped = false;
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                StickPadIME ime = StickPadIME.getInstance();
                if (ime == null) return false;
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        lastX = e.getRawX();
                        swiped = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = e.getRawX() - lastX;
                        if (Math.abs(dx) > dp(14)) {
                            swiped = true;
                            ime.moveTextCursor(dx > 0 ? 1 : -1);
                            lastX = e.getRawX();
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (!swiped) {
                            if (!currentWord.isEmpty()) {
                                WordPredictor.recordWord(StickPadOverlayService.this, currentWord);
                                currentWord = "";
                                refreshSuggestions();
                            }
                            ime.commitText(" ");
                        }
                        return true;
                }
                return false;
            }
        });
        bottom.addView(spaceBtn);

        bottom.addView(makeActionKey("DEL", 1.1f, v -> {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.sendDelete();
        }));
        bottom.addView(makeActionKey("↵", 1.3f, v -> {
            if (!currentWord.isEmpty()) {
                WordPredictor.recordWord(this, currentWord);
                currentWord = "";
                refreshSuggestions();
            }
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.sendEnter();
        }));
        keysContainer.addView(bottom, rowParams());
    }

    private void renderToolbar() {
        rightToolbar.removeAllViews();
        rightToolbar.addView(makeToolBtn(showTrackpad ? "KEYS" : "PAD", v -> {
            showTrackpad = !showTrackpad;
            if (showTrackpad) showShortcuts = false;
            else {
                StickPadAccessibilityService acc = StickPadAccessibilityService.getInstance();
                if (acc != null) acc.hideCursor();
            }
            buildUI();
        }));
        rightToolbar.addView(makeToolBtn((showShortcuts || showTrackpad) ? "ABC" : (isQwerty ? "SYM" : "ABC"), v -> {
            if (showShortcuts || showTrackpad) {
                showShortcuts = false;
                showTrackpad = false;
                StickPadAccessibilityService acc = StickPadAccessibilityService.getInstance();
                if (acc != null) acc.hideCursor();
            } else {
                isQwerty = !isQwerty;
            }
            buildUI();
        }));
        rightToolbar.addView(makeToolBtn(showShortcuts ? "BACK" : "SHORT", v -> {
            showShortcuts = !showShortcuts;
            if (showShortcuts) {
                showTrackpad = false;
                StickPadAccessibilityService acc = StickPadAccessibilityService.getInstance();
                if (acc != null) acc.hideCursor();
            }
            buildUI();
        }));
        rightToolbar.addView(makeToolBtn(isListening ? "STOP" : "MIC", v -> {
            if (isListening) stopVoiceListening();
            else startVoiceListening();
        }));
        rightToolbar.addView(makeToolBtn("CLIP", v -> pasteClipboard()));
        rightToolbar.addView(makeToolBtn("DOCK", v -> cycleDockMode()));
        rightToolbar.addView(makeToolBtn(isTransparent ? "SOLID" : "TRANS", v -> {
            isTransparent = !isTransparent;
            root.setAlpha(isTransparent ? 0.55f : 1.0f);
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
            saveWindowState();
            StickPadAccessibilityService acc = StickPadAccessibilityService.getInstance();
            if (acc != null) acc.hideCursor();
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.requestHideSelf(0);
            stopSelf();
        }));
    }

    private void pasteClipboard() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null && cm.hasPrimaryClip()) {
            ClipData cd = cm.getPrimaryClip();
            if (cd != null && cd.getItemCount() > 0 && cd.getItemAt(0).getText() != null) {
                StickPadIME ime = StickPadIME.getInstance();
                if (ime != null) ime.commitText(cd.getItemAt(0).getText().toString());
                return;
            }
        }
        Toast.makeText(this, "Clipboard is empty", Toast.LENGTH_SHORT).show();
    }

    private void cycleDockMode() {
        DisplayMetrics realMetrics = new DisplayMetrics();
        windowManager.getDefaultDisplay().getRealMetrics(realMetrics);
        int sw = realMetrics.widthPixels;
        int sh = realMetrics.heightPixels;
        dockMode = (dockMode + 1) % 3;

        switch (dockMode) {
            case 0: // Bottom Left
                params.width = Math.min(dp(440), sw / 2);
                params.height = dp(310);
                params.x = 0;
                params.y = Math.max(0, sh - params.height - dp(16));
                break;
            case 1: // Bottom Right
                params.width = Math.min(dp(440), sw / 2);
                params.height = dp(310);
                params.x = Math.max(0, sw - params.width);
                params.y = Math.max(0, sh - params.height - dp(16));
                break;
            case 2: // Bottom Whole
                params.width = sw;
                params.height = dp(310);
                params.x = 0;
                params.y = Math.max(0, sh - params.height);
                break;
        }
        try {
            windowManager.updateViewLayout(root, params);
        } catch (Exception ignored) {}
        saveWindowState();
    }

    private void startVoiceListening() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Enable Microphone permission for StickPad in App Settings", Toast.LENGTH_LONG).show();
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            Toast.makeText(this, "Speech service unavailable on this device", Toast.LENGTH_LONG).show();
            return;
        }
        isListening = true;
        buildUI();

        if (speechRecognizer == null) {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this);
            speechRecognizer.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle params) {}
                @Override public void onBeginningOfSpeech() {}
                @Override public void onRmsChanged(float rmsdB) {}
                @Override public void onBufferReceived(byte[] buffer) {}
                @Override public void onEndOfSpeech() {}
                @Override public void onPartialResults(Bundle partialResults) {}
                @Override public void onEvent(int eventType, Bundle params) {}

                @Override
                public void onError(int error) {
                    if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                        Toast.makeText(StickPadOverlayService.this, "Mic permission denied — enable in App Settings", Toast.LENGTH_LONG).show();
                        stopVoiceListening();
                        return;
                    }
                    if (isListening) {
                        handler.postDelayed(() -> {
                            if (isListening && speechRecognizer != null) launchRecognizerIntent();
                        }, 350);
                    }
                }

                @Override
                public void onResults(Bundle results) {
                    ArrayList<String> matches = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (matches != null && !matches.isEmpty()) {
                        StickPadIME ime = StickPadIME.getInstance();
                        if (ime != null) ime.commitText(matches.get(0) + " ");
                    }
                    if (isListening) {
                        handler.postDelayed(() -> {
                            if (isListening && speechRecognizer != null) launchRecognizerIntent();
                        }, 150);
                    }
                }
            });
        }
        launchRecognizerIntent();
    }

    private void launchRecognizerIntent() {
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN");
        intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false);
        try {
            speechRecognizer.startListening(intent);
        } catch (Exception e) {
            Toast.makeText(this, "Mic start error: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            stopVoiceListening();
        }
    }

    private void stopVoiceListening() {
        isListening = false;
        if (speechRecognizer != null) {
            try {
                speechRecognizer.stopListening();
                speechRecognizer.destroy();
            } catch (Exception ignored) {}
            speechRecognizer = null;
        }
        if (root != null) buildUI();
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
                currentWord = "";
                renderKeys();
                return;
            }

            ime.commitText(label);
            if (label.length() == 1 && Character.isLetterOrDigit(label.charAt(0))) {
                currentWord += label.toLowerCase();
            } else {
                currentWord = "";
            }
            refreshSuggestions();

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
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        saveWindowState();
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
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        saveWindowState();
                        return true;
                }
                return false;
            }
        });
    }
}
