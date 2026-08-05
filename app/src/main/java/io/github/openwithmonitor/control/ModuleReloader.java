package io.github.openwithmonitor.control;

import android.content.Context;
import android.content.pm.PackageManager;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

public final class ModuleReloader {
    private static final String[] TARGET_PACKAGES = {
            "com.android.intentresolver",
            "com.android.packageinstaller",
            "com.google.android.permissioncontroller",
            "com.oplus.resolver",
            "com.oplus.intentresolver",
            "com.coloros.resolver",
            "com.coloros.intentresolver"
    };

    private ModuleReloader() {
    }

    public static Result reload(Context context) {
        int userId = android.os.Process.myUid() / 100000;
        List<String> installedTargets = installedTargets(context.getPackageManager());
        if (installedTargets.isEmpty()) {
            return new Result(false, "没有找到可独立重启的选择器包。此设备可能使用 system_server，"
                    + "这种情况仍需要软重启或重启手机。");
        }

        StringBuilder report = new StringBuilder();
        int succeeded = 0;
        for (String packageName : installedTargets) {
            CommandResult result = runRoot(
                    "am force-stop --user " + userId + " " + packageName);
            report.append(packageName).append('\n')
                    .append("退出码：").append(result.exitCode).append('\n')
                    .append(result.output).append("\n\n");
            if (result.exitCode == 0) {
                succeeded++;
            }
        }
        report.append("已处理：").append(succeeded).append('/')
                .append(installedTargets.size()).append(" 个目标包");
        return new Result(succeeded == installedTargets.size(), report.toString().trim());
    }

    private static List<String> installedTargets(PackageManager packageManager) {
        ArrayList<String> result = new ArrayList<>();
        for (String packageName : TARGET_PACKAGES) {
            try {
                packageManager.getApplicationInfo(
                        packageName, 0);
                result.add(packageName);
            } catch (PackageManager.NameNotFoundException ignored) {
            }
        }
        return result;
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
                return new CommandResult(-1, "Root 命令超时");
            }
            StringBuilder output = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    output.append(line).append('\n');
                }
            }
            String detail = output.toString().trim();
            return new CommandResult(process.exitValue(),
                    detail.isEmpty() ? "<无输出>" : detail);
        } catch (Exception error) {
            if (process != null) {
                process.destroyForcibly();
            }
            return new CommandResult(-1,
                    error.getClass().getName() + ": " + String.valueOf(error.getMessage()));
        }
    }

    public static final class Result {
        public final boolean success;
        public final String detail;

        private Result(boolean success, String detail) {
            this.success = success;
            this.detail = detail;
        }
    }

    private static final class CommandResult {
        final int exitCode;
        final String output;

        CommandResult(int exitCode, String output) {
            this.exitCode = exitCode;
            this.output = output;
        }
    }
}
