package io.github.openwithmonitor.control;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;

import io.github.openwithmonitor.model.CandidateActivity;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

public final class ComponentController {
    private static final String PREFERENCES = "disabled_components";
    private static final String KEY_COMPONENTS = "components";
    private static final String KEY_OPERATION_LOG = "operation_log";

    private ComponentController() {
    }

    public static boolean isDisabled(Context context, CandidateActivity candidate) {
        ComponentName component = new ComponentName(candidate.packageName, candidate.activityName);
        PackageManager packageManager = context.getPackageManager();
        int setting;
        try {
            setting = packageManager.getComponentEnabledSetting(component);
        } catch (RuntimeException ignored) {
            return !candidate.enabled;
        }
        if (setting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                || setting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
                || setting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED) {
            return true;
        }
        if (setting == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
            return false;
        }
        try {
            ActivityInfo info = packageManager.getActivityInfo(
                    component, PackageManager.MATCH_DISABLED_COMPONENTS);
            return !info.enabled;
        } catch (PackageManager.NameNotFoundException ignored) {
            return !candidate.enabled;
        }
    }

    public static boolean isProtectedResolver(CandidateActivity candidate) {
        return "io.github.openwithmonitor".equals(candidate.packageName)
                || "com.android.intentresolver".equals(candidate.packageName)
                || ("android".equals(candidate.packageName)
                && (candidate.activityName.contains("ResolverActivity")
                || candidate.activityName.contains("ChooserActivity")));
    }

    public static Result setEnabled(
            Context context, CandidateActivity candidate, boolean enabled) {
        String component = candidate.componentName();
        if (!component.matches("[A-Za-z0-9_.$]+/[A-Za-z0-9_.$]+")) {
            return new Result(false, false, "组件名称包含不支持的字符：" + component);
        }
        int userId = android.os.Process.myUid() / 100000;
        String quoted = "'" + component + "'";
        String[] commands = enabled
                ? new String[]{
                "cmd package default-state --user " + userId + " " + quoted,
                "cmd package enable --user " + userId + " " + quoted,
                "pm enable --user " + userId + " " + quoted}
                : new String[]{
                "cmd package disable --user " + userId + " " + quoted,
                "pm disable --user " + userId + " " + quoted,
                "cmd package disable-user --user " + userId + " " + quoted};

        StringBuilder details = new StringBuilder();
        boolean timedOut = false;
        for (String command : commands) {
            CommandResult commandResult = runRoot(command);
            timedOut |= commandResult.timedOut;
            details.append("$ ").append(command).append('\n')
                    .append("退出码：").append(commandResult.exitCode).append('\n')
                    .append(commandResult.output).append('\n');
            if (commandResult.exitCode == 0) {
                try {
                    Thread.sleep(250L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                boolean actualEnabled = !isDisabled(context, candidate);
                boolean shellVerified = reportsDesiredState(commandResult.output, enabled);
                details.append("验证状态：")
                        .append(actualEnabled ? "enabled" : "disabled")
                        .append(shellVerified ? "（系统命令已确认）" : "（应用侧读取）")
                        .append('\n');
                if (shellVerified || actualEnabled == enabled) {
                    String detail = details.toString().trim();
                    appendOperationLog(context, candidate, enabled, true, detail);
                    return new Result(true, timedOut, detail);
                }
            }
        }
        String detail = details.toString().trim();
        appendOperationLog(context, candidate, enabled, false, detail);
        return new Result(false, timedOut, detail);
    }

    private static boolean reportsDesiredState(String output, boolean enabled) {
        String normalized = safe(output).toLowerCase(Locale.ROOT);
        if (!normalized.contains("new state:")) {
            return false;
        }
        if (enabled) {
            return normalized.contains("new state: enabled")
                    || normalized.contains("new state: default");
        }
        return normalized.contains("new state: disabled")
                || normalized.contains("new state: disabled-user")
                || normalized.contains("new state: disabled-until-used");
    }

    private static CommandResult runRoot(String command) {
        Process process = null;
        try {
            process = new ProcessBuilder("su", "-c", command)
                    .redirectErrorStream(true)
                    .start();
            boolean finished = process.waitFor(20, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return new CommandResult(-1, true,
                        "Root 命令超时，请确认 Magisk 授权状态。");
            }
            StringBuilder output = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    output.append(line).append('\n');
                }
            }
            int exitCode = process.exitValue();
            String detail = output.toString().trim();
            return new CommandResult(exitCode, false,
                    detail.isEmpty() ? "<无输出>" : detail);
        } catch (Exception error) {
            if (process != null) {
                process.destroyForcibly();
            }
            return new CommandResult(-1, false,
                    error.getClass().getName() + ": " + safe(error.getMessage()));
        }
    }

    public static synchronized String operationLog(Context context) {
        JSONArray events = readOperationLog(context);
        if (events.length() == 0) {
            return "无组件控制记录。";
        }
        StringBuilder output = new StringBuilder();
        for (int index = 0; index < events.length(); index++) {
            JSONObject event = events.optJSONObject(index);
            if (event == null) {
                continue;
            }
            output.append(index + 1).append(". ")
                    .append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
                            .format(new Date(event.optLong("time"))))
                    .append(" · ").append(event.optBoolean("enable") ? "恢复" : "关闭")
                    .append(" · ").append(event.optBoolean("success") ? "成功" : "失败")
                    .append('\n').append(event.optString("component"))
                    .append('\n').append(event.optString("detail")).append("\n\n");
        }
        return output.toString().trim();
    }

    public static synchronized void clearOperationLog(Context context) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                .edit().remove(KEY_OPERATION_LOG).apply();
    }

    private static synchronized void appendOperationLog(
            Context context,
            CandidateActivity candidate,
            boolean enabled,
            boolean success,
            String detail) {
        JSONArray events = readOperationLog(context);
        while (events.length() >= 50) {
            events.remove(0);
        }
        JSONObject event = new JSONObject();
        try {
            event.put("time", System.currentTimeMillis());
            event.put("component", candidate.componentName());
            event.put("enable", enabled);
            event.put("success", success);
            event.put("detail", detail);
            events.put(event);
        } catch (Exception ignored) {
        }
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                .edit().putString(KEY_OPERATION_LOG, events.toString()).apply();
    }

    private static JSONArray readOperationLog(Context context) {
        try {
            return new JSONArray(context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                    .getString(KEY_OPERATION_LOG, "[]"));
        } catch (Exception ignored) {
            return new JSONArray();
        }
    }

    public static synchronized void rememberDisabled(
            Context context, CandidateActivity candidate) {
        JSONObject components = readComponents(context);
        try {
            components.put(candidate.componentName(), candidate.toJson());
        } catch (Exception ignored) {
        }
        writeComponents(context, components);
    }

    public static synchronized void forgetDisabled(
            Context context, CandidateActivity candidate) {
        JSONObject components = readComponents(context);
        components.remove(candidate.componentName());
        writeComponents(context, components);
    }

    public static synchronized List<CandidateActivity> rememberedDisabled(Context context) {
        JSONObject components = readComponents(context);
        ArrayList<CandidateActivity> result = new ArrayList<>();
        JSONArray names = components.names();
        if (names == null) {
            return result;
        }
        for (int index = 0; index < names.length(); index++) {
            JSONObject value = components.optJSONObject(names.optString(index));
            if (value != null) {
                result.add(CandidateActivity.fromJson(value));
            }
        }
        return result;
    }

    private static JSONObject readComponents(Context context) {
        SharedPreferences preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
        try {
            return new JSONObject(preferences.getString(KEY_COMPONENTS, "{}"));
        } catch (Exception ignored) {
            return new JSONObject();
        }
    }

    private static void writeComponents(Context context, JSONObject components) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_COMPONENTS, components.toString())
                .apply();
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    public static final class Result {
        public final boolean success;
        public final boolean timedOut;
        public final String detail;

        private Result(boolean success, boolean timedOut, String detail) {
            this.success = success;
            this.timedOut = timedOut;
            this.detail = detail;
        }
    }

    private static final class CommandResult {
        final int exitCode;
        final boolean timedOut;
        final String output;

        CommandResult(int exitCode, boolean timedOut, String output) {
            this.exitCode = exitCode;
            this.timedOut = timedOut;
            this.output = output;
        }
    }
}
