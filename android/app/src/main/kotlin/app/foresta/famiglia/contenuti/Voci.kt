package app.foresta.famiglia.contenuti

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import app.foresta.contratto.models.Area
import app.foresta.contratto.models.Categoria
import app.foresta.contratto.models.Contenuto
import app.foresta.contratto.models.ContenutoSintesi
import app.foresta.contratto.models.Elaborazione
import app.foresta.contratto.models.ErroreElaborazione
import app.foresta.contratto.models.Famiglia
import app.foresta.contratto.models.PassoElaborazione
import app.foresta.contratto.models.StatoContenuto
import app.foresta.contratto.models.TipoDocumento
import app.foresta.design.IconaVoce
import app.foresta.design.componenti.IconaSuFondo
import app.foresta.design.componenti.Riga
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.giorno
import app.foresta.famiglia.comuni.giornoDetto
import app.foresta.famiglia.comuni.scadenza
import app.foresta.famiglia.comuni.voce

/** Ciò che serve agli elenchi. */
fun Contenuto.sintesi() = ContenutoSintesi(
    id = id,
    categoria = categoria,
    stato = stato,
    titolo = titolo,
    tipoDocumento = tipoDocumento,
    personeIds = personeIds,
    areeIds = areeIds,
    dataDocumento = dataDocumento,
    haAnteprima = haAnteprima,
    domandaVerifica = domandaVerifica,
    elaborazione = elaborazione,
    lottoId = lottoId,
    creatoDa = creatoDa,
    creatoIl = creatoIl,
    eliminatoDa = eliminatoDa,
    eliminatoIl = eliminatoIl,
    cancellazioneIl = cancellazioneIl,
    etag = etag,
)

/** Il server ci sta lavorando adesso: fra poco ci sarà qualcosa di nuovo da leggere. */
fun inLettura(stato: StatoContenuto, elaborazione: Elaborazione) =
    stato == StatoContenuto.in_elaborazione && elaborazione.rinviataAl == null

/** F-ACQ-14: che cosa manca prima che sia pronto. Nullo se è pronto. */
@Composable
fun statoLettura(stato: StatoContenuto, elaborazione: Elaborazione, categoria: Categoria): String? = when (stato) {
    StatoContenuto.pronto -> null
    StatoContenuto.in_caricamento -> stringResource(R.string.lettura_caricamento)
    StatoContenuto.da_verificare -> stringResource(R.string.da_verificare)
    StatoContenuto.errore -> stringResource(causa(elaborazione.errore))
    StatoContenuto.in_elaborazione -> elaborazione.rinviataAl?.let { stringResource(R.string.lettura_rinviata, scadenza(it)) }
        ?: stringResource(
            when (elaborazione.passo) {
                PassoElaborazione.lettura_testo -> if (categoria == Categoria.audio) R.string.lettura_trascrivo else R.string.lettura_testo
                PassoElaborazione.catalogazione -> R.string.lettura_catalogazione
                PassoElaborazione.in_coda, null -> R.string.lettura_in_coda
            },
        )
}

@StringRes
fun causa(errore: ErroreElaborazione?): Int = when (errore) {
    ErroreElaborazione.file_illeggibile -> R.string.causa_illeggibile
    ErroreElaborazione.file_protetto -> R.string.causa_protetto
    ErroreElaborazione.file_non_corrispondente -> R.string.causa_non_corrispondente
    ErroreElaborazione.audio_troppo_lungo -> R.string.causa_audio_lungo
    ErroreElaborazione.servizio_non_disponibile -> R.string.causa_servizio
    ErroreElaborazione.sconosciuto, null -> R.string.causa_sconosciuta
}

val TipoDocumento.nome: Int
    @StringRes get() = when (this) {
        TipoDocumento.bolletta -> R.string.tipo_bolletta
        TipoDocumento.fattura -> R.string.tipo_fattura
        TipoDocumento.ricevuta -> R.string.tipo_ricevuta
        TipoDocumento.ricetta -> R.string.tipo_ricetta
        TipoDocumento.referto -> R.string.tipo_referto
        TipoDocumento.circolare -> R.string.tipo_circolare
        TipoDocumento.contratto -> R.string.tipo_contratto
        TipoDocumento.assicurazione -> R.string.tipo_assicurazione
        TipoDocumento.fiscale -> R.string.tipo_fiscale
        TipoDocumento.garanzia -> R.string.tipo_garanzia
        TipoDocumento.identita -> R.string.tipo_identita
        TipoDocumento.nota -> R.string.tipo_nota
        TipoDocumento.altro -> R.string.tipo_altro
    }

/** L'icona della prima area; altrimenti quella del genere di contenuto. */
fun icona(voce: ContenutoSintesi, aree: List<Area>): IconaVoce = when {
    voce.categoria == Categoria.nota -> IconaVoce.NOTE
    else -> aree.find { it.id in voce.areeIds }?.icona?.voce
        ?: if (voce.categoria == Categoria.immagine) IconaVoce.IMMAGINE else IconaVoce.DOCUMENTO
}

/** Di chi, o dove, e quando: "Giulia, oggi". In una sezione [persona] il nome sarebbe di troppo. */
@Composable
private fun contesto(voce: ContenutoSintesi, famiglia: Famiglia, persona: Boolean): String {
    val giorno = giornoDetto(voce.creatoIl.giorno())
    if (voce.categoria == Categoria.nota) return stringResource(R.string.voce_nota, voce.creatoDa.nome, giorno)
    val persone = famiglia.membri.filter { it.id in voce.personeIds }.map { it.nome }
    val aree = famiglia.aree.filter { it.id in voce.areeIds }.map { it.nome }
    val dove = if (persona) aree else persone.ifEmpty { aree }
    return (dove + giorno).joinToString()
}

@Composable
fun RigaContenuto(voce: ContenutoSintesi, famiglia: Famiglia, apri: () -> Unit, persona: Boolean = false) = Riga(
    voce.titolo,
    Modifier.semantics { role = Role.Button },
    dettaglio = statoLettura(voce.stato, voce.elaborazione, voce.categoria) ?: contesto(voce, famiglia, persona),
    urgente = voce.stato == StatoContenuto.errore,
    premi = apri,
) { IconaSuFondo(icona(voce, famiglia.aree)) }
