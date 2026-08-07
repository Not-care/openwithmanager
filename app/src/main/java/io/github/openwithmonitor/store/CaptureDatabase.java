package io.github.openwithmonitor.store;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.os.Bundle;

import io.github.openwithmonitor.model.CandidateActivity;
import io.github.openwithmonitor.model.CaptureSession;
import io.github.openwithmonitor.model.OpenWithScenario;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

public final class CaptureDatabase extends SQLiteOpenHelper {
    private static final String DATABASE_NAME = "captures.db";
    private static final int DATABASE_VERSION = 2;
    private static final String TABLE = "captures";

    public CaptureDatabase(Context context) {
        super(context, DATABASE_NAME, null, DATABASE_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE " + TABLE + " ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "captured_at INTEGER NOT NULL,"
                + "capture_group TEXT NOT NULL,"
                + "source_package TEXT NOT NULL,"
                + "source_activity TEXT NOT NULL,"
                + "intent_action TEXT NOT NULL,"
                + "intent_data TEXT NOT NULL,"
                + "mime_type TEXT NOT NULL,"
                + "categories TEXT NOT NULL,"
                + "intent_flags INTEGER NOT NULL,"
                + "hook_strategy TEXT NOT NULL,"
                + "diagnostic TEXT NOT NULL,"
                + "candidates_json TEXT NOT NULL"
                + ")");
        db.execSQL("CREATE INDEX captures_time_idx ON " + TABLE + "(captured_at DESC)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE " + TABLE
                    + " ADD COLUMN capture_group TEXT NOT NULL DEFAULT 'other'");
            db.execSQL("UPDATE " + TABLE + " SET capture_group = 'install'"
                    + " WHERE mime_type LIKE '%android.package-archive%'");
            db.execSQL("UPDATE " + TABLE + " SET capture_group = 'share'"
                    + " WHERE intent_action IN ('android.intent.action.SEND',"
                    + " 'android.intent.action.SEND_MULTIPLE')");
            db.execSQL("UPDATE " + TABLE + " SET capture_group = 'image'"
                    + " WHERE mime_type LIKE 'image/%'");
            db.execSQL("UPDATE " + TABLE + " SET capture_group = 'video'"
                    + " WHERE mime_type LIKE 'video/%'");
            db.execSQL("UPDATE " + TABLE + " SET capture_group = 'audio'"
                    + " WHERE mime_type LIKE 'audio/%'");
            db.execSQL("UPDATE " + TABLE + " SET capture_group = 'pdf'"
                    + " WHERE mime_type LIKE '%pdf%'");
        }
    }

    public synchronized long insert(Bundle values, int maximumRows) {
        ContentValues row = new ContentValues();
        row.put("captured_at", values.getLong("captured_at", System.currentTimeMillis()));
        String captureGroup = safe(values.getString("capture_group"));
        row.put("capture_group", captureGroup.isEmpty() ? OpenWithScenario.OTHER : captureGroup);
        row.put("source_package", safe(values.getString("source_package")));
        row.put("source_activity", safe(values.getString("source_activity")));
        row.put("intent_action", safe(values.getString("intent_action")));
        row.put("intent_data", safe(values.getString("intent_data")));
        row.put("mime_type", safe(values.getString("mime_type")));
        row.put("categories", safe(values.getString("categories")));
        row.put("intent_flags", values.getInt("intent_flags"));
        row.put("hook_strategy", safe(values.getString("hook_strategy")));
        row.put("diagnostic", safe(values.getString("diagnostic")));
        row.put("candidates_json", safeJson(values.getString("candidates_json")));

        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            long id = db.insertOrThrow(TABLE, null, row);
            db.execSQL("DELETE FROM " + TABLE + " WHERE id NOT IN (SELECT id FROM "
                    + TABLE + " ORDER BY captured_at DESC LIMIT ?)",
                    new Object[]{Math.max(20, maximumRows)});
            db.setTransactionSuccessful();
            return id;
        } finally {
            db.endTransaction();
        }
    }

    public synchronized List<CaptureSession> list(int limit) {
        ArrayList<CaptureSession> result = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().query(
                TABLE,
                null,
                null,
                null,
                null,
                null,
                "captured_at DESC",
                Integer.toString(Math.max(1, limit)))) {
            while (cursor.moveToNext()) {
                result.add(fromCursor(cursor));
            }
        }
        return result;
    }

    public synchronized CaptureSession get(long id) {
        try (Cursor cursor = getReadableDatabase().query(
                TABLE, null, "id = ?", new String[]{Long.toString(id)},
                null, null, null, "1")) {
            return cursor.moveToFirst() ? fromCursor(cursor) : null;
        }
    }

    public synchronized int count() {
        try (Cursor cursor = getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM " + TABLE, null)) {
            return cursor.moveToFirst() ? cursor.getInt(0) : 0;
        }
    }

    public synchronized void clear() {
        getWritableDatabase().delete(TABLE, null, null);
    }

    public synchronized boolean delete(long id) {
        return getWritableDatabase().delete(
                TABLE, "id = ?", new String[]{Long.toString(id)}) > 0;
    }

    public synchronized void clearGroup(String group) {
        ArrayList<Long> ids = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().query(
                TABLE, null, null, null, null, null, null)) {
            while (cursor.moveToNext()) {
                if (safe(group).equals(resolvedGroup(cursor))) {
                    ids.add(cursor.getLong(cursor.getColumnIndexOrThrow("id")));
                }
            }
        }
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (long id : ids) {
                db.delete(TABLE, "id = ?", new String[]{Long.toString(id)});
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private CaptureSession fromCursor(Cursor cursor) {
        List<CandidateActivity> candidates = parseCandidates(string(cursor, "candidates_json"));
        return new CaptureSession(
                cursor.getLong(cursor.getColumnIndexOrThrow("id")),
                cursor.getLong(cursor.getColumnIndexOrThrow("captured_at")),
                resolvedGroup(cursor),
                string(cursor, "source_package"),
                string(cursor, "source_activity"),
                string(cursor, "intent_action"),
                string(cursor, "intent_data"),
                string(cursor, "mime_type"),
                string(cursor, "categories"),
                cursor.getInt(cursor.getColumnIndexOrThrow("intent_flags")),
                string(cursor, "hook_strategy"),
                string(cursor, "diagnostic"),
                candidates);
    }

    private static String resolvedGroup(Cursor cursor) {
        String stored = string(cursor, "capture_group");
        if (!stored.isEmpty() && !OpenWithScenario.OTHER.equals(stored)) {
            return stored;
        }
        String action = string(cursor, "intent_action");
        String mime = string(cursor, "mime_type");
        String data = string(cursor, "intent_data");
        android.content.Intent synthetic = new android.content.Intent(action);
        synthetic.setType(mime);
        if (!data.isEmpty() && !data.startsWith("<")) {
            try {
                synthetic.setData(android.net.Uri.parse(data));
            } catch (RuntimeException ignored) {
            }
        }
        return OpenWithScenario.classify(synthetic);
    }

    private static List<CandidateActivity> parseCandidates(String json) {
        ArrayList<CandidateActivity> candidates = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(json);
            for (int i = 0; i < array.length(); i++) {
                JSONObject object = array.optJSONObject(i);
                if (object != null) {
                    candidates.add(CandidateActivity.fromJson(object));
                }
            }
        } catch (Exception ignored) {
        }
        return candidates;
    }

    private static String string(Cursor cursor, String column) {
        String value = cursor.getString(cursor.getColumnIndexOrThrow(column));
        return safe(value);
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    private static String safeJson(String value) {
        if (value == null || value.isEmpty()) {
            return "[]";
        }
        try {
            new JSONArray(value);
            return value;
        } catch (Exception ignored) {
            return "[]";
        }
    }
}
