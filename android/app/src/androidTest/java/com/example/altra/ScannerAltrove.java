package com.example.altra;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;

/**
 * Resta davanti finché non riceve FINISCI, poi restituisce il risultato che ha ricevuto, senza aprirlo.
 * In Java perché nel suo processo la libreria di Kotlin non c'è.
 */
public class ScannerAltrove extends Activity {
    /** Un tasto arriverebbe solo alla finestra attiva: con il telefono lento può non essere ancora questa. */
    private final BroadcastReceiver finisci = new BroadcastReceiver() {
        @Override
        public void onReceive(Context contesto, Intent intento) {
            ScannerAltrove.this.setResult(RESULT_OK, getIntent().getParcelableExtra("risultato", Intent.class));
            finish();
        }
    };

    @Override
    protected void onCreate(Bundle stato) {
        super.onCreate(stato);
        registerReceiver(finisci, new IntentFilter("com.example.altra.FINISCI"), RECEIVER_EXPORTED);
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(finisci);
        super.onDestroy();
    }
}
