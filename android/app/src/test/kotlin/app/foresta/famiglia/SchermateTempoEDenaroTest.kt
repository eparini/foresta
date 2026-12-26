package app.foresta.famiglia

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import app.foresta.contratto.models.Autore
import app.foresta.contratto.models.Categoria
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.Contenuto
import app.foresta.contratto.models.Pagamento
import app.foresta.contratto.models.PaginaPagamenti
import app.foresta.contratto.models.Riepilogo
import app.foresta.contratto.models.RiepilogoPerAreaInner
import app.foresta.contratto.models.RiepilogoPerFornitoreInner
import app.foresta.contratto.models.RiepilogoPerMeseInner
import app.foresta.contratto.models.RiepilogoProposte
import app.foresta.contratto.models.Ripetizione
import app.foresta.contratto.models.StatoEvento
import app.foresta.contratto.models.StatoPagamento
import app.foresta.contratto.models.TipoVoce
import app.foresta.contratto.models.TotalePeriodo
import app.foresta.contratto.models.VoceCalendario
import app.foresta.dati.Dati
import app.foresta.dati.ErroreForesta
import app.foresta.dati.FiltroContenuti
import app.foresta.dati.FiltroVoci
import app.foresta.dati.Lettura
import app.foresta.famiglia.BackendFinto.Companion.membro
import app.foresta.famiglia.archivio.Prossima
import app.foresta.famiglia.archivio.Raccolta
import app.foresta.famiglia.archivio.SezioneContenuto
import app.foresta.famiglia.archivio.inArrivo
import app.foresta.famiglia.calendario.AzioniCalendario
import app.foresta.famiglia.calendario.Calendario
import app.foresta.famiglia.calendario.CalendarioContenuto
import app.foresta.famiglia.calendario.CalendarioModello
import app.foresta.famiglia.calendario.EventoContenuto
import app.foresta.famiglia.calendario.ModificaEvento
import app.foresta.famiglia.calendario.ModificaEventoModello
import app.foresta.famiglia.calendario.ScelteCalendario
import app.foresta.famiglia.calendario.VersoCalendario
import app.foresta.famiglia.calendario.Vista
import app.foresta.famiglia.comuni.Barra
import app.foresta.famiglia.comuni.FiltroPersoneAree
import app.foresta.famiglia.comuni.Letto
import app.foresta.famiglia.comuni.LocalOggi
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.comuni.Scheda
import app.foresta.famiglia.comuni.StatoAzione
import app.foresta.famiglia.contenuti.AzioniCollegati
import app.foresta.famiglia.contenuti.DettaglioContenuto
import app.foresta.famiglia.contenuti.StatoElenco
import app.foresta.famiglia.pagamenti.AzioniPagamenti
import app.foresta.famiglia.pagamenti.AzioniPagamento
import app.foresta.famiglia.pagamenti.DatiPagamenti
import app.foresta.famiglia.pagamenti.ModificaPagamento
import app.foresta.famiglia.pagamenti.ModificaPagamentoModello
import app.foresta.famiglia.pagamenti.PagamentiContenuto
import app.foresta.famiglia.pagamenti.PagamentoContenuto
import app.foresta.famiglia.pagamenti.RigaPagamento
import app.foresta.famiglia.pagamenti.SceltePagamenti
import app.foresta.famiglia.pagamenti.VersoPagamenti
import app.foresta.famiglia.pagamenti.VersoPagamento
import app.foresta.famiglia.pagamenti.VistaPagamenti
import app.foresta.famiglia.proposte.ProposteContenuto
import app.foresta.famiglia.proposte.StatoProposte
import app.foresta.famiglia.proposte.VersoProposte
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config

/** Come [SchermateTest], per calendario e pagamenti. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(qualifiers = "w360dp-h4000dp-mdpi")
class SchermateTempoEDenaroTest(private val scala: Float) {
    @get:Rule
    val compose = createComposeRule()
    private val oggi = LocalDate.of(2026, 12, 23)
    private val giulia = membro('G', "Giulia", Colore.petalo)
    private val sara = membro('S', "Sara", Colore.sole)
    private val finto = BackendFinto().also { it.close() }.conFamiglia(giulia, sara)
    private val voci = finto.voci.also { it.oggi = oggi }
    private val famiglia = finto.famiglia!!
    private val lettura = Lettura(Dati(finto.io, famiglia, null, Instant.parse("2026-12-23T09:00:00Z")))
    private val fermo = StatoAzione()
    private val rete = ErroreForesta.ReteAssente(IOException())
    private val fatto = mutableListOf<String>()

    private fun verifica(schermata: @Composable () -> Unit) =
        compose.verifica(scala) { CompositionLocalProvider(LocalOggi provides { oggi }, schermata) }
    private fun c(testo: String) = compose.onAllNodes(hasText(testo, substring = true) or hasContentDescription(testo, substring = true)).onFirst().assertExists()
    private fun nonC(testo: String) =
        assertEquals(testo, 0, compose.onAllNodes(hasText(testo, substring = true) or hasContentDescription(testo, substring = true)).fetchSemanticsNodes().size)
    private fun premi(testo: String) = compose.onNode(hasText(testo) and hasClickAction()).performClick()

    // Calendario

    private fun evento(titolo: String, giorno: LocalDate, ora: String? = null, persone: Set<String> = emptySet(), fine: LocalDate? = null) =
        VoceCalendario(TipoVoce.evento, titolo, titolo, giorno, ora, fine, null, false, null, null, null, false, persone, emptySet())

    private fun scadenza(titolo: String, giorno: LocalDate, centesimi: Long, ritardo: Boolean = false, valuta: String = "EUR") = VoceCalendario(
        TipoVoce.pagamento, titolo, titolo, giorno, null, null, null, false, centesimi, valuta, StatoPagamento.da_pagare, ritardo, emptySet(), setOf("area-casa"),
    )

    private val dicembre = listOf(
        scadenza("Condominio", LocalDate.of(2026, 12, 20), 10_000, ritardo = true),
        evento("Recita di Natale", oggi, "16:30", setOf(giulia.id)),
        evento("Cena della vigilia", LocalDate.of(2026, 12, 24), "20:00"),
        evento("Settimana bianca", LocalDate.of(2026, 12, 27), fine = LocalDate.of(2027, 1, 2)),
        scadenza("Bolletta della luce", LocalDate.of(2026, 12, 28), 8_430),
    )

    private fun calendario(scelte: ScelteCalendario, letto: Letto<List<VoceCalendario>>) = verifica {
        CalendarioContenuto(
            lettura, scelte, letto,
            AzioniCalendario({ fatto += "$it" }, { fatto += "$it" }, { fatto += "$it" }, { fatto += "$it" }, { fatto += "$it" }, { fatto += "altri" }, { fatto += "riprova" }),
            VersoCalendario({ id, g -> fatto += "$id $g" }, { fatto += it }, { fatto += "nuovo $it" }),
        )
    }

    private val mese = ScelteCalendario(Vista.MESE, oggi, oggi)

    @Test
    fun `F-CAL-01 il mese con l'elenco da oggi`() {
        calendario(mese, Letto(dicembre))
        c("Dicembre 2026")
        nonC("Condominio") // Prima di oggi: si vede toccando il suo giorno.
        c("Recita di Natale, mercoledì 23 dicembre, alle 16.30, Giulia")
        c("Cena della vigilia, giovedì 24 dicembre, alle 20.00, Tutta la famiglia")
        c("Settimana bianca, domenica 27 dicembre, Tutta la famiglia, fino a sabato 2 gennaio 2027")
        c("Bolletta della luce, lunedì 28 dicembre, 84 euro e 30, Da pagare")
        c("giovedì 31 dicembre, con voci")
        compose.onNodeWithContentDescription("Mese seguente").performClick()
        premi("Nuovo evento")
        compose.onNode(hasContentDescription("Recita di Natale", substring = true) and hasClickAction()).performClick()
        assertEquals(listOf("2027-01", "nuovo 2026-12-23", "Recita di Natale 2026-12-23"), fatto)
        compose.fotografa("calendario-$scala")
    }

    @Test
    fun `F-CAL-02 un importo in altra valuta non si legge in euro`() {
        calendario(mese, Letto(listOf(scadenza("Hotel", oggi, 12_000, valuta = "USD"))))
        c("USD")
        nonC("€")
        nonC("euro")
    }

    @Test
    fun `F-PAG-05 di una proposta collegata si apre l'altro pagamento, di una scartata no`() {
        val p = voci.aggiungiPagamento("Luce", 8_430, da = nota, stato = StatoPagamento.scartato) { copy(abbinatoA = "ALTRO") }.copy(abbinatoA = "ALTRO")
        pagamento(p)
        nonC("Scartato")
        premi("Collegato a un altro pagamento")
        assertEquals(listOf("pagamento ALTRO"), fatto)
    }

    @Test
    fun `la barra ha tre schede e il pulsante per aggiungere`() {
        verifica { Barra(Scheda.CALENDARIO, { fatto += it.name }, { fatto += "aggiungi" }) }
        listOf("Home", "Calendario", "Archivio").forEach(::premi)
        compose.onNodeWithContentDescription("Aggiungi").performClick()
        assertEquals(listOf("HOME", "CALENDARIO", "ARCHIVIO", "aggiungi"), fatto)
        compose.fotografa("barra-$scala")
    }

    @Test
    fun `F-PAG-03 in ritardo si dice a parole`() {
        calendario(mese.copy(scelto = LocalDate.of(2026, 12, 20)), Letto(dicembre))
        c("In ritardo, scadeva domenica 20 dicembre")
        c("Da domenica 20 dicembre")
    }

    @Test
    fun `F-CAL-01 l'agenda per mesi, vuota e con un filtro`() {
        calendario(mese.copy(vista = Vista.AGENDA), Letto(dicembre + evento("Dentista", LocalDate.of(2027, 1, 14), "15:00")))
        c("Gennaio 2027")
        c("Mostra altri 3 mesi")
        compose.fotografa("agenda-$scala")
    }

    @Test
    fun `F-CAL-01 un evento lungo già cominciato c'è ancora, nel mese che si guarda`() {
        val lungo = evento("Mercatini", LocalDate.of(2026, 11, 28), fine = LocalDate.of(2027, 1, 6))
        calendario(mese, Letto(listOf(lungo)))
        c("Mercatini, sabato 28 novembre, Tutta la famiglia, fino a mercoledì 6 gennaio 2027")
        listOf("martedì 1 dicembre, con voci", "giovedì 31 dicembre, con voci").forEach(::c)
    }

    @Test
    fun `F-CAL-01 nell'agenda un evento già cominciato sta nel primo mese`() {
        calendario(mese.copy(vista = Vista.AGENDA), Letto(listOf(evento("Mercatini", LocalDate.of(2026, 11, 28), fine = LocalDate.of(2027, 1, 6)))))
        c("Dicembre 2026")
        nonC("Novembre 2026")
    }

    @Test
    fun `F-CAL-01 con l'app aperta oltre mezzanotte si comincia dal giorno nuovo`() {
        var adesso = oggi
        val foresta = finto.foresta(DepositoFinto("refresh"))
        val modello = CalendarioModello(foresta, SavedStateHandle()) { adesso }
        compose.setContent {
            CompositionLocalProvider(LocalOggi provides { adesso }) {
                Calendario(modello, lettura, VersoCalendario({ _, _ -> }, {}, { fatto += "$it" }))
            }
        }
        c("Da oggi")
        adesso = oggi.plusDays(1)
        compose.mainClock.advanceTimeBy(61_000)
        compose.waitForIdle()
        c("Da oggi")
        premi("Nuovo evento")
        assertEquals(listOf("2026-12-24"), fatto)
    }

    @Test
    fun `F-CAL-01 agenda vuota`() {
        calendario(mese.copy(vista = Vista.AGENDA), Letto(emptyList()))
        c("Niente nei prossimi 3 mesi")
    }

    @Test
    fun `F-CAL-01 senza rete e senza dati si puo riprovare`() {
        calendario(mese, Letto(errore = rete))
        premi("Riprova")
        assertEquals(listOf("riprova"), fatto)
    }

    @Test
    fun `F-CAL-01 senza rete e senza dati il mese vuoto ha il suo avviso, l'agenda un messaggio solo`() {
        val senzaRete = lettura.copy(errore = rete)
        var letto by mutableStateOf(Letto<List<VoceCalendario>>(errore = rete))
        var scelte by mutableStateOf(mese)
        compose.mostra(scala) {
            CalendarioContenuto(senzaRete, scelte, letto, AzioniCalendario({}, {}, {}, {}, {}, {}, {}), VersoCalendario({ _, _ -> }, {}, {}))
        }
        c("Non riesco a leggere i dati")
        c("Sei offline")
        scelte = mese.copy(vista = Vista.AGENDA)
        compose.waitForIdle()
        c("Non riesco a leggere i dati")
        nonC("Sei offline")
        letto = Letto(inCorso = true) // Mentre si riprova.
        compose.waitForIdle()
        nonC("Sei offline")
        letto = Letto(dicembre)
        compose.waitForIdle()
        c("Sei offline")
    }

    @Test
    fun `F-CAL-01 senza rete restano i dati di prima`() {
        calendario(mese, Letto(dicembre, errore = rete, alle = Instant.parse("2026-12-23T09:00:00Z")))
        c("Sei offline")
        c("Recita di Natale")
    }

    @Test
    fun `F-CAL-01 il filtro dice che cosa si guarda e si cambia`() {
        verifica { FiltroPersoneAree(famiglia, FiltroVoci(giulia.id, "area-casa")) { fatto += "${it.membroId} ${it.areaId}" } }
        c("Solo Giulia, Casa")
        premi("Filtra")
        premi("Sara")
        premi("Auto")
        assertEquals(listOf("${sara.id} area-casa", "${giulia.id} area-auto"), fatto)
    }

    // Evento

    private val nota = finto.contenuti.aggiungi("Dentista spostato", Categoria.nota)

    private fun evento(e: app.foresta.contratto.models.Evento, giorno: LocalDate? = null, letto: Letto<app.foresta.contratto.models.Evento> = Letto(e)) = verifica {
        EventoContenuto(
            letto, e, famiglia, fermo, giorno, {}, { fatto += "modifica" }, { fatto += "elimina" }, { fatto += "ripristina" }, { fatto += "riproponi" },
            { id, pagina -> fatto += "$id $pagina" },
        )
    }

    private fun dentista(stato: StatoEvento = StatoEvento.confermato) = voci.aggiungiEvento(
        "Dentista", LocalDate.of(2027, 1, 14), "15:00", da = nota, stato = stato, citazione = "Il dentista ha spostato Giulia a giovedì 14 gennaio alle 15",
        persone = setOf(giulia.id), aree = setOf("area-salute"),
    )

    @Test
    fun `F-CAL-10 il dettaglio dell'evento apre il contenuto da cui nasce`() {
        evento(voci.evento(dentista().id))
        c("giovedì 14 gennaio 2027, alle 15.00, Tra 22 giorni")
        c("Un giorno prima e il giorno stesso")
        c("Salute")
        compose.onNode(hasText("Nota «Dentista spostato»") and hasClickAction()).performClick()
        premi("Modifica")
        premi("Elimina evento")
        assertEquals(listOf("${nota.id} null", "modifica", "elimina"), fatto)
        compose.fotografa("evento-$scala")
    }

    @Test
    fun `F-CAL-04 di una ricorrenza si vede il giorno toccato`() {
        val e = voci.aggiungiEvento("Vacanza", oggi) {
            copy(ripetizione = Ripetizione(Ripetizione.Ogni.anno, LocalDate.of(2030, 12, 31)), giornoFine = oggi.plusDays(2))
        }
        evento(e, LocalDate.of(2027, 12, 23))
        c("giovedì 23 dicembre 2027, Tutto il giorno, Fino a sabato 25 dicembre 2027, Tra 365 giorni")
        c("Ogni anno, fino a martedì 31 dicembre 2030")
        c("vale per tutte le ricorrenze")
    }

    @Test
    fun `F-CAL-02 un evento spostato mostra il giorno nuovo, non quello da cui si è arrivati`() {
        evento(voci.evento(dentista().id), oggi)
        c("giovedì 14 gennaio 2027, alle 15.00, Tra 22 giorni")
        nonC("23 dicembre")
    }

    @Test
    fun `F-ELI-01 un evento eliminato si ripristina`() {
        val e = dentista()
        voci.cambiaEvento(e.id) { copy(eliminatoIl = voci.decisione(Autore(sara.id, "Sara")).il) }
        evento(voci.evento(e.id))
        nonC("Modifica")
        premi("Ripristina")
        assertEquals(listOf("ripristina"), fatto)
    }

    @Test
    fun `uno scartato si riprende`() {
        evento(voci.evento(dentista(StatoEvento.scartato).id))
        premi("Rimetti tra quelli da confermare")
        assertEquals(listOf("riproponi"), fatto)
    }

    @Test
    fun `F-CAL-02 il modulo dell'evento`() {
        val foresta = finto.foresta(DepositoFinto("refresh"))
        val modello = ModificaEventoModello(foresta, Operazioni(foresta), SavedStateHandle(), null, oggi)
        modello.cambia { copy(ogni = Ripetizione.Ogni.mese) }
        verifica { ModificaEvento(modello, lettura) {} }
        premi("Salva")
        c("Scrivi un titolo")
        c("Fino al")
        compose.fotografa("modulo-evento-$scala")
    }

    // Pagamenti

    private fun pagina(vararg voci: Pagamento, altreValute: Int = 0, cursore: String? = null) =
        PaginaPagamenti(voci.toList(), cursore, voci.sumOf { it.importoCentesimi }, voci.size, altreValute)

    private fun pagamenti(vista: VistaPagamenti, dati: DatiPagamenti?, errore: ErroreForesta? = null) = verifica {
        val verso = VersoProposte({}, {}, { _, _ -> })
        PagamentiContenuto(
            lettura, SceltePagamenti(vista, YearMonth.of(2026, 12), FiltroVoci(giulia.id, "area-casa")), Letto(dati, errore = errore),
            AzioniPagamenti({ fatto += "$it" }, { fatto += "$it" }, { fatto += "$it" }, {}, { fatto += "altri" }, { fatto += "riprova" }),
            {},
            VersoPagamenti({ fatto += it }, { fatto += "nuovo ${it.membroId} ${it.areaId}" }, verso),
        ) { ProposteContenuto(it, StatoProposte(), fermo, null, { _, s -> fatto += "$s" }, {}, {}, verso) }
    }

    private val luce = voci.aggiungiPagamento("Bolletta della luce", 8_430, LocalDate.of(2026, 12, 28), area = "area-bollette")
    private val mensa = voci.aggiungiPagamento("Mensa scolastica", 6_200, LocalDate.of(2026, 12, 30), area = "area-scuola")

    @Test
    fun `F-PAG-10 da pagare, con totale e proposte`() {
        val idraulico = voci.aggiungiPagamento("Idraulico", 12_000, da = nota)
        pagamenti(VistaPagamenti.DA_PAGARE, DatiPagamenti.DaPagare(pagina(luce, mensa, altreValute = 1), listOf(idraulico)))
        c("146 euro e 30")
        c("2 pagamenti entro mercoledì 30")
        c("1 pagamento è in un’altra valuta e non è nel totale")
        c("Bolletta della luce, Scade lunedì 28, 84 euro e 30")
        premi("Già pagato")
        premi("Nuovo pagamento")
        assertEquals(listOf("PAGATO", "nuovo ${giulia.id} area-casa"), fatto)
        compose.fotografa("pagamenti-$scala")
    }

    @Test
    fun `F-PAG-03 un pagamento in ritardo lo dice, e il totale non promette una data`() {
        val vecchio = voci.aggiungiPagamento("Condominio", 10_000, LocalDate.of(2026, 12, 20))
        pagamenti(VistaPagamenti.DA_PAGARE, DatiPagamenti.DaPagare(pagina(vecchio, cursore = "30"), emptyList()))
        c("Condominio, In ritardo, scadeva domenica 20 dicembre, 100 euro")
        nonC("entro")
        nonC("Da confermare")
        premi("Mostra altri")
        assertEquals(listOf("altri"), fatto)
    }

    @Test
    fun `F-PAG-10 con altre pagine il totale non dice entro quando`() {
        pagamenti(VistaPagamenti.DA_PAGARE, DatiPagamenti.DaPagare(pagina(luce, mensa, cursore = "30"), emptyList()))
        c("2 pagamenti")
        nonC("entro")
    }

    @Test
    fun `F-PAG-05 una proposta collegata non si dice scartata nemmeno in elenco`() {
        val p = voci.aggiungiPagamento("Luce", 8_430, da = nota, stato = StatoPagamento.scartato).copy(abbinatoA = "ALTRO")
        verifica { RigaPagamento(p, famiglia) {} }
        c("Collegato a un altro pagamento")
        nonC("Scartato")
    }

    @Test
    fun `F-PAG-10 niente da pagare`() {
        pagamenti(VistaPagamenti.DA_PAGARE, DatiPagamenti.DaPagare(pagina(), emptyList()))
        c("Niente da pagare")
    }

    @Test
    fun `F-PAG-10 pagati per mese`() {
        val bollo = voci.aggiungiPagamento("Bollo", 21_460, stato = StatoPagamento.pagato) {
            copy(pagatoDa = Autore(sara.id, "Sara"), pagatoIl = LocalDate.of(2026, 12, 3))
        }
        pagamenti(VistaPagamenti.PAGATI, DatiPagamenti.Pagati(pagina(bollo)))
        c("Bollo, Pagato da Sara, 3 dicembre, 214 euro e 60")
        nonC("Mese seguente")
        compose.onNodeWithContentDescription("Mese precedente").performClick()
        assertEquals(listOf("2026-11"), fatto)
    }

    @Test
    fun `senza rete e senza dati si puo riprovare`() {
        pagamenti(VistaPagamenti.PAGATI, null, rete)
        premi("Riprova")
        assertEquals(listOf("riprova"), fatto)
    }

    private fun riepilogo(anno: Int, al: LocalDate, prima: LocalDate, proposte: Int = 0) = Riepilogo(
        TotalePeriodo(LocalDate.of(anno, 1, 1), al, 153_000, 12),
        TotalePeriodo(LocalDate.of(anno - 1, 1, 1), prima, 102_000, 9),
        listOf(RiepilogoPerAreaInner("area-bollette", 100_000, 102_000), RiepilogoPerAreaInner("area-casa", 53_000, 0)),
        listOf(RiepilogoPerFornitoreInner("Energia inventata", 100_000, 90_000), RiepilogoPerFornitoreInner(null, 53_000, 12_000)),
        listOf(RiepilogoPerMeseInner(3, 153_000)),
        RiepilogoProposte(proposte, 12_000),
        0,
    )

    @Test
    fun `F-PAG-07 F-PAG-08 le spese dicono con che periodo si confrontano e che le proposte le cambierebbero`() {
        pagamenti(VistaPagamenti.SPESE, DatiPagamenti.Spese(riepilogo(2026, oggi, LocalDate.of(2025, 12, 23), proposte = 1)))
        c("1530 euro")
        c("Rispetto a 1.020,00\u00A0€ nello stesso periodo del 2025")
        c("Casa, 530 euro, Nessuna spesa nello stesso periodo del 2025")
        c("Senza fornitore")
        nonC("in tutto il")
        c("1 pagamento da confermare")
        premi("Guarda")
        compose.onNode(hasContentDescription("Marzo", substring = true) and hasClickAction()).performClick()
        assertEquals(listOf("DA_PAGARE", "2026-03"), fatto)
        compose.fotografa("spese-$scala")
    }

    @Test
    fun `F-PAG-07 un anno finito si confronta con tutto quello prima`() {
        pagamenti(VistaPagamenti.SPESE, DatiPagamenti.Spese(riepilogo(2025, LocalDate.of(2025, 12, 31), LocalDate.of(2024, 12, 31))))
        c("Rispetto a 1.020,00\u00A0€ in tutto il 2024")
        nonC("stesso periodo")
        nonC("da confermare")
    }

    private fun pagamento(p: Pagamento, azione: StatoAzione = fermo) = verifica {
        PagamentoContenuto(
            Letto(p), p, famiglia, azione,
            AzioniPagamento({ fatto += "pagato" }, { fatto += "da pagare" }, { fatto += "scollega" }, { fatto += "elimina" }, {}, {}),
            {},
            VersoPagamento({ fatto += "modifica" }, { fatto += "ricevuta" }, { id, _ -> fatto += id }, { fatto += "pagamento $it" }),
        )
    }

    @Test
    fun `F-PAG-04 F-PAG-05 il dettaglio da pagare`() {
        pagamento(voci.aggiungiPagamento("Luce", 8_430, LocalDate.of(2026, 12, 20), "Energia inventata", nota, StatoPagamento.da_pagare, "area-bollette"))
        c("In ritardo, scadeva domenica 20 dicembre")
        listOf("Segna pagato", "Modifica", "Elimina pagamento").forEach(::premi)
        compose.onNode(hasText("Collega la ricevuta") and hasClickAction()).performClick()
        assertEquals(listOf("pagato", "modifica", "elimina", "ricevuta"), fatto)
        c("Da dove arriva")
        compose.fotografa("pagamento-$scala")
    }

    @Test
    fun `F-PAG-04 F-PAG-05 il dettaglio pagato, con la ricevuta`() {
        val p = voci.aggiungiPagamento("Luce", 8_430, stato = StatoPagamento.pagato) {
            copy(pagatoDa = Autore(sara.id, "Sara"), pagatoIl = LocalDate.of(2026, 12, 3), ricevuta = app.foresta.contratto.models.Fonte(nota.id, null, null, null, null, true))
        }
        pagamento(p, StatoAzione(avviso = R.string.voce_cambiata))
        c("Pagato da Sara")
        c("giovedì 3 dicembre")
        premi("Torna da pagare")
        premi("Scollega")
        compose.onNode(hasText("Dentista spostato", substring = true) and hasClickAction()).performClick()
        assertEquals(listOf("da pagare", "scollega", nota.id), fatto)
    }

    @Test
    fun `F-PAG-04 il modulo del pagamento`() {
        val foresta = finto.foresta(DepositoFinto("refresh"))
        val modello = ModificaPagamentoModello(foresta, Operazioni(foresta), SavedStateHandle(), null) { oggi }
        verifica { ModificaPagamento(modello, lettura) {} }
        premi("È già pagato")
        c("Chi ha pagato")
        premi("Salva")
        listOf("Scrivi per che cosa, oppure il fornitore", "Scrivi un importo, per esempio 84,30", "Scegli un’area").forEach(::c)
        compose.fotografa("modulo-pagamento-$scala")
    }

    // Sezione e contenuto

    @Test
    fun `F-SEZ-02 la sezione comincia con cio che e in arrivo`() {
        val prossime = listOf(Prossima(evento = dicembre[1]), Prossima(pagamento = mensa))
        verifica {
            SezioneContenuto(
                Raccolta.Persona(giulia.id), lettura, StatoElenco(FiltroContenuti(membroId = giulia.id), emptyList()), "", { _, _ -> }, {}, {}, {}, {}, {}, {},
            ) {
                inArrivo(Letto(prossime), famiglia, {}, VersoCalendario({ id, _ -> fatto += id }, { fatto += it }, {})) { fatto += "tutti" }
            }
        }
        compose.onNode(hasContentDescription("Recita di Natale, mercoledì 23 dicembre, alle 16.30, Oggi") and hasClickAction()).performClick()
        compose.onNode(hasContentDescription("Mensa scolastica, Scade mercoledì 30", substring = true) and hasClickAction()).performClick()
        premi("Pagamenti")
        assertEquals(listOf("Recita di Natale", mensa.id, "tutti"), fatto)
        compose.fotografa("sezione-$scala")
    }

    /** Vecchio di giorni diversi: vale la data più vecchia tra ciò che si vede. */
    @Test
    fun `F-SEZ-02 cio che e in arrivo dice se non e aggiornato`() {
        val ieri = Instant.parse("2026-12-24T09:00:00Z")
        val vecchio = Instant.parse("2026-12-05T09:00:00Z")
        val guasto = ErroreForesta.ReteAssente(IOException())
        val filtro = FiltroContenuti(membroId = giulia.id)
        var elenco by mutableStateOf(StatoElenco(filtro, emptyList()))
        val arrivo = Letto(listOf(Prossima(pagamento = mensa)), errore = guasto, alle = vecchio)
        compose.mostra(scala) {
            SezioneContenuto(Raccolta.Persona(giulia.id), lettura, elenco, "", { _, _ -> }, {}, {}, {}, {}, {}, {}, arrivo) {
                inArrivo(arrivo, famiglia, {}, VersoCalendario({ _, _ -> }, {}, {})) {}
            }
        }
        val riga = hasText("5 dicembre", substring = true) and hasText("offline", substring = true, ignoreCase = true)
        compose.onNode(riga).assertExists() // L'elenco è aggiornato.
        elenco = StatoElenco(filtro, emptyList(), errore = guasto, lettiAlle = ieri)
        compose.waitForIdle()
        compose.onNode(riga).assertExists()
        elenco = StatoElenco(filtro, null, errore = guasto) // Una pillola mai letta.
        compose.waitForIdle()
        compose.onNode(riga).assertExists()
    }

    private fun dettaglio(contenuto: Contenuto) = verifica {
        DettaglioContenuto(
            contenuto.copy(collegati = voci.collegati(contenuto.id)), null, famiglia, fermo, {}, {}, {}, {}, {}, { fatto += "elimina $it" }, {},
            collegati = AzioniCollegati({ fatto += "evento" }, { fatto += "pagamento" }, { fatto += "paga ${it.causale}" }) {
                fatto += "proposte ${it.size}"
            },
        )
    }

    @Test
    fun `F-SEZ-04 F-ELI-04 i collegati si vedono, si pagano e si chiede se eliminarli`() {
        val bolletta = finto.contenuti.aggiungi("Bolletta") { copy(elaborazione = elaborazione.copy(incompleta = true)) }
        voci.aggiungiPagamento("Luce", 8_430, oggi.plusDays(5), da = bolletta, stato = StatoPagamento.da_pagare)
        voci.aggiungiEvento("Lettura del contatore", oggi.plusDays(9), da = bolletta, stato = StatoEvento.confermato)
        dettaglio(bolletta)
        c("Non ho preso tutto")
        c("Luce. Scade lunedì 28")
        premi("Segna pagato")
        compose.onNode(hasText("Lettura del contatore") and hasClickAction()).performClick()
        premi("Sposta nel cestino")
        compose.onNode(hasText("Elimina anche 1 evento e 1 pagamento") and isToggleable()).performClick()
        compose.onNode(hasText("Sposta nel cestino") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        assertEquals(listOf("paga Luce", "evento", "elimina true"), fatto.filter { !it.startsWith("proposte") })
    }

    @Test
    fun `F-CAL-04 F-SEZ-04 di un evento collegato che si ripete si vede la prossima volta`() {
        val volantino = finto.contenuti.aggiungi("Volantino")
        fun evento(titolo: String, ripetizione: Ripetizione?) =
            voci.aggiungiEvento(titolo, oggi.minusDays(21), da = volantino, stato = StatoEvento.confermato) { copy(ripetizione = ripetizione) }
        evento("Nuoto", Ripetizione(Ripetizione.Ogni.settimana))
        evento("Corso finito", Ripetizione(Ripetizione.Ogni.settimana, oggi.minusDays(10)))
        evento("Gita", null)
        dettaglio(volantino)
        fun riga(titolo: String, giorno: String) = compose.onNode(hasText(titolo) and hasText(giorno) and hasClickAction()).assertExists()
        riga("Nuoto", "Oggi")
        riga("Corso finito", "Mercoledì 9") // Il 16 sarebbe dopo la fine.
        riga("Gita", "Mercoledì 2")
    }

    @Test
    fun `F-ELI-04 di un pagamento di cui e solo la ricevuta non si chiede nulla`() {
        val ricevuta = finto.contenuti.aggiungi("Ricevuta")
        voci.cambiaPagamento(luce.id) { copy(ricevuta = app.foresta.contratto.models.Fonte(ricevuta.id, null, null, null, null, true)) }
        dettaglio(ricevuta)
        premi("Sposta nel cestino")
        nonC("Elimina anche")
        compose.onNode(hasText("Sposta nel cestino") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        assertEquals("elimina false", fatto.last())
    }

    @Test
    fun `una decisione sola per schermata, prima le proposte`() {
        val fattura = finto.contenuti.aggiungi("Fattura")
        voci.aggiungiPagamento("Da fare", 100, oggi, da = fattura, stato = StatoPagamento.da_pagare)
        voci.aggiungiPagamento("Proposto", 100, oggi, da = fattura)
        dettaglio(fattura)
        nonC("Segna pagato")
        assertEquals("proposte 1", fatto.last())
    }


    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "scala {0}")
        fun scale() = listOf(1f, 2f)
    }
}
