package dev.mate.assistant;

import android.app.*;
import android.os.Bundle;
import android.view.*;
import android.widget.*;

/** Disposable local controls only: no messages, accounts, purchases or network operations. */
public class ExplorerFixtureActivity extends Activity {
    private TextView status;
    private LinearLayout content;
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        content=new LinearLayout(this); content.setOrientation(LinearLayout.VERTICAL);
        status=new TextView(this); status.setText("Explorer fixture ready"); content.addView(status);
        if(getIntent().getBooleanExtra("stateOnly",false)) {
            CheckBox option=new CheckBox(this); option.setText("This option"); content.addView(option);
            RadioButton radio=new RadioButton(this); radio.setText("Sample radio"); content.addView(radio);
            Button details=button("Details",()->{});
            boolean[] expanded={false};
            details.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override public void onInitializeAccessibilityNodeInfo(View host,android.view.accessibility.AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host,info);
                    info.addAction(expanded[0] ? android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_COLLAPSE : android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_EXPAND);
                }
                @Override public boolean performAccessibilityAction(View host,int action,Bundle args) {
                    if(action==android.view.accessibility.AccessibilityNodeInfo.ACTION_EXPAND || action==android.view.accessibility.AccessibilityNodeInfo.ACTION_COLLAPSE) {
                        expanded[0]=action==android.view.accessibility.AccessibilityNodeInfo.ACTION_EXPAND;
                        status.setText(expanded[0] ? "Details expanded" : "Details collapsed");
                        host.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED);
                        return true;
                    }
                    return super.performAccessibilityAction(host,action,args);
                }
            });
            setContentView(content);
            return;
        }
        Button profile=button("Profile",()->status.setText("Profile selected"));
        profile.setId(android.R.id.button1);
        LinearLayout row=new LinearLayout(this); row.setClickable(true); row.setFocusable(true); row.setMinimumHeight(75);
        TextView name=new TextView(this); name.setText("Muneeb"); name.setTextSize(23); row.addView(name);
        row.setOnClickListener(v->status.setText("Muneeb selected")); content.addView(row);
        if(getIntent().getBooleanExtra("ambiguous",false)) button("Muneer",()->status.setText("Muneer selected"));
        ImageButton search=new ImageButton(this); search.setImageResource(android.R.drawable.ic_menu_search); search.setContentDescription("Search"); search.setOnClickListener(v->status.setText("Search selected")); content.addView(search);
        Switch notifications=new Switch(this); notifications.setText("Notifications"); content.addView(notifications);
        Button disabled=button("Disabled option",()->status.setText("ERROR disabled activated")); disabled.setEnabled(false);
        Button unlabeled=button("",()->status.setText("Unlabeled selected")); unlabeled.setMinimumHeight(55);
        button("Show dialog",()->new AlertDialog.Builder(this).setTitle("Fixture dialog").setPositiveButton("Dismiss",(d,w)->status.setText("Dialog dismissed")).show());
        button("Change screen",()->{ profile.setText("Updated profile"); status.setText("Screen changed"); });
        button("Delete sample",()->status.setText("Local sample deleted"));
        ScrollView scroll=new ScrollView(this); LinearLayout list=new LinearLayout(this); list.setOrientation(LinearLayout.VERTICAL);
        for(int i=0;i<30;i++) { Button b=new Button(this); b.setText("Result "+i); final int index=i; b.setOnClickListener(v->status.setText("Result "+index+" selected")); list.addView(b); }
        scroll.addView(list); content.addView(scroll,new LinearLayout.LayoutParams(-1,0,1f));
        setContentView(content);
    }
    private Button button(String text,Runnable action) {
        Button button=new Button(this); button.setAllCaps(false); button.setText(text); button.setOnClickListener(v->action.run()); content.addView(button); return button;
    }
}
