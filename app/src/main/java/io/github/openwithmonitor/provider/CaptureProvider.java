package io.github.openwithmonitor.provider;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;

import io.github.openwithmonitor.R;
import io.github.openwithmonitor.store.CaptureDatabase;
import io.github.openwithmonitor.ui.MainActivity;

import org.json.JSONArray;
import org.json.JSONObject;

public final class CaptureProvider extends ContentProvider {
    public static final String METHOD_CAPTURE = "capture";
    public static final String METHOD_PING = "ping";
    public static final String METHOD_ERROR = "error";
    public static final String ACTION_CAPTURE = "io.github.openwithmonitor.CAPTURE";
    public static final String ACTION_PING = "io.github.openwithmonitor.PING";
    public static final String ACTION_ERROR = "io.github.openwithmonitor.ERROR";
    public static final String EXTRA_CAPTURE_PAYLOAD = "capture_payload";
    public static final String SETTINGS_NAME = "settings";
    public static final String KEY_STORE_RAW_URI = "store_raw_uri";
    public static final String KEY_MAXIMUM_ROWS = "maximum_rows";
    public static final String KEY_NOTIFICATIONS_ENABLED = "notifications_enabled";
    public static final String KEY_LAST_CAPTURE = "last_capture";
    public static final String KEY_LAST_SOURCE = "last_source";
    public static final String KEY_LAST_PING = "last_ping";
    public static final String KEY_LAST_PING_PACKAGE = "last_ping_package";
    public static final String KEY_LAST_PING_ACTIVITY = "last_ping_activity";
    public static final String KEY_LAST_PING_PROCESS = "last_ping_process";
    public static final String KEY_LAST_PING_PHASE = "last_ping_phase";
    public static final String KEY_HOOK_EVENTS = "hook_events";
    public static final String KEY_ENTRY_EVENTS = "entry_events";
    public static final String KEY_ACTIVITY_EVENTS = "activity_events";
    public static final String KEY_LAST_ENTRY = "last_entry";
    public static final String KEY_LAST_ENTRY_PACKAGE = "last_entry_package";
    public static final String KEY_LAST_ENTRY_PROCESS = "last_entry_process";
    public static final String KEY_LAST_ERROR = "last_error";
    public static final String KEY_LAST_ERROR_TIME = "last_error_time";
    public static final String KEY_LAST_CAPTURE_COUNT = "last_capture_count";
    public static final String KEY_DIAGNOSTIC_EVENTS = "diagnostic_events";
    public static final String KEY_DIAGNOSTIC_STARTED_AT = "diagnostic_started_at";
    public static final String EXTRA_SESSION_ID = "session_id";

    private static final String CHANNEL_ID = "capture_status";
    private static final int NOTIFICATION_ID = 24001;
    private CaptureDatabase database;

    @Override
    public boolean onCreate() {
        Context context = getContext();
        if (context == null) {
            return false;
        }
        database = new CaptureDatabase(context);
        createNotificationChannel(context);
        return true;
    }

    @Override
    public Bundle call(String method, String argument, Bundle extras) {
        if (!METHOD_CAPTURE.equals(method) && !METHOD_PING.equals(method)
                && !METHOD_ERROR.equals(method)) {
            throw new IllegalArgumentException("Unsupported provider method");
        }
        if (!isTrustedCaller()) {
            Bundle rejected = extras == null ? new Bundle() : new Bundle(extras);
            rejected.putString("error", "Provider 拒绝 UID " + Binder.getCallingUid());
            appendDiagnosticEvent(providerContext(), "provider_rejected", rejected);
            throw new SecurityException("Capture caller is not a system application");
        }
        if (extras == null) {
            throw new IllegalArgumentException("Missing capture payload");
        }

        Context context = providerContext();
        if (METHOD_PING.equals(method)) {
            recordPing(context, extras);
            return new Bundle();
        }
        if (METHOD_ERROR.equals(method)) {
            recordError(context, extras);
            return new Bundle();
        }
        long sessionId = recordPayload(context, database, extras);

        Bundle result = new Bundle();
        result.putLong(EXTRA_SESSION_ID, sessionId);
        return result;
    }

    public static long recordFromReceiver(Context context, Bundle extras) {
        CaptureDatabase receiverDatabase = new CaptureDatabase(context.getApplicationContext());
        try {
            return recordPayload(context.getApplicationContext(), receiverDatabase, extras);
        } finally {
            receiverDatabase.close();
        }
    }

    public static void pingFromReceiver(Context context, Bundle extras) {
        recordPing(context.getApplicationContext(), extras);
    }

    public static void errorFromReceiver(Context context, Bundle extras) {
        recordError(context.getApplicationContext(), extras);
    }

    public static void rejectedFromReceiver(Context context, int uid, String action) {
        Bundle payload = new Bundle();
        payload.putString("error", "Broadcast 拒绝 UID " + uid + "，action=" + action);
        appendDiagnosticEvent(context.getApplicationContext(), "broadcast_rejected", payload);
    }

    public static void resetDiagnostics(Context context) {
        context.getSharedPreferences(SETTINGS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_LAST_CAPTURE)
                .remove(KEY_LAST_SOURCE)
                .remove(KEY_LAST_CAPTURE_COUNT)
                .remove(KEY_LAST_PING)
                .remove(KEY_LAST_PING_PACKAGE)
                .remove(KEY_LAST_PING_ACTIVITY)
                .remove(KEY_LAST_PING_PROCESS)
                .remove(KEY_LAST_PING_PHASE)
                .remove(KEY_HOOK_EVENTS)
                .remove(KEY_ENTRY_EVENTS)
                .remove(KEY_ACTIVITY_EVENTS)
                .remove(KEY_LAST_ENTRY)
                .remove(KEY_LAST_ENTRY_PACKAGE)
                .remove(KEY_LAST_ENTRY_PROCESS)
                .remove(KEY_LAST_ERROR)
                .remove(KEY_LAST_ERROR_TIME)
                .putString(KEY_DIAGNOSTIC_EVENTS, "[]")
                .putLong(KEY_DIAGNOSTIC_STARTED_AT, System.currentTimeMillis())
                .apply();
    }

    private static long recordPayload(Context context, CaptureDatabase database, Bundle extras) {
        SharedPreferences preferences = context.getSharedPreferences(SETTINGS_NAME, Context.MODE_PRIVATE);
        Bundle sanitized = new Bundle(extras);
        if (!preferences.getBoolean(KEY_STORE_RAW_URI, false)) {
            sanitized.putString("intent_data", redactUri(extras.getString("intent_data")));
        }

        int maximumRows = preferences.getInt(KEY_MAXIMUM_ROWS, 200);
        long sessionId = database.insert(sanitized, maximumRows);
        long timestamp = sanitized.getLong("captured_at", System.currentTimeMillis());
        String source = sanitized.getString("source_package", "");
        preferences.edit()
                .putLong(KEY_LAST_CAPTURE, timestamp)
                .putString(KEY_LAST_SOURCE, source)
                .putInt(KEY_LAST_CAPTURE_COUNT, candidateCount(sanitized.getString("candidates_json")))
                .apply();

        int candidateCount = candidateCount(sanitized.getString("candidates_json"));
        sanitized.putInt("candidate_count", candidateCount);
        appendDiagnosticEvent(context, "capture", sanitized);
        if (preferences.getBoolean(KEY_NOTIFICATIONS_ENABLED, true)) {
            postNotification(context, sessionId, candidateCount);
        }
        return sessionId;
    }

    private static void recordPing(Context context, Bundle extras) {
        SharedPreferences preferences = context.getSharedPreferences(SETTINGS_NAME, Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        int events = preferences.getInt(KEY_HOOK_EVENTS, 0);
        String phase = extras.getString("phase", "unknown");
        SharedPreferences.Editor editor = preferences.edit()
                .putLong(KEY_LAST_PING, now)
                .putString(KEY_LAST_PING_PACKAGE, extras.getString("package", ""))
                .putString(KEY_LAST_PING_ACTIVITY, extras.getString("activity", ""))
                .putString(KEY_LAST_PING_PROCESS, extras.getString("process", ""))
                .putString(KEY_LAST_PING_PHASE, phase)
                .putInt(KEY_HOOK_EVENTS, events + 1)
                .putInt(KEY_ACTIVITY_EVENTS,
                        preferences.getInt(KEY_ACTIVITY_EVENTS, 0)
                                + ("process_attach".equals(phase) ? 0 : 1));
        if ("process_attach".equals(phase)) {
            editor.putInt(KEY_ENTRY_EVENTS, preferences.getInt(KEY_ENTRY_EVENTS, 0) + 1)
                    .putLong(KEY_LAST_ENTRY, now)
                    .putString(KEY_LAST_ENTRY_PACKAGE, extras.getString("package", ""))
                    .putString(KEY_LAST_ENTRY_PROCESS, extras.getString("process", ""));
        }
        editor.apply();
        appendDiagnosticEvent(context, "ping", extras);
    }

    private static void recordError(Context context, Bundle extras) {
        context.getSharedPreferences(SETTINGS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putLong(KEY_LAST_ERROR_TIME, System.currentTimeMillis())
                .putString(KEY_LAST_ERROR, extras.getString("error", "未知错误"))
                .apply();
        appendDiagnosticEvent(context, "error", extras);
    }

    private static synchronized void appendDiagnosticEvent(
            Context context, String type, Bundle extras) {
        SharedPreferences preferences = context.getSharedPreferences(
                SETTINGS_NAME, Context.MODE_PRIVATE);
        JSONArray events;
        try {
            events = new JSONArray(preferences.getString(KEY_DIAGNOSTIC_EVENTS, "[]"));
        } catch (Exception ignored) {
            events = new JSONArray();
        }
        while (events.length() >= 100) {
            events.remove(0);
        }
        JSONObject event = new JSONObject();
        try {
            event.put("time", System.currentTimeMillis());
            event.put("type", type);
            event.put("phase", extras == null ? "" : extras.getString("phase", ""));
            event.put("package", extras == null ? "" : extras.getString("package", ""));
            event.put("process", extras == null ? "" : extras.getString("process", ""));
            event.put("activity", extras == null ? "" : extras.getString("activity", ""));
            event.put("error", extras == null ? "" : extras.getString("error", ""));
            event.put("count", extras == null ? 0 : extras.getInt("candidate_count", 0));
            events.put(event);
        } catch (Exception ignored) {
        }
        preferences.edit().putString(KEY_DIAGNOSTIC_EVENTS, events.toString()).apply();
    }

    private boolean isTrustedCaller() {
        Context context = getContext();
        if (context == null) {
            return false;
        }
        return isTrustedUid(context, Binder.getCallingUid());
    }

    public static boolean isTrustedUid(Context context, int callingUid) {
        if (callingUid == Process.myUid()
                || callingUid == Process.SYSTEM_UID
                || callingUid == Process.ROOT_UID
                || callingUid == Process.SHELL_UID) {
            return true;
        }

        PackageManager packageManager = context.getPackageManager();
        String[] packages = packageManager.getPackagesForUid(callingUid);
        if (packages == null) {
            return false;
        }
        for (String packageName : packages) {
            if (isExpectedResolverPackage(packageName)) {
                return true;
            }
            try {
                ApplicationInfo info = packageManager.getApplicationInfo(packageName, 0);
                int trustedFlags = ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP;
                if ((info.flags & trustedFlags) != 0) {
                    return true;
                }
            } catch (PackageManager.NameNotFoundException ignored) {
            }
        }
        return false;
    }

    private static boolean isExpectedResolverPackage(String packageName) {
        return "android".equals(packageName)
                || "com.android.intentresolver".equals(packageName)
                || "com.android.packageinstaller".equals(packageName)
                || "com.google.android.permissioncontroller".equals(packageName)
                || "com.oplus.resolver".equals(packageName)
                || "com.oplus.intentresolver".equals(packageName)
                || "com.coloros.resolver".equals(packageName)
                || "com.coloros.intentresolver".equals(packageName);
    }

    private static String redactUri(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        try {
            Uri uri = Uri.parse(value);
            boolean hadQuery = uri.getEncodedQuery() != null;
            boolean hadFragment = uri.getEncodedFragment() != null;
            String redacted = uri.buildUpon().clearQuery().fragment(null).build().toString();
            if (hadQuery) {
                redacted += "?<参数已隐藏>";
            }
            if (hadFragment) {
                redacted += "#<片段已隐藏>";
            }
            return redacted;
        } catch (Exception ignored) {
            return "<无法解析，内容已隐藏>";
        }
    }

    private static int candidateCount(String json) {
        try {
            return new JSONArray(json == null ? "[]" : json).length();
        } catch (Exception ignored) {
            return 0;
        }
    }

    private static void createNotificationChannel(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, "捕获提示", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("发现新的“用其他应用打开”候选列表时显示安静通知");
        channel.enableVibration(false);
        channel.setSound(null, null);
        manager.createNotificationChannel(channel);
    }

    private static void postNotification(Context context, long sessionId, int count) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        Intent intent = new Intent(context, MainActivity.class)
                .putExtra(EXTRA_SESSION_ID, sessionId)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pendingIntent = PendingIntent.getActivity(
                context,
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        android.app.Notification notification = new android.app.Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("打开方式管理")
                .setContentText("发现 " + count + " 个候选 Activity，点按查看")
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setCategory(android.app.Notification.CATEGORY_STATUS)
                .build();
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager != null) {
            manager.notify(NOTIFICATION_ID, notification);
        }
    }

    private Context providerContext() {
        Context context = getContext();
        if (context == null) {
            throw new IllegalStateException("Provider has no context");
        }
        return context;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Use ContentProvider.call");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
