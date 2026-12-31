package com.stickpad;

import android.graphics.Color;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.InputConnection;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.FrameLayout;

public class StickPadIME extends InputMethodService {

    private WebView webView;

    @Override
public View onCreateInputView() {
    android.widget.Button testBtn = new android.widget.Button(this);
    testBtn.setText("STICKPAD IS ALIVE - TAP TO TYPE");
    testBtn.setBackgroundColor(android.graphics.Color.RED);
    testBtn.setTextColor(android.graphics.Color.WHITE);
    testBtn.setMinHeight((int) (200 * getResources().getDisplayMetrics().density));
    testBtn.setOnClickListener(v -> {
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) ic.commitText("Hello ", 1);
    });
    return testBtn;
}

    @Override
    public boolean onEvaluateFullscreenMode() {
        return false; // Keeps the app visible behind the keyboard
    }

    public class KeyboardBridge {

        @JavascriptInterface
        public void commitText(String text) {
            InputConnection ic = getCurrentInputConnection();
            if (ic != null) {
                ic.commitText(text, 1);
            }
        }

        @JavascriptInterface
        public void sendBackspace() {
            InputConnection ic = getCurrentInputConnection();
            if (ic != null) {
                ic.deleteSurroundingText(1, 0);
            }
        }

        @JavascriptInterface
        public void sendEnter() {
            InputConnection ic = getCurrentInputConnection();
            if (ic != null) {
                ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER));
                ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER));
            }
        }

        @JavascriptInterface
        public void hideKeyboard() {
            new Handler(Looper.getMainLooper()).post(() -> requestHideSelf(0));
        }
    }
}
