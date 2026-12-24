package com.example.altra;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** In Java perché nel processo di questo provider la libreria di Kotlin non c'è. */
public class AltraApp extends ContentProvider {
    /** Tenute aperte: chi legge "Bloccato" aspetta dati che non arrivano mai. */
    private static final List<ParcelFileDescriptor> APERTE = new ArrayList<>();

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] p, String s, String[] a, String o) {
        MatrixCursor righe = new MatrixCursor(new String[] {OpenableColumns.DISPLAY_NAME});
        righe.addRow(new Object[] {uri.getLastPathSegment()});
        return righe;
    }

    @Override
    public String getType(Uri uri) {
        return "text/plain";
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String modo) throws FileNotFoundException {
        try {
            ParcelFileDescriptor[] tubo = ParcelFileDescriptor.createPipe();
            if ("Bloccato".equals(uri.getLastPathSegment())) {
                synchronized (APERTE) {
                    APERTE.add(tubo[1]);
                }
            } else {
                try (ParcelFileDescriptor.AutoCloseOutputStream uscita = new ParcelFileDescriptor.AutoCloseOutputStream(tubo[1])) {
                    uscita.write("testo inventato".getBytes());
                }
            }
            return tubo[0];
        } catch (IOException e) {
            throw new FileNotFoundException();
        }
    }

    @Override
    public Uri insert(Uri uri, ContentValues v) {
        return null;
    }

    @Override
    public int delete(Uri uri, String s, String[] a) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues v, String s, String[] a) {
        return 0;
    }
}
