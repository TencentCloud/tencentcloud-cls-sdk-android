package com.tencentcloudapi.cls;

import android.os.Bundle;
import android.text.TextUtils;
import android.widget.Button;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.tencentcloudapi.cls.android.producer.util.AuthUtils;

import java.util.regex.Pattern;

public class MainActivity extends AppCompatActivity {
    private static final Pattern TOPIC_ID = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private final DemoSession session = DemoSession.INSTANCE;
    private EditText topicField, uinField;
    private Button initialize, sendLog, runProbe;
    private Spinner probeType;
    private TextView status, results;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        setTitle(R.string.demo_title);
        topicField = findViewById(R.id.topic_id);
        uinField = findViewById(R.id.uin);
        initialize = findViewById(R.id.initialize);
        sendLog = findViewById(R.id.send_log);
        runProbe = findViewById(R.id.run_probe);
        probeType = findViewById(R.id.probe_type);
        status = findViewById(R.id.session_status);
        results = findViewById(R.id.results);

        initialize.setOnClickListener(v -> initializeSdk());
        sendLog.setOnClickListener(v -> session.sendLog());
        runProbe.setOnClickListener(v -> session.runProbe(probeType.getSelectedItemPosition(),
                probeType.getSelectedItem().toString()));
        session.history.observe(this, history -> {
            results.setText(history.isEmpty() ? getString(R.string.no_results) : history);
            renderControls();
        });
        renderControls();
    }

    private void initializeSdk() {
        String topic = topicField.getText().toString().trim();
        String uin = uinField.getText().toString();
        if (!TOPIC_ID.matcher(topic).matches()) {
            topicField.setError(getString(R.string.invalid_topic));
            topicField.requestFocus();
            return;
        }
        if (!AuthUtils.isValidUin(uin)) {
            uinField.setError(getString(R.string.invalid_uin));
            uinField.requestFocus();
            return;
        }
        session.initialize(getApplicationContext(), topic, uin);
    }

    private void renderControls() {
        boolean ready = session.isReady();
        if (ready) {
            if (!TextUtils.equals(topicField.getText(), session.topic())) topicField.setText(session.topic());
            if (!TextUtils.equals(uinField.getText(), session.uin())) uinField.setText(session.uin());
        }
        topicField.setEnabled(!ready);
        uinField.setEnabled(!ready);
        initialize.setEnabled(!ready);
        sendLog.setEnabled(ready);
        probeType.setEnabled(session.canProbe());
        runProbe.setEnabled(session.canProbe());
        status.setText(ready ? R.string.ready : R.string.not_ready);
    }
}
