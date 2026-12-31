package com.stickpad;

import android.graphics.drawable.ColorDrawable;
import android.content.Context;
import android.view.inputmethod.InputMethodManager;
import android.graphics.Color;
import android.graphics.Region;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.InputConnection;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

public class StickPadIME extends InputMethodService {

    private WebView webView;
    private final Region touchableRegion = new Region();

    @Override
    public View onCreateInputView() {
        FrameLayout container = new FrameLayout(this);
        container.setBackgroundColor(Color.TRANSPARENT);
        container.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        webView = new WebView(this);
        webView.setBackgroundColor(Color.TRANSPARENT);
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        webView.setWebViewClient(new WebViewClient());

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage consoleMessage) {
                if (consoleMessage.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    Toast.makeText(
                        StickPadIME.this,
                        "JS Error: " + consoleMessage.message(),
                        Toast.LENGTH_LONG
                    ).show();
                }
                return true;
            }
        });

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);

        webView.addJavascriptInterface(new KeyboardBridge(), "AndroidBridge");
        webView.loadUrl("file:///android_asset/stickpad.html");

        FrameLayout.LayoutParams webParams = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
        );
        container.addView(webView, webParams);
        return container;
    }

@Override
public void onConfigureWindow(Window win, boolean isFullscreen, boolean isCandidatesOnly) {
    super.onConfigureWindow(win, isFullscreen, isCandidatesOnly);
    win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
    win.setDimAmount(0f);
}

@Override
public void onComputeInsets(Insets outInsets) {
    super.onComputeInsets(outInsets);
    int screenHeight = getResources().getDisplayMetrics().heightPixels;
    // Keep Android from pushing the app upward or treating the whole screen as covered
    outInsets.contentTopInsets = screenHeight;
    outInsets.visibleTopInsets = screenHeight;
    if (!touchableRegion.isEmpty()) {
        outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_REGION;
        outInsets.touchableRegion.set(touchableRegion);
    } else {
        // Fallback before JS sends the first bounding box
        outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_VISIBLE;
    }
}


    @Override
    public boolean onEvaluateFullscreenMode() {
        return false;
    }

    public class KeyboardBridge {

        @JavascriptInterface
        public void updateTouchableRegion(int left, int top, int right, int bottom) {
            new Handler(Looper.getMainLooper()).post(() -> {
                touchableRegion.set(left, top, right, bottom);
                if (getWindow() != null && getWindow().getWindow() != null) {
                    getWindow().getWindow().getDecorView().requestLayout();
                }
            });
        }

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
        public void sendDelete() {
            InputConnection ic = getCurrentInputConnection();
            if (ic != null) {
                ic.deleteSurroundingText(0, 1);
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
        @JavascriptInterface
        public void showKeyboardPicker() {
         new Handler(Looper.getMainLooper()).post(() -> {
             InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
             if (imm != null) {
                 imm.showInputMethodPicker();
             }
         });
     }
        
    }
}
