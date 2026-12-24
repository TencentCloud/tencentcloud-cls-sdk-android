package com.tencentcloudapi.cls;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.tencentcloudapi.cls.android.ClsConfigOptions;
import com.tencentcloudapi.cls.android.ClsDataAPI;
import com.tencentcloudapi.cls.android.Credential;
import com.tencentcloudapi.cls.android.producer.data.ClsProviderHelper;
import com.tencentcloudapi.cls.android.producer.data.adapter.DbAdapter;
import com.tencentcloudapi.cls.android.producer.data.adapter.DbParams;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * 验证缓存水位判定：Android 未开启 auto_vacuum，DELETE 不会缩小数据库文件，
 * 水位必须按有效页计算，否则文件涨到上限后新日志会被永久拒绝。
 */
@RunWith(AndroidJUnit4.class)
public class CacheWatermarkTest {
    private static final int MAX_CACHE = 16 * 1024 * 1024;

    @Test
    public void cacheOverflowKeepsNewEvents() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        // 模拟绝大多数 Android 设备：auto_vacuum 未开启，DELETE 不缩小文件
        File dbFile = context.getDatabasePath(DbParams.DATABASE_NAME);
        context.deleteDatabase(DbParams.DATABASE_NAME);
        android.database.sqlite.SQLiteDatabase tmp = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(dbFile, null);
        tmp.execSQL("PRAGMA auto_vacuum = 0");
        tmp.execSQL("VACUUM");
        tmp.close();

        ClsDataAPI.startWithConfigOptions(context, new ClsConfigOptions(
                "https://ap-guangzhou-open.cls.tencentcs.com", "test-topic",
                new Credential("AK", "SK")).enableLog(true)
                .setMaxCacheSize(MAX_CACHE));

        DbAdapter adapter = DbAdapter.getInstance(context);
        adapter.deleteAllEvents();

        // 大日志加速写满缓存，每条 100KB，约 170 条达到 16MB
        StringBuilder sb = new StringBuilder(100 * 1024);
        for (int i = 0; i < 100 * 1024; i++) {
            sb.append('a');
        }
        String event = sb.toString();

        Uri uri = Uri.parse("content://" + context.getPackageName() + ".ClsDataContentProvider/" + DbParams.TABLE_EVENTS);
        ContentResolver resolver = context.getContentResolver();
        // 必须走 SDK 正常写入路径 addLogEvent -> deleteDataLowMemory
        for (int i = 0; i < 400; i++) {
            adapter.addLogEvent(event);
            if (ClsProviderHelper.getInstance(context).getDatabaseUsedBytes() >= MAX_CACHE) {
                break;
            }
        }

        long fileLength = fileLength(dbFile);
        long usedBytes = ClsProviderHelper.getInstance(context).getDatabaseUsedBytes();
        int count = rowCount(resolver, uri);
        long freelist = queryPragma(context, "PRAGMA freelist_count");
        long mode = queryPragma(context, "PRAGMA auto_vacuum");
        android.util.Log.i("CacheWatermarkTest", "filled: file=" + fileLength + " used=" + usedBytes
                + " rows=" + count + " freelist=" + freelist + " auto_vacuum=" + mode);

        android.util.Log.i("CacheWatermarkTest", "filled: file=" + fileLength + " used=" + usedBytes
                + " rows=" + count + " freelist=" + freelist + " auto_vacuum=" + mode);

        // 复现前提：文件长度已达到上限，且未开启 auto_vacuum（DELETE 不缩小文件）
        assertTrue("file length should reach limit, was " + fileLength, fileLength >= MAX_CACHE);
        assertEquals("auto_vacuum should be off", 0, mode);
        assertTrue("filled rows, was " + count, count > 0);

        // 继续通过 SDK 写入 60 条，修复后应只淘汰最旧的 100 条，而不是把表删空
        int lastCode = 0;
        int written = 0;
        for (int i = 0; i < 60; i++) {
            lastCode = adapter.addLogEvent("new-event-" + i);
            written++;
        }
        android.util.Log.i("CacheWatermarkTest", "wrote " + written + " events, last addLogEvent=" + lastCode);

        int rowsAfter = rowCount(resolver, uri);
        long usedAfter = ClsProviderHelper.getInstance(context).getDatabaseUsedBytes();
        long fileAfter = fileLength(dbFile);
        long freelistAfter = queryPragma(context, "PRAGMA freelist_count");
        int newest = countNewest(resolver, uri, "new-event-");
        android.util.Log.i("CacheWatermarkTest", "after insert: file=" + fileAfter + " used=" + usedAfter
                + " rows=" + rowsAfter + " newest=" + newest + " freelist=" + freelistAfter);

        assertTrue("addLogEvent should not report out of memory, last=" + lastCode, lastCode > 0);
        assertTrue("live usage should drop below limit, was " + usedAfter, usedAfter < MAX_CACHE);
        assertTrue("newest events must be kept, rows=" + rowsAfter, rowsAfter >= 60);
        assertEquals(60, newest);
        assertTrue("file length must not shrink (premise), was " + fileAfter, fileAfter >= MAX_CACHE);
    }

    private long fileLength(File file) throws Exception {
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(file, "r")) {
            return raf.length();
        }
    }

    private int rowCount(ContentResolver resolver, Uri uri) {
        Cursor cursor = null;
        try {
            cursor = resolver.query(uri, new String[]{"_id"}, null, null, null);
            return cursor == null ? 0 : cursor.getCount();
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
    }

    private int countNewest(ContentResolver resolver, Uri uri, String prefix) {
        Cursor cursor = null;
        try {
            cursor = resolver.query(uri, new String[]{DbParams.KEY_DATA}, DbParams.KEY_DATA + " LIKE ?", new String[]{prefix + "%"}, null);
            return cursor == null ? 0 : cursor.getCount();
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
    }

    private long queryPragma(Context context, String sql) {
        android.database.sqlite.SQLiteDatabase db = android.database.sqlite.SQLiteDatabase.openDatabase(
                context.getDatabasePath(DbParams.DATABASE_NAME).getPath(), null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
        Cursor cursor = null;
        try {
            cursor = db.rawQuery(sql, null);
            return cursor != null && cursor.moveToFirst() ? cursor.getLong(0) : -1;
        } finally {
            if (cursor != null) {
                cursor.close();
            }
            db.close();
        }
    }
}
