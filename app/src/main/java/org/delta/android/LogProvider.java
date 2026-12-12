package org.delta.android;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/** Lends the prepared log report, and nothing else, to the app it is shared with. */
public final class LogProvider extends ContentProvider {
    static final String AUTHORITY = "org.delta.android.logs", NAME = "eos-log.txt";

    @Override public boolean onCreate() { return true; }

    private File report(Uri uri) throws FileNotFoundException {
        if (getContext() == null || !("/" + NAME).equals(uri.getPath())) throw new FileNotFoundException();
        return Logs.report(getContext());
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("Read only");
        return ParcelFileDescriptor.open(report(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Cursor query(Uri uri, String[] columns, String where, String[] values, String order) {
        String[] wanted = columns == null ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE} : columns;
        MatrixCursor result = new MatrixCursor(wanted, 1);
        try {
            File file = report(uri);
            MatrixCursor.RowBuilder row = result.newRow();
            for (String column : wanted) {
                row.add(OpenableColumns.DISPLAY_NAME.equals(column) ? NAME
                        : OpenableColumns.SIZE.equals(column) ? (Object) file.length() : null);
            }
        } catch (FileNotFoundException missing) {
            return result;
        }
        return result;
    }

    @Override public String getType(Uri uri) { return "text/plain"; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String where, String[] values) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues v, String w, String[] a) { throw new UnsupportedOperationException(); }
}
