package io.github.xiaotong6666.meowscope.testtarget;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;

public final class MainActivity extends Activity {
    @Override
    public void onCreate(Bundle saved) {
        super.onCreate(saved);
        TextView text = new TextView(this);
        text.setText(
                RuntimeProbe.lspSession != null
                        ? "RUNTIME LSP PASS: " + RuntimeProbe.lspSession
                        : "RUNTIME: waiting for LSP module");
        setContentView(text);
    }
}
