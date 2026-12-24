package app.foresta.famiglia.visore;

import android.graphics.Bitmap;
import android.os.ParcelFileDescriptor;

/** Vedi PdfServizio. */
interface IPdf {
    /** Quante pagine ha, o uno dei codici negativi di PdfServizio. */
    int apri(in ParcelFileDescriptor file);

    /** Nullo se la pagina non si riesce a disegnare. */
    Bitmap pagina(int indice, int larghezza);

    /** Vuoto se nella pagina non c'è testo, nullo se questo Android non sa dirlo. */
    String testo(int indice);
}
