package com.tencentcloudapi.cls.android.producer.common;

import com.tencentcloudapi.cls.android.producer.AsyncProducerConfig;
import com.tencentcloudapi.cls.android.producer.Result;
import com.tencentcloudapi.cls.android.producer.http.comm.RequestMessage;
import com.tencentcloudapi.cls.android.producer.response.PutLogsResponse;
import com.tencentcloudapi.cls.android.producer.util.QcloudClsSignature;

import org.junit.After;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class SendProducerBatchTaskTest {
    private final ProducerBatch batch = new ProducerBatch("topic", "package", 1024, 10, 3, System.currentTimeMillis());
    private final RetryQueue retries = new RetryQueue();
    private final BlockingQueue<ProducerBatch> successes = new LinkedBlockingQueue<>();
    private final BlockingQueue<ProducerBatch> failures = new LinkedBlockingQueue<>();
    private final List<RequestMessage> requests = new ArrayList<>();
    private final List<Result> results = new ArrayList<>();
    private final long serverTime = System.currentTimeMillis() / 1000 + 3600;

    @After
    public void resetClock() {
        QcloudClsSignature.resetServerTimeOffset();
    }

    @Test
    public void alreadyCalibratedInFlightBatchUsesRetryQueueAndResigns() {
        SendProducerBatchTask task = task(strongConfig(), serverTime, true);
        task.run();
        assertTrue(failures.isEmpty());
        assertTrue(successes.isEmpty());
        batch.setNextRetryMs(0);
        assertEquals(Collections.singletonList(batch), retries.expiredBatches(0));
        task.run();
        assertSame(batch, successes.poll());
        batch.fireCallbacksAndSetFutures();
        assertEquals(1, results.size());
        assertTrue(results.get(0).isSuccessful());
        assertEquals(ErrorCodes.SIGNATURE_CLOCK_SKEW, results.get(0).getReservedAttempts().get(0).getErrorCode());
        assertEquals(2, requests.size());
        String original = requests.get(0).getHeaders().get(Constants.CONST_AUTHORIZATION);
        String retried = requests.get(1).getHeaders().get(Constants.CONST_AUTHORIZATION);
        assertNotNull(original);
        assertNotNull(retried);
        assertNotEquals(original, retried);
        assertEquals(Constants.SDK_USER_AGENT, requests.get(1).getHeaders().get("User-Agent"));
    }

    @Test
    public void ordinary401IsNotRetriedOrCalibrated() {
        task(strongConfig(), serverTime - 3600, false).run();
        assertFinalUnauthorized(ErrorCodes.UNAUTHORIZED_ERROR);
    }

    @Test
    public void weak401WithLargeSkewIsNotRetriedOrCalibrated() {
        task(AsyncProducerConfig.withUin(null, "example.invalid", "42", ""), serverTime, false).run();
        assertFinalUnauthorized(ErrorCodes.WEAK_AUTH_UNAUTHORIZED);
    }

    private void assertFinalUnauthorized(String expectedError) {
        assertEquals(1, requests.size());
        assertEquals(0, QcloudClsSignature.getServerTimeOffsetMs());
        retries.close();
        assertTrue(retries.remainingBatches().isEmpty());
        assertSame(batch, failures.poll());
        batch.fireCallbacksAndSetFutures();
        assertEquals(1, results.size());
        assertEquals(expectedError, results.get(0).getErrorCode());
    }

    private AsyncProducerConfig strongConfig() {
        return new AsyncProducerConfig(null, "example.invalid", "id", "secret", "", "");
    }

    private SendProducerBatchTask task(AsyncProducerConfig config, long responseTime, boolean anotherCalibrated) {
        batch.tryAppend(new LogItem(1), 1, results::add);
        return new SendProducerBatchTask(batch, config, retries, successes, failures, new AtomicInteger(1)) {
            @Override PutLogsResponse post(RequestMessage request) {
                requests.add(request);
                PutLogsResponse response = new PutLogsResponse(Collections.singletonMap("X-Cls-Server-Time",
                        Collections.singletonList(Long.toString(responseTime))));
                if (requests.size() == 1) {
                    if (anotherCalibrated) {
                        QcloudClsSignature.updateServerTimeOffset(responseTime);
                    }
                    response.SetHttpStatusCode(401);
                } else {
                    response.SetHttpStatusCode(200);
                }
                return response;
            }
        };
    }
}
