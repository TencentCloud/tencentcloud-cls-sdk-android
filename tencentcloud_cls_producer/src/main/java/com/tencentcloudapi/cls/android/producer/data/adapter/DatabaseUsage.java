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
     * @return 占用字节数，非法输入返回 0，溢出时返回 Long.MAX_VALUE
     */
    public static long usedBytes(long pageCount, long freelistCount, long pageSize) {
        if (pageCount <= 0 || pageSize <= 0) {
            return 0;
        }
        long usedPages = pageCount - Math.max(0, freelistCount);
        if (usedPages <= 0) {
            return 0;
        }
        if (usedPages > Long.MAX_VALUE / pageSize) {
            return Long.MAX_VALUE;
        }
        return usedPages * pageSize;
    }
}
