package com.tencentcloudapi.cls;

import android.widget.Button;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.tencentcloudapi.cls.android.ClsDataAPI;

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
