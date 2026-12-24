package com.example.altra;

import android.app.Activity;
import android.content.Intent;
import android.view.KeyEvent;

/**
 * Resta davanti finché non si preme Invio, poi restituisce il risultato che ha ricevuto, senza aprirlo.
 * In Java perché nel suo processo la libreria di Kotlin non c'è.
 */
public class ScannerAltrove extends Activity {
    @Override
    public boolean onKeyDown(int tasto, KeyEvent evento) {
        if (tasto != KeyEvent.KEYCODE_ENTER) return super.onKeyDown(tasto, evento);
        setResult(RESULT_OK, getIntent().getParcelableExtra("risultato", Intent.class));
        finish();
        return true;
    }
}
