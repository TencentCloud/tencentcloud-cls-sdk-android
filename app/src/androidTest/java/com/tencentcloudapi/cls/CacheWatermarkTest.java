package com.tencentcloudapi.cls;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.database.DatabaseErrorHandler;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteConstraintException;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteFullException;
import android.net.Uri;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;

import com.tencentcloudapi.cls.android.producer.data.ClsDataContentProvider;
import com.tencentcloudapi.cls.android.producer.data.ClsDataDBHelper;
import com.tencentcloudapi.cls.android.producer.data.adapter.DbAdapter;
import com.tencentcloudapi.cls.android.producer.data.adapter.DbParams;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

@RunWith(AndroidJUnit4.class)
public class CacheWatermarkTest {
    private static final long LIMIT = 16 * 1024 * 1024;
    private File dbFile;
    private ClsDataDBHelper observer;
    private SQLiteDatabase db;
    private ClsDataContentProvider provider;
    private Uri uri;

    @Before
    public void setUp() {
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String name = "cache-watermark-" + UUID.randomUUID();
        dbFile = target.getDatabasePath(name);
        // Redirect both SQLiteOpenHelper paths (pre/post API 28). Never start the SDK uploader
        // or open/unlink the target application's event database.
        Context isolated = new ContextWrapper(target) {
            @Override public File getDatabasePath(String ignored) {
                return dbFile;
            }
            @Override public SQLiteDatabase openOrCreateDatabase(String ignored, int mode,
                    SQLiteDatabase.CursorFactory factory, DatabaseErrorHandler errorHandler) {
                return target.openOrCreateDatabase(name, mode, factory, errorHandler);
            }
            @Override public SQLiteDatabase openOrCreateDatabase(String ignored, int mode,
                    SQLiteDatabase.CursorFactory factory) {
                return target.openOrCreateDatabase(name, mode, factory);
            }
        };
        observer = new ClsDataDBHelper(isolated);
        db = observer.getWritableDatabase();
        db.execSQL("PRAGMA auto_vacuum = NONE");
        db.execSQL("VACUUM");
        assertEquals(0, scalar("PRAGMA auto_vacuum"));

        provider = new ClsDataContentProvider();
        ProviderInfo info = new ProviderInfo();
        info.authority = target.getPackageName() + ".ClsDataContentProvider";
        provider.attachInfo(isolated, info);
        uri = Uri.parse("content://" + info.authority + "/" + DbParams.TABLE_EVENTS).buildUpon()
                .appendQueryParameter(DbParams.PARAM_MAX_CACHE_BYTES, Long.toString(LIMIT)).build();
    }

    @After
    public void tearDown() {
        try {
            if (provider != null) provider.shutdown();
        } finally {
            try {
                if (observer != null) observer.close();
            } finally {
                if (dbFile != null && dbFile.exists()) {
                    assertTrue("Failed to remove isolated database", SQLiteDatabase.deleteDatabase(dbFile));
                }
            }
        }
    }

    @Test
    public void concurrentInsertsEvictOnlyOneOldestBatchIncludingOversizeRow() throws Exception {
        List<Long> original = fillCache();
        long lastOld = original.get(original.size() - 1);
        // The 4 MiB row has the smallest timestamp, followed by the last 99 seeded IDs.
        List<Long> expected = new ArrayList<>(original.subList(1, original.size() - 99));
        ExecutorService writers = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Long>> results = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                final String marker = "new-" + i;
                results.add(writers.submit(() -> {
                    ready.countDown();
                    assertTrue(start.await(10, TimeUnit.SECONDS));
                    Uri inserted = provider.insert(uri, event(marker));
                    assertNotNull(inserted);
                    return ContentUris.parseId(inserted);
                }));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            for (int i = 0; i < results.size(); i++) {
                long id = results.get(i).get(10, TimeUnit.SECONDS);
                assertTrue(id > lastOld);
                assertEquals("new-" + i, DatabaseUtils.stringForQuery(db,
                        "SELECT data FROM events WHERE _id = ?", new String[]{Long.toString(id)}));
            }
        } finally {
            start.countDown();
            writers.shutdownNow();
            assertTrue(writers.awaitTermination(10, TimeUnit.SECONDS));
        }
        expected.add(lastOld + 1);
        expected.add(lastOld + 2);
        assertEquals(expected, ids());
        assertTrue(liveBytes() < LIMIT);
        assertTrue(scalar("PRAGMA freelist_count") > 0);
        assertTrue("File remains full even though pages are reusable", dbFile.length() >= LIMIT);
    }

    @Test
    public void failedWriteRollsBackEviction() {
        List<Long> original = fillCache();
        ContentValues invalid = event("invalid");
        invalid.putNull(DbParams.KEY_DATA);
        try {
            provider.insert(uri, invalid);
            fail("Invalid event must not be acknowledged");
        } catch (SQLiteConstraintException expected) {
            assertEquals(original, ids());
        }
        assertEquals(0, provider.bulkInsert(uri, new ContentValues[]{event("new"), invalid}));
        assertEquals(original, ids());
    }

    @Test
    @SdkSuppress(minSdkVersion = 29) // ContentResolver.wrap(provider)
    public void standaloneAdapterUsesDefaultLimitAndPropagatesInsertFailures() throws Exception {
        ContentResolver resolver = ContentResolver.wrap(provider);
        Context context = new ContextWrapper(provider.getContext()) {
            @Override public Context getApplicationContext() { return this; } // no configured SDK
            @Override public ContentResolver getContentResolver() { return resolver; }
        };
        // Don't replace or initialize the application's singleton adapter/resolver.
        java.lang.reflect.Constructor<DbAdapter> ctor = DbAdapter.class.getDeclaredConstructor(Context.class);
        ctor.setAccessible(true);
        DbAdapter adapter = ctor.newInstance(context);
        List<Long> original = fillCache();
        assertTrue(liveBytes() < DbParams.DEFAULT_MAX_CACHE_BYTES);
        assertEquals(original.size() + 1, adapter.addLogEvent("first"));
        List<Long> expected = new ArrayList<>(original);
        expected.add(original.get(original.size() - 1) + 1);
        assertEquals(expected, ids());
        assertEquals(DbParams.DB_UPDATE_ERROR, adapter.addLogEvent(null));
        assertEquals(expected, ids());

        db.execSQL("INSERT INTO events(data, created_at) VALUES(zeroblob(16777216), 1)");
        assertTrue(liveBytes() >= DbParams.DEFAULT_MAX_CACHE_BYTES);
        // Simulate SQLite making no deletion progress at a full watermark.
        db.execSQL("CREATE TRIGGER keep_events BEFORE DELETE ON events BEGIN SELECT RAISE(IGNORE); END");
        List<Long> full = ids();
        assertEquals(DbParams.DB_OUT_OF_MEMORY_ERROR, adapter.addLogEvent("blocked"));
        assertEquals(full, ids());
    }

    @Test
    public void cacheWithNothingReclaimableDoesNotAdmitNewEvent() {
        Uri full = uri.buildUpon().clearQuery().appendQueryParameter(DbParams.PARAM_MAX_CACHE_BYTES, "1").build();
        try {
            provider.insert(full, event("new"));
            fail("Unreclaimable watermark must reject the insert");
        } catch (SQLiteFullException expected) {
            assertTrue(ids().isEmpty());
        }
    }

    private List<Long> fillCache() {
        // Seed a row larger than a typical CursorWindow without relying on Binder's transaction
        // size. Mix instant/normal rows; timestamps run backwards to distinguish _id ordering.
        db.beginTransaction();
        try {
            db.execSQL("INSERT INTO events(data, created_at, is_instant_event) VALUES(zeroblob(4194304), -1000, 1)");
            for (int i = 1; i <= 400 && liveBytes() < LIMIT; i++) {
                db.execSQL("INSERT INTO events(data, created_at, is_instant_event) VALUES(zeroblob(65536), ?, ?)",
                        new Object[]{-i, i % 2});
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        // Make the physical-file premise independent of the device's default WAL mode.
        scalar("PRAGMA wal_checkpoint(TRUNCATE)");
        assertTrue("Live pages did not reach limit", liveBytes() >= LIMIT);
        assertTrue("Physical file did not reach limit", dbFile.length() >= LIMIT);
        List<Long> original = ids();
        assertTrue("Must have a surviving old tail", original.size() > 100);
        return original;
    }

    private long liveBytes() {
        return (scalar("PRAGMA page_count") - scalar("PRAGMA freelist_count")) * scalar("PRAGMA page_size");
    }

    private long scalar(String sql) {
        return DatabaseUtils.longForQuery(db, sql, null);
    }

    private List<Long> ids() {
        List<Long> result = new ArrayList<>();
        try (Cursor cursor = db.rawQuery("SELECT _id FROM events ORDER BY _id", null)) {
            while (cursor.moveToNext()) result.add(cursor.getLong(0));
        }
        return result;
    }

    private static ContentValues event(String data) {
        ContentValues values = new ContentValues();
        values.put(DbParams.KEY_DATA, data);
        values.put(DbParams.KEY_CREATED_AT, 0);
        return values;
    }
}
