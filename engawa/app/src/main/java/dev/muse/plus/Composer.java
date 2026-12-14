package dev.muse.plus;

import android.content.Context;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import java.util.function.Consumer;

/**
 * Compact, warm ivory-and-sakura IME chat bar shared between Veranda and the non-modal overlay.
 * Child 0 remains the close button for existing instrumentation test compatibility.
 */
final class Composer extends LinearLayout {
    final EditText field;
    private boolean seenIme;

    Composer(Context c, Consumer<String> send, Runnable close) {
        super(c);
        setGravity(Gravity.CENTER_VERTICAL);
        setBackground(Ui.outlined(c, 0xFAFFFDF9, Ui.BORDER, 0));
        setElevation(Ui.dp(c, 8));
        Ui.padding(this, 10, 8);

        // Child 0: compact soft close button
        Button closeBtn = Ui.pillButton(c, "閉じる", Ui.SURFACE_TINT, Ui.MUTED, 0, close);
        closeBtn.setTextSize(13);
        Ui.padding(closeBtn, 12, 8);
        LayoutParams closeLp = new LayoutParams(-2, Ui.dp(c, 42));
        closeLp.rightMargin = Ui.dp(c, 8);
        addView(closeBtn, closeLp);

        // Child 1: rounded warm cream text pill
        field = new EditText(c);
        field.setOnKeyListener((v, code, event) -> {
            if (code != KeyEvent.KEYCODE_BACK) return false;
            if (event.getAction() == KeyEvent.ACTION_UP) close.run();
            return true;
        });
        field.setHint("話しかける…");
        field.setTextSize(15);
        field.setTextColor(Ui.TEXT);
        field.setHintTextColor(Ui.MUTED);
        field.setSingleLine();
        field.setImeOptions(EditorInfo.IME_ACTION_SEND | EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        field.setBackground(Ui.outlined(c, Ui.BG, Ui.BORDER, 22));
        Ui.padding(field, 16, 10);

        Runnable submit = () -> {
            String value = field.getText().toString().strip();
            if (value.isBlank()) return;
            if (value.length() > 4000) { field.setError("4000文字までです"); return; }
            field.setText("");
            close.run();
            send.accept(value);
        };
        field.setOnEditorActionListener((v, action, event) -> {
            if (action == EditorInfo.IME_ACTION_SEND
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER && event.getAction() == KeyEvent.ACTION_DOWN)) {
                submit.run();
                return true;
            }
            return false;
        });
        LayoutParams fieldLp = new LayoutParams(0, -2, 1);
        fieldLp.rightMargin = Ui.dp(c, 8);
        addView(field, fieldLp);

        // Child 2: warm sakura-rose send pill
        Button sendBtn = Ui.pillButton(c, "送信", Ui.ACCENT, 0xFFFFFDF9, 0, submit);
        sendBtn.setTextSize(14);
        Ui.padding(sendBtn, 16, 8);
        addView(sendBtn, new LayoutParams(-2, Ui.dp(c, 42)));

        setOnApplyWindowInsetsListener((v, insets) -> {
            if (insets.isVisible(WindowInsets.Type.ime())) seenIme = true;
            else if (seenIme && isShown()) {
                seenIme = false;
                post(() -> { if (isShown() && field.hasFocus()) close.run(); });
            }
            return insets;
        });
    }

    void focus() {
        seenIme = false;
        field.requestFocus();
        field.post(() -> {
            if (field.isShown()) getContext().getSystemService(InputMethodManager.class).showSoftInput(field, 0);
        });
    }

    @Override public void onWindowFocusChanged(boolean value) {
        super.onWindowFocusChanged(value);
        if (value && isShown() && field.hasFocus()) focus();
    }

    void dismiss() {
        seenIme = false;
        getContext().getSystemService(InputMethodManager.class).hideSoftInputFromWindow(field.getWindowToken(), 0);
        field.clearFocus();
    }
}
