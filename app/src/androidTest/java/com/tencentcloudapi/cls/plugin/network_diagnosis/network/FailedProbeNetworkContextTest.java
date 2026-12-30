package com.tencentcloudapi.cls.plugin.network_diagnosis.network;

import android.net.Network;
import android.os.Parcel;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

@RunWith(AndroidJUnit4.class)
public class FailedProbeNetworkContextTest {
    private static final String LOOPBACK = "127.0.0.1";

    @Test
    public void tcpRefusedAfterResolutionRetainsOnlyKnownFields() throws Exception {
        // A bound but non-listening loopback port refuses connections without a close/rebind race.
        try (Socket reserved = new Socket()) {
            reserved.bind(new InetSocketAddress(InetAddress.getByName(LOOPBACK), 0));
            TcpPingConfig config = new TcpPingConfig("tcp", LOOPBACK, reserved.getLocalPort(), 1, 1000, null);
            JSONObject info = new JSONObject().put("usedNet", "WIFI").put("dns", "192.0.2.53");
            JSONObject result = new DetectTcpPing().doDetectTcpPing("tcp", "WIFI", null, info, config);
            assertEquals(DetectTcpPing.NotReach, result.getInt("errCode"));
            assertEquals(LOOPBACK, result.getString("host_ip"));
            assertTrue(result.get("dnsTime") instanceof String);
            assertFalse(result.getString("dnsTime").isEmpty());
            assertEquals(reserved.getLocalPort(), result.getInt("port"));
            assertEquals("WIFI", result.getString("interface"));
            assertEquals(info.toString(), result.getJSONObject("netInfo").toString());
            assertFalse(result.has("latency"));
            assertFalse(result.has("responseNum"));
        }
    }

    @Test
    public void tcpResolutionFailureHasNoAddressOrTiming() throws Exception {
        // An overlong DNS label cannot be encoded in a DNS query; no working resolver is needed.
        String invalidHost = new String(new char[64]).replace('\0', 'a') + ".invalid";
        TcpPingConfig config = new TcpPingConfig("tcp", invalidHost, 8443, 1, 1000, null);
        JSONObject info = new JSONObject().put("usedNet", "VPN");
        JSONObject result = new DetectTcpPing().doDetectTcpPing("tcp", "VPN", null, info, config);
        assertEquals(DetectTcpPing.UnknownHost, result.getInt("errCode"));
        assertEquals(invalidHost, result.getString("domain"));
        assertEquals(8443, result.getInt("port"));
        assertEquals("VPN", result.getString("interface"));
        assertEquals(info.toString(), result.getJSONObject("netInfo").toString());
        assertFalse(result.has("host_ip"));
        assertFalse(result.has("dnsTime"));
        assertFalse(result.has("latency"));
        assertFalse(result.has("responseNum"));
    }

    @Test
    public void allCandidatesRejectedDoNotReportDefaultWifiAsSelected() throws Exception {
        // Supply handles only; capabilities are local fixtures. No real Network is used.
        Network[] candidates = {networkHandle(701), networkHandle(702)};
        assertNoNetwork(candidates, Channel.ConnectionType.CONNECTION_WIFI, "WIFI", "all network are invalid");
    }

    @Test
    public void noCandidatesReportNoneWithoutDnsOrGeo() throws Exception {
        assertNoNetwork(new Network[0], Channel.ConnectionType.CONNECTION_NONE, "NONE", "NONE valid Network");
    }

    private static Network networkHandle(int id) {
        Parcel parcel = Parcel.obtain();
        try {
            parcel.writeInt(id);
            parcel.setDataPosition(0);
            return Network.CREATOR.createFromParcel(parcel);
        } finally {
            parcel.recycle();
        }
    }

    private static void assertNoNetwork(Network[] candidates, Channel.ConnectionType defaultType,
                                        String expectedDefault, String expectedError) throws Exception {
        Channel.ConnectivityManagerDelegate cmd = new Channel.ConnectivityManagerDelegate(
                InstrumentationRegistry.getInstrumentation().getTargetContext()) {
            @Override Network[] getAllNetworks() { return candidates; }
            @Override boolean hasInternetCapability(Network network) { return false; }
            @Override JSONObject getNetInfo(Network network, long netId) { throw new AssertionError("unexpected Geo lookup"); }
            @Override String getDnsServers(Network network) { throw new AssertionError("unexpected DNS lookup"); }
        };
        BlockingQueue<JSONObject> results = new ArrayBlockingQueue<>(1);
        TcpPingConfig config = new TcpPingConfig("multi", LOOPBACK, 8443, 1, 1000, results::add);
        config.multiplePortsDetect = true;
        Diagnosis.detectOnAvailableNetworks((id, type, net, info, cfg, netId, name) -> fail("unexpected probe"),
                "multi", config, cmd, defaultType);
        JSONObject result = results.remove();
        assertEquals(-9004, result.getInt("errCode"));
        assertEquals(expectedError, result.getString("errMsg"));
        assertEquals(8443, result.getInt("port"));
        assertEquals("NONE", result.getString("interface"));
        JSONObject info = result.getJSONObject("netInfo");
        assertEquals(expectedDefault, info.getString("defaultNet"));
        assertEquals("NONE", info.getString("usedNet"));
        assertEquals(2, info.length());
        assertFalse(result.has("host_ip"));
        assertFalse(result.has("dnsTime"));
        assertFalse(result.has("latency"));
    }

    @Test
    public void asynchronousHttpFailuresUseTheSelectedNetwork() throws Exception {
        try (Socket reserved = new Socket()) {
            reserved.bind(new InetSocketAddress(InetAddress.getByName(LOOPBACK), 0));
            BlockingQueue<JSONObject> results = new ArrayBlockingQueue<>(2);
            HttpConfig config = new HttpConfig("http", "https://" + LOOPBACK + ":" + reserved.getLocalPort(),
                    result -> {
                        // The listener reuses its result object between connectFailed and callFailed.
                        try {
                            results.add(new JSONObject(result.toString()));
                        } catch (org.json.JSONException e) {
                            throw new AssertionError(e);
                        }
                    });
            JSONObject info = new JSONObject().put("defaultNet", "WIFI").put("usedNet", "VPN");
            new DetectHttpPing().doDetectHttpPing("http", "VPN", null, info, config);
            for (int code : new int[] {-10002, -10001}) {
                JSONObject result = results.poll(5, TimeUnit.SECONDS);
                assertNotNull("missing HTTP failure " + code, result);
                assertEquals(code, result.getInt("errCode"));
                assertEquals("VPN", result.getString("interface"));
                assertEquals(info.toString(), result.getJSONObject("netInfo").toString());
                assertFalse(result.has("httpCode"));
            }
        }
    }

    @Test
    public void unavailableNativeLibraryCompletesEachNativeProbeOnceWithAFailure() throws Exception {
        Diagnosis.NativeLibrary original = Diagnosis.nativeLibrary;
        // Simulate a missing ABI without touching the packaged library or starting a probe.
        Diagnosis.nativeLibrary = () -> { throw new UnsatisfiedLinkError("missing for test"); };
        try {
            BlockingQueue<JSONObject> results = new ArrayBlockingQueue<>(3);
            Diagnosis.statPingInner(new PingConfig("ping", "ping.example.invalid", 1, 1000, results::add));
            Diagnosis.statDnsInner(new DnsConfig("dns", null, "dns.example.invalid", "A", 1000, results::add, ""));
            MtrConfig mtr = new MtrConfig("mtr", "mtr.example.invalid", 3, 1, 1, 1000, results::add, "");
            assertEquals("all", mtr.protocol); // Both protocols would otherwise run: still one failure.
            Diagnosis.startMtrInner(mtr);

            assertNativeFailure(results.remove(), "host", "ping.example.invalid");
            assertNativeFailure(results.remove(), "domain", "dns.example.invalid");
            assertNativeFailure(results.remove(), "host", "mtr.example.invalid");
            assertTrue(results.isEmpty());
        } finally {
            Diagnosis.nativeLibrary = original;
        }
        original.load(); // The production loader still finds the packaged library.
    }

    private static void assertNativeFailure(JSONObject result, String targetField, String target) throws Exception {
        assertEquals(Diagnosis.NATIVE_LIBRARY_UNAVAILABLE, result.getInt("errCode"));
        assertEquals(target, result.getString(targetField));
        assertFalse(result.getString("errMsg").isEmpty());
        assertEquals(3, result.length());
    }
}
