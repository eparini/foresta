package app.foresta.dati

import app.foresta.contratto.models.CampoAzzerabile
import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.Contenuto
import app.foresta.contratto.models.Famiglia
import app.foresta.contratto.models.IconaArea
import app.foresta.contratto.models.Io
import app.foresta.contratto.models.ModificaContenuto
import app.foresta.contratto.models.ModificaMembro
import app.foresta.contratto.models.Problema
import app.foresta.contratto.models.Ruolo
import app.foresta.contratto.models.StatoContenuto
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FormatoJsonTest {
    @Test
    fun `campi e valori sconosciuti sono tollerati`() {
        val famiglia = FormatoJson.decodeFromString(
            Famiglia.serializer(),
            """
            {"id":"01JFRX0000000000000000000A","nome":"Casa nostra","motto":"nuovo campo",
             "membri":[{"id":"01JFRX0000000000000000000B","nome":"Ema","soprannomi":[],"colore":"corallo",
                        "haAccount":true,"ruolo":"ospite","fotoVersione":null,"etag":"\"1\"","eta":40}],
             "inviti":[],
             "aree":[{"id":"area-orto","nome":"Orto","icona":"pianta","archiviata":false,"protetta":false,"etag":"\"1\""}]}
            """,
        )
        assertEquals(Colore.bosco, famiglia.membri[0].colore)
        // Un ruolo sconosciuto non dà mai i comandi dell'amministratore.
        assertEquals(Ruolo.membro, famiglia.membri[0].ruolo)
        assertEquals(IconaArea.altro, famiglia.aree[0].icona)
    }

    @Test
    fun `un campo nullo si puo anche omettere`() {
        val io = FormatoJson.decodeFromString(
            Io.serializer(),
            """{"utenteId":"01JFRX0000000000000000000A","email":"paola@example.com","invitiRicevuti":[],"puoCreareFamiglia":false}""",
        )
        assertNull(io.membroId)
        assertNull(io.ruolo)
    }

    @Test
    fun `un codice di errore sconosciuto non impedisce di leggere il problema`() {
        val problema = FormatoJson.decodeFromString(Problema.serializer(), """{"title":"?","status":409,"codice":"mai_visto"}""")
        assertEquals(CodiceErrore.errore_interno, problema.codice)
    }

    @Test
    fun `una modifica contiene solo i campi cambiati`() {
        val corpo = FormatoJson.encodeToString(ModificaMembro.serializer(), ModificaMembro(colore = Colore.lilla))
        assertEquals("""{"colore":"lilla"}""", corpo)
    }

    @Test
    fun `F-SEZ-04 un contenuto con file e valori sconosciuti si legge`() {
        val contenuto = FormatoJson.decodeFromString(
            Contenuto.serializer(),
            nota()
                .replace("\"stato\":\"pronto\"", "\"stato\":\"in_viaggio\"")
                .replace("\"scadenza\":null", "\"scadenza\":\"2027-01-15\"")
                .replace("\"file\":null", """"file":{"nomeOriginale":"bolletta.pdf","mime":"application/pdf","byte":1200,"pagine":2,"trascrivibile":false,"testoRicercabile":true}"""),
        )
        assertEquals("bolletta.pdf", contenuto.documento?.nomeOriginale)
        // Uno stato nuovo non deve far girare per sempre l'indicatore di elaborazione.
        assertEquals(StatoContenuto.pronto, contenuto.stato)
        assertEquals(LocalDate.of(2027, 1, 15), contenuto.datiEstratti.scadenza)
    }

    @Test
    fun `F-CAT-03 una domanda su un campo sconosciuto si legge`() {
        val contenuto = FormatoJson.decodeFromString(
            Contenuto.serializer(),
            nota().replace("\"domandaVerifica\":null", """"domandaVerifica":{"id":"d","campo":"garanzia","domanda":"Quanto dura?","opzioni":[]}"""),
        )
        assertEquals("garanzia", contenuto.domandaVerifica?.campo)
    }

    @Test
    fun `F-CAT-05 i campi da azzerare si scrivono come nel contratto`() {
        val corpo = FormatoJson.encodeToString(ModificaContenuto.serializer(), ModificaContenuto(campiDaAzzerare = setOf(CampoAzzerabile.scadenza)))
        assertEquals("""{"campiDaAzzerare":["scadenza"]}""", corpo)
    }
}
