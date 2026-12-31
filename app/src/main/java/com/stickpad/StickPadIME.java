package com.stickpad;

import android.graphics.Color;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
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

    @Override
    public View onCreateInputView() {
        FrameLayout container = new FrameLayout(this);
        container.setBackgroundColor(Color.parseColor("#1e1e1e"));

        int heightPx = (int) (380 * getResources().getDisplayMetrics().density);
        container.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                heightPx
        ));

        webView = new WebView(this);
        webView.setBackgroundColor(Color.parseColor("#1e1e1e"));
        webView.setWebViewClient(new WebViewClient());

        // Shows JavaScript errors as a popup toast on your tablet screen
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
                heightPx
        );
        container.addView(webView, webParams);
        return container;
    }

    @Override
    public boolean onEvaluateFullscreenMode() {
        return false;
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
