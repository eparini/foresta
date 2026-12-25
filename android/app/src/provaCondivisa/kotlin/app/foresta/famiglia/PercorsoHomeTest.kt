package app.foresta.famiglia

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.foresta.contratto.models.Autore
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.Contenuto
import app.foresta.contratto.models.Novita
import app.foresta.contratto.models.Ruolo
import app.foresta.contratto.models.StatoEvento
import app.foresta.contratto.models.StatoPagamento
import app.foresta.contratto.models.TipoDocumento
import app.foresta.contratto.models.TipoVoce
import app.foresta.dati.BozzeCifrate
import app.foresta.dati.DepositoBozze
import app.foresta.dati.ErroreForesta
import app.foresta.design.TemaForesta
import app.foresta.famiglia.BackendFinto.Companion.membro
import app.foresta.famiglia.BackendFinto.Companion.ulid
import app.foresta.famiglia.comuni.LocalOggi
import app.foresta.famiglia.comuni.giornoPerEsteso
import app.foresta.famiglia.notifiche.Meta
import java.io.File
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Come [PercorsoCompletoTest], per il briefing e per ciò che si apre da una notifica. */
@RunWith(AndroidJUnit4::class)
class PercorsoHomeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()
    private val sara = membro('S', "Sara", Colore.sole, Ruolo.membro)
    private val giulia = membro('G', "Giulia", Colore.petalo)
    private val backend = BackendFinto().conFamiglia(sara, giulia)
    private val deposito = DepositoFinto("refresh")
    private val postino = PostinoFinto()

    /** Sull'emulatore quella vera, con il Keystore. */
    private val copia: DepositoBozze by lazy { if (conRobolectric) BozzeFinte() else BozzeCifrate(compose.activity.application, "prova") }

    @After
    fun chiudi() {
        listOf("casa", "briefing").forEach(copia::cancella)
        backend.close()
    }

    @Volatile
    private var giorno = oggiInventato()

    private fun apri(scala: Float = 1f): Dipendenze {
        val dipendenze = backend.segui(Dipendenze(backend.foresta(deposito, copia), GoogleFinto(), BozzeFinte(), compose.activity.application, postino = postino))
        compose.activity.mostraSempre {
            key(dipendenze) { // La seconda volta è un processo nuovo: i modelli di prima non ci sono più.
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, scala),
                    LocalOggi provides { giorno },
                    LocalViewModelStoreOwner provides rememberViewModelStoreOwner(),
                ) { TemaForesta { Radice(dipendenze) } }
            }
        }
        return dipendenze
    }

    private fun detto(testo: String) = hasText(testo, substring = true) or hasContentDescription(testo, substring = true)
    private fun quanti(cerca: SemanticsMatcher) = compose.onAllNodes(cerca).fetchSemanticsNodes().size
    private fun aspetta(testo: String) = compose.waitUntil(LIMITE) { quanti(detto(testo)) > 0 }
    private fun sparisce(testo: String) = compose.waitUntil(LIMITE) { quanti(detto(testo)) == 0 }
    private fun tocca(testo: String) {
        val comando = detto(testo) and hasClickAction() and isEnabled()
        compose.waitUntil(LIMITE) { quanti(comando) > 0 }
        val _ = runCatching { compose.onAllNodes(comando)[0].performScrollTo() }
        compose.onAllNodes(comando)[0].performClick()
    }

    private fun fotografa(nome: String) {
        compose.waitForIdle()
        val immagine = compose.onRoot().captureToImage().asAndroidBitmap()
        File(cartellaSchermate(compose.activity), "$nome.png").outputStream().use { immagine.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Come `design/anteprime/Main.png`. */
    private fun giornata() {
        val oggi = oggiInventato()
        val circolare = backend.contenuti.aggiungi("Circolare gita", aree = setOf("area-scuola"), autore = sara)
        backend.voci.aggiungiEvento("Gita al museo", oggi.plusDays(20), "08:15", da = circolare)
        backend.voci.aggiungiEvento("Cena dai nonni", oggi.plusDays(1), "20:00")
        backend.voci.aggiungiPagamento("Bolletta della luce", 8_430, oggi.plusDays(3), area = "area-bollette")
        backend.giornata.novita = listOf(Novita(Autore(sara.id, "Sara"), 2, setOf("area-scuola"), null, oggi))
        backend.giornata.introduzione = "Una giornata tranquilla"
    }

    @Test
    fun dallaDecisioneAllAgenda() { // F-HOM-01, F-HOM-02, F-HOM-05
        giornata()
        apri()
        aspetta("Una giornata tranquilla")
        aspetta("Gita al museo")
        aspetta("Bolletta della luce, scade")
        aspetta("Sara ha aggiunto 2 contenuti")
        aspetta("Chiedi a Foresta")
        fotografa("H-Home")
        tocca("Aggiungi al calendario")
        aspetta("aggiunto al calendario")
        assertEquals(StatoEvento.confermato, backend.voci.tuttiEventi.first().stato)
        tocca("Annulla")
        aspetta("Aggiungi al calendario")
        assertEquals(StatoEvento.proposto, backend.voci.tuttiEventi.first().stato)
        tocca("Cena dai nonni")
        sparisce("Chiedi a Foresta")
        aspetta("Cena dai nonni")
        tocca("Indietro")
        tocca("Bolletta della luce")
        sparisce("Chiedi a Foresta")
        aspetta("Bolletta della luce")
    }

    @Test
    fun leNovitaDiUnaPersonaSiFiltranoESiToglieIlFiltro() { // F-HOM-02
        val prima = OffsetDateTime.now(ZoneOffset.UTC).minusDays(3)
        backend.contenuti.aggiungi("Circolare gita", autore = sara)
        backend.contenuti.aggiungi("Certificato", autore = sara)
        backend.contenuti.aggiungi("Vecchia ricetta", autore = sara, quando = prima)
        backend.contenuti.aggiungi("Mio appunto")
        backend.giornata.novita = listOf(Novita(Autore(sara.id, "Sara"), 2, emptySet(), null, oggiInventato()))
        apri()
        tocca("Sara ha aggiunto 2 contenuti")
        aspetta("Aggiunti da Sara, da oggi")
        aspetta("Circolare gita")
        aspetta("Certificato")
        listOf("Vecchia ricetta", "Mio appunto", sara.id).forEach { assertEquals(it, 0, quanti(detto(it))) }
        fotografa("H-Novita")
        tocca("Togli i filtri")
        sparisce("Aggiunti da Sara")
        aspetta("Persone")
        compose.waitUntil(LIMITE) { backend.richieste.last { it.url.encodedPath == "/v1/contenuti" }.url.queryParameter("autoreId") == null }
    }

    @Test
    fun conIlTestoRaddoppiato() {
        giornata()
        apri(scala = 2f)
        aspetta("Gita al museo")
        fotografa("H-Home-200")
        suUnaRigaSua("Aggiungi al calendario", "Scarta")
    }

    @Test
    fun conIlTestoRaddoppiatoLaRicevutaSiLeggeTutta() { // F-PAG-05
        backend.voci.aggiungiPagamento("Bolletta della luce", 8_430, oggiInventato().plusDays(3), "Energia inventata")
        backend.voci.aggiungiPagamento("Luce", 8_430, null, "Energia inventata", ricevuta())
        apri(scala = 2f)
        aspetta("Sembra la ricevuta di «Bolletta della luce»")
        fotografa("H-Ricevuta-200")
        suUnaRigaSua("Collega", "Già pagato")
    }

    private fun ricevuta() = backend.contenuti.aggiungi("Ricevuta luce") { copy(tipoDocumento = TipoDocumento.ricevuta) }

    /** La prima alternativa sta sotto il pulsante principale, non accanto. */
    private fun suUnaRigaSua(testo: String, alternativa: String) {
        fun riquadro(t: String) = compose.onNode(hasText(t) and hasClickAction()).getUnclippedBoundsInRoot()
        val principale = riquadro(testo)
        val sotto = riquadro(alternativa)
        assertTrue("$principale $sotto", sotto.top >= principale.bottom && sotto.left == principale.left)
    }

    @Test
    fun laRicevutaDiceQualePagamentoESeCambiaSiRiguarda() { // F-HOM-05, F-PAG-05
        val oggi = oggiInventato()
        val luce = backend.voci.aggiungiPagamento("Bolletta della luce", 8_430, oggi.plusDays(3), "Energia inventata")
        val seconda = backend.voci.aggiungiPagamento("Luce di febbraio", 8_430, oggi.plusDays(10), "Energia inventata")
        val ricevuta = ricevuta()
        backend.voci.aggiungiPagamento("Luce", 8_430, null, "Energia inventata", ricevuta)
        val attese = mapOf(luce.id to CountDownLatch(1), seconda.id to CountDownLatch(1))
        backend.primaDiRispondere = { r -> if (r.method == "GET") attese[r.url.pathSegments.last()]?.await() }
        val collega = hasText("Collega") and hasClickAction()
        fun spento() {
            aspetta("Controllo quale")
            assertEquals(1, quanti(collega and isNotEnabled()))
            assertEquals(1, quanti(hasText("Già pagato") and hasClickAction() and isEnabled()))
        }
        try {
            val dipendenze = apri()
            spento()
            attese.getValue(luce.id).countDown()
            aspetta("Sembra la ricevuta di «Bolletta della luce»")
            assertEquals(1, quanti(collega and isEnabled()))
            fotografa("H-Ricevuta")

            // Quello che si vedeva ora è pagato: la stessa ricevuta sembra di un altro.
            runBlocking { dipendenze.foresta.run { voci.segnaPagato(turno, luce.id, luce.etag) } }
            aspetta("Nel frattempo è cambiata")
            spento()
            attese.getValue(seconda.id).countDown()
            aspetta("Sembra la ricevuta di «Luce di febbraio»")
            tocca("Collega")
            aspetta("ricevuta collegata")
            assertEquals(ricevuta.id, backend.voci.pagamento(seconda.id).ricevuta?.contenutoId)
            assertEquals(null, backend.voci.pagamento(luce.id).ricevuta)
        } finally {
            attese.values.forEach(CountDownLatch::countDown)
        }
    }

    @Test
    fun senzaReteLaHomeSiApreLoStesso() { // F-HOM-04
        giornata()
        apri()
        aspetta("Cena dai nonni")
        compose.waitUntil(LIMITE) { copia.leggi("briefing") != null && copia.leggi("casa") != null }
        backend.offline = true
        backend.giornata.introduzione = null
        val dopo = apri() // Come dopo un riavvio.
        aspetta("Cena dai nonni")
        aspetta("Sei offline")
        fotografa("H-Offline")
        // Fallisce anche la lettura della famiglia, che qui è troppo recente per ripartire da sola: chi resta
        // sulla Home non deve muoversi per rileggerla.
        runBlocking { dopo.foresta.aggiorna() }
        assertTrue(dopo.foresta.lettura.value.errore is ErroreForesta.ReteAssente)
        backend.offline = false
        sparisce("Sei offline") // Da sola, entro qualche secondo.
        dopo.operazioni.ambito.launch { dopo.foresta.esci(dopo.foresta.turno) }
        aspetta("Accedi con Google")
        compose.waitUntil(LIMITE) { copia.leggi("briefing") == null && copia.leggi("casa") == null }
    }

    private fun Dipendenze.apre(meta: Meta) {
        this.verso.value = Verso.Notifica(ulid('E'), meta)
        compose.waitUntil(LIMITE) { this.verso.value == null }
        compose.waitForIdle()
    }

    /** Con la [prima] aperta arriva la notifica della [seconda]: schermata, comandi e ritorno sono di quella che si vede. */
    private fun daVoceAVoce(prima: Meta, seconda: Meta, titoli: Pair<String, String>, comando: String, resto: () -> Unit = {}) {
        val dipendenze = apri()
        aspetta("Ciao, Ema")
        dipendenze.apre(prima)
        aspetta(titoli.first)
        dipendenze.apre(seconda)
        aspetta(titoli.second)
        sparisce(titoli.first)
        tocca(comando)
        compose.waitUntil(LIMITE) { quanti(hasText(titoli.second) and hasSetTextAction()) == 1 }
        assertEquals(0, quanti(detto(titoli.first)))
        resto()
        tocca("Indietro")
        aspetta(comando)
        aspetta(titoli.second)
        dipendenze.apre(seconda) // Di nuovo la stessa: non se ne apre un'altra.
        tocca("Indietro")
        aspetta(titoli.first)
        sparisce(titoli.second)
        tocca("Indietro")
        aspetta("Ciao, Ema")
    }

    @Test
    fun daUnContenutoAUnAltro() { // F-NOT-03
        val (uno, due) = listOf("Pagella inventata", "Referto inventato").map { backend.contenuti.aggiungi(it) }
        daVoceAVoce(Meta.Contenuto(uno.id), Meta.Contenuto(due.id), uno.titolo to due.titolo, "Correggi")
    }

    @Test
    fun daUnEventoAUnAltro() { // F-NOT-03, F-CAL-02
        val giorno = oggiInventato().plusDays(20)
        val (uno, due) = listOf("Dentista inventato", "Saggio inventato").map { backend.voci.aggiungiEvento(it, giorno) }
        fun meta(id: String) = Meta.Voce(TipoVoce.evento, id, giorno)
        daVoceAVoce(meta(uno.id), meta(due.id), uno.titolo to due.titolo, "Modifica")
    }

    @Test
    fun daUnPagamentoAUnAltro() { // F-NOT-03, F-PAG-04
        val giorno = oggiInventato().plusDays(20)
        val (uno, due) = listOf("Gas inventato", "Acqua inventata").map { backend.voci.aggiungiPagamento(it, 1_000, giorno) }
        fun meta(id: String) = Meta.Voce(TipoVoce.pagamento, id, giorno)
        daVoceAVoce(meta(uno.id), meta(due.id), uno.causale!! to due.causale!!, "Modifica")
    }

    @Test
    fun ilPagamentoCollegatoSiApre() { // F-PAG-05
        val luce = backend.voci.aggiungiPagamento("Bolletta inventata", 8_430, oggiInventato().plusDays(20), "Energia inventata")
        val proposta = backend.voci.aggiungiPagamento("Ricevuta trovata", 8_430, null, "Energia inventata", ricevuta())
        val dipendenze = apri()
        aspetta("Sembra la ricevuta di «Bolletta inventata»")
        tocca("Collega")
        aspetta("ricevuta collegata")
        dipendenze.apre(Meta.Voce(TipoVoce.pagamento, proposta.id, oggiInventato()))
        tocca("Collegato a un altro pagamento")
        aspetta("Bolletta inventata")
        aspetta("Torna da pagare")
        sparisce("Collegato a un altro pagamento")
        assertEquals(StatoPagamento.pagato, backend.voci.pagamento(luce.id).stato)
        tocca("Indietro")
        aspetta("Collegato a un altro pagamento")
    }

    @Test
    fun daUnGruppoAUnAltro() { // F-NOT-03
        val (uno, due) = listOf("Pagella inventata", "Referto inventato").map { backend.contenuti.aggiungi(it, autore = sara) }
        val dipendenze = apri()
        aspetta("Ciao, Ema")
        fun gruppo(contenuto: Contenuto) = Meta.Gruppo(backend.giornata.avvisa(Autore(sara.id, "Sara"), contenuto))
        dipendenze.apre(gruppo(uno))
        aspetta(uno.titolo)
        dipendenze.apre(gruppo(due))
        aspetta(due.titolo)
        sparisce(uno.titolo)
        tocca("Indietro")
        aspetta(uno.titolo)
        sparisce(due.titolo)
    }

    @Test
    fun conLaHomeApertaOltreMezzanotteCambiaIlGiorno() { // F-HOM-01
        backend.voci.aggiungiEvento("Cena dai nonni", giorno.plusDays(1), "20:00")
        apri()
        aspetta("Cena dai nonni, domani")
        aspetta(giornoPerEsteso(giorno))
        giorno = giorno.plusDays(1)
        backend.voci.oggi = giorno
        backend.voci.aggiungiEvento("Visita", giorno.plusDays(1))
        compose.mainClock.advanceTimeBy(61_000)
        aspetta("Cena dai nonni, oggi")
        aspetta(giornoPerEsteso(giorno))
        aspetta("Visita, domani") // Il briefing si rilegge.
    }

    @Test
    fun ilDoppioToccoApreUnaSchermataSola() {
        backend.voci.aggiungiPagamento("Gas inventato", 1_000, oggiInventato())
        apri()
        val riga = detto("Gas inventato") and hasClickAction()
        compose.waitUntil(LIMITE) { quanti(riga) == 1 }
        compose.onNode(riga).performTouchInput {
            click()
            click()
        }
        aspetta("Elimina pagamento")
        tocca("Indietro")
        aspetta("Ciao, Ema")
    }

    @Test
    fun ilToccoDiUnaNotificaApreSoloAChiEraDiretta() { // F-NOT-03
        val uno = backend.contenuti.aggiungi("Circolare gita", autore = sara)
        val due = backend.contenuti.aggiungi("Certificato", autore = sara)
        backend.contenuti.aggiungi("Di un altro giorno", autore = sara)
        val gruppo = backend.giornata.avvisa(Autore(sara.id, "Sara"), uno, due)
        val dipendenze = apri()
        aspetta("Ciao, Ema")
        fun verso(membroId: String, meta: Meta) {
            dipendenze.verso.value = Verso.Notifica(membroId, meta)
            compose.waitUntil(LIMITE) { dipendenze.verso.value == null }
            compose.waitForIdle()
        }
        verso(sara.id, Meta.Gruppo(gruppo))
        assertEquals(1, quanti(hasText("Ciao, Ema")))
        verso(ulid('E'), Meta.Gruppo(gruppo))
        aspetta("Circolare gita")
        aspetta("Certificato")
        assertEquals(0, quanti(detto("Di un altro giorno")))
        fotografa("H-Gruppo")
        verso(ulid('E'), Meta.Contenuto(uno.id))
        aspetta("Cosa ho letto")
        verso(ulid('E'), Meta.Home)
        aspetta("Ciao, Ema")
    }
}
