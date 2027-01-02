package com.stickpad;

import android.content.Intent;
import android.inputmethodservice.InputMethodService;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.Toast;
import java.util.ArrayDeque;
import java.util.Deque;

public class StickPadIME extends InputMethodService {

    private static StickPadIME instance;
    private final Deque<String> undoStack = new ArrayDeque<>();
    private final Deque<String> redoStack = new ArrayDeque<>();

    public static StickPadIME getInstance() {
        return instance;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (instance == this) instance = null;
        stopService(new Intent(this, StickPadOverlayService.class));
    }

    @Override
    public View onCreateInputView() {
        android.content.SharedPreferences sp = getSharedPreferences("stickpad_window_state", MODE_PRIVATE);
        boolean docked = sp.getBoolean("win_docked_bottom", false);
        int sh = getResources().getDisplayMetrics().heightPixels;
        int h = docked ? Math.min(Math.round(320 * getResources().getDisplayMetrics().density), Math.round(sh * 0.44f)) : 0;

        android.widget.FrameLayout wrap = new android.widget.FrameLayout(this);
        View spacer = new View(this);
        spacer.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        wrap.addView(spacer, new android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, h));
        return wrap;
    }

    @Override
    public void onComputeInsets(Insets outInsets) {
        super.onComputeInsets(outInsets);
        android.content.SharedPreferences sp = getSharedPreferences("stickpad_window_state", MODE_PRIVATE);
        boolean docked = sp.getBoolean("win_docked_bottom", false);
        int sh = getResources().getDisplayMetrics().heightPixels;

        if (docked) {
            int h = Math.min(Math.round(320 * getResources().getDisplayMetrics().density), Math.round(sh * 0.44f));
            int top = Math.max(0, sh - h);
            outInsets.contentTopInsets = top;
            outInsets.visibleTopInsets = top;
        } else {
            outInsets.contentTopInsets = sh;
            outInsets.visibleTopInsets = sh;
        }
        outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_REGION;
        outInsets.touchableRegion.setEmpty();
    }



    @Override
    public boolean onEvaluateFullscreenMode() {
        return false;
    }

    @Override
    public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Enable 'Display over other apps' for StickPad", Toast.LENGTH_LONG).show();
            Intent perm = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            perm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(perm);
            return;
        }
        startService(new Intent(this, StickPadOverlayService.class));
    }

    @Override
    public void onFinishInputView(boolean finishingInput) {
        super.onFinishInputView(finishingInput);
        if (finishingInput) {
            stopService(new Intent(this, StickPadOverlayService.class));
        }
    }

    private void saveUndoSnapshot() {
        String before = getTextBefore(400);
        if (undoStack.isEmpty() || !undoStack.peek().equals(before)) {
            undoStack.push(before);
            if (undoStack.size() > 30) undoStack.removeLast();
        }
    }

    public void commitText(String text) {
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) {
            saveUndoSnapshot();
            redoStack.clear();
            ic.commitText(text, 1);
        }
    }

    public String getTextBefore(int maxChars) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return "";
        CharSequence cs = ic.getTextBeforeCursor(maxChars, 0);
        return cs == null ? "" : cs.toString();
    }

    public boolean replaceLastSpaceWithPeriod() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return false;
        CharSequence before = ic.getTextBeforeCursor(2, 0);
        if (before != null && before.length() == 2 && before.charAt(1) == ' ' && before.charAt(0) != ' ' && before.charAt(0) != '.') {
            saveUndoSnapshot();
            redoStack.clear();
            ic.deleteSurroundingText(1, 0);
            ic.commitText(". ", 1);
            return true;
        }
        return false;
    }

    public void performUndo() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            if (ic.performContextMenuAction(android.R.id.undo)) return;
        }
        String current = getTextBefore(400);
        if (!undoStack.isEmpty()) {
            String prev = undoStack.pop();
            redoStack.push(current);
            ic.deleteSurroundingText(current.length(), 0);
            ic.commitText(prev, 1);
        }
    }

    public void performRedo() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            if (ic.performContextMenuAction(android.R.id.redo)) return;
        }
        if (!redoStack.isEmpty()) {
            String current = getTextBefore(400);
            String next = redoStack.pop();
            undoStack.push(current);
            ic.deleteSurroundingText(current.length(), 0);
            ic.commitText(next, 1);
        }
    }

    public void performCtrlAction(int keyCode) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        if (keyCode == KeyEvent.KEYCODE_A) {
            ic.performContextMenuAction(android.R.id.selectAll);
        } else if (keyCode == KeyEvent.KEYCODE_C) {
            ic.performContextMenuAction(android.R.id.copy);
        } else if (keyCode == KeyEvent.KEYCODE_X) {
            saveUndoSnapshot();
            ic.performContextMenuAction(android.R.id.cut);
        } else if (keyCode == KeyEvent.KEYCODE_V) {
            saveUndoSnapshot();
            redoStack.clear();
            ic.performContextMenuAction(android.R.id.paste);
        } else if (keyCode == KeyEvent.KEYCODE_Z) {
            performUndo();
        } else if (keyCode == KeyEvent.KEYCODE_Y) {
            performRedo();
        } else {
            sendCtrlKey(keyCode);
        }
    }

    public void sendBackspace() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        saveUndoSnapshot();
        CharSequence selected = ic.getSelectedText(0);
        if (selected != null && selected.length() > 0) {
            ic.commitText("", 1);
            return;
        }
        long now = System.currentTimeMillis();
        ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL, 0));
        ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL, 0));
    }

    public void sendDelete() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        saveUndoSnapshot();
        CharSequence selected = ic.getSelectedText(0);
        if (selected != null && selected.length() > 0) {
            ic.commitText("", 1);
            return;
        }
        long now = System.currentTimeMillis();
        ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_FORWARD_DEL, 0));
        ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_FORWARD_DEL, 0));
    }

    public void sendEnter() {
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) {
            saveUndoSnapshot();
            redoStack.clear();
            ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER));
            ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER));
        }
    }

    public void moveTextCursor(int direction) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;

        // Prevent DPAD from escaping the text box into browser toolbar buttons
        if (direction < 0) {
            CharSequence before = ic.getTextBeforeCursor(1, 0);
            if (before == null || before.length() == 0) return;
        } else {
            CharSequence after = ic.getTextAfterCursor(1, 0);
            if (after == null || after.length() == 0) return;
        }

        int keyCode = direction < 0 ? KeyEvent.KEYCODE_DPAD_LEFT : KeyEvent.KEYCODE_DPAD_RIGHT;
        long now = System.currentTimeMillis();
        ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
        ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));
    }

    public void sendArrowKey(int keyCode) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        long now = System.currentTimeMillis();
        ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
        ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));
    }

    public void sendCtrlKey(int keyCode) {
        if (keyCode == KeyEvent.KEYCODE_Z) {
            performUndo();
            return;
        }
        if (keyCode == KeyEvent.KEYCODE_Y) {
            performRedo();
            return;
        }
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) {
            int meta = KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON;
            long now = System.currentTimeMillis();
            ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, meta));
            ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, meta));
        }
    }

    public void sendKeyWithMeta(int keyCode, int metaState) {
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) {
            int fullMeta = metaState;
            if ((metaState & KeyEvent.META_CTRL_ON) != 0) {
                fullMeta |= KeyEvent.META_CTRL_LEFT_ON;
            }
            long now = System.currentTimeMillis();
            ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, fullMeta));
            ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, fullMeta));
        }
    }
}
