package app.foresta.design

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.foresta.design.componenti.Avanzamento
import app.foresta.design.componenti.Avatar
import app.foresta.design.componenti.Azione
import app.foresta.design.componenti.AzioneDistruttiva
import app.foresta.design.componenti.BarraNavigazione
import app.foresta.design.componenti.CampoChat
import app.foresta.design.componenti.CampoTesto
import app.foresta.design.componenti.Destinazione
import app.foresta.design.componenti.Divisorio
import app.foresta.design.componenti.DomandaChat
import app.foresta.design.componenti.FasciaHome
import app.foresta.design.componenti.FasciaSuperiore
import app.foresta.design.componenti.Filtri
import app.foresta.design.componenti.FoglioCondivisione
import app.foresta.design.componenti.IconaSuFondo
import app.foresta.design.componenti.MeseCalendario
import app.foresta.design.componenti.PannelloDecisione
import app.foresta.design.componenti.Pulsante
import app.foresta.design.componenti.PulsanteIcona
import app.foresta.design.componenti.Riga
import app.foresta.design.componenti.RigaErrore
import app.foresta.design.componenti.RigaEsito
import app.foresta.design.componenti.RigaOffline
import app.foresta.design.componenti.RigheInCaricamento
import app.foresta.design.componenti.RiquadroScelta
import app.foresta.design.componenti.RispostaChat
import app.foresta.design.componenti.SceltaColore
import app.foresta.design.componenti.SchedaAzione
import app.foresta.design.componenti.SchedaElenco
import app.foresta.design.componenti.StatoVuoto
import app.foresta.design.componenti.StilePulsante
import app.foresta.design.componenti.VoceLista
import java.time.LocalDate
import java.time.YearMonth

/** Tutti i componenti con dati inventati. Serve a design e prove, non fa parte dell'app finita. */
@Composable
fun Catalogo(modifier: Modifier = Modifier) {
    var destinazione by remember { mutableStateOf(Destinazione.HOME) }
    Column(modifier.fillMaxSize().background(Colori.radura)) {
        FasciaHome("Mercoledì 23 dicembre", "Oggi c’è la recita di Giulia, alle 16.30") {
            Avatar("Ema", ColorePersona.BOSCO)
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Decisione()
                Elenco()
                Sezione("Stati")
                RigaOffline("Sei offline. Dati aggiornati alle 14.20")
                RigheInCaricamento(2)
                StatoVuoto("Nessun documento per l’auto.", azione = Azione("Aggiungi il primo") {})
                Sezione("Calendario")
                Calendario()
                Sezione("Lista")
                Lista()
                Sezione("Chat")
                Chat()
                Sezione("Moduli")
                Moduli()
                Sezione("Condivisione")
                FoglioCondivisione("Sto caricando") {
                    Avanzamento(0.61f, "1,1 di 1,8 MB")
                    Pulsante("Chiudi", {}, stile = StilePulsante.CHIARO)
                }
            }
            FasciaSuperiore("Archivio", indietro = {})
        }
        CampoChat("Quanto ho speso di bollo?", {}, {}, Modifier.padding(horizontal = 16.dp))
        BarraNavigazione(destinazione, { destinazione = it }, {})
    }
}

@Composable
private fun Sezione(titolo: String) = Text(
    titolo,
    Modifier.padding(start = 4.dp, top = 10.dp).semantics { heading() },
    style = Stili.titoloSezione,
)

@Composable
private fun Decisione() {
    var esito by remember { mutableStateOf<String?>(null) }
    val scelta = esito
    if (scelta == null) {
        PannelloDecisione(
            "Trovato in una nota di Sara",
            "Dentista per Giulia, giovedì 14 gennaio alle 15.00",
            Azione("Aggiungi al calendario") { esito = "Dentista aggiunto al calendario" },
            alternative = listOf(Azione("Scarta") { esito = "Proposta scartata" }),
        )
    } else {
        RigaEsito(scelta, { esito = null })
    }
}

@Composable
private fun Elenco() = SchedaElenco {
    Riga("Cena della vigilia dai nonni", dettaglio = "Domani, tutta la famiglia", valore = "20.00", premi = {}) {
        IconaSuFondo(IconaVoce.CASA)
    }
    Divisorio()
    Riga(
        "Bolletta della luce",
        dettaglio = "Scade lunedì 28",
        valore = "84,30 €",
        urgente = true,
        lettura = "Bolletta della luce, scade lunedì 28, 84 euro e 30",
        premi = {},
    ) { IconaSuFondo(IconaVoce.BOLLETTE) }
    IconaVoce.entries.drop(1).filter { it != IconaVoce.BOLLETTE }.forEach {
        Divisorio()
        Riga(it.name.lowercase().replaceFirstChar(Char::uppercase)) { IconaSuFondo(it) }
    }
    Divisorio()
    RigaErrore("Ricetta.jpg", "Non riesco a leggere il file", {})
}

@Composable
private fun Calendario() {
    val oggi = LocalDate.of(2026, 12, 23)
    var scelto by remember { mutableStateOf(LocalDate.of(2026, 12, 28)) }
    var filtro by remember { mutableStateOf(0) }
    Filtri(listOf("Tutto", "Eventi", "Pagamenti"), filtro, { filtro = it })
    MeseCalendario(YearMonth.of(2026, 12), scelto, oggi, setOf(oggi, LocalDate.of(2026, 12, 28)), { scelto = it })
}

@Composable
private fun Lista() = SchedaElenco {
    var latte by remember { mutableStateOf(false) }
    VoceLista("Latte", latte, { latte = it }, quantita = "2 litri")
    Divisorio()
    var uova by remember { mutableStateOf(true) }
    VoceLista("Uova", uova, { uova = it }, quantita = "6")
}

@Composable
private fun Chat() {
    DomandaChat("Quanto ho speso di bollo auto l’anno scorso?")
    RispostaChat("Un solo pagamento, il 28 gennaio 2025.", dato = "214,60 €") {
        SchedaAzione("Bollo auto", "Giovedì 28 gennaio 2027", Azione("Annulla") {})
    }
}

@Composable
private fun Moduli() {
    var usaApp by remember { mutableStateOf(true) }
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        RiquadroScelta("Userà l’app", "Lo inviti con il suo account Google", usaApp, { usaApp = true }, Modifier.fillMaxWidth())
        RiquadroScelta("Non userà l’app", "Serve a raggruppare documenti ed eventi", !usaApp, { usaApp = false }, Modifier.fillMaxWidth())
    }
    CampoTesto("Nome", rememberTextFieldState("Paola"))
    CampoTesto("Email Google", rememberTextFieldState("paola@"), errore = "Controlla l’indirizzo")
    CampoTesto("Soprannomi", rememberTextFieldState(), esempio = "Giuli, la piccola")
    Pulsante("Aggiungi un membro", {}, Modifier.fillMaxWidth(), StilePulsante.AZIONE, icona = Icone.aggiungi)
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icone.scansiona, null, tint = Colori.bosco)
        PulsanteIcona(Icone.invia, "Invia", {}, fondo = Colori.sole)
        PulsanteIcona(Icone.cronologia, "Conversazioni precedenti", {})
        PulsanteIcona(Icone.riduci, "Riduci", {})
    }
    var colore by remember { mutableStateOf(ColorePersona.GERMOGLIO) }
    SceltaColore(colore, { colore = it })
    AzioneDistruttiva("Rimuovi dalla famiglia", {})
    AzioneDistruttiva("Revoca l’invito", {}, abilitata = false)
}

@Preview(heightDp = 2600)
@Composable
private fun AnteprimaCatalogo() = TemaForesta { Catalogo() }
