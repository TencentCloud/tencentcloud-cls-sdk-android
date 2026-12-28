package com.tencentcloudapi.cls.android.producer.util;

import com.tencentcloudapi.cls.android.producer.common.Constants;

import org.junit.After;
import org.junit.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class QcloudClsSignatureTest {

    @After
    public void tearDown() {
        QcloudClsSignature.resetServerTimeOffset();
    }

    @Test
    public void updateOffset_acceptsSignificantSkewAndAppliesToSignatureTime() throws Exception {
        long localNowSec = System.currentTimeMillis() / 1000;
        long serverTimeSec = localNowSec + 3600; // 设备时钟慢 1 小时
        assertTrue(QcloudClsSignature.updateServerTimeOffset(serverTimeSec));
        assertTrue(Math.abs(QcloudClsSignature.getServerTimeOffsetMs() - 3600_000L) < 5000L);

        String signature = QcloudClsSignature.buildSignature("ak", "sk", "POST", "/structuredlog",
                new HashMap<>(), new HashMap<>(), 300000);
        String signTime = extractParam(signature, "q-sign-time");
        long start = Long.parseLong(signTime.split(";")[0]);
        long end = Long.parseLong(signTime.split(";")[1]);
        assertTrue("start should use calibrated server time, was " + start, Math.abs(start - (serverTimeSec - 60)) < 5);
        assertTrue("end should use calibrated server time, was " + end, Math.abs(end - (serverTimeSec + 300)) < 5);
    }

    @Test
    public void calibrationDuringSigningDoesNotChangeTheCapturedClock() throws Exception {
        long now = System.currentTimeMillis() / 1000;
        long server = now + 3600;
        Map<String, String> headers = new HashMap<String, String>() {
            @Override public Set<Map.Entry<String, String>> entrySet() {
                // 构造签名的过程中，另一个请求先收到了 401。
                QcloudClsSignature.updateServerTimeOffset(server);
                return super.entrySet();
            }
        };
        AuthUtils.RequestAuth auth = AuthUtils.applyRequestAuth("POST", "/structuredlog", new HashMap<>(),
                headers, "id", "key", "", "", 300000);
        String window = extractParam(headers.get(Constants.CONST_AUTHORIZATION), "q-sign-time");
        long start = Long.parseLong(window.split(";")[0]);
        assertTrue(Math.abs(start - (now - 60)) < 5);
        assertTrue(auth.shouldRetryUnauthorized(server));
    }

    @Test
    public void updateOffset_rejectsSmallOrInvalidValues() {
        long localNowSec = System.currentTimeMillis() / 1000;
        assertFalse(QcloudClsSignature.updateServerTimeOffset(localNowSec + 10)); // 偏移变化 10 秒，不足阈值
        assertEquals(0L, QcloudClsSignature.getServerTimeOffsetMs());

        assertFalse(QcloudClsSignature.updateServerTimeOffset(0));
        assertFalse(QcloudClsSignature.updateServerTimeOffset(-1));
        assertFalse(QcloudClsSignature.updateServerTimeOffset(Double.NaN));
        assertFalse(QcloudClsSignature.updateServerTimeOffset(Double.POSITIVE_INFINITY));
    }

    @Test
    public void updateOffset_ignoresSubsequentSmallChanges() {
        long localNowSec = System.currentTimeMillis() / 1000;
        long offset = 3600;
        assertTrue(QcloudClsSignature.updateServerTimeOffset(localNowSec + offset));

        // 第二次服务端时间只偏差 5 秒，不应重置已经校准的偏移
        long previous = QcloudClsSignature.getServerTimeOffsetMs();
        assertFalse(QcloudClsSignature.updateServerTimeOffset(localNowSec + offset + 5));
        assertEquals(previous, QcloudClsSignature.getServerTimeOffsetMs());
    }

    private String extractParam(String signature, String key) {
        for (String part : signature.split("&")) {
            if (part.startsWith(key + "=")) {
                return part.substring(key.length() + 1);
            }
        }
        return "";
    }
}
