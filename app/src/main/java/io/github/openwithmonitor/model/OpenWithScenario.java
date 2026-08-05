package io.github.openwithmonitor.model;

import android.content.Intent;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

public final class OpenWithScenario {
    public static final String EXTRA_SCENARIO =
            "io.github.openwithmonitor.extra.OPEN_WITH_SCENARIO";
    public static final String ALL = "all";
    public static final String OTHER = "other";

    public static final int MODE_VIEW_FILE = 1;
    public static final int MODE_VIEW_WEB = 2;
    public static final int MODE_SHARE = 3;

    public static final OpenWithScenario INSTALL = new OpenWithScenario(
            "install", "安装包", "application/vnd.android.package-archive", "apk", MODE_VIEW_FILE);
    public static final OpenWithScenario IMAGE = new OpenWithScenario(
            "image", "图片", "image/png", "png", MODE_VIEW_FILE);
    public static final OpenWithScenario VIDEO = new OpenWithScenario(
            "video", "视频", "video/mp4", "mp4", MODE_VIEW_FILE);
    public static final OpenWithScenario AUDIO = new OpenWithScenario(
            "audio", "音频", "audio/mpeg", "mp3", MODE_VIEW_FILE);
    public static final OpenWithScenario PDF = new OpenWithScenario(
            "pdf", "PDF", "application/pdf", "pdf", MODE_VIEW_FILE);
    public static final OpenWithScenario TEXT = new OpenWithScenario(
            "text", "文本", "text/plain", "txt", MODE_VIEW_FILE);
    public static final OpenWithScenario ARCHIVE = new OpenWithScenario(
            "archive", "压缩包", "application/zip", "zip", MODE_VIEW_FILE);
    public static final OpenWithScenario WORD = new OpenWithScenario(
            "word", "Word", "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "docx", MODE_VIEW_FILE);
    public static final OpenWithScenario EXCEL = new OpenWithScenario(
            "excel", "Excel", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "xlsx", MODE_VIEW_FILE);
    public static final OpenWithScenario POWERPOINT = new OpenWithScenario(
            "powerpoint", "PowerPoint",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "pptx", MODE_VIEW_FILE);
    public static final OpenWithScenario EBOOK = new OpenWithScenario(
            "ebook", "电子书", "application/epub+zip", "epub", MODE_VIEW_FILE);
    public static final OpenWithScenario WEB = new OpenWithScenario(
            "web", "网页链接", "text/html", "html", MODE_VIEW_WEB);
    public static final OpenWithScenario SHARE = new OpenWithScenario(
            "share", "文本分享", "text/plain", "txt", MODE_SHARE);

    private static final List<OpenWithScenario> VALUES = Collections.unmodifiableList(Arrays.asList(
            INSTALL, IMAGE, VIDEO, AUDIO, PDF, TEXT, ARCHIVE,
            WORD, EXCEL, POWERPOINT, EBOOK, WEB, SHARE));

    public final String id;
    public final String label;
    public final String mimeType;
    public final String extension;
    public final int mode;

    private OpenWithScenario(
            String id, String label, String mimeType, String extension, int mode) {
        this.id = id;
        this.label = label;
        this.mimeType = mimeType;
        this.extension = extension;
        this.mode = mode;
    }

    public static List<OpenWithScenario> values() {
        return VALUES;
    }

    public static OpenWithScenario byId(String id) {
        for (OpenWithScenario value : VALUES) {
            if (value.id.equals(id)) {
                return value;
            }
        }
        return null;
    }

    public static OpenWithScenario byExtension(String extension) {
        for (OpenWithScenario value : VALUES) {
            if (value.extension.equalsIgnoreCase(extension)) {
                return value;
            }
        }
        return null;
    }

    public static String labelFor(String id) {
        if (ALL.equals(id)) {
            return "全部";
        }
        OpenWithScenario value = byId(id);
        return value == null ? "其他" : value.label;
    }

    public static String classify(Intent intent) {
        if (intent == null) {
            return OTHER;
        }
        String explicit = null;
        try {
            explicit = intent.getStringExtra(EXTRA_SCENARIO);
        } catch (RuntimeException ignored) {
        }
        if (byId(explicit) != null) {
            return explicit;
        }
        String action = safe(intent.getAction());
        String mime = safe(intent.getType()).toLowerCase(Locale.ROOT);
        String data = safe(intent.getDataString()).toLowerCase(Locale.ROOT);
        if (Intent.ACTION_SEND.equals(action) || Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            return SHARE.id;
        }
        if (mime.contains("android.package-archive") || data.endsWith(".apk")) {
            return INSTALL.id;
        }
        if (mime.startsWith("image/")) {
            return IMAGE.id;
        }
        if (mime.startsWith("video/")) {
            return VIDEO.id;
        }
        if (mime.startsWith("audio/")) {
            return AUDIO.id;
        }
        if (mime.contains("pdf") || data.endsWith(".pdf")) {
            return PDF.id;
        }
        if (mime.contains("wordprocessingml") || mime.contains("msword")
                || data.endsWith(".doc") || data.endsWith(".docx")) {
            return WORD.id;
        }
        if (mime.contains("spreadsheetml") || mime.contains("ms-excel")
                || data.endsWith(".xls") || data.endsWith(".xlsx")) {
            return EXCEL.id;
        }
        if (mime.contains("presentationml") || mime.contains("powerpoint")
                || data.endsWith(".ppt") || data.endsWith(".pptx")) {
            return POWERPOINT.id;
        }
        if (mime.contains("epub") || data.endsWith(".epub")) {
            return EBOOK.id;
        }
        if (mime.contains("zip") || mime.contains("rar") || mime.contains("7z")
                || data.endsWith(".zip") || data.endsWith(".rar") || data.endsWith(".7z")) {
            return ARCHIVE.id;
        }
        if (mime.startsWith("text/") && !mime.contains("html")) {
            return TEXT.id;
        }
        if (data.startsWith("http://") || data.startsWith("https://")
                || mime.contains("html")) {
            return WEB.id;
        }
        return OTHER;
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }
}
