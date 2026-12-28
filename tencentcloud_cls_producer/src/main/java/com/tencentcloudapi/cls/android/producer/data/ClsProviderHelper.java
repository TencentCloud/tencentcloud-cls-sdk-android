package com.tencentcloudapi.cls.android.producer.data;

import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.UriMatcher;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteFullException;
import android.net.Uri;

import com.tencentcloudapi.cls.android.producer.data.adapter.DatabaseUsage;
import com.tencentcloudapi.cls.android.producer.data.adapter.DbParams;

public class ClsProviderHelper {
    private static final String OLDEST_EVENTS = "_id IN (SELECT _id FROM " + DbParams.TABLE_EVENTS
            + " ORDER BY " + DbParams.KEY_CREATED_AT + " ASC, _id ASC LIMIT 100)";
    private static ClsProviderHelper INSTANCE;
    private final ClsDataDBHelper mDbHelper;

    ClsProviderHelper(Context context) {
        mDbHelper = new ClsDataDBHelper(context);
    }

    public static synchronized ClsProviderHelper getInstance(Context context) {
        if (INSTANCE == null) {
            INSTANCE = new ClsProviderHelper(context.getApplicationContext());
        }
        return INSTANCE;
    }

    public void appendUri(UriMatcher uriMatcher, String authority) {
        uriMatcher.addURI(authority, DbParams.TABLE_EVENTS, URI_CODE.EVENTS);
    }

    public Uri insertEvent(Uri uri, ContentValues values) {
        long limit = cacheLimit(uri);
        SQLiteDatabase db = mDbHelper.getWritableDatabase();
        db.beginTransaction();
        try {
            long id = insertEvent(db, values, limit, db.getPageSize());
            db.setTransactionSuccessful();
            return ContentUris.withAppendedId(uri, id);
        } finally {
            db.endTransaction();
        }
    }

    public int bulkInsert(Uri uri, ContentValues[] values) {
        long limit = cacheLimit(uri);
        SQLiteDatabase db = mDbHelper.getWritableDatabase();
        db.beginTransaction();
        try {
            long pageSize = db.getPageSize();
            for (ContentValues event : values) {
                insertEvent(db, event, limit, pageSize);
            }
            db.setTransactionSuccessful();
            return values.length;
        } finally {
            db.endTransaction();
        }
    }

    private static long cacheLimit(Uri uri) {
        String parameter = uri.getQueryParameter(DbParams.PARAM_MAX_CACHE_BYTES);
        long limit = parameter == null ? DbParams.DEFAULT_MAX_CACHE_BYTES : Long.parseLong(parameter);
        if (limit <= 0) {
            throw new IllegalArgumentException("Cache limit must be positive");
        }
        return limit;
    }

    // All callers hold the SQLite write transaction: no other writer can prune against this snapshot.
    private static long insertEvent(SQLiteDatabase db, ContentValues values, long limit, long pageSize) {
        while (usedBytes(db, pageSize) >= limit) {
            // SQLite reads only row IDs; even an event too large for CursorWindow can be evicted.
            if (db.delete(DbParams.TABLE_EVENTS, OLDEST_EVENTS, null) == 0) {
                throw new SQLiteFullException("Cannot reclaim enough event cache space");
            }
        }
        long id = db.insertOrThrow(DbParams.TABLE_EVENTS, null, values);
        if (id == -1) {
            throw new SQLiteException("Event was not inserted");
        }
        return id;
    }

    private static long usedBytes(SQLiteDatabase db, long pageSize) {
        return DatabaseUsage.usedBytes(DatabaseUtils.longForQuery(db, "PRAGMA page_count", null),
                DatabaseUtils.longForQuery(db, "PRAGMA freelist_count", null), pageSize);
    }

    /** Returns live page usage; unavailable or inconsistent measurements are errors, not zero usage. */
    public long getDatabaseUsedBytes() {
        SQLiteDatabase db = mDbHelper.getWritableDatabase();
        db.beginTransaction();
        try {
            long usage = usedBytes(db, db.getPageSize());
            db.setTransactionSuccessful();
            return usage;
        } finally {
            db.endTransaction();
        }
    }

    public int deleteEvents(String selection, String[] selectionArgs) {
        return mDbHelper.getWritableDatabase().delete(DbParams.TABLE_EVENTS, selection, selectionArgs);
    }

    public Cursor queryByTable(String tableName, String[] projection, String selection, String[]
            selectionArgs, String sortOrder) {
        return mDbHelper.getReadableDatabase().query(tableName, projection, selection, selectionArgs,
                null, null, sortOrder);
    }

    void close() {
        mDbHelper.close();
    }

    public interface URI_CODE {
        int EVENTS = 1;
    }
}
