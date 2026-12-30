package com.tencentcloudapi.cls.android.producer.data.adapter;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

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
    public void usedBytes_rejectsMissingOrInconsistentStatistics() {
        long[][] invalid = {{0, 0, 4096}, {-1, 0, 4096}, {10, 10, 4096}, {10, 100, 4096},
                {10, -5, 4096}, {10, 0, 0}, {10, 0, -4096}};
        for (long[] stats : invalid) {
            assertThrows(IllegalArgumentException.class,
                    () -> DatabaseUsage.usedBytes(stats[0], stats[1], stats[2]));
        }
    }

    @Test
    public void usedBytes_clampsOverflow() {
        assertEquals(Long.MAX_VALUE, DatabaseUsage.usedBytes(Long.MAX_VALUE, 0, 4096));
    }
}
