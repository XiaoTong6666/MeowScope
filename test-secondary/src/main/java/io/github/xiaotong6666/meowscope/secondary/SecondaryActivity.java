package io.github.xiaotong6666.meowscope.secondary;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;

public final class SecondaryActivity extends Activity {
    @Override
    public void onCreate(Bundle saved) {
        super.onCreate(saved);
        TextView view = new TextView(this);
        view.setText("Secondary target: " + Probe.value("x"));
        setContentView(view);
    }
}
