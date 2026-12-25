package app.foresta.famiglia.pagamenti

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Famiglia
import app.foresta.contratto.models.Pagamento
import app.foresta.contratto.models.StatoPagamento
import app.foresta.dati.ErroreForesta
import app.foresta.dati.FiltroContenuti
import app.foresta.dati.Foresta
import app.foresta.dati.Lettura
import app.foresta.dati.Turno
import app.foresta.design.componenti.Azione
import app.foresta.design.componenti.AzioneDistruttiva
import app.foresta.design.componenti.CampoTesto
import app.foresta.design.componenti.PannelloDecisione
import app.foresta.design.componenti.Pulsante
import app.foresta.design.componenti.Riga
import app.foresta.design.componenti.SchedaElenco
import app.foresta.design.componenti.StatoVuoto
import app.foresta.design.componenti.StilePulsante
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.Arrivo
import app.foresta.famiglia.comuni.Avviso
import app.foresta.famiglia.comuni.DatiMancanti
import app.foresta.famiglia.comuni.Dato
import app.foresta.famiglia.comuni.Eliminato
import app.foresta.famiglia.comuni.Letto
import app.foresta.famiglia.comuni.Lettore
import app.foresta.famiglia.comuni.LocalOggi
import app.foresta.famiglia.comuni.ModelloAzioni
import app.foresta.famiglia.comuni.NonAggiornati
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.comuni.Pagina
import app.foresta.famiglia.comuni.PaginaElenco
import app.foresta.famiglia.comuni.PulsanteLargo
import app.foresta.famiglia.comuni.RigaApribile
import app.foresta.famiglia.comuni.RigaFonte
import app.foresta.famiglia.comuni.SchedaDati
import app.foresta.famiglia.comuni.StatoAzione
import app.foresta.famiglia.comuni.TitoloConAzione
import app.foresta.famiglia.comuni.blocco
import app.foresta.famiglia.comuni.giornoIntero
import app.foresta.famiglia.comuni.importo
import app.foresta.famiglia.comuni.importoLetto
import app.foresta.famiglia.comuni.nome
import app.foresta.famiglia.comuni.nomiAree
import app.foresta.famiglia.comuni.nomiPersone
import app.foresta.famiglia.comuni.periodo
import app.foresta.famiglia.comuni.scadenzaDetta
import app.foresta.famiglia.comuni.statoDi
import app.foresta.famiglia.comuni.statoLetto
import app.foresta.famiglia.contenuti.ElencoModello
import app.foresta.famiglia.contenuti.ElencoNonAggiornato
import app.foresta.famiglia.contenuti.RigaContenuto
import app.foresta.famiglia.contenuti.statoElenco
import app.foresta.famiglia.contenuti.voci
import app.foresta.famiglia.membri.NonCePiu
import app.foresta.famiglia.proposte.Proposta
import app.foresta.famiglia.proposte.Proposte
import app.foresta.famiglia.proposte.ProposteModello
import app.foresta.famiglia.proposte.VersoProposte
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Il dettaglio di un pagamento, e la scelta della sua ricevuta. */
class PagamentoModello(private val foresta: Foresta, private val operazioni: Operazioni, private val id: String) : ModelloAzioni(operazioni) {
    private val mio = foresta.turno
    val pagamento = Lettore(viewModelScope, foresta, foresta.voci.cambiamenti, foresta.contenuti.cambiamenti) { foresta.voci.pagamento(mio, id) }
    private val _concluso = MutableStateFlow(false)
    val concluso: StateFlow<Boolean> = _concluso.asStateFlow()

    fun segnaPagato() = cambia { mio, etag -> foresta.voci.segnaPagato(mio, id, etag) }
    fun segnaDaPagare() = cambia { mio, etag -> foresta.voci.segnaDaPagare(mio, id, etag) }
    fun scollega() = cambia { mio, etag -> foresta.voci.scollegaRicevuta(mio, id, etag) }

    /** Uno scartato si può riprendere. */
    fun riproponi() = cambia { mio, etag -> foresta.voci.riproponiPagamento(mio, id, etag) }

    fun collega(contenutoId: String) = cambia { mio, etag ->
        foresta.voci.collegaRicevuta(mio, id, etag, contenutoId).also { _concluso.value = true }
    }

    fun elimina() = esegui { mio ->
        foresta.voci.eliminaPagamento(mio, id)
        operazioni.eliminato(Eliminato(Eliminato.Tipo.PAGAMENTO, id))
        _concluso.value = true
    }

    fun ripristina() = esegui { mio -> pagamento.mostra(foresta.voci.ripristinaPagamento(mio, id)) }

    override fun testo(errore: ErroreForesta) =
        if (errore.codice == CodiceErrore.versione_superata) R.string.voce_cambiata else super.testo(errore)

    private fun cambia(chiedi: suspend (Turno, String) -> Pagamento) {
        val etag = pagamento.stato.value.dati?.etag ?: return
        esegui { mio -> pagamento.mostra(chiedi(mio, etag)) }
    }
}

/** Dove porta il dettaglio di un pagamento. */
class VersoPagamento(
    val modifica: () -> Unit,
    val ricevuta: () -> Unit,
    val contenuto: (String, Int?) -> Unit,
    val pagamento: (String) -> Unit,
)

class AzioniPagamento(
    val segnaPagato: () -> Unit,
    val segnaDaPagare: () -> Unit,
    val scollega: () -> Unit,
    val elimina: () -> Unit,
    val ripristina: () -> Unit,
    val riproponi: () -> Unit,
)

@Composable
fun DettaglioPagamento(modello: PagamentoModello, proposte: ProposteModello, lettura: Lettura, indietro: () -> Unit, vai: VersoPagamento) {
    val azione by statoDi(modello)
    val letto by statoLetto(modello.pagamento)
    val concluso by modello.concluso.collectAsStateWithLifecycle()
    LaunchedEffect(concluso) { if (concluso) indietro() }
    val famiglia = lettura.dati?.famiglia
    val pagamento = letto.dati
    when {
        letto.sparito -> NonCePiu(indietro)
        pagamento == null || famiglia == null ->
            Pagina(stringResource(R.string.pagamenti), indietro) { DatiMancanti(letto.errore, letto.inCorso, modello.pagamento::aggiorna) }
        else -> PagamentoContenuto(
            letto,
            pagamento,
            famiglia,
            azione,
            AzioniPagamento(
                modello::segnaPagato, modello::segnaDaPagare, modello::scollega, modello::elimina, modello::ripristina, modello::riproponi,
            ),
            indietro,
            vai,
        ) {
            Proposte(
                proposte,
                listOf(Proposta.DiPagamento(pagamento)),
                lettura.dati?.io?.membroId,
                VersoProposte(modifica = { vai.modifica() }, apri = null, fonte = null),
            )
        }
    }
}

@Composable
fun PagamentoContenuto(
    letto: Letto<Pagamento>,
    pagamento: Pagamento,
    famiglia: Famiglia,
    azione: StatoAzione,
    fai: AzioniPagamento,
    indietro: () -> Unit,
    vai: VersoPagamento,
    proposta: @Composable () -> Unit = {},
) {
    val oggi = LocalOggi.current()
    val eliminato = pagamento.eliminatoIl != null
    val scartato = pagamento.stato == StatoPagamento.scartato
    val confermato = !eliminato && (pagamento.stato == StatoPagamento.da_pagare || pagamento.stato == StatoPagamento.pagato)
    Pagina(
        pagamento.nome,
        indietro,
        azioni = {
            if (!eliminato && !scartato) Pulsante(stringResource(R.string.modifica), vai.modifica, stile = StilePulsante.CHIARO)
        },
        avviso = { NonAggiornati(letto.errore, letto.alle) },
        piede = {
            Avviso(azione.avviso)
            when {
                eliminato -> PulsanteLargo(stringResource(R.string.ripristina), fai.ripristina, abilitato = !azione.inCorso)
                scartato -> PulsanteLargo(stringResource(R.string.rimetti_tra_le_proposte), fai.riproponi, abilitato = !azione.inCorso)
                confermato ->
                    AzioneDistruttiva(stringResource(R.string.elimina_pagamento), fai.elimina, Modifier.fillMaxWidth(), abilitata = !azione.inCorso)
            }
        },
    ) {
        val valore = importo(pagamento.importoCentesimi, pagamento.valuta)
        when {
            eliminato -> SchedaElenco { Riga(stringResource(R.string.pagamento_eliminato)) }
            pagamento.abbinatoA != null -> SchedaElenco {
                RigaApribile(
                    stringResource(R.string.abbinato),
                    dettaglio = stringResource(R.string.abbinato_spiegazione),
                    premi = { vai.pagamento(pagamento.abbinatoA!!) },
                )
            }
            scartato -> SchedaElenco { Riga(stringResource(R.string.scartato), dettaglio = stringResource(R.string.scartato_spiegazione)) }
            pagamento.stato == StatoPagamento.da_pagare -> PannelloDecisione(
                scadenzaDetta(pagamento.scadenza, pagamento.inRitardo, oggi),
                valore,
                Azione(stringResource(R.string.segna_pagato), fai.segnaPagato),
                abilitato = !azione.inCorso,
            )
            pagamento.stato == StatoPagamento.pagato -> {
                SchedaElenco {
                    Riga(
                        stringResource(R.string.pagato_da, pagamento.pagatoDa?.nome ?: stringResource(R.string.qualcuno)),
                        dettaglio = pagamento.pagatoIl?.let { giornoIntero(it, oggi) },
                        valore = valore,
                        lettura = listOfNotNull(
                            stringResource(R.string.pagato_da, pagamento.pagatoDa?.nome ?: stringResource(R.string.qualcuno)),
                            pagamento.pagatoIl?.let { giornoIntero(it, oggi) },
                            importoLetto(pagamento.importoCentesimi, pagamento.valuta),
                        ).joinToString(),
                    )
                }
                PulsanteLargo(stringResource(R.string.torna_da_pagare), fai.segnaDaPagare, stile = StilePulsante.CHIARO, abilitato = !azione.inCorso)
            }
        }
        if (!eliminato) proposta()
        val area = nomiAree(famiglia, setOf(pagamento.areaId)).ifEmpty { stringResource(R.string.area_tolta) }
        SchedaDati(
            listOfNotNull(
                pagamento.fornitore?.let { Dato(stringResource(R.string.fornitore), it) },
                Dato(stringResource(R.string.importo), valore, importoLetto(pagamento.importoCentesimi, pagamento.valuta)),
                Dato(stringResource(R.string.scadenza), pagamento.scadenza?.let { giornoIntero(it, oggi) } ?: stringResource(R.string.no)),
                periodo(pagamento.periodoDa, pagamento.periodoA, oggi)?.let { Dato(stringResource(R.string.periodo), it) },
                Dato(stringResource(R.string.area), area),
                Dato(stringResource(R.string.per_chi), nomiPersone(famiglia, pagamento.personeIds)),
            ),
        )
        val ricevuta = pagamento.ricevuta
        if (ricevuta != null || confermato) {
            TitoloConAzione(
                stringResource(R.string.ricevuta),
                Azione(stringResource(R.string.scollega)) { if (!azione.inCorso) fai.scollega() }.takeIf { ricevuta != null && confermato },
            )
            SchedaElenco {
                if (ricevuta != null) {
                    RigaFonte(ricevuta, null, vai.contenuto)
                } else {
                    RigaApribile(
                        stringResource(R.string.collega_ricevuta),
                        dettaglio = stringResource(R.string.collega_ricevuta_testo),
                        premi = vai.ricevuta,
                    )
                }
            }
        }
        pagamento.provenienza?.let { Arrivo(it, vai.contenuto) }
    }
}

/** F-PAG-05: quale contenuto è la ricevuta. */
@Composable
fun ScegliRicevuta(modello: PagamentoModello, contenuti: ElencoModello, lettura: Lettura, indietro: () -> Unit) {
    val azione by statoDi(modello)
    val letto by statoLetto(modello.pagamento)
    val concluso by modello.concluso.collectAsStateWithLifecycle()
    LaunchedEffect(concluso) { if (concluso) indietro() }
    val elenco by statoElenco(contenuti)
    val famiglia = lettura.dati?.famiglia ?: return
    val cercato = rememberTextFieldState()
    LaunchedEffect(cercato.text.toString()) {
        delay(ATTESA_RICERCA)
        contenuti.filtra(FiltroContenuti(testo = cercato.text.trim().toString().takeIf { it.length >= 2 }))
    }
    if (letto.sparito) return NonCePiu(indietro)
    PaginaElenco(
        stringResource(R.string.collega_ricevuta),
        indietro,
        avviso = { ElencoNonAggiornato(lettura, elenco) },
        piede = if (azione.avviso == null) null else { { Avviso(azione.avviso) } },
    ) {
        blocco("cerca") { CampoTesto(stringResource(R.string.cerca_ricevuta), cercato) }
        voci(elenco, contenuti::aggiorna, contenuti::altre, vuoto = { StatoVuoto(stringResource(R.string.niente_con_filtro)) }) { voce ->
            RigaContenuto(voce, famiglia, { if (letto.dati != null) modello.collega(voce.id) })
        }
    }
}

private const val ATTESA_RICERCA = 300L
