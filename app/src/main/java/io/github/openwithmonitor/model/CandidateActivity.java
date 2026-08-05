package io.github.openwithmonitor.model;

import org.json.JSONException;
import org.json.JSONObject;

public final class CandidateActivity {
    public final String label;
    public final String packageName;
    public final String activityName;
    public final boolean enabled;
    public final boolean exported;
    public final boolean systemApp;
    public final String requiredPermission;
    public final int match;
    public final int priority;
    public final String source;

    public CandidateActivity(
            String label,
            String packageName,
            String activityName,
            boolean enabled,
            boolean exported,
            boolean systemApp,
            String requiredPermission,
            int match,
            int priority,
            String source) {
        this.label = valueOrEmpty(label);
        this.packageName = valueOrEmpty(packageName);
        this.activityName = valueOrEmpty(activityName);
        this.enabled = enabled;
        this.exported = exported;
        this.systemApp = systemApp;
        this.requiredPermission = valueOrEmpty(requiredPermission);
        this.match = match;
        this.priority = priority;
        this.source = valueOrEmpty(source);
    }

    public String componentName() {
        return packageName + "/" + activityName;
    }

    public JSONObject toJson() throws JSONException {
        JSONObject object = new JSONObject();
        object.put("label", label);
        object.put("package", packageName);
        object.put("activity", activityName);
        object.put("enabled", enabled);
        object.put("exported", exported);
        object.put("system", systemApp);
        object.put("permission", requiredPermission);
        object.put("match", match);
        object.put("priority", priority);
        object.put("source", source);
        return object;
    }

    public static CandidateActivity fromJson(JSONObject object) {
        return new CandidateActivity(
                object.optString("label"),
                object.optString("package"),
                object.optString("activity"),
                object.optBoolean("enabled", true),
                object.optBoolean("exported", true),
                object.optBoolean("system", false),
                object.optString("permission"),
                object.optInt("match"),
                object.optInt("priority"),
                object.optString("source"));
    }

    private static String valueOrEmpty(String value) {
        return value == null ? "" : value;
    }
}
