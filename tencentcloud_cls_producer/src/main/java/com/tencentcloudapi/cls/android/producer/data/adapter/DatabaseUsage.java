package com.tencentcloudapi.cls.android.producer.data.adapter;

/**
 * 数据库占用空间计算。
 * <p>
 * Android 默认未开启 auto_vacuum，DELETE 只会把页放入 freelist 而不会缩小数据库文件，
 * 因此缓存水位不能用数据库文件长度衡量，而应按实际存放数据的页数计算。
 */
public final class DatabaseUsage {

    private DatabaseUsage() {
    }

    /**
     * 计算数据库实际占用（已分配页数减去 freelist 页数）的字节数。
     *
     * @param pageCount      PRAGMA page_count
     * @param freelistCount  PRAGMA freelist_count
     * @param pageSize       PRAGMA page_size
     * @return 占用字节数，溢出时返回 Long.MAX_VALUE
     * @throws IllegalArgumentException 页统计不可用或不一致时，不将其当作空数据库
     */
    public static long usedBytes(long pageCount, long freelistCount, long pageSize) {
        if (pageCount <= 0 || pageSize <= 0 || freelistCount < 0 || freelistCount >= pageCount) {
            throw new IllegalArgumentException("Invalid SQLite page statistics");
        }
        long usedPages = pageCount - freelistCount;
        if (usedPages > Long.MAX_VALUE / pageSize) {
            return Long.MAX_VALUE;
        }
        return usedPages * pageSize;
    }
}
