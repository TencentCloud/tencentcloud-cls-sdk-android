package com.tencentcloudapi.cls;

import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.view.View;
import android.widget.AdapterView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;

import com.tencentcloudapi.cls.android.producer.util.AuthUtils;

import java.util.regex.Pattern;

public class MainActivity extends AppCompatActivity {
    private static final Pattern TOPIC_ID = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    // Keep drafts across rotation without putting probe URLs in persistent saved state.
    public static final class ProbeDraft extends ViewModel {
        int selection = ProbeTarget.HTTP;
        String url = DemoSession.ENDPOINT;
        String host = DemoSession.HOST;
        String port = "443";
    }

    private final DemoSession session = DemoSession.INSTANCE;
    private ProbeDraft draft;
    private EditText topicField, uinField, urlField, hostField, portField;
    private Button initialize, sendLog, runProbe;
    private Spinner probeType;
    private TextView targetLabel, portLabel, status, results;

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
        targetLabel = findViewById(R.id.probe_target_label);
        portLabel = findViewById(R.id.probe_port_label);
        urlField = findViewById(R.id.probe_url);
        hostField = findViewById(R.id.probe_host);
        portField = findViewById(R.id.probe_port);
        status = findViewById(R.id.session_status);
        results = findViewById(R.id.results);

        // Validate the original paste: single-line EditTexts may silently truncate it, and
        // a numeric KeyListener would turn a malformed port such as "44x3" into "443".
        for (EditText field : new EditText[]{urlField, hostField, portField}) {
            field.setFilters(new InputFilter[0]);
        }
        portField.setRawInputType(InputType.TYPE_CLASS_NUMBER);
        draft = new ViewModelProvider(this).get(ProbeDraft.class);
        urlField.setText(draft.url);
        hostField.setText(draft.host);
        portField.setText(draft.port);
        probeType.setSelection(draft.selection);
        showProbeFields(draft.selection);
        probeType.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                showProbeFields(position);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) { }
        });
        initialize.setOnClickListener(v -> initializeSdk());
        sendLog.setOnClickListener(v -> session.sendLog());
        runProbe.setOnClickListener(v -> runSelectedProbe());
        session.history.observe(this, history -> {
            results.setText(history.isEmpty() ? getString(R.string.no_results) : history);
            renderControls();
        });
        renderControls();
    }

    @Override
    protected void onDestroy() {
        if (isChangingConfigurations()) {
            draft.selection = probeType.getSelectedItemPosition();
            draft.url = urlField.getText().toString();
            draft.host = hostField.getText().toString();
            draft.port = portField.getText().toString();
        }
        super.onDestroy();
    }

    private void showProbeFields(int selection) {
        boolean http = selection == ProbeTarget.HTTP;
        targetLabel.setText(http ? R.string.probe_url_label : R.string.probe_host_label);
        targetLabel.setLabelFor(http ? R.id.probe_url : R.id.probe_host);
        urlField.setVisibility(http ? View.VISIBLE : View.GONE);
        hostField.setVisibility(http ? View.GONE : View.VISIBLE);
        int portVisibility = selection == ProbeTarget.TCP ? View.VISIBLE : View.GONE;
        portLabel.setVisibility(portVisibility);
        portField.setVisibility(portVisibility);
    }

    private void runSelectedProbe() {
        if (!session.canProbe()) return;
        int selection = probeType.getSelectedItemPosition();
        EditText target = selection == ProbeTarget.HTTP ? urlField : hostField;
        try {
            ProbeTarget parsed = ProbeTarget.parse(selection, target.getText().toString(), portField.getText().toString());
            session.runProbe(selection, probeType.getSelectedItem().toString(), parsed);
        } catch (ProbeTarget.InvalidInput ex) {
            EditText field = ex.port ? portField : target;
            int message = ex.port ? R.string.invalid_probe_port
                    : (selection == ProbeTarget.HTTP ? R.string.invalid_probe_url : R.string.invalid_probe_host);
            field.setError(getString(message));
            field.requestFocus();
        }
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
        runProbe.setEnabled(session.canProbe());
        status.setText(ready ? R.string.ready : R.string.not_ready);
    }
}
