package app.foresta.famiglia.visore;

import android.graphics.Bitmap;
import android.os.ParcelFileDescriptor;

/** Vedi LettoreServizio. */
interface ILettore {
    /** Quante pagine ha, o uno dei codici negativi di LettoreServizio. Una foto ne ha una. */
    int apri(in ParcelFileDescriptor file, boolean foto);

    /** Nullo se la pagina non si riesce a disegnare. */
    Bitmap pagina(int indice, int larghezza);

    /** Vuoto se nella pagina non c'è testo, nullo se questo Android non sa dirlo. */
    String testo(int indice);
}
