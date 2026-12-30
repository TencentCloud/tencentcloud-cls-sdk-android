package com.tencentcloudapi.cls.plugin.network_diagnosis;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.tencentcloudapi.cls.android.producer.common.LogItem;
import com.tencentcloudapi.cls.android.producer.common.Logs;
import com.tencentcloudapi.cls.android.scheme.Resource;
import com.tencentcloudapi.cls.android.utils.TimeUtils;
import com.tencentcloudapi.cls.plugin.network_diagnosis.INetworkDiagnosis.Type;

import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(AndroidJUnit4.class)
public class NetworkDiagnosisFailedTargetTest {
    private static final String HOST = "example.invalid";
    private static final String IP = "192.0.2.12";

    @Test
    public void failedPingAndMtrFillHostWithoutInventingAnIp() throws JSONException {
        JSONObject ping = new JSONObject().put("errCode", -1);
        NetworkDiagnosis.fillFailedTarget(ping, Type.PING, HOST);
        assertEquals(HOST, ping.getString("host"));
        assertEquals(-1, ping.getInt("errCode"));
        assertEquals(2, ping.length());

        JSONObject mtr = new JSONObject().put("errCode", -9004).put("host", JSONObject.NULL)
                .put("errMsg", "NONE valid Network");
        NetworkDiagnosis.fillFailedTarget(mtr, Type.MTR, IP);
        assertEquals(IP, mtr.getString("host"));
        assertEquals(-9004, mtr.getInt("errCode"));
        assertEquals("NONE valid Network", mtr.getString("errMsg"));
        assertEquals(3, mtr.length());
    }

    @Test
    public void numericAndBooleanBindFailuresFillDomainEvenWithoutAnErrorCode() throws JSONException {
        JSONObject dns = new JSONObject().put("errCode", 0).put("bindFailed", 2).put("domain", "");
        NetworkDiagnosis.fillFailedTarget(dns, Type.DNS, HOST);
        assertEquals(HOST, dns.getString("domain"));
        assertEquals(3, dns.length());

        JSONObject tcp = new JSONObject().put("bindFailed", true);
        NetworkDiagnosis.fillFailedTarget(tcp, Type.TCPPING, HOST);
        assertEquals(HOST, tcp.getString("domain"));
        assertEquals(2, tcp.length());
    }

    @Test
    public void failedHttpReportsOnlyTheRequestedOrigin() throws JSONException {
        JSONObject http = new JSONObject().put("errCode", -9004);
        NetworkDiagnosis.fillFailedTarget(http, Type.HTTP,
                "https://demo:example@example.invalid:8443/private/path?token=example#section");
        assertEquals("https://example.invalid:8443/", http.getString("url"));
        assertEquals(2, http.length());
    }

    @Test
    public void failuresPreserveReportedTargetsAndMeasuredIp() throws JSONException {
        JSONObject ping = new JSONObject().put("errCode", -1).put("host", "native.example.invalid")
                .put("host_ip", IP);
        assertUnchanged(ping, Type.PING, HOST);
        JSONObject dns = new JSONObject().put("errCode", -9004).put("domain", "native.example.invalid");
        assertUnchanged(dns, Type.DNS, HOST);
        JSONObject http = new JSONObject().put("errCode", -1)
                .put("url", "http://native.example.invalid/reported?sample=1").put("remoteAddr", IP);
        assertUnchanged(http, Type.HTTP, "https://example.invalid/replacement");
    }

    @Test
    public void successAndEmptyResultsAreNotEnriched() throws JSONException {
        assertUnchanged(new JSONObject().put("errCode", 0).put("bindFailed", 0), Type.PING, HOST);
        assertUnchanged(new JSONObject().put("bindFailed", false).put("domain", JSONObject.NULL),
                Type.DNS, HOST);
        assertUnchanged(new JSONObject(), Type.MTR, HOST);
        NetworkDiagnosis.fillFailedTarget(null, Type.TCPPING, HOST);
    }

    @Test
    public void nonHttpTargetsWithUrlDelimitersOrNewlinesAreNotCopied() throws JSONException {
        String[] invalid = {"example.invalid/path", "demo@example.invalid", "example.invalid?x=1",
                "example.invalid#fragment", "example.invalid\nother"};
        for (String target : invalid) {
            assertUnchanged(new JSONObject().put("errCode", -1), Type.PING, target);
        }
    }

    @Test
    public void unavailableResourceFieldDoesNotDiscardOtherFields() {
        Resource resource = Resource.of("app.version", "1.0");
        NetworkDiagnosis.addResourceField(resource, "carrier", () -> { throw new SecurityException(); });
        NetworkDiagnosis.addResourceField(resource, "net.access", () -> "Unknown");
        assertEquals(2, resource.attributes.size());
        assertEquals("app.version", resource.attributes.get(0).key);
        assertEquals("net.access", resource.attributes.get(1).key);
    }

    @Test
    public void failedAndSuccessfulReportsKeepResourcesInSerializedLogNotInOrigin() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        PackageInfo pkg = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
        final LogItem[] captured = new LogItem[1];
        NetworkDiagnosis diagnosis = new NetworkDiagnosis() {
            @Override void trackDiagnosisLog(LogItem item) { captured[0] = item; }
        };
        diagnosis.initializeDefaultSpanProvider(context);
        for (int code : new int[]{-9004, -1, 0}) {
            captured[0] = null;
            JSONObject input = new JSONObject().put("errCode", code);
            final INetworkDiagnosis.Response[] response = new INetworkDiagnosis.Response[1];
            long start = TimeUtils.instance.now();
            diagnosis.report(value -> response[0] = value, input, null, Type.PING, HOST, "probe", start);

            assertNotNull(captured[0]);
            Logs.Log log = Logs.Log.parseFrom(captured[0].mContents.build().toByteArray());
            JSONObject fields = new JSONObject();
            for (Logs.Log.Content entry : log.getContentsList()) fields.put(entry.getKey(), entry.getValue());
            JSONObject resource = new JSONObject(fields.getString("resource"));
            assertEquals(Build.MODEL, resource.getString("device.model.identifier"));
            assertEquals(pkg.versionName, resource.getString("app.version"));
            assertEquals(String.valueOf(pkg.versionCode), resource.getString("app.versionCode"));
            assertTrue(resource.getString("device.id").length() > 0);
            assertEquals(Long.toString(start), fields.getString("start"));
            JSONObject attribute = new JSONObject(fields.getString("attribute"));
            JSONObject origin = new JSONObject(attribute.getString("net.origin"));
            assertEquals(code, origin.getInt("errCode"));
            assertEquals("probe", origin.getString("task_id"));
            if (code == 0) assertFalse(origin.has("host"));
            else assertEquals(HOST, origin.getString("host"));
            assertEquals(Type.PING, response[0].type);
            assertEquals(origin.toString(), response[0].content);
            assertFalse(origin.has("resource"));
        }
    }

    private static void assertUnchanged(JSONObject result, Type type, String target) throws JSONException {
        String before = result.toString();
        NetworkDiagnosis.fillFailedTarget(result, type, target);
        assertEquals(type.name(), before, result.toString());
    }
}
