package dev.muse.plus;

import android.content.Context;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import java.util.function.Consumer;

/** A narrow IME client shared between the activity and the non-modal overlay. */
final class Composer extends LinearLayout {
    final EditText field;
    private boolean seenIme;
    Composer(Context c,Consumer<String> send,Runnable close){
        super(c);
        setGravity(Gravity.CENTER_VERTICAL);
        setBackgroundColor(Ui.BG);
        Ui.padding(this,6,6);
        field=new EditText(c);
        field.setOnKeyListener((v,code,event)->{
            if(code!=KeyEvent.KEYCODE_BACK)return false;
            if(event.getAction()==KeyEvent.ACTION_UP)close.run();
            return true;
        });
        field.setHint("話しかける…");
        field.setTextColor(Ui.TEXT);
        field.setHintTextColor(Ui.MUTED);
        field.setSingleLine();
        field.setImeOptions(EditorInfo.IME_ACTION_SEND|EditorInfo.IME_FLAG_NO_EXTRACT_UI|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        field.setBackground(Ui.background(c,Ui.SURFACE,20));
        Ui.padding(field,14,9);
        Runnable submit=()->{
            String value=field.getText().toString().strip();
            if(value.isBlank())return;
            if(value.length()>4000){field.setError("4000文字までです");return;}
            field.setText("");
            close.run();
            send.accept(value);
        };
        field.setOnEditorActionListener((v,action,event)->{
            if(action==EditorInfo.IME_ACTION_SEND || event!=null && event.getKeyCode()==KeyEvent.KEYCODE_ENTER && event.getAction()==KeyEvent.ACTION_DOWN){
                submit.run();return true;
            }
            return false;
        });
        addView(Ui.button(c,"閉じる",close));
        addView(field,new LayoutParams(0,-2,1));
        addView(Ui.button(c,"送信",submit));
        setOnApplyWindowInsetsListener((v,insets)->{
            if(insets.isVisible(WindowInsets.Type.ime()))seenIme=true;
            else if(seenIme && isShown()){seenIme=false;post(()->{if(isShown() && field.hasFocus())close.run();});}
            return insets;
        });
    }
    void focus(){
        seenIme=false;
        field.requestFocus();
        field.post(()->{if(field.isShown())getContext().getSystemService(InputMethodManager.class).showSoftInput(field,0);});
    }
    @Override public void onWindowFocusChanged(boolean value){
        super.onWindowFocusChanged(value);
        if(value && isShown() && field.hasFocus())focus();
    }
    void dismiss(){
        seenIme=false;
        getContext().getSystemService(InputMethodManager.class).hideSoftInputFromWindow(field.getWindowToken(),0);
        field.clearFocus();
    }
}
