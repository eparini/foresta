package app.foresta.famiglia

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.lifecycle.SavedStateHandle
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.ModificaEvento
import app.foresta.contratto.models.ModificaPagamento
import app.foresta.contratto.models.Ripetizione
import app.foresta.contratto.models.StatoEvento
import app.foresta.contratto.models.StatoPagamento
import app.foresta.contratto.models.TipoVoce
import app.foresta.dati.ErroreForesta
import app.foresta.dati.FiltroVoci
import app.foresta.famiglia.BackendFinto.Companion.membro
import app.foresta.famiglia.archivio.InArrivoModello
import app.foresta.famiglia.calendario.CalendarioModello
import app.foresta.famiglia.calendario.ErroriEvento
import app.foresta.famiglia.calendario.EventoModello
import app.foresta.famiglia.calendario.ModificaEventoModello
import app.foresta.famiglia.calendario.ModuloEvento
import app.foresta.famiglia.calendario.Vista
import app.foresta.famiglia.calendario.erroriDi
import app.foresta.famiglia.calendario.giorniOccupati
import app.foresta.famiglia.calendario.modificaDi
import app.foresta.famiglia.calendario.moduloDi
import app.foresta.famiglia.calendario.prossima
import app.foresta.famiglia.calendario.ricorre
import app.foresta.famiglia.comuni.Eliminato
import app.foresta.famiglia.comuni.oggiARoma
import app.foresta.famiglia.comuni.oraDa
import app.foresta.famiglia.contenuti.CestinoModello
import app.foresta.famiglia.contenuti.DettaglioModello
import app.foresta.famiglia.pagamenti.DatiPagamenti
import app.foresta.famiglia.pagamenti.ErroriPagamento
import app.foresta.famiglia.pagamenti.ModificaPagamentoModello
import app.foresta.famiglia.pagamenti.ModuloPagamento
import app.foresta.famiglia.pagamenti.PagamentiModello
import app.foresta.famiglia.pagamenti.PagamentoModello
import app.foresta.famiglia.pagamenti.VistaPagamenti
import app.foresta.famiglia.pagamenti.erroriDi
import app.foresta.famiglia.pagamenti.modificaDi
import app.foresta.famiglia.pagamenti.moduloDi
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TempoEDenaroTest {
    @get:Rule
    val banco = Banco()
    private val voci get() = banco.backend.voci
    private val sara = membro('S', "Sara", Colore.sole)
    private val oggi = LocalDate.of(2026, 12, 25)

    @Before
    fun entra() {
        voci.oggi = oggi
        banco.entra(sara)
    }

    private fun calendario(salvato: SavedStateHandle = SavedStateHandle()) = CalendarioModello(banco.foresta, salvato) { oggi }.also {
        it.voci.davanti(true)
        banco.fino(it.voci)
    }

    private fun CalendarioModello.titoli(): List<String> {
        banco.gira()
        banco.fino(voci)
        return voci.stato.value.dati!!.map { it.titolo }
    }

    // Calendario

    @Test
    fun `F-CAL-01 mese, agenda e filtri chiedono al server`() {
        voci.aggiungiEvento("Cena", oggi.plusDays(2), persone = setOf(sara.id))
        voci.aggiungiEvento("Gita", oggi.plusMonths(1), aree = setOf("area-scuola"))
        voci.aggiungiPagamento("Luce", 8_430, oggi.plusDays(3))
        val modello = calendario()
        assertEquals(listOf("Cena", "Luce"), modello.titoli())
        modello.tipo(TipoVoce.pagamento)
        assertEquals(listOf("Luce"), modello.titoli())
        modello.tipo(null)
        modello.filtra(FiltroVoci(membroId = sara.id))
        assertEquals(listOf("Cena"), modello.titoli())
        modello.vista(Vista.AGENDA)
        modello.filtra(FiltroVoci(areaId = "area-scuola"))
        assertEquals(listOf("Gita"), modello.titoli())
    }

    @Test
    fun `F-CAL-01 l'agenda si allunga fino a un anno, dentro il limite del server`() {
        voci.aggiungiEvento("Lontano", oggi.plusMonths(11))
        val modello = calendario()
        modello.vista(Vista.AGENDA)
        assertEquals(emptyList<String>(), modello.titoli())
        repeat(5) {
            modello.altri()
            modello.titoli()
        }
        assertEquals(listOf("Lontano"), modello.titoli())
        assertEquals(12, modello.scelte.value.mesi)
        assertNull(modello.voci.stato.value.errore)
    }

    @Test
    fun `F-CAL-01 scegliere un giorno dello stesso mese non rilegge, cambiare mese si`() {
        val salvato = SavedStateHandle()
        val modello = calendario(salvato)
        val lette = banco.richieste("GET", "calendario")
        modello.giorno(LocalDate.of(2026, 12, 3))
        banco.gira()
        assertEquals(lette, banco.richieste("GET", "calendario"))
        modello.mese(YearMonth.of(2027, 1))
        assertEquals(LocalDate.of(2027, 1, 1), modello.scelte.value.scelto)
        modello.titoli()
        assertEquals(lette + 1, banco.richieste("GET", "calendario"))
        // Android chiude l'app: si ritrova lo stesso mese.
        assertEquals(YearMonth.of(2027, 1), calendario(salvato).scelte.value.mese)
        modello.mese(YearMonth.of(2026, 12))
        assertEquals(oggi, modello.scelte.value.scelto)
    }

    @Test
    fun `F-CAL-04 le ricorrenze si vedono ogni volta e un evento lungo occupa tutti i suoi giorni`() {
        voci.aggiungiEvento("Piscina", LocalDate.of(2026, 12, 2), "17:00") { copy(ripetizione = Ripetizione(Ripetizione.Ogni.settimana)) }
        voci.aggiungiEvento("Vacanza", LocalDate.of(2026, 12, 30)) { copy(giornoFine = LocalDate.of(2027, 1, 2)) }
        val modello = calendario()
        assertEquals(6, modello.titoli().size)
        val dicembre = giorniOccupati(modello.voci.stato.value.dati!!, YearMonth.of(2026, 12))
        assertEquals(setOf(2, 9, 16, 23, 30, 31), dicembre.map { it.dayOfMonth }.toSet())
        modello.mese(YearMonth.of(2027, 1))
        modello.titoli()
        val gennaio = giorniOccupati(modello.voci.stato.value.dati!!, YearMonth.of(2027, 1))
        assertTrue(gennaio.map { it.dayOfMonth }.containsAll(listOf(1, 2, 6)))
    }

    @Test
    fun `senza rete il calendario di prima resta e poi si aggiorna`() {
        voci.aggiungiEvento("Cena", oggi)
        val modello = calendario()
        banco.backend.offline = true
        modello.voci.aggiorna()
        banco.finche("errore") { modello.voci.stato.value.errore is ErroreForesta.ReteAssente }
        assertEquals(1, modello.voci.stato.value.dati!!.size)
    }

    @Test
    fun `oggi e quello di Roma`() {
        val notte = Clock.fixed(Instant.parse("2026-12-24T23:30:00Z"), ZoneOffset.UTC)
        assertEquals(LocalDate.of(2026, 12, 25), oggiARoma(notte))
    }

    @Test
    fun `F-CAL-01 passata la mezzanotte chi guardava oggi guarda il giorno nuovo, chi ne aveva scelto un altro no`() {
        val modello = calendario()
        val lette = banco.richieste("GET", "calendario")
        modello.giornoNuovo(oggi)
        banco.gira()
        assertEquals("lo stesso giorno", lette, banco.richieste("GET", "calendario"))
        modello.giornoNuovo(oggi.plusDays(1))
        assertEquals(oggi.plusDays(1) to oggi.plusDays(1), modello.scelte.value.run { da to scelto })
        modello.titoli()
        assertEquals("cambia chi è in ritardo", lette + 1, banco.richieste("GET", "calendario"))
        modello.giorno(LocalDate.of(2026, 12, 3))
        modello.giornoNuovo(oggi.plusDays(2))
        assertEquals(LocalDate.of(2026, 12, 3), modello.scelte.value.scelto)
        modello.titoli()
        modello.vista(Vista.AGENDA)
        assertEquals(oggi.plusDays(2), modello.scelte.value.giorni.first)
    }

    // Evento

    @Test
    fun `F-CAL-04 un giorno è una ricorrenza solo se l'evento ci torna`() {
        val fine = LocalDate.of(2027, 1, 31)
        fun evento(ogni: Ripetizione.Ogni?, finoAl: LocalDate? = null) =
            voci.aggiungiEvento("Rata", fine) { copy(ripetizione = ogni?.let { Ripetizione(it, finoAl) }) }
        fun giorno(testo: String) = LocalDate.parse(testo)
        assertEquals(listOf(true, false), listOf("2027-01-31", "2027-02-07").map { evento(null).ricorre(giorno(it)) })
        val settimana = evento(Ripetizione.Ogni.settimana, giorno("2027-02-14"))
        assertEquals(
            listOf(false, true, true, false, true, false),
            listOf("2027-01-24", "2027-01-31", "2027-02-07", "2027-02-08", "2027-02-14", "2027-02-21").map { settimana.ricorre(giorno(it)) },
        )
        val mese = evento(Ripetizione.Ogni.mese)
        assertEquals(
            listOf(true, true, false, true),
            listOf("2027-02-28", "2027-03-31", "2027-03-28", "2027-04-30").map { mese.ricorre(giorno(it)) },
        )
        val anno = evento(Ripetizione.Ogni.anno)
        assertEquals(listOf(true, false, false), listOf("2030-01-31", "2030-02-28", "2026-01-31").map { anno.ricorre(giorno(it)) })
    }

    @Test
    fun `F-CAL-04 si mostra la prima ricorrenza non ancora finita`() {
        fun giorno(testo: String) = LocalDate.parse(testo)
        fun evento(ogni: Ripetizione.Ogni?, inizio: String, finoAl: String? = null, fine: String? = null) =
            voci.aggiungiEvento("Rata", giorno(inizio)) {
                copy(ripetizione = ogni?.let { Ripetizione(it, finoAl?.let(::giorno)) }, giornoFine = fine?.let(::giorno))
            }
        val mese = evento(Ripetizione.Ogni.mese, "2026-08-31")
        assertEquals(
            listOf("2026-08-31", "2026-08-31", "2026-09-30", "2026-09-30", "2026-10-31", "2027-02-28", "2027-03-31"),
            listOf("2026-01-01", "2026-08-31", "2026-09-01", "2026-09-30", "2026-10-01", "2027-02-10", "2027-03-01").map { mese.prossima(giorno(it)).toString() },
        )
        val settimana = evento(Ripetizione.Ogni.settimana, "2026-12-02", finoAl = "2026-12-20")
        assertEquals(
            listOf("2026-12-09", "2026-12-16", "2026-12-16", "2026-12-16"),
            listOf("2026-12-03", "2026-12-10", "2026-12-17", "2027-06-01").map { settimana.prossima(giorno(it)).toString() },
        )
        // La ricorrenza dell'ultimo mese cadrebbe dopo la fine.
        assertEquals(giorno("2026-11-30"), evento(Ripetizione.Ogni.mese, "2026-08-31", finoAl = "2026-12-10").prossima(giorno("2027-01-05")))
        assertEquals(giorno("2027-05-04"), evento(Ripetizione.Ogni.anno, "2020-05-04").prossima(giorno("2026-12-25")))
        // Un evento lungo è ancora in corso.
        val lungo = evento(Ripetizione.Ogni.mese, "2026-10-30", fine = "2026-11-02")
        assertEquals(giorno("2026-11-30"), lungo.prossima(giorno("2026-12-03")))
        assertEquals(giorno("2026-12-30"), lungo.prossima(giorno("2026-12-04")))
        assertEquals("non si ripete", giorno("2026-10-01"), evento(null, "2026-10-01").prossima(oggi))
    }

    private fun modulo(id: String?, salvato: SavedStateHandle = SavedStateHandle()) =
        ModificaEventoModello(banco.foresta, banco.operazioni, salvato, id, oggi).also { m -> banco.finche("modulo") { m.stato.value.modulo != null } }

    @Test
    fun `F-CAL-02 F-CAL-04 si crea un evento che si ripete, e una risposta persa non ne crea due`() {
        val modello = modulo(null)
        modello.titolo.setTextAndPlaceCursorAtEnd(" Piscina ")
        modello.ora.setTextAndPlaceCursorAtEnd("17")
        modello.cambia { copy(ogni = Ripetizione.Ogni.settimana, finoAl = oggi.plusMonths(2), persone = setOf(sara.id)) }
        repeat(4) { banco.backend.guasti += 500 }
        repeat(5) {
            if (!modello.stato.value.concluso) modello.salva()
            banco.fino(modello)
        }
        assertTrue(modello.stato.value.concluso)
        assertTrue(banco.richieste("POST", "eventi") >= 5)
        val evento = voci.tuttiEventi.single()
        assertEquals("Piscina" to "17:00", evento.titolo to evento.ora)
        assertEquals(Ripetizione(Ripetizione.Ogni.settimana, oggi.plusMonths(2)), evento.ripetizione)
        assertEquals(1, banco.backend.richieste.filter { it.url.encodedPath == "/v1/eventi" }.map { it.headers["Idempotency-Key"] }.toSet().size)
    }

    @Test
    fun `gli errori del modulo si dicono prima di inviare`() {
        val modello = modulo(null)
        modello.salva()
        banco.gira()
        assertEquals(R.string.errore_titolo_vuoto, modello.stato.value.errori.titolo)
        assertEquals(0, banco.richieste("POST", "eventi"))
        val giusto = ModuloEvento("Cena", giorno = oggi, ora = "20", oraFine = "22.30")
        assertEquals(ErroriEvento(), erroriDi(giusto))
        assertEquals(R.string.errore_ora, erroriDi(giusto.copy(ora = "25")).ora)
        assertEquals(R.string.errore_ora_inizio, erroriDi(giusto.copy(ora = "")).oraFine)
        assertEquals(R.string.errore_periodo, erroriDi(giusto.copy(oraFine = "19")).oraFine)
        assertNull(erroriDi(giusto.copy(oraFine = "1", giornoFine = oggi.plusDays(1))).oraFine)
        assertEquals(R.string.errore_periodo, erroriDi(giusto.copy(giornoFine = oggi.minusDays(1))).giornoFine)
        assertEquals(R.string.errore_periodo, erroriDi(giusto.copy(ogni = Ripetizione.Ogni.mese, finoAl = oggi.minusDays(1))).finoAl)
        assertEquals(R.string.errore_giorno, erroriDi(giusto.copy(giorno = null)).giorno)
        // Una settimana bianca può tornare ogni settimana solo se finisce prima di ricominciare.
        val lungo = giusto.copy(ogni = Ripetizione.Ogni.settimana, giornoFine = oggi.plusDays(6))
        assertNull(erroriDi(lungo).giornoFine)
        assertEquals(R.string.errore_ripetizione, erroriDi(lungo.copy(giornoFine = oggi.plusDays(7))).giornoFine)
        assertNull(erroriDi(lungo.copy(giornoFine = oggi.plusDays(7), ogni = Ripetizione.Ogni.mese)).giornoFine)
    }

    @Test
    fun `le ore si scrivono come si dicono`() {
        assertEquals(listOf("16:30", "16:30", "09:00", null, null, null), listOf("16.30", "16:30", " 9 ", "24", "16.60", "le 4").map(::oraDa))
    }

    @Test
    fun `si inviano solo i campi cambiati, e quelli tolti si dicono`() {
        val evento = voci.aggiungiEvento("Cena", oggi, "20:00") {
            copy(oraFine = "22:00", giornoFine = oggi, ripetizione = Ripetizione(Ripetizione.Ogni.anno))
        }
        val uguale = moduloDi(evento)
        assertNull(modificaDi(evento, uguale))
        assertEquals(ModificaEvento(titolo = "Pranzo"), modificaDi(evento, uguale.copy(titolo = "Pranzo ")))
        assertEquals(
            ModificaEvento(campiDaAzzerare = setOf(ModificaEvento.CampiDaAzzerare.ora, ModificaEvento.CampiDaAzzerare.oraFine, ModificaEvento.CampiDaAzzerare.ripetizione)),
            modificaDi(evento, uguale.copy(ora = "", oraFine = "", ogni = null)),
        )
        val pagamento = voci.aggiungiPagamento("Luce", 8_430, oggi, "Energia")
        val suo = moduloDi(pagamento)
        assertNull(modificaDi(pagamento, suo))
        assertEquals(
            ModificaPagamento(importoCentesimi = 9_000, campiDaAzzerare = setOf(ModificaPagamento.CampiDaAzzerare.fornitore, ModificaPagamento.CampiDaAzzerare.scadenza)),
            modificaDi(pagamento, suo.copy(importo = "90", fornitore = " ", scadenza = null)),
        )
        // Chi ha pagato si invia solo se è pagato.
        assertNull(modificaDi(pagamento, suo.copy(pagatoIl = oggi)))
    }

    @Test
    fun `se intanto un altro lo cambia, le due modifiche si uniscono e si chiede di ricontrollare`() {
        val id = voci.aggiungiEvento("Cena", oggi, "20:00").id
        val modello = modulo(id)
        voci.cambiaEvento(id) { copy(ora = "21:00") }
        modello.titolo.setTextAndPlaceCursorAtEnd("Cena da Sara")
        modello.salva()
        banco.fino(modello)
        assertEquals(R.string.errore_versione, modello.azione.value.avviso)
        assertEquals("Cena da Sara" to "21.00", modello.titolo.text.toString() to modello.ora.text.toString())
        modello.salva()
        banco.fino(modello)
        assertTrue(modello.stato.value.concluso)
        assertEquals("Cena da Sara" to "21:00", voci.evento(id).run { titolo to ora })
    }

    @Test
    fun `cio che e scritto nel modulo resta se Android chiude l'app`() {
        val id = voci.aggiungiEvento("Cena", oggi).id
        val salvato = SavedStateHandle()
        val prima = modulo(id, salvato)
        prima.titolo.setTextAndPlaceCursorAtEnd("Cena da Sara")
        prima.cambia { copy(persone = setOf(sara.id)) }
        @Suppress("RestrictedApi")
        val dopo = modulo(id, SavedStateHandle.createHandle(salvato.savedStateProvider().saveState(), null))
        assertEquals("Cena da Sara", dopo.titolo.text.toString())
        assertEquals(setOf(sara.id), dopo.stato.value.modulo!!.persone)
        assertEquals(voci.evento(id).etag, dopo.stato.value.base!!.etag)
    }

    @Test
    fun `F-ELI-01 un evento eliminato si annulla`() {
        val id = voci.aggiungiEvento("Cena", oggi).id
        val calendario = calendario()
        val modello = EventoModello(banco.foresta, banco.operazioni, id)
        modello.elimina()
        banco.fino(modello)
        assertTrue(modello.concluso.value)
        assertEquals(Eliminato(Eliminato.Tipo.EVENTO, id), banco.operazioni.eliminato.value)
        assertEquals(emptyList<String>(), calendario.titoli())
        val annulla = CestinoModello(banco.foresta, banco.operazioni)
        annulla.ripristina(banco.operazioni.eliminato.value!!)
        banco.fino(annulla)
        assertNull(voci.evento(id).eliminatoIl)
        assertNull(banco.operazioni.eliminato.value)
        assertEquals(listOf("Cena"), calendario.titoli())
    }

    // Pagamenti

    private fun pagamenti(filtro: FiltroVoci = FiltroVoci(), salvato: SavedStateHandle = SavedStateHandle()) =
        PagamentiModello(banco.foresta, salvato, filtro) { oggi }.also {
        it.dati.davanti(true)
        banco.fino(it.dati)
    }

    private inline fun <reified T : DatiPagamenti> PagamentiModello.letti(): T {
        banco.gira()
        banco.fino(dati)
        return dati.stato.value.dati as T
    }

    private fun pagato(causale: String, centesimi: Long, il: LocalDate, area: String = "area-casa") =
        voci.aggiungiPagamento(causale, centesimi, fornitore = "Fornitore $causale", stato = StatoPagamento.pagato, area = area) {
            copy(pagatoIl = il, pagatoDa = app.foresta.contratto.models.Autore(sara.id, "Sara"))
        }

    @Test
    fun `F-PAG-10 le tre viste, con i totali del server`() {
        voci.aggiungiPagamento("Luce", 8_430, oggi.plusDays(3))
        voci.aggiungiPagamento("Mensa", 6_200, oggi.plusDays(5))
        voci.aggiungiPagamento("Estero", 9_900, oggi) { copy(valuta = "USD") }
        voci.aggiungiPagamento("Idraulico", 12_000, da = banco.backend.contenuti.aggiungi("Fattura"), saldato = true)
        pagato("Bollo", 21_460, LocalDate.of(2026, 12, 3))
        pagato("Bollo 2025", 20_000, LocalDate.of(2025, 6, 3))
        pagato("Dopo", 5_000, LocalDate.of(2025, 12, 28))
        val modello = pagamenti()
        modello.letti<DatiPagamenti.DaPagare>().run {
            assertEquals(14_630L to 1, pagina.totaleCentesimi to pagina.altreValute)
            assertEquals(listOf("Idraulico"), proposte.map { it.causale })
        }
        modello.vista(VistaPagamenti.PAGATI)
        assertEquals(listOf("Bollo"), modello.letti<DatiPagamenti.Pagati>().pagina.voci.map { it.causale })
        modello.vista(VistaPagamenti.SPESE)
        modello.letti<DatiPagamenti.Spese>().riepilogo.run {
            assertEquals(21_460L, periodo.totaleCentesimi)
            // Solo fino al 25 dicembre dell'anno prima.
            assertEquals(20_000L to LocalDate.of(2025, 12, 25), precedente.totaleCentesimi to precedente.al)
            assertEquals(1, proposte.numero)
        }
        modello.anno(2025)
        assertEquals(25_000L, modello.letti<DatiPagamenti.Spese>().riepilogo.periodo.totaleCentesimi)
        modello.mese(YearMonth.of(2025, 6))
        assertEquals(listOf("Bollo 2025"), modello.letti<DatiPagamenti.Pagati>().pagina.voci.map { it.causale })
    }

    @Test
    fun `F-PAG-08 le spese di una persona o di un'area sono solo le sue`() {
        val giorno = LocalDate.of(2026, 12, 3)
        pagato("Bollo", 10_000, giorno, "area-auto")
        voci.cambiaPagamento(pagato("Mensa", 2_000, giorno, "area-scuola").id) { copy(personeIds = setOf(sara.id)) }
        voci.cambiaPagamento(pagato("Revisione", 300, giorno, "area-auto").id) { copy(personeIds = setOf(sara.id)) }
        val modello = pagamenti()
        modello.vista(VistaPagamenti.SPESE)
        fun totale(filtro: FiltroVoci): Pair<Long, Set<String>> {
            modello.filtra(filtro)
            return modello.letti<DatiPagamenti.Spese>().riepilogo.run { periodo.totaleCentesimi to perArea.map { it.areaId }.toSet() }
        }
        assertEquals(12_300L to setOf("area-auto", "area-scuola"), totale(FiltroVoci()))
        assertEquals(2_300L to setOf("area-auto", "area-scuola"), totale(FiltroVoci(membroId = sara.id)))
        assertEquals(10_300L to setOf("area-auto"), totale(FiltroVoci(areaId = "area-auto")))
        assertEquals(300L to setOf("area-auto"), totale(FiltroVoci(sara.id, "area-auto")))
    }

    @Test
    fun `F-PAG-10 il filtro scelto resta se Android chiude l'app, anche se si era partiti da una sezione`() {
        voci.aggiungiPagamento("Luce", 100, oggi, area = "area-casa")
        voci.aggiungiPagamento("Bollo", 200, oggi, area = "area-auto")
        val salvato = SavedStateHandle()
        val sezione = FiltroVoci(areaId = "area-casa")
        pagamenti(sezione, salvato).filtra(FiltroVoci(areaId = "area-auto"))
        @Suppress("RestrictedApi")
        fun riaperta(da: SavedStateHandle) = SavedStateHandle.createHandle(da.savedStateProvider().saveState(), null)
        val dopo = riaperta(salvato)
        assertEquals(listOf("Bollo"), pagamenti(sezione, dopo).letti<DatiPagamenti.DaPagare>().pagina.voci.map { it.causale })
        // Anche se si era tolto del tutto.
        pagamenti(sezione, dopo).filtra(FiltroVoci())
        assertEquals(300L, pagamenti(sezione, riaperta(dopo)).letti<DatiPagamenti.DaPagare>().pagina.totaleCentesimi)
    }

    @Test
    fun `un pagamento nuovo non nasce in un'area archiviata`() {
        banco.backend.cambiaAreaAltrove("area-auto") { copy(archiviata = true) }
        kotlinx.coroutines.runBlocking { banco.foresta.aggiorna() }
        fun area(id: String) = ModificaPagamentoModello(banco.foresta, banco.operazioni, SavedStateHandle(), null, FiltroVoci(areaId = id)) { oggi }.stato.value.modulo!!.area
        assertEquals("area-casa" to null, area("area-casa") to area("area-auto"))
    }

    @Test
    fun `una lista lunga si legge a pagine e il totale e sempre di tutti`() {
        repeat(150) { voci.aggiungiPagamento("P$it", 100, oggi.plusDays(it.toLong())) }
        val modello = pagamenti()
        assertEquals(30 to 15_000L, modello.letti<DatiPagamenti.DaPagare>().pagina.run { voci.size to totaleCentesimi })
        modello.altri()
        modello.letti<DatiPagamenti.DaPagare>()
        modello.altri()
        modello.letti<DatiPagamenti.DaPagare>().pagina.run {
            assertEquals(150, voci.size)
            assertNull(cursoreSuccessivo)
        }
    }

    private fun dettaglio(id: String) = PagamentoModello(banco.foresta, banco.operazioni, id).also {
        it.pagamento.davanti(true)
        banco.fino(it.pagamento)
    }

    @Test
    fun `F-PAG-04 pagato e ritorno, con chi e quando dal server`() {
        val id = voci.aggiungiPagamento("Luce", 8_430, oggi.minusDays(2)).id
        assertTrue(voci.pagamento(id).inRitardo)
        val modello = dettaglio(id)
        modello.segnaPagato()
        banco.fino(modello)
        voci.pagamento(id).run {
            assertEquals(StatoPagamento.pagato, stato)
            assertEquals(oggi to banco.backend.io.membroId, pagatoIl to pagatoDa!!.membroId)
        }
        modello.segnaDaPagare()
        banco.fino(modello)
        assertEquals(StatoPagamento.da_pagare, voci.pagamento(id).stato)
        assertNull(voci.pagamento(id).pagatoIl)
    }

    @Test
    fun `F-PAG-04 se intanto e cambiato non si segna senza riguardarlo`() {
        val id = voci.aggiungiPagamento("Luce", 8_430, oggi).id
        val modello = dettaglio(id)
        voci.cambiaPagamento(id) { copy(importoCentesimi = 10_000) }
        modello.segnaPagato()
        banco.fino(modello)
        assertEquals(R.string.voce_cambiata, modello.azione.value.avviso)
        assertEquals(StatoPagamento.da_pagare, voci.pagamento(id).stato)
        banco.finche("riletto") { modello.pagamento.stato.value.dati?.importoCentesimi == 10_000L }
        modello.segnaPagato()
        banco.fino(modello)
        assertEquals(StatoPagamento.pagato, voci.pagamento(id).stato)
    }

    @Test
    fun `F-PAG-05 la ricevuta si collega e si scollega`() {
        val id = voci.aggiungiPagamento("Luce", 8_430, oggi).id
        val ricevuta = banco.backend.contenuti.aggiungi("Ricevuta")
        val modello = dettaglio(id)
        modello.collega(ricevuta.id)
        banco.fino(modello)
        assertTrue(modello.concluso.value)
        assertEquals("Ricevuta", voci.pagamento(id).ricevuta!!.titolo)
        dettaglio(id).run {
            scollega()
            banco.fino(this)
        }
        assertNull(voci.pagamento(id).ricevuta)
    }

    @Test
    fun `F-PAG-04 un pagamento scritto a mano nasce anche pagato, e chi e quando si cambiano`() {
        val modello = ModificaPagamentoModello(banco.foresta, banco.operazioni, SavedStateHandle(), null, FiltroVoci(areaId = "area-casa")) { oggi }
        modello.causale.setTextAndPlaceCursorAtEnd("Spesa")
        modello.importo.setTextAndPlaceCursorAtEnd("84,30")
        modello.pagato(true)
        modello.cambia { copy(pagatoDa = sara.id, pagatoIl = oggi.minusDays(1)) }
        modello.salva()
        banco.fino(modello)
        assertTrue(modello.stato.value.concluso)
        val nato = voci.tuttiPagamenti.single()
        assertEquals(listOf(8_430L, "Sara", oggi.minusDays(1)), listOf(nato.importoCentesimi, nato.pagatoDa!!.nome, nato.pagatoIl))
        val cambio = ModificaPagamentoModello(banco.foresta, banco.operazioni, SavedStateHandle(), nato.id) { oggi }
        banco.finche("modulo") { cambio.stato.value.modulo != null }
        cambio.cambia { copy(pagatoIl = oggi) }
        cambio.salva()
        banco.fino(cambio)
        assertEquals("Sara" to oggi, voci.pagamento(nato.id).run { pagatoDa!!.nome to pagatoIl })
    }

    @Test
    fun `gli errori del pagamento`() {
        val giusto = ModuloPagamento("Luce", importo = "84,30", area = "area-casa")
        assertEquals(ErroriPagamento(), erroriDi(giusto, oggi))
        assertEquals(R.string.errore_causale, erroriDi(giusto.copy(causale = " "), oggi).causale)
        assertNull(erroriDi(giusto.copy(causale = "", fornitore = "Energia"), oggi).causale)
        assertEquals(R.string.errore_importo_limite, erroriDi(giusto.copy(importo = "0"), oggi).importo)
        assertEquals(R.string.errore_importo, erroriDi(giusto.copy(importo = "tanto"), oggi).importo)
        assertEquals(R.string.errore_area, erroriDi(giusto.copy(area = null), oggi).area)
        assertEquals(R.string.errore_futuro, erroriDi(giusto.copy(pagato = true, pagatoIl = oggi.plusDays(1)), oggi).pagatoIl)
    }

    // Sezione e contenuto

    @Test
    fun `F-SEZ-02 in arrivo prima chi e in ritardo, in fondo chi non ha scadenza, solo della sezione`() {
        voci.aggiungiPagamento("Senza data", 100, area = "area-casa")
        voci.aggiungiPagamento("In ritardo", 100, oggi.minusDays(4), area = "area-casa")
        voci.aggiungiPagamento("Altra area", 100, oggi, area = "area-auto")
        voci.aggiungiEvento("Riunione", oggi.plusDays(1), aree = setOf("area-casa"))
        pagato("Fatto", 100, oggi)
        val modello = InArrivoModello(banco.foresta, FiltroVoci(areaId = "area-casa")) { oggi }
        modello.prossime.davanti(true)
        banco.fino(modello.prossime)
        assertEquals(
            listOf("In ritardo", "Riunione", "Senza data"),
            modello.prossime.stato.value.dati!!.map { it.evento?.titolo ?: it.pagamento!!.causale },
        )
    }

    @Test
    fun `F-ELI-04 i collegati confermati si eliminano solo se si chiede, e tornano con il contenuto`() {
        fun nascita(titolo: String): Triple<String, String, String> {
            val contenuto = banco.backend.contenuti.aggiungi(titolo)
            return Triple(
                contenuto.id,
                voci.aggiungiEvento("Recita", oggi, da = contenuto, stato = StatoEvento.confermato).id,
                voci.aggiungiPagamento("Biglietti", 1_000, oggi, da = contenuto, stato = StatoPagamento.da_pagare).id,
            )
        }
        val (primo, evento, pagamento) = nascita("Circolare")
        val (secondo, resta, _) = nascita("Altra")
        fun elimina(id: String, collegati: Boolean) = DettaglioModello(banco.foresta, banco.operazioni, banco.dipendenze.file, id).run {
            elimina(collegati)
            banco.fino(this)
        }
        elimina(primo, true)
        elimina(secondo, false)
        assertNotNull(voci.evento(evento).eliminatoIl)
        assertNotNull(voci.pagamento(pagamento).eliminatoIl)
        assertNull(voci.evento(resta).eliminatoIl)
        CestinoModello(banco.foresta, banco.operazioni).run {
            ripristina(primo)
            banco.fino(this)
        }
        assertNull(voci.evento(evento).eliminatoIl)
        assertNull(voci.pagamento(pagamento).eliminatoIl)
    }

    @Test
    fun `F-SEZ-04 il contenuto si rilegge quando cambia un suo collegato`() {
        val contenuto = banco.backend.contenuti.aggiungi("Bolletta")
        val p = voci.aggiungiPagamento("Luce", 8_430, oggi, da = contenuto, stato = StatoPagamento.da_pagare)
        val modello = DettaglioModello(banco.foresta, banco.operazioni, banco.dipendenze.file, contenuto.id)
        modello.visibile(true)
        banco.finche("letto") { modello.stato.value.contenuto?.collegati?.pagamenti?.size == 1 }
        modello.segnaPagato(modello.stato.value.contenuto!!.collegati.pagamenti.single())
        banco.finche("riletto") { modello.stato.value.contenuto!!.collegati.pagamenti.single().stato == StatoPagamento.pagato }
        assertNotEquals(p.etag, voci.pagamento(p.id).etag)
    }
}
