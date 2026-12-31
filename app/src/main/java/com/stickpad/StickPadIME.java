package com.stickpad;

import android.graphics.Color;
import android.inputmethodservice.InputMethodService;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.Toast;

public class StickPadIME extends InputMethodService {

    @Override
    public View onCreateInputView() {
        Toast.makeText(this, "StickPad Native Test OK", Toast.LENGTH_LONG).show();

        FrameLayout box = new FrameLayout(this);
        box.setBackgroundColor(Color.parseColor("#CCFF0000"));
        box.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                500 // fixed 500px height so it cannot collapse to 0
        ));

        Button btn = new Button(this);
        btn.setText("STICKPAD WORKS - TAP TO TYPE A");
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
        );
        btn.setOnClickListener(v -> {
            if (getCurrentInputConnection() != null) {
                getCurrentInputConnection().commitText("A", 1);
            }
        });
        box.addView(btn, bp);
        return box;
    }

    @Override
    public boolean onEvaluateFullscreenMode() {
        return false;
    }
}
