package com.tencentcloudapi.cls.android.producer;

import com.tencentcloudapi.cls.android.ClsConfigOptions;
import com.tencentcloudapi.cls.android.Credential;
import com.tencentcloudapi.cls.android.TrackLogEventCallBack;
import com.tencentcloudapi.cls.android.producer.common.Constants;
import com.tencentcloudapi.cls.android.producer.common.Logs;
import com.tencentcloudapi.cls.android.producer.util.LZ4Encoder;
import com.tencentcloudapi.cls.android.producer.util.QcloudClsSignature;

import org.junit.After;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;

import static org.junit.Assert.*;

public class EventMessagesStatusCodeTest {
    private final List<Integer> callbacks = new ArrayList<>();
    private final Logs.LogGroup.Builder group = Logs.LogGroup.newBuilder().addLogs(Logs.Log.newBuilder().setTime(1L));
    private final long serverTime = System.currentTimeMillis() / 1000 + 3600;
    private final Credential strong = new Credential("id", "secret");

    @After
    public void resetClock() {
        QcloudClsSignature.resetServerTimeOffset();
    }

    @Test
    public void transientErrorsKeepEvents() {
        assertFalse(EventMessages.isDeleteEventsByCode(403));
        assertFalse(EventMessages.isDeleteEventsByCode(408));
        assertFalse(EventMessages.isDeleteEventsByCode(429));
        assertFalse(EventMessages.isDeleteEventsByCode(500));
    }

    @Test
    public void clientErrorsIncluding401DeleteEvents() {
        assertTrue(EventMessages.isDeleteEventsByCode(400));
        assertTrue(EventMessages.isDeleteEventsByCode(401));
        assertTrue(EventMessages.isDeleteEventsByCode(404));
    }

    @Test
    public void concurrentCalibrationResignsIdenticalBodyAndReportsOnlySuccess() throws Exception {
        Attempt first = new Attempt(401, serverTime);
        // 请求已经签名，另一批请求却先收到了同一服务端时钟的 401 并校准了偏移。
        first.beforeResponse = () -> assertTrue(QcloudClsSignature.updateServerTimeOffset(serverTime));
        Attempt second = new Attempt(200, null);
        assertTrue(upload(strong, first, second));
        assertEquals(Collections.singletonList(TrackLogEventCallBack.SUCCESS), callbacks);
        String originalAuth = first.getRequestProperty(Constants.CONST_AUTHORIZATION);
        String retriedAuth = second.getRequestProperty(Constants.CONST_AUTHORIZATION);
        assertNotNull(originalAuth);
        assertNotNull(retriedAuth);
        assertNotEquals(originalAuth, retriedAuth);
        assertEquals(Constants.SDK_USER_AGENT, second.getRequestProperty("User-Agent"));
        assertArrayEquals(first.body.toByteArray(), second.body.toByteArray());
        byte[] rawGroup = Logs.LogGroupList.newBuilder().addLogGroupList(group).build().toByteArray();
        assertArrayEquals(rawGroup, LZ4Encoder.decompressFromLhLz4Chunk(first.body.toByteArray(), rawGroup.length));
        assertFalse(group.getContextFlow().isEmpty());
        assertEquals(1, group.getLogTagsCount());
    }

    @Test
    public void weak401WithServerTimeDoesNotCalibrateOrRetry() {
        assertTrue(upload(Credential.withUin("42"), new Attempt(401, serverTime)));
        assertEquals(0, QcloudClsSignature.getServerTimeOffsetMs());
        assertEquals(Collections.singletonList(TrackLogEventCallBack.FAIL), callbacks);
    }

    @Test
    public void ordinary401DoesNotUndoConcurrentCalibrationOrRetry() {
        Attempt first = new Attempt(401, serverTime - 3600);
        first.beforeResponse = () -> assertTrue(QcloudClsSignature.updateServerTimeOffset(serverTime));
        assertTrue(upload(strong, first));
        assertTrue(QcloudClsSignature.getServerTimeOffsetMs() > 3500000);
        assertEquals(Collections.singletonList(TrackLogEventCallBack.FAIL), callbacks);
    }

    @Test
    public void clockRetryStopsAfterSecondSkewAndRetainsBatch() {
        assertFalse(upload(strong, new Attempt(401, serverTime), new Attempt(401, serverTime + 3600)));
        assertEquals(Collections.singletonList(TrackLogEventCallBack.FAIL), callbacks);
    }

    private boolean upload(Credential credential, Attempt... attempts) {
        ClsConfigOptions config = new ClsConfigOptions("https://example.invalid", "topic", credential);
        config.addTag("test", "value");
        config.setCallback((status, message) -> callbacks.add(status));
        Iterator<Attempt> responses = Arrays.asList(attempts).iterator();
        boolean delete = EventMessages.uploadEvents("topic", group, "producer", config, path -> {
            assertTrue("unexpected HTTP attempt", responses.hasNext());
            assertTrue("no intermediate callback", callbacks.isEmpty());
            return responses.next();
        });
        assertFalse("not all expected HTTP attempts were made", responses.hasNext());
        return delete;
    }

    private static final class Attempt extends HttpURLConnection {
        final ByteArrayOutputStream body = new ByteArrayOutputStream();
        final Long serverTime;
        Runnable beforeResponse;

        Attempt(int code, Long serverTime) {
            super(null);
            responseCode = code;
            this.serverTime = serverTime;
        }

        @Override public void connect() { }
        @Override public void disconnect() { }
        @Override public boolean usingProxy() { return false; }
        @Override public OutputStream getOutputStream() { return body; }
        @Override public InputStream getInputStream() { return new ByteArrayInputStream(new byte[0]); }
        @Override public InputStream getErrorStream() { return null; }
        @Override public int getResponseCode() {
            if (beforeResponse != null) {
                beforeResponse.run();
            }
            return responseCode;
        }
        @Override public String getHeaderField(String name) {
            return serverTime != null && Constants.CONST_X_SLS_SERVER_TIME.equalsIgnoreCase(name)
                    ? serverTime.toString() : null;
        }
    }
}
