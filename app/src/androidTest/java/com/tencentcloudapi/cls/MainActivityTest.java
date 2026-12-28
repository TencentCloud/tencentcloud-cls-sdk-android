package com.tencentcloudapi.cls;

import android.widget.Button;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.tencentcloudapi.cls.android.ClsDataAPI;
import com.tencentcloudapi.cls.plugin.network_diagnosis.INetworkDiagnosis;
import com.tencentcloudapi.cls.plugin.network_diagnosis.NetworkDiagnosis;

import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

@RunWith(AndroidJUnit4.class)
public class MainActivityTest {
    private static final String EXAMPLE_TOPIC = "00000000-0000-4000-8000-000000000000";
    private static final String OVERFLOW_UIN = "18446744073709551616";

    @Test
    public void launchAndRecreateWaitForConfiguration() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                assertNotConfigured(activity);
                EditText topic = activity.findViewById(R.id.topic_id);
                EditText uin = activity.findViewById(R.id.uin);
                assertEquals("", topic.getText().toString());
                assertEquals("", uin.getText().toString());
                TextView results = activity.findViewById(R.id.results);
                assertEquals(activity.getString(R.string.no_results), results.getText().toString());

                Spinner probes = activity.findViewById(R.id.probe_type);
                String[] expected = {"HTTP", "DNS", "Ping", "MTR", "TCP Ping"};
                assertEquals(expected.length, probes.getCount());
                for (int i = 0; i < expected.length; i++) {
                    assertEquals(expected[i], probes.getItemAtPosition(i).toString());
                }
            });
            scenario.recreate();
            scenario.onActivity(MainActivityTest::assertNotConfigured);
        }
    }

    @Test
    public void invalidSettingsShowFieldErrorsAndAllowCorrection() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                EditText topic = activity.findViewById(R.id.topic_id);
                EditText uin = activity.findViewById(R.id.uin);
                Button initialize = activity.findViewById(R.id.initialize);

                assertTrue(initialize.performClick());
                assertNotNull(topic.getError());
                assertNotConfigured(activity);

                topic.setText("not-a-uuid");
                uin.setText("1");
                assertTrue(initialize.performClick());
                assertNotNull(topic.getError());
                assertNotConfigured(activity);

                // Keep at least one field invalid at all times: never start a real session.
                uin.setText("");
                topic.setText(EXAMPLE_TOPIC);
                assertTrue(initialize.performClick());
                assertNotNull(uin.getError());
                assertNotConfigured(activity);

                uin.setText(OVERFLOW_UIN);
                // A truncated value would be a valid UIN; do not submit it.
                assertEquals(OVERFLOW_UIN, uin.getText().toString());
                assertTrue(initialize.performClick());
                assertNotNull(uin.getError());
                assertNotConfigured(activity);

                topic.setText("");
                uin.setText("1");
                assertEquals("1", uin.getText().toString());
                assertTrue(initialize.performClick());
                assertNotNull(topic.getError());
                assertNotConfigured(activity);
            });
        }
    }

    @Test
    public void switchingAndRecreatingKeepIndependentProbeDraftsBeforeInitialization() {
        String url = "https://http.example.invalid/status";
        String host = "probe.example.invalid";
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            waitForUi();
            scenario.onActivity(activity -> {
                assertProbeFields(activity, 0);
                EditText field = activity.findViewById(R.id.probe_url);
                assertEquals(DemoSession.ENDPOINT, field.getText().toString());
                field.setText(url);
            });

            selectProbe(scenario, 4);
            scenario.onActivity(activity -> {
                assertProbeFields(activity, 4);
                EditText hostField = activity.findViewById(R.id.probe_host);
                EditText portField = activity.findViewById(R.id.probe_port);
                assertEquals(DemoSession.HOST, hostField.getText().toString());
                assertEquals("443", portField.getText().toString());
                hostField.setText(host);
                portField.setText("8443");
            });
            for (int selection = 1; selection <= 3; selection++) {
                final int probe = selection;
                selectProbe(scenario, probe);
                scenario.onActivity(activity -> {
                    assertProbeFields(activity, probe);
                    EditText hostField = activity.findViewById(R.id.probe_host);
                    assertEquals(host, hostField.getText().toString());
                });
            }

            selectProbe(scenario, 4);
            scenario.recreate();
            waitForUi();
            scenario.onActivity(activity -> {
                assertProbeFields(activity, 4);
                EditText hostField = activity.findViewById(R.id.probe_host);
                EditText portField = activity.findViewById(R.id.probe_port);
                assertEquals(host, hostField.getText().toString());
                assertEquals("8443", portField.getText().toString());
            });
            selectProbe(scenario, 0);
            scenario.onActivity(activity -> {
                assertProbeFields(activity, 0);
                EditText field = activity.findViewById(R.id.probe_url);
                assertEquals(url, field.getText().toString());
                assertNotConfigured(activity);
            });
        }
    }

    private static void selectProbe(ActivityScenario<MainActivity> scenario, int selection) {
        scenario.onActivity(activity -> {
            Spinner spinner = activity.findViewById(R.id.probe_type);
            spinner.setSelection(selection);
        });
        waitForUi(); // Spinner can defer its selection callback until the next layout.
    }

    private static void waitForUi() {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    private static void assertProbeFields(MainActivity activity, int selection) {
        Spinner spinner = activity.findViewById(R.id.probe_type);
        assertTrue(spinner.isEnabled());
        assertEquals(selection, spinner.getSelectedItemPosition());
        assertFalse(activity.findViewById(R.id.run_probe).isEnabled());
        assertEditableWhenShown(activity.findViewById(R.id.probe_url), selection == 0);
        assertEditableWhenShown(activity.findViewById(R.id.probe_host), selection != 0);
        assertEditableWhenShown(activity.findViewById(R.id.probe_port), selection == 4);
    }

    private static void assertEditableWhenShown(EditText field, boolean shown) {
        assertEquals(shown, field.isShown());
        if (shown) assertTrue(field.isEnabled());
    }

    @Test
    public void dispatchUsesEachEditedTargetAndOnlyReadsPortForTcp() {
        RecordingDiagnosis diagnosis = new RecordingDiagnosis();
        String url = "https://http.example.invalid:443/status";
        String dns = "dns.example.invalid";
        String ipv4 = "192.0.2.7";
        String ipv6 = "2001:db8::7";
        dispatch(diagnosis, 0, url, "ignored");
        dispatch(diagnosis, 1, dns, "ignored");
        dispatch(diagnosis, 2, ipv4, "ignored");
        dispatch(diagnosis, 3, ipv6, "ignored");
        assertEquals(url, diagnosis.http.domain);
        assertEquals(dns, diagnosis.dns.domain);
        assertEquals(ipv4, diagnosis.ping.domain);
        assertEquals(ipv6, diagnosis.mtr.domain);
        String plainHttp = "http://http.example.invalid:80/status";
        dispatch(diagnosis, 0, plainHttp, "ignored");
        assertEquals(plainHttp, diagnosis.http.domain);

        dispatch(diagnosis, 4, ipv6, "1");
        INetworkDiagnosis.TcpPingRequest first = diagnosis.tcp;
        dispatch(diagnosis, 4, ipv4, "65535");
        assertEquals(ipv4, diagnosis.tcp.domain);
        assertEquals(65535, diagnosis.tcp.port);
        assertEquals(ipv6, first.domain);
        assertEquals(1, first.port);
    }

    private static void dispatch(RecordingDiagnosis diagnosis, int selection, String value, String port) {
        ProbeTarget target = ProbeTarget.parse(selection, value, port);
        DemoSession.dispatchProbe(diagnosis, selection, target, null);
    }

    // Capture the requests delivered to the plugin without installing or invoking a real probe.
    private static final class RecordingDiagnosis extends NetworkDiagnosis {
        HttpRequest http;
        DnsRequest dns;
        PingRequest ping;
        MtrRequest mtr;
        TcpPingRequest tcp;

        @Override public void http(HttpRequest request, Callback callback) { http = request; }
        @Override public void dns(DnsRequest request, Callback callback) { dns = request; }
        @Override public void ping(PingRequest request, Callback callback) { ping = request; }
        @Override public void mtr(MtrRequest request, Callback callback) { mtr = request; }
        @Override public void tcpPing(TcpPingRequest request, Callback callback) { tcp = request; }
    }

    @Test
    public void invalidTargetsAndPortsIdentifyTheFieldToCorrect() {
        for (String url : new String[]{"", "example.invalid", "ftp://example.invalid/path",
                "https://user:pass@example.invalid/", "https://example.invalid/path?key=value",
                "https://example.invalid/#fragment", "https://example.invalid:8443/path"}) {
            assertInvalid(0, url, "", false);
        }
        for (String host : new String[]{"", "https://example.invalid", "example.invalid:443",
                "example.invalid/path", "invalid host"}) {
            assertInvalid(4, host, "443", false);
        }
        for (String port : new String[]{"", "abc", "-1", "0", "65536", "999999999999"}) {
            assertInvalid(4, "example.invalid", port, true);
        }
    }

    private static void assertInvalid(int selection, String value, String port, boolean portError) {
        try {
            ProbeTarget.parse(selection, value, port);
            fail("Unexpectedly accepted target: " + value + ", port: " + port);
        } catch (ProbeTarget.InvalidInput expected) {
            assertEquals("Error field for target: " + value + ", port: " + port, portError, expected.port);
        }
    }

    private static void assertNotConfigured(MainActivity activity) {
        assertTrue(activity.findViewById(R.id.topic_id).isEnabled());
        assertTrue(activity.findViewById(R.id.uin).isEnabled());
        assertTrue(activity.findViewById(R.id.initialize).isEnabled());
        assertFalse(activity.findViewById(R.id.send_log).isEnabled());
        assertFalse(activity.findViewById(R.id.run_probe).isEnabled());
        TextView status = activity.findViewById(R.id.session_status);
        assertTrue(status.length() > 0);
        try {
            ClsDataAPI.sharedInstance(activity); // Lookup only; does not create a client.
            fail("The demo initialized the SDK without a valid manual configuration");
        } catch (RuntimeException expected) {
            // The public API throws when no SDK singleton has been registered.
        }
    }
}
