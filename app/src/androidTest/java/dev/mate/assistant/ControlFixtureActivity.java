package dev.mate.assistant;

import android.app.Activity;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.widget.*;

public class ControlFixtureActivity extends Activity {
    private int page = 1;
    private float down;
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
        if (getIntent().getBooleanExtra("phase05", false)) {
            phase05();
            return;
        }
        TextView title = new TextView(this);
        title.setText("Page 1");
        title.setTextSize(30);
        LinearLayout layout = new LinearLayout(this) {
            @Override public boolean dispatchTouchEvent(MotionEvent event) {
                if (event.getAction() == MotionEvent.ACTION_DOWN) down = event.getX();
                if (event.getAction() == MotionEvent.ACTION_UP && Math.abs(event.getX() - down) > 100) {
                    page += event.getX() < down ? 1 : -1;
                    title.setText("Page " + page);
                    return true;
                }
                return super.dispatchTouchEvent(event);
            }
        };
        layout.setOrientation(LinearLayout.VERTICAL);
        FrameLayout swipe = new FrameLayout(this);
        swipe.addView(title);
        layout.addView(swipe, new LinearLayout.LayoutParams(-1, getResources().getDisplayMetrics().heightPixels / 2));
        Button mark = new Button(this);
        mark.setAllCaps(false);
        mark.setText("Mark");
        mark.setOnClickListener(view -> mark.setText("Marked"));
        layout.addView(mark);
        EditText editor = new EditText(this);
        editor.setHint("Message");
        editor.setContentDescription("Message input");
        editor.setSingleLine(true);
        editor.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        editor.setOnEditorActionListener((view, actionId, event) -> { title.setText("Submitted locally"); return true; });
        layout.addView(editor);
        ScrollView scroll = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        for (int index = 0; index < 50; index++) {
            TextView row = new TextView(this);
            row.setText("Item " + index);
            row.setTextSize(24);
            row.setPadding(8, 18, 8, 18);
            list.addView(row);
        }
        scroll.addView(list);
        scroll.setContentDescription("Scroll position 0");
        scroll.setOnScrollChangeListener((view, x, y, oldX, oldY) -> scroll.setContentDescription("Scroll position " + y));
        layout.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(layout);
    }
    private void phase05() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setFocusableInTouchMode(true);
        EditText name = new EditText(this);
        name.setHint("Name");
        name.setContentDescription("Name");
        EditText roll = new EditText(this);
        roll.setHint("Roll Number");
        roll.setContentDescription("Roll Number");
        layout.addView(name);
        layout.addView(roll);
        ScrollView scroll = new ScrollView(this);
        LinearLayout contents = new LinearLayout(this);
        contents.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < 18; i++) {
            TextView paragraph = new TextView(this);
            paragraph.setText(i == 0 ? "hello first. hello second." : "Page passage " + i + ".");
            paragraph.setTextSize(20);
            paragraph.setPadding(12, 36, 12, 36);
            contents.addView(paragraph);
        }
        scroll.addView(contents);
        layout.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(layout);
        layout.requestFocus();
    }
}
