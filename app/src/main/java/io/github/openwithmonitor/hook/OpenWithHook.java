package io.github.openwithmonitor.hook;

import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcelable;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

import io.github.openwithmonitor.BuildConfig;
import io.github.openwithmonitor.model.CandidateActivity;
import io.github.openwithmonitor.model.OpenWithScenario;
import io.github.openwithmonitor.provider.CaptureProvider;

import org.json.JSONArray;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class OpenWithHook implements IXposedHookLoadPackage {
    private static final String TAG = "OpenWithMonitor";
    private static final Uri CAPTURE_URI = Uri.parse("content://" + BuildConfig.CAPTURE_AUTHORITY);
    private static final long CAPTURE_DELAY_MS = 700L;
    private static final long DUPLICATE_WINDOW_MS = 2500L;
    private static final Map<String, Long> RECENT_CAPTURES = new LinkedHashMap<>();
    private static boolean processHooksInstalled;
    private static boolean diagnosticProviderFailureLogged;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam loadPackageParam) {
        String packageName = safe(loadPackageParam.packageName);
        if (BuildConfig.APPLICATION_ID.equals(packageName)) {
            return;
        }
        synchronized (OpenWithHook.class) {
            if (processHooksInstalled) {
                return;
            }
            processHooksInstalled = true;
        }
        XposedBridge.log(TAG + ": handleLoadPackage entered for " + packageName);

        try {
            XposedBridge.hookAllMethods(
                    Application.class,
                    "attach",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Context context = findContextArgument(param.args);
                            if (context != null) {
                                reportPing(context, packageName,
                                        "<Application.attach>", "process_attach");
                            }
                        }
                    });
            XposedBridge.hookAllMethods(
                    Instrumentation.class,
                    "callActivityOnCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Activity activity = findActivityArgument(param.args);
                            if (activity != null) {
                                reportPing(activity, packageName,
                                        activity.getClass().getName(), "activity_create");
                                if (isResolverActivity(activity, packageName)) {
                                    captureSafely(activity, packageName, true);
                                }
                            }
                        }
                    });
            XposedBridge.hookAllMethods(
                    Instrumentation.class,
                    "callActivityOnResume",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Activity activity = findActivityArgument(param.args);
                            if (activity != null) {
                                reportPing(activity, packageName,
                                        activity.getClass().getName(), "activity_resume");
                                if (isResolverActivity(activity, packageName)) {
                                    new Handler(Looper.getMainLooper()).postDelayed(
                                            () -> captureSafely(activity, packageName, false),
                                            CAPTURE_DELAY_MS);
                                }
                            }
                        }
                    });
            installKnownResolverHooks(loadPackageParam, packageName);
            XposedBridge.log(TAG + ": lifecycle hook installed in " + packageName);
        } catch (Throwable error) {
            XposedBridge.log(TAG + ": unable to install lifecycle hook in " + packageName
                    + ": " + error);
        }
    }

    /**
     * Some OEM resolver processes do not reach the framework Instrumentation callback in the
     * injected class loader. The concrete AOSP resolver classes provide a reliable fallback.
     */
    private static void installKnownResolverHooks(
            XC_LoadPackage.LoadPackageParam loadPackageParam,
            String packageName) {
        ArrayList<String> classNames = new ArrayList<>();
        if ("com.android.intentresolver".equals(packageName)) {
            classNames.add("com.android.intentresolver.ChooserActivityLauncher");
            classNames.add("com.android.intentresolver.ResolverActivity");
            classNames.add("com.android.intentresolver.ChooserActivity");
            classNames.add("com.android.internal.app.ResolverActivity");
            classNames.add("com.android.internal.app.ChooserActivity");
        } else if ("com.android.packageinstaller".equals(packageName)) {
            classNames.add("com.android.packageinstaller.permission.ui.ResolverActivity");
        } else if ("android".equals(packageName)) {
            classNames.add("com.android.internal.app.ResolverActivity");
            classNames.add("com.android.internal.app.ChooserActivity");
        }

        for (String className : classNames) {
            try {
                Class<?> resolverClass = XposedHelpers.findClass(
                        className, loadPackageParam.classLoader);
                XposedBridge.hookAllMethods(
                        resolverClass,
                        "onCreate",
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                if (param.thisObject instanceof Activity) {
                                    Activity activity = (Activity) param.thisObject;
                                    reportPing(activity, packageName,
                                            activity.getClass().getName(),
                                            "direct_onCreate:" + className);
                                    boolean launcher = className.endsWith("ActivityLauncher");
                                    if (launcher) {
                                        captureSafely(activity, packageName, true);
                                    } else {
                                        new Handler(Looper.getMainLooper()).postDelayed(
                                                () -> captureSafely(
                                                        activity, packageName, false),
                                                CAPTURE_DELAY_MS + 250L);
                                    }
                                }
                            }
                        });
                XposedBridge.log(TAG + ": concrete resolver hook installed in " + className);
            } catch (Throwable error) {
                XposedBridge.log(TAG + ": concrete resolver class unavailable " + className);
            }
        }
    }

    private static Activity findActivityArgument(Object[] arguments) {
        if (arguments == null) {
            return null;
        }
        for (Object argument : arguments) {
            if (argument instanceof Activity) {
                return (Activity) argument;
            }
        }
        return null;
    }

    private static Context findContextArgument(Object[] arguments) {
        if (arguments == null) {
            return null;
        }
        for (Object argument : arguments) {
            if (argument instanceof Context) {
                return (Context) argument;
            }
        }
        return null;
    }

    private static boolean isResolverActivity(Activity activity, String loadedPackage) {
        Intent launchIntent = activity.getIntent();
        if (launchIntent == null) {
            return false;
        }
        String className = activity.getClass().getName().toLowerCase(Locale.ROOT);
        String activityPackage = activity.getPackageName().toLowerCase(Locale.ROOT);
        String loaded = loadedPackage.toLowerCase(Locale.ROOT);
        boolean resolverIdentity = className.contains("resolver")
                || className.contains("chooser")
                || activityPackage.contains("intentresolver")
                || activityPackage.endsWith(".resolver")
                || loaded.contains("intentresolver")
                || loaded.endsWith(".resolver");
        return resolverIdentity || Intent.ACTION_CHOOSER.equals(launchIntent.getAction());
    }

    private static void captureSafely(
            Activity activity, String loadedPackage, boolean allowFinishing) {
        try {
            if (!allowFinishing && (activity.isFinishing() || activity.isDestroyed())) {
                return;
            }
            capture(activity, loadedPackage);
        } catch (Throwable error) {
            XposedBridge.log(TAG + ": capture failed in " + loadedPackage + ": " + error);
            reportError(activity, loadedPackage, error);
        }
    }

    private static void reportPing(
            Context context, String loadedPackage, String activityName, String phase) {
        Bundle payload = new Bundle();
        payload.putString("package", loadedPackage);
        payload.putString("activity", activityName);
        payload.putString("process", currentProcessName(context));
        payload.putString("phase", phase);
        deliverDiagnostic(context, CaptureProvider.METHOD_PING,
                CaptureProvider.ACTION_PING, payload);
    }

    private static String currentProcessName(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            String processName = Application.getProcessName();
            if (processName != null && !processName.isEmpty()) {
                return processName;
            }
        }
        return safe(context.getApplicationInfo().processName);
    }

    private static void reportError(Activity activity, String loadedPackage, Throwable error) {
        Bundle payload = new Bundle();
        payload.putString("package", loadedPackage);
        payload.putString("activity", activity.getClass().getName());
        payload.putString("error", error.getClass().getName() + ": " + safe(error.getMessage()));
        deliverDiagnostic(activity, CaptureProvider.METHOD_ERROR,
                CaptureProvider.ACTION_ERROR, payload);
    }

    private static void deliverDiagnostic(
            Context context,
            String providerMethod,
            String broadcastAction,
            Bundle payload) {
        try {
            Bundle result = context.getContentResolver().call(
                    CAPTURE_URI, providerMethod, null, payload);
            if (result != null) {
                return;
            }
        } catch (Throwable error) {
            synchronized (OpenWithHook.class) {
                if (!diagnosticProviderFailureLogged) {
                    diagnosticProviderFailureLogged = true;
                    XposedBridge.log(TAG + ": diagnostic provider call failed: " + error);
                }
            }
        }
        try {
            Intent fallback = new Intent(broadcastAction)
                    .setPackage(BuildConfig.APPLICATION_ID)
                    .putExtra(CaptureProvider.EXTRA_CAPTURE_PAYLOAD, payload);
            context.sendBroadcast(fallback);
        } catch (Throwable error) {
            XposedBridge.log(TAG + ": diagnostic broadcast failed: " + error);
        }
    }

    private static void capture(Activity activity, String loadedPackage) throws Exception {
        Intent outerIntent = activity.getIntent();
        Intent targetIntent = unwrapChooserIntent(outerIntent);
        if (targetIntent == null) {
            return;
        }

        PackageManager packageManager = activity.getPackageManager();
        LinkedHashMap<String, CandidateActivity> candidates = new LinkedHashMap<>();
        collectFromResolverAdapters(activity, packageManager, candidates);
        String strategy = "选择器适配器";

        if (candidates.isEmpty()) {
            strategy = "PackageManager.queryIntentActivities";
            collectResolvedActivities(packageManager, targetIntent, "系统解析", candidates);
            collectAdditionalIntents(packageManager, outerIntent, candidates);
        }
        removeExcludedComponents(outerIntent, candidates);

        JSONArray candidateJson = new JSONArray();
        for (CandidateActivity candidate : candidates.values()) {
            candidateJson.put(candidate.toJson());
        }

        String fingerprint = buildFingerprint(activity, targetIntent, candidates);
        if (isRecentDuplicate(fingerprint)) {
            return;
        }

        Bundle payload = new Bundle();
        payload.putLong("captured_at", System.currentTimeMillis());
        payload.putString("capture_group", OpenWithScenario.classify(targetIntent));
        payload.putString("source_package", loadedPackage);
        payload.putString("source_activity", activity.getClass().getName());
        payload.putString("intent_action", safe(targetIntent.getAction()));
        payload.putString("intent_data", safe(targetIntent.getDataString()));
        payload.putString("mime_type", safe(targetIntent.getType()));
        payload.putString("categories", join(targetIntent.getCategories()));
        payload.putInt("intent_flags", targetIntent.getFlags());
        payload.putString("hook_strategy", strategy);
        payload.putString("diagnostic", candidates.isEmpty()
                ? "选择器已出现，但没有解析到 Activity；可在 LSPosed 日志中搜索 OpenWithMonitor。"
                : "");
        payload.putString("candidates_json", candidateJson.toString());

        try {
            Bundle response = activity.getContentResolver().call(
                    CAPTURE_URI, "capture", null, payload);
            if (response != null) {
                return;
            }
            XposedBridge.log(TAG + ": capture provider returned no response");
        } catch (Throwable error) {
            XposedBridge.log(TAG + ": capture provider call failed: " + error);
        }
        Intent fallback = new Intent(CaptureProvider.ACTION_CAPTURE)
                .setPackage(BuildConfig.APPLICATION_ID)
                .putExtra(CaptureProvider.EXTRA_CAPTURE_PAYLOAD, payload);
        activity.sendBroadcast(fallback);
    }

    private static Intent unwrapChooserIntent(Intent original) {
        Intent current = original;
        for (int depth = 0; depth < 4 && current != null; depth++) {
            if (!Intent.ACTION_CHOOSER.equals(current.getAction())) {
                break;
            }
            Intent nested = parcelableExtra(current, Intent.EXTRA_INTENT, Intent.class);
            if (nested == null || nested == current) {
                break;
            }
            current = nested;
        }
        return current;
    }

    private static void collectFromResolverAdapters(
            Activity activity,
            PackageManager packageManager,
            LinkedHashMap<String, CandidateActivity> output) {
        ArrayList<Object> adapters = new ArrayList<>();
        Set<Integer> identities = new HashSet<>();

        Object pager = readNamedField(activity, "mMultiProfilePagerAdapter");
        if (pager != null) {
            addAdapter(callNoArgs(pager, "getActiveListAdapter"), adapters, identities);
            addAdapter(callNoArgs(pager, "getInactiveListAdapter"), adapters, identities);
        }
        addAdapter(readNamedField(activity, "mAdapter"), adapters, identities);
        addAdapter(readNamedField(activity, "mResolverListAdapter"), adapters, identities);
        addAdapter(readNamedField(activity, "mChooserListAdapter"), adapters, identities);

        for (Class<?> type = activity.getClass(); type != null && type != Object.class;
             type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                String fieldName = field.getName().toLowerCase(Locale.ROOT);
                if (!fieldName.contains("adapter")) {
                    continue;
                }
                try {
                    field.setAccessible(true);
                    Object value = field.get(activity);
                    String valueClass = value == null ? "" : value.getClass().getName().toLowerCase(Locale.ROOT);
                    if (valueClass.contains("resolverlistadapter")
                            || valueClass.contains("chooserlistadapter")) {
                        addAdapter(value, adapters, identities);
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        for (Object adapter : adapters) {
            extractAdapterItems(adapter, packageManager, output);
        }
    }

    private static void addAdapter(Object adapter, List<Object> adapters, Set<Integer> identities) {
        if (adapter == null) {
            return;
        }
        int identity = System.identityHashCode(adapter);
        if (identities.add(identity)) {
            adapters.add(adapter);
        }
    }

    private static void extractAdapterItems(
            Object adapter,
            PackageManager packageManager,
            LinkedHashMap<String, CandidateActivity> output) {
        int count = asInt(callNoArgs(adapter, "getCount"), 0);
        if (count <= 0) {
            count = asInt(callNoArgs(adapter, "getUnfilteredCount"), 0);
        }
        count = Math.min(count, 300);
        for (int index = 0; index < count; index++) {
            Object item = call(adapter, "getItem", index);
            CandidateActivity candidate = candidateFromResolverItem(item, packageManager);
            if (candidate != null) {
                output.putIfAbsent(candidate.componentName(), candidate);
            }
        }
    }

    private static CandidateActivity candidateFromResolverItem(Object item, PackageManager pm) {
        if (item == null) {
            return null;
        }
        ResolveInfo resolveInfo = item instanceof ResolveInfo
                ? (ResolveInfo) item
                : cast(callNoArgs(item, "getResolveInfo"), ResolveInfo.class);
        CharSequence displayLabel = cast(callNoArgs(item, "getDisplayLabel"), CharSequence.class);
        ComponentName component = cast(callNoArgs(item, "getResolvedComponentName"), ComponentName.class);

        if (resolveInfo != null && resolveInfo.activityInfo != null) {
            return fromResolveInfo(resolveInfo, pm, displayLabel, "界面列表");
        }
        if (component != null) {
            try {
                ActivityInfo activityInfo = pm.getActivityInfo(component, 0);
                String label = displayLabel == null
                        ? String.valueOf(activityInfo.loadLabel(pm))
                        : displayLabel.toString();
                return fromActivityInfo(activityInfo, label, 0, 0, "界面列表");
            } catch (Throwable ignored) {
                return new CandidateActivity(
                        displayLabel == null ? component.getPackageName() : displayLabel.toString(),
                        component.getPackageName(), component.getClassName(),
                        true, true, false, "", 0, 0, "界面列表");
            }
        }
        return null;
    }

    private static void collectResolvedActivities(
            PackageManager packageManager,
            Intent intent,
            String source,
            LinkedHashMap<String, CandidateActivity> output) {
        if (intent == null) {
            return;
        }
        List<ResolveInfo> resolveInfos;
        long flags = PackageManager.MATCH_DEFAULT_ONLY | PackageManager.GET_RESOLVED_FILTER;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                resolveInfos = packageManager.queryIntentActivities(
                        intent, PackageManager.ResolveInfoFlags.of(flags));
            } else {
                resolveInfos = packageManager.queryIntentActivities(intent, (int) flags);
            }
        } catch (Throwable error) {
            resolveInfos = Collections.emptyList();
        }
        for (ResolveInfo resolveInfo : resolveInfos) {
            if (resolveInfo.activityInfo == null) {
                continue;
            }
            CandidateActivity candidate = fromResolveInfo(resolveInfo, packageManager, null, source);
            output.putIfAbsent(candidate.componentName(), candidate);
        }

        ComponentName explicitComponent = intent.getComponent();
        if (explicitComponent != null && !output.containsKey(explicitComponent.flattenToString())) {
            try {
                ActivityInfo info = packageManager.getActivityInfo(explicitComponent, 0);
                CandidateActivity candidate = fromActivityInfo(
                        info, String.valueOf(info.loadLabel(packageManager)), 0, 0, source);
                output.putIfAbsent(candidate.componentName(), candidate);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void collectAdditionalIntents(
            PackageManager packageManager,
            Intent chooserIntent,
            LinkedHashMap<String, CandidateActivity> output) {
        if (chooserIntent == null) {
            return;
        }
        collectParcelableIntents(packageManager, chooserIntent,
                Intent.EXTRA_INITIAL_INTENTS, "初始候选项", output);
        collectParcelableIntents(packageManager, chooserIntent,
                Intent.EXTRA_ALTERNATE_INTENTS, "备用 Intent", output);
    }

    private static void collectParcelableIntents(
            PackageManager packageManager,
            Intent container,
            String key,
            String source,
            LinkedHashMap<String, CandidateActivity> output) {
        Parcelable[] values;
        try {
            values = container.getParcelableArrayExtra(key);
        } catch (Throwable error) {
            return;
        }
        if (values == null) {
            return;
        }
        for (Parcelable value : values) {
            if (value instanceof Intent) {
                collectResolvedActivities(packageManager, (Intent) value, source, output);
            }
        }
    }

    private static void removeExcludedComponents(
            Intent chooserIntent,
            LinkedHashMap<String, CandidateActivity> candidates) {
        if (chooserIntent == null) {
            return;
        }
        Parcelable[] excluded;
        try {
            excluded = chooserIntent.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS);
        } catch (Throwable error) {
            return;
        }
        if (excluded == null) {
            return;
        }
        for (Parcelable value : excluded) {
            if (value instanceof ComponentName) {
                ComponentName component = (ComponentName) value;
                candidates.remove(component.getPackageName() + "/" + component.getClassName());
            }
        }
    }

    private static CandidateActivity fromResolveInfo(
            ResolveInfo info,
            PackageManager packageManager,
            CharSequence displayLabel,
            String source) {
        ActivityInfo activityInfo = info.activityInfo;
        CharSequence resolvedLabel = displayLabel;
        if (resolvedLabel == null || resolvedLabel.length() == 0) {
            try {
                resolvedLabel = info.loadLabel(packageManager);
            } catch (Throwable ignored) {
                resolvedLabel = activityInfo.name;
            }
        }
        return fromActivityInfo(
                activityInfo,
                resolvedLabel == null ? activityInfo.name : resolvedLabel.toString(),
                info.match,
                info.priority,
                source);
    }

    private static CandidateActivity fromActivityInfo(
            ActivityInfo activityInfo,
            String label,
            int match,
            int priority,
            String source) {
        ApplicationInfo app = activityInfo.applicationInfo;
        int appFlags = app == null ? 0 : app.flags;
        boolean system = (appFlags & (ApplicationInfo.FLAG_SYSTEM
                | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
        return new CandidateActivity(
                label,
                activityInfo.packageName,
                activityInfo.name,
                activityInfo.enabled,
                activityInfo.exported,
                system,
                activityInfo.permission,
                match,
                priority,
                source);
    }

    private static Object readNamedField(Object target, String name) {
        try {
            return XposedHelpers.getObjectField(target, name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object callNoArgs(Object target, String methodName) {
        if (target == null) {
            return null;
        }
        try {
            return XposedHelpers.callMethod(target, methodName);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object call(Object target, String methodName, Object argument) {
        if (target == null) {
            return null;
        }
        try {
            return XposedHelpers.callMethod(target, methodName, argument);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int asInt(Object value, int fallback) {
        return value instanceof Number ? ((Number) value).intValue() : fallback;
    }

    private static <T> T cast(Object value, Class<T> type) {
        return type.isInstance(value) ? type.cast(value) : null;
    }

    private static <T extends Parcelable> T parcelableExtra(Intent intent, String key, Class<T> type) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                return intent.getParcelableExtra(key, type);
            }
            Parcelable value = intent.getParcelableExtra(key);
            return type.isInstance(value) ? type.cast(value) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String buildFingerprint(
            Activity activity,
            Intent target,
            LinkedHashMap<String, CandidateActivity> candidates) {
        StringBuilder builder = new StringBuilder(activity.getClass().getName())
                .append('|').append(safe(target.getAction()))
                .append('|').append(safe(target.getDataString()))
                .append('|').append(safe(target.getType()));
        for (String component : candidates.keySet()) {
            builder.append('|').append(component);
        }
        return builder.toString();
    }

    private static synchronized boolean isRecentDuplicate(String fingerprint) {
        long now = System.currentTimeMillis();
        Long previous = RECENT_CAPTURES.get(fingerprint);
        RECENT_CAPTURES.entrySet().removeIf(entry -> now - entry.getValue() > 30_000L);
        if (previous != null && now - previous < DUPLICATE_WINDOW_MS) {
            return true;
        }
        RECENT_CAPTURES.put(fingerprint, now);
        return false;
    }

    private static String join(Set<String> values) {
        if (values == null || values.isEmpty()) {
            return "";
        }
        ArrayList<String> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        return String.join(", ", sorted);
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }
}
