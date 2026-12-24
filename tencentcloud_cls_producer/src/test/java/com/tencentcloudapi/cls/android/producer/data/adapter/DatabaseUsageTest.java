package com.tencentcloudapi.cls.android.producer.data.adapter;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class DatabaseUsageTest {

    @Test
    public void usedBytes_excludesFreelistPages() {
        assertEquals(4L * 4096L, DatabaseUsage.usedBytes(8015, 8011, 4096));
    }

    @Test
    public void usedBytes_fullDatabase() {
        assertEquals(8192L * 4096L, DatabaseUsage.usedBytes(8192, 0, 4096));
    }

    @Test
    public void usedBytes_handlesEmptyAndInvalidValues() {
        assertEquals(0L, DatabaseUsage.usedBytes(0, 0, 4096));
        assertEquals(0L, DatabaseUsage.usedBytes(-1, 0, 4096));
        assertEquals(0L, DatabaseUsage.usedBytes(10, 100, 4096));
        assertEquals(10L * 4096L, DatabaseUsage.usedBytes(10, -5, 4096));
        assertEquals(0L, DatabaseUsage.usedBytes(10, 0, 0));
        assertEquals(0L, DatabaseUsage.usedBytes(10, 0, -4096));
    }

    @Test
    public void usedBytes_clampsOverflow() {
        assertEquals(Long.MAX_VALUE, DatabaseUsage.usedBytes(Long.MAX_VALUE, 0, 4096));
    }
}
