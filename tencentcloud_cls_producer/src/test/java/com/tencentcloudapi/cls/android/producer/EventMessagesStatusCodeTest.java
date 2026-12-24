package com.tencentcloudapi.cls.android.producer;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class EventMessagesStatusCodeTest {

    @Test
    public void unauthorizedKeepsEventsForClockCalibration() {
        assertFalse(EventMessages.isDeleteEventsByCode(401));
        assertFalse(EventMessages.isDeleteEventsByCode(403));
        assertFalse(EventMessages.isDeleteEventsByCode(408));
        assertFalse(EventMessages.isDeleteEventsByCode(429));
        assertFalse(EventMessages.isDeleteEventsByCode(500));
    }

    @Test
    public void clientErrorsDeleteEvents() {
        assertTrue(EventMessages.isDeleteEventsByCode(400));
        assertTrue(EventMessages.isDeleteEventsByCode(404));
    }
}
