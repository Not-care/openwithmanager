package io.github.openwithmonitor.model;

import java.util.Collections;
import java.util.List;
import java.util.Locale;

public final class CaptureSession {
    public final long id;
    public final long capturedAt;
    public final String group;
    public final String sourcePackage;
    public final String sourceActivity;
    public final String action;
    public final String data;
    public final String mimeType;
    public final String categories;
    public final int flags;
    public final String hookStrategy;
    public final String diagnostic;
    public final List<CandidateActivity> candidates;

    public CaptureSession(
            long id,
            long capturedAt,
            String group,
            String sourcePackage,
            String sourceActivity,
            String action,
            String data,
            String mimeType,
            String categories,
            int flags,
            String hookStrategy,
            String diagnostic,
            List<CandidateActivity> candidates) {
        this.id = id;
        this.capturedAt = capturedAt;
        this.group = safe(group);
        this.sourcePackage = safe(sourcePackage);
        this.sourceActivity = safe(sourceActivity);
        this.action = safe(action);
        this.data = safe(data);
        this.mimeType = safe(mimeType);
        this.categories = safe(categories);
        this.flags = flags;
        this.hookStrategy = safe(hookStrategy);
        this.diagnostic = safe(diagnostic);
        this.candidates = candidates == null ? Collections.emptyList() : candidates;
    }

    public boolean matches(String normalizedQuery) {
        if (normalizedQuery == null || normalizedQuery.isEmpty()) {
            return true;
        }
        String base = (group + " " + OpenWithScenario.labelFor(group) + " "
                + sourcePackage + " " + sourceActivity + " " + action + " " + data
                + " " + mimeType).toLowerCase(Locale.ROOT);
        if (base.contains(normalizedQuery)) {
            return true;
        }
        for (CandidateActivity candidate : candidates) {
            String candidateText = (candidate.label + " " + candidate.packageName + " "
                    + candidate.activityName).toLowerCase(Locale.ROOT);
            if (candidateText.contains(normalizedQuery)) {
                return true;
            }
        }
        return false;
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }
}
