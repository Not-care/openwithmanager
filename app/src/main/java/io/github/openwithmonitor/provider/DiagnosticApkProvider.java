package io.github.openwithmonitor.provider;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.util.Base64;

import io.github.openwithmonitor.model.OpenWithScenario;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Serves private sample files through temporary URI grants for resolver self-tests. */
public final class DiagnosticApkProvider extends ContentProvider {
    public static final String AUTHORITY = "io.github.openwithmonitor.testfile";
    private static final String FILE_PREFIX = "openwithmonitor-test-";

    public static Uri prepare(Context context, OpenWithScenario scenario) throws IOException {
        String fileName = FILE_PREFIX + scenario.id + "." + scenario.extension;
        File destination = new File(context.getCacheDir(), fileName);
        if (OpenWithScenario.INSTALL.id.equals(scenario.id)) {
            copyFile(context.getApplicationInfo().sourceDir, destination);
        } else if (OpenWithScenario.IMAGE.id.equals(scenario.id)) {
            byte[] png = Base64.decode(
                    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=",
                    Base64.DEFAULT);
            try (OutputStream output = new FileOutputStream(destination, false)) {
                output.write(png);
            }
        } else if (OpenWithScenario.PDF.id.equals(scenario.id)) {
            writeText(destination, "%PDF-1.4\n1 0 obj<</Type/Catalog>>endobj\ntrailer<</Root 1 0 R>>\n%%EOF\n");
        } else if (OpenWithScenario.TEXT.id.equals(scenario.id)) {
            writeText(destination, "打开方式管理文件类型自检\n");
        } else if (OpenWithScenario.ARCHIVE.id.equals(scenario.id)
                || OpenWithScenario.WORD.id.equals(scenario.id)
                || OpenWithScenario.EXCEL.id.equals(scenario.id)
                || OpenWithScenario.POWERPOINT.id.equals(scenario.id)
                || OpenWithScenario.EBOOK.id.equals(scenario.id)) {
            writeZip(destination, scenario);
        } else {
            writeText(destination, "打开方式管理 " + scenario.label + " self-test\n");
        }
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath(fileName)
                .build();
    }

    private static void copyFile(String source, File destination) throws IOException {
        try (InputStream input = new FileInputStream(source);
             OutputStream output = new FileOutputStream(destination, false)) {
            byte[] buffer = new byte[16 * 1024];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                output.write(buffer, 0, read);
            }
        }
    }

    private static void writeText(File destination, String content) throws IOException {
        try (OutputStream output = new FileOutputStream(destination, false)) {
            output.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void writeZip(File destination, OpenWithScenario scenario) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(destination, false))) {
            if (OpenWithScenario.EBOOK.id.equals(scenario.id)) {
                ZipEntry mimetype = new ZipEntry("mimetype");
                zip.putNextEntry(mimetype);
                zip.write("application/epub+zip".getBytes(StandardCharsets.US_ASCII));
                zip.closeEntry();
            }
            ZipEntry marker = new ZipEntry("打开方式管理.txt");
            zip.putNextEntry(marker);
            zip.write((scenario.label + " self-test").getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public String getType(Uri uri) {
        OpenWithScenario scenario = scenarioFor(uri);
        return scenario == null ? "application/octet-stream" : scenario.mimeType;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        String fileName = uri.getLastPathSegment();
        if (fileName == null || !fileName.startsWith(FILE_PREFIX)
                || mode == null || !mode.startsWith("r")) {
            throw new FileNotFoundException("Unsupported diagnostic APK request");
        }
        Context context = getContext();
        if (context == null) {
            throw new FileNotFoundException("Provider context is unavailable");
        }
        File file = new File(context.getCacheDir(), fileName);
        if (!file.isFile()) {
            throw new FileNotFoundException("Diagnostic sample is unavailable");
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        Context context = getContext();
        if (context == null) {
            return null;
        }
        String[] columns = projection == null
                ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}
                : projection;
        MatrixCursor cursor = new MatrixCursor(columns, 1);
        MatrixCursor.RowBuilder row = cursor.newRow();
        String fileName = uri.getLastPathSegment();
        File file = new File(context.getCacheDir(), fileName == null ? "" : fileName);
        for (String column : columns) {
            if (OpenableColumns.DISPLAY_NAME.equals(column)) {
                row.add(column, file.getName());
            } else if (OpenableColumns.SIZE.equals(column)) {
                row.add(column, file.length());
            } else {
                row.add(column, null);
            }
        }
        return cursor;
    }

    private static OpenWithScenario scenarioFor(Uri uri) {
        String fileName = uri.getLastPathSegment();
        if (fileName == null) {
            return null;
        }
        int dot = fileName.lastIndexOf('.');
        return dot < 0 ? null : OpenWithScenario.byExtension(fileName.substring(dot + 1));
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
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
