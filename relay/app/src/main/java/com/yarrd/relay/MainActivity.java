package com.yarrd.relay;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

public class MainActivity extends Activity {

    private TextView status;
    private TextView logs;
    private Button toggle;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);

        status = new TextView(this);
        status.setTextSize(16);
        root.addView(status);

        toggle = new Button(this);
        toggle.setText("启动");
        toggle.setOnClickListener(v -> {
            if (RelayService.server != null && RelayService.server.isRunning()) {
                stopService(new Intent(this, RelayService.class));
            } else {
                startRelayService();
            }
            refresh();
        });
        root.addView(toggle);

        ScrollView sv = new ScrollView(this);
        logs = new TextView(this);
        logs.setTextSize(11);
        sv.addView(logs);
        root.addView(sv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);

        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
        }
        refresh();
    }

    private void startRelayService() {
        Intent i = new Intent(this, RelayService.class);
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(i);
        } else {
            startService(i);
        }
        if (RelayService.server != null) {
            RelayService.server.setLog(this::appendLog);
        }
    }

    private void appendLog(String line) {
        runOnUiThread(() -> {
            CharSequence old = logs.getText();
            String merged = (old == null ? "" : old.toString()) + line + "\n";
            if (merged.length() > 8000) {
                merged = merged.substring(merged.length() - 8000);
            }
            logs.setText(merged);
        });
    }

    private void refresh() {
        boolean on = RelayService.server != null && RelayService.server.isRunning();
        status.setText(on ? "运行中：127.0.0.1:" + RelayServer.PORT : "已停止");
        toggle.setText(on ? "停止" : "启动");
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (RelayService.server != null) {
            RelayService.server.setLog(this::appendLog);
        }
        refresh();
    }
}
